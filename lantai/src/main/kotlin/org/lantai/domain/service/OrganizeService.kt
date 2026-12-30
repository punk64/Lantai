package org.lantai.domain.service

import io.github.oshai.kotlinlogging.KotlinLogging
import org.lantai.domain.model.Book
import org.lantai.domain.model.BookMetadata
import org.lantai.domain.model.BookWithMedia
import org.lantai.domain.model.DomainEvent
import org.lantai.domain.model.Library
import org.lantai.domain.model.OrganizeField
import org.lantai.domain.model.OrganizeJob
import org.lantai.domain.model.OrganizeJobError
import org.lantai.domain.model.OrganizeLayer
import org.lantai.domain.model.OrganizeRule
import org.lantai.domain.model.ScrapeMatch
import org.lantai.domain.model.Series
import org.lantai.domain.model.SeriesMetadata
import org.lantai.domain.persistence.BookMetadataRepository
import org.lantai.domain.persistence.BookRepository
import org.lantai.domain.persistence.LibraryRepository
import org.lantai.domain.persistence.MediaRepository
import org.lantai.domain.persistence.OrganizeJobRepository
import org.lantai.domain.persistence.OrganizeRuleRepository
import org.lantai.domain.persistence.OrganizeTargetRepository
import org.lantai.domain.persistence.ScrapeMatchRepository
import org.lantai.domain.persistence.SeriesMetadataRepository
import org.lantai.domain.persistence.SeriesRepository
import org.lantai.infrastructure.metadata.SeriesMetadataFromBookProvider
import org.lantai.infrastructure.metadata.SeriesTitleCleaner
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDateTime
import java.util.UUID
import kotlin.io.path.toPath

private val logger = KotlinLogging.logger {}

data class OrganizePlanEntry(
  val bookId: String,
  val title: String,
  val sourcePath: String,
  val targetPath: String,
  val relativePath: String,
  val seriesName: String?,
  val mode: String,
  val conflict: Boolean,
)

data class OrganizePreview(
  val ruleId: String,
  val ruleName: String,
  val sourceLibraryId: String,
  val targetLibraryId: String,
  val total: Int,
  val entries: List<OrganizePlanEntry>,
)

@Service
class OrganizeService(
  private val organizeRuleRepository: OrganizeRuleRepository,
  private val organizeTargetRepository: OrganizeTargetRepository,
  private val organizeJobRepository: OrganizeJobRepository,
  private val libraryRepository: LibraryRepository,
  private val bookRepository: BookRepository,
  private val bookMetadataRepository: BookMetadataRepository,
  private val seriesRepository: SeriesRepository,
  private val seriesMetadataRepository: SeriesMetadataRepository,
  private val mediaRepository: MediaRepository,
  private val scrapeMatchRepository: ScrapeMatchRepository,
  private val seriesLifecycle: SeriesLifecycle,
  private val fileSystemScanner: FileSystemScanner,
  private val seriesMetadataFromBookProviders: List<SeriesMetadataFromBookProvider>,
  private val eventPublisher: ApplicationEventPublisher,
) {
  fun listRules(): List<OrganizeRule> {
    if (organizeRuleRepository.count() == 0L) {
      organizeRuleRepository.insert(OrganizeRule.typeYear())
      organizeRuleRepository.insert(OrganizeRule.typeSeries())
    }
    return organizeRuleRepository.findAll()
  }

  fun getRule(id: String): OrganizeRule =
    organizeRuleRepository.findByIdOrNull(id) ?: throw NoSuchElementException("Organize rule $id does not exist")

  fun createRule(
    name: String,
    layers: List<OrganizeLayer>,
  ): OrganizeRule {
    require(name.isNotBlank()) { "Rule name must not be blank" }
    require(layers.isNotEmpty()) { "Rule must contain at least one layer" }
    val rule = OrganizeRule(name = name.trim(), layers = layers)
    organizeRuleRepository.insert(rule)
    return rule
  }

  fun updateRule(
    id: String,
    name: String,
    layers: List<OrganizeLayer>,
  ): OrganizeRule {
    require(name.isNotBlank()) { "Rule name must not be blank" }
    require(layers.isNotEmpty()) { "Rule must contain at least one layer" }
    val existing = getRule(id)
    val updated = existing.copy(name = name.trim(), layers = layers, lastModifiedDate = LocalDateTime.now())
    organizeRuleRepository.update(updated)
    return updated
  }

  fun deleteRule(id: String) {
    organizeRuleRepository.delete(id)
  }

  fun listTargets(): List<String> = organizeTargetRepository.findAllLibraryIds()

  fun markTarget(libraryId: String) {
    val library = libraryRepository.findByIdOrNull(libraryId) ?: throw NoSuchElementException("Library $libraryId does not exist")
    require(library.type == Library.Type.LOCAL) { "Only local libraries can be organize targets" }
    organizeTargetRepository.add(libraryId)
  }

  fun unmarkTarget(libraryId: String) {
    organizeTargetRepository.remove(libraryId)
  }

  fun preview(
    sourceLibraryId: String,
    targetLibraryId: String,
    ruleId: String,
    bookIds: Collection<String>? = null,
  ): OrganizePreview {
    val source = libraryRepository.findByIdOrNull(sourceLibraryId) ?: throw NoSuchElementException("Library $sourceLibraryId does not exist")
    val target = libraryRepository.findByIdOrNull(targetLibraryId) ?: throw NoSuchElementException("Library $targetLibraryId does not exist")
    validateLibraries(source, target)
    val rule = getRule(ruleId)
    val planned = planBooks(source, target, rule, bookIds)
    return OrganizePreview(
      ruleId = rule.id,
      ruleName = rule.name,
      sourceLibraryId = source.id,
      targetLibraryId = target.id,
      total = planned.size,
      entries =
        planned.map {
          OrganizePlanEntry(
            bookId = it.book.id,
            title = it.metadata.title.ifBlank { it.book.name },
            sourcePath = it.book.path.toString(),
            targetPath = it.targetFile.toString(),
            relativePath = target.path.relativize(it.targetFile).toString().replace(File.separatorChar, '/'),
            seriesName = it.metaSeriesName,
            mode = it.mode,
            conflict = it.conflict,
          )
        },
    )
  }

  fun createJob(
    sourceLibraryId: String,
    targetLibraryId: String,
    ruleId: String,
    deleteSource: Boolean = false,
    bookIds: Collection<String>? = null,
  ): OrganizeJob {
    val source = libraryRepository.findByIdOrNull(sourceLibraryId) ?: throw NoSuchElementException("Library $sourceLibraryId does not exist")
    val target = libraryRepository.findByIdOrNull(targetLibraryId) ?: throw NoSuchElementException("Library $targetLibraryId does not exist")
    validateLibraries(source, target)
    getRule(ruleId)
    if (!organizeTargetRepository.exists(target.id)) {
      require(bookRepository.findAllIdsByLibraryId(target.id).isEmpty()) {
        "Target library ${target.name} must be empty or already be marked as an organize target"
      }
      organizeTargetRepository.add(target.id)
    }
    organizeJobRepository
      .findActive()
      .firstOrNull { it.sourceLibraryId == source.id && it.targetLibraryId == target.id }
      ?.let { throw IllegalStateException("An organize job is already queued or running for these libraries") }
    val job =
      OrganizeJob(
        ruleId = ruleId,
        sourceLibraryId = source.id,
        targetLibraryId = target.id,
        deleteSource = deleteSource,
        bookIds = bookIds?.takeIf { it.isNotEmpty() }?.toList(),
      )
    organizeJobRepository.insert(job)
    return job
  }

  fun runJob(jobId: String) {
    val job = organizeJobRepository.findByIdOrNull(jobId) ?: throw NoSuchElementException("Organize job $jobId does not exist")
    if (job.state == OrganizeJob.STATE_SUCCEEDED) return
    val source = libraryRepository.findByIdOrNull(job.sourceLibraryId) ?: throw NoSuchElementException("Library ${job.sourceLibraryId} does not exist")
    val target = libraryRepository.findByIdOrNull(job.targetLibraryId) ?: throw NoSuchElementException("Library ${job.targetLibraryId} does not exist")
    val rule = getRule(job.ruleId)
    var current = job.copy(state = OrganizeJob.STATE_RUNNING, lastModifiedDate = LocalDateTime.now())
    organizeJobRepository.update(current)
    try {
      validateLibraries(source, target)
      val planned = planBooks(source, target, rule, job.bookIds)
      current = current.copy(total = current.processed + planned.size)
      organizeJobRepository.update(current)
      val cache = TargetSeriesCache(target)
      val touchedSourceSeriesIds = linkedSetOf<String>()

      planned.forEach { plan ->
        try {
          val sourceDeleted = transferBook(plan, target, rule, job.deleteSource, cache)
          current =
            current.copy(
              processed = current.processed + 1,
              moved = current.moved + 1,
              deletedSourceCount = current.deletedSourceCount + if (sourceDeleted) 1 else 0,
            )
          plan.book.seriesId.takeIf { it.isNotBlank() }?.let { touchedSourceSeriesIds += it }
        } catch (e: Exception) {
          logger.warn(e) { "Failed to organize book ${plan.book.id} (${plan.book.path})" }
          current =
            current.copy(
              processed = current.processed + 1,
              failed = current.failed + 1,
              errors =
                current.errors +
                  OrganizeJobError(
                    bookId = plan.book.id,
                    sourcePath = plan.book.path.toString(),
                    message = e.message ?: e.javaClass.simpleName,
                  ),
            )
        }
        organizeJobRepository.update(current)
      }

      cache.touchedIds.forEach { seriesId ->
        seriesRepository.findByIdOrNull(seriesId)?.let { series ->
          if (series.deletedDate == null) seriesLifecycle.sortBooks(series)
        }
      }

      touchedSourceSeriesIds.forEach { seriesId ->
        val series = seriesRepository.findByIdOrNull(seriesId) ?: return@forEach
        if (series.deletedDate != null) return@forEach
        val remaining = bookRepository.findAllBySeriesId(seriesId).count { it.deletedDate == null && it.libraryId == source.id }
        if (remaining == 0) {
          logger.info { "Soft deleting emptied source series: $seriesId" }
          seriesLifecycle.softDeleteMany(listOf(series))
        }
      }

      current = current.copy(state = OrganizeJob.STATE_SUCCEEDED, lastModifiedDate = LocalDateTime.now())
      organizeJobRepository.update(current)
      logger.info {
        "Organize job ${job.id} finished: total=${current.total} moved=${current.moved} failed=${current.failed} deletedSource=${current.deletedSourceCount} rule=${rule.id}"
      }
    } catch (e: Exception) {
      logger.error(e) { "Organize job ${job.id} failed" }
      organizeJobRepository.update(current.copy(state = OrganizeJob.STATE_FAILED, lastModifiedDate = LocalDateTime.now()))
      throw e
    }
  }

  fun listJobs(limit: Int = 20): List<OrganizeJob> = organizeJobRepository.findRecent(limit)

  fun getJob(id: String): OrganizeJob =
    organizeJobRepository.findByIdOrNull(id) ?: throw NoSuchElementException("Organize job $id does not exist")

  private data class PlannedBook(
    val book: Book,
    val metadata: BookMetadata,
    val sourceSeries: Series?,
    val sourceSeriesMetadata: SeriesMetadata?,
    val metaSeriesName: String?,
    val targetFile: Path,
    val mode: String,
    val conflict: Boolean,
  )

  private inner class TargetSeriesCache(
    val targetLibrary: Library,
  ) {
    val byKey: MutableMap<String, Series> = mutableMapOf()
    val byUrl: MutableMap<String, Series> = mutableMapOf()
    val touchedIds: MutableSet<String> = linkedSetOf()

    init {
      seriesRepository
        .findAllByLibraryId(targetLibrary.id)
        .filter { it.deletedDate == null && it.excludedDate == null }
        .forEach {
          byKey[normalizeSeriesName(it.name)] = it
          byUrl[it.url.toString()] = it
        }
    }
  }

  private fun planBooks(
    source: Library,
    target: Library,
    rule: OrganizeRule,
    bookIds: Collection<String>?,
  ): List<PlannedBook> {
    val targetRoot = target.path.normalize()
    val candidates =
      (
        if (bookIds != null) {
          bookIds.chunked(100).flatMap { chunk -> bookRepository.findAllByIds(chunk) }
        } else {
          bookRepository.findAllIdsByLibraryId(source.id).chunked(100).flatMap { chunk -> bookRepository.findAllByIds(chunk) }
        }
      ).filter { it.libraryId == source.id && it.deletedDate == null && it.excludedDate == null }

    val metadataByBook =
      candidates
        .map { it.id }
        .chunked(100)
        .flatMap { chunk -> bookMetadataRepository.findAllByIds(chunk) }
        .associateBy { it.bookId }
    val seriesById =
      candidates
        .map { it.seriesId }
        .filter { it.isNotBlank() }
        .distinct()
        .chunked(100)
        .flatMap { chunk -> seriesRepository.findAllByIds(chunk) }
        .associateBy { it.id }
    val seriesMetadataById = mutableMapOf<String, SeriesMetadata>()
    seriesById.keys.forEach { seriesId ->
      seriesMetadataRepository.findByIdOrNull(seriesId)?.let { seriesMetadataById[seriesId] = it }
    }

    return candidates.mapNotNull { book ->
      val metadata = metadataByBook[book.id] ?: return@mapNotNull null
      val sourceSeries = seriesById[book.seriesId]
      val sourceSeriesMetadata = seriesMetadataById[book.seriesId]
      val metaSeriesName = resolveMetaSeriesName(book, sourceSeries, sourceSeriesMetadata, source)
      val segments =
        rule.layers
          .map { layer -> layerValue(layer, metadata, sourceSeries, sourceSeriesMetadata, metaSeriesName) }
          .ifEmpty { listOf(layerValue(OrganizeLayer(OrganizeField.GENRE), metadata, sourceSeries, sourceSeriesMetadata, metaSeriesName)) }
      val targetDir = targetRoot.resolve(segments.joinToString(File.separator)).normalize()
      require(targetDir.startsWith(targetRoot)) { "Target path escapes the target library root: $targetDir" }
      val candidateFile = targetDir.resolve(book.path.fileName.toString())
      val (targetFile, conflict) = resolveCandidate(candidateFile, book.path)
      PlannedBook(
        book = book,
        metadata = metadata,
        sourceSeries = sourceSeries,
        sourceSeriesMetadata = sourceSeriesMetadata,
        metaSeriesName = metaSeriesName,
        targetFile = targetFile,
        mode = if (sameStore(book.path, targetRoot)) "HARDLINK" else "COPY",
        conflict = conflict,
      )
    }
  }

  private fun transferBook(
    plan: PlannedBook,
    target: Library,
    rule: OrganizeRule,
    deleteSource: Boolean,
    cache: TargetSeriesCache,
  ): Boolean {
    val sourceFile = plan.book.path
    if (!Files.exists(sourceFile)) throw IOException("Source file does not exist: $sourceFile")
    val targetFile = plan.targetFile
    val targetDir = targetFile.parent
    Files.createDirectories(targetDir)
    val sourceSize = Files.size(sourceFile)
    var createdTarget: Path? = null

    try {
      val alreadyLinked = Files.exists(targetFile) && runCatching { Files.isSameFile(targetFile, sourceFile) }.getOrDefault(false)
      if (!alreadyLinked) {
        if (Files.exists(targetFile)) throw FileAlreadyExistsException(targetFile.toString())
        if (sameStore(sourceFile, targetDir)) {
          try {
            Files.createLink(targetFile, sourceFile)
          } catch (e: Exception) {
            logger.info { "Hardlink not possible (${e.message}), copying instead: $sourceFile -> $targetFile" }
            copyFile(sourceFile, targetFile)
          }
        } else {
          copyFile(sourceFile, targetFile)
        }
        createdTarget = targetFile
      }
      if (!Files.exists(targetFile) || Files.size(targetFile) != sourceSize) {
        throw IOException("Target file verification failed: $targetFile")
      }

      val targetSeries = resolveTargetSeries(plan, target, rule, targetDir, targetFile, cache)
      val baseName = targetFile.fileName.toString().substringBeforeLast('.', targetFile.fileName.toString())
      val updated =
        plan.book.copy(
          name = SeriesTitleCleaner.clean(baseName) ?: baseName,
          url = targetFile.toUri().toURL(),
          fileLastModified = Files.readAttributes(targetFile, BasicFileAttributes::class.java).getUpdatedTime(),
          fileSize = sourceSize,
          seriesId = targetSeries.series.id,
          libraryId = target.id,
          oneshot = targetSeries.oneshot,
          deletedDate = null,
          excludedDate = null,
          lastModifiedDate = LocalDateTime.now(),
        )
      bookRepository.update(updated)
      eventPublisher.publishEvent(DomainEvent.BookUpdated(updated))

      val copiedSidecars = copySidecars(sourceFile, targetFile, targetDir)

      if (deleteSource) {
        val deleted = Files.deleteIfExists(sourceFile)
        copiedSidecars.forEach { sidecar -> runCatching { Files.deleteIfExists(sidecar) } }
        return deleted
      }
      return false
    } catch (e: Exception) {
      createdTarget?.let { runCatching { Files.deleteIfExists(it) } }
      throw e
    }
  }

  private data class TargetSeries(
    val series: Series,
    val oneshot: Boolean,
  )

  private fun resolveTargetSeries(
    plan: PlannedBook,
    target: Library,
    rule: OrganizeRule,
    targetDir: Path,
    targetFile: Path,
    cache: TargetSeriesCache,
  ): TargetSeries {
    val metaSeriesName = plan.metaSeriesName
    if (!metaSeriesName.isNullOrBlank()) {
      val key = normalizeSeriesName(metaSeriesName)
      val existing = cache.byKey[key]
      if (existing != null) {
        mergeSeriesMetadata(existing.id, plan.sourceSeriesMetadata)
        cache.touchedIds += existing.id
        return TargetSeries(existing, false)
      }
      val created =
        createSeriesWithMetadata(
          target,
          metaSeriesName.trim(),
          targetDir.toUri().toURL(),
          false,
          plan.sourceSeriesMetadata,
        )
      cache.byKey[key] = created
      cache.byUrl[created.url.toString()] = created
      cache.touchedIds += created.id
      return TargetSeries(created, false)
    }
    if (rule.layers.size <= 1) {
      val base = targetFile.fileName.toString().substringBeforeLast('.', targetFile.fileName.toString())
      val name = SeriesTitleCleaner.clean(base) ?: base
      val created =
        seriesLifecycle.createSeries(
          Series(
            name = name,
            url = targetFile.toUri().toURL(),
            fileLastModified = LocalDateTime.now(),
            libraryId = target.id,
            oneshot = true,
          ),
        )
      cache.byKey[normalizeSeriesName(name)] = created
      cache.byUrl[created.url.toString()] = created
      cache.touchedIds += created.id
      return TargetSeries(created, true)
    }
    val dirUrl = targetDir.toUri().toURL()
    val existing = cache.byUrl[dirUrl.toString()]
    if (existing != null) {
      mergeSeriesMetadata(existing.id, plan.sourceSeriesMetadata)
      cache.touchedIds += existing.id
      return TargetSeries(existing, existing.oneshot)
    }
    val dirName = targetDir.fileName?.toString().orEmpty()
    val name = SeriesTitleCleaner.clean(dirName)?.takeIf { it.isNotBlank() } ?: dirName
    val created = createSeriesWithMetadata(target, name, dirUrl, false, plan.sourceSeriesMetadata)
    cache.byKey[normalizeSeriesName(name)] = created
    cache.byUrl[created.url.toString()] = created
    cache.touchedIds += created.id
    return TargetSeries(created, false)
  }

  private fun createSeriesWithMetadata(
    targetLibrary: Library,
    name: String,
    url: URL,
    oneshot: Boolean,
    sourceMetadata: SeriesMetadata?,
  ): Series {
    val created =
      seriesLifecycle.createSeries(
        Series(
          name = name,
          url = url,
          fileLastModified = LocalDateTime.now(),
          libraryId = targetLibrary.id,
          oneshot = oneshot,
        ),
      )
    if (sourceMetadata != null) {
      val metadata = seriesMetadataRepository.findById(created.id)
      seriesMetadataRepository.update(
        metadata.copy(
          title = name,
          titleSort = name,
          summary = sourceMetadata.summary,
          publisher = sourceMetadata.publisher,
          region = sourceMetadata.region,
          language = sourceMetadata.language,
          ageRating = sourceMetadata.ageRating,
          status = sourceMetadata.status,
          genres = metadata.genres + sourceMetadata.genres,
          tags = metadata.tags + sourceMetadata.tags,
        ),
      )
    }
    return created
  }

  private fun mergeSeriesMetadata(
    seriesId: String,
    sourceMetadata: SeriesMetadata?,
  ) {
    if (sourceMetadata == null) return
    val target = seriesMetadataRepository.findByIdOrNull(seriesId) ?: return
    val genres = target.genres + sourceMetadata.genres
    val tags = target.tags + sourceMetadata.tags
    if (genres != target.genres || tags != target.tags) {
      seriesMetadataRepository.update(target.copy(genres = genres, tags = tags))
    }
  }

  private fun resolveMetaSeriesName(
    book: Book,
    series: Series?,
    seriesMetadata: SeriesMetadata?,
    library: Library,
  ): String? {
    if (series != null && seriesMetadata != null && seriesMetadata.title.isNotBlank()) {
      val scrapedTitle =
        scrapeMatchRepository
          .findBySeriesId(series.id)
          .any { it.status == ScrapeMatch.Status.APPLIED && it.appliedFields.contains("title") }
      if (scrapedTitle) return seriesMetadata.title
      val cleanedFolder = SeriesTitleCleaner.clean(series.name) ?: series.name
      if (seriesMetadata.title != series.name && seriesMetadata.title != cleanedFolder) return seriesMetadata.title
    }
    val media = mediaRepository.findByIdOrNull(book.id) ?: return null
    return seriesMetadataFromBookProviders.firstNotNullOfOrNull { provider ->
      runCatching {
        provider
          .getSeriesMetadataFromBook(BookWithMedia(book, media), library.importComicInfoSeriesAppendVolume)
          ?.title
          ?.takeIf { it.isNotBlank() }
      }.getOrNull()
    }
  }

  private fun layerValue(
    layer: OrganizeLayer,
    metadata: BookMetadata,
    series: Series?,
    seriesMetadata: SeriesMetadata?,
    metaSeriesName: String?,
  ): String {
    val raw =
      when (layer.field) {
        OrganizeField.GENRE ->
          (metadata.genres + (seriesMetadata?.genres ?: emptySet()))
            .filter { it.isNotBlank() }
            .minByOrNull { it.lowercase() }
            .orEmpty()
        OrganizeField.YEAR -> metadata.releaseDate?.year?.toString().orEmpty()
        OrganizeField.SERIES -> (metaSeriesName ?: series?.name).orEmpty()
        OrganizeField.AUTHOR -> metadata.authors.firstOrNull()?.name.orEmpty()
        OrganizeField.PUBLISHER -> metadata.publisher.ifBlank { seriesMetadata?.publisher.orEmpty() }
        OrganizeField.LANGUAGE -> metadata.language.ifBlank { seriesMetadata?.language.orEmpty() }
        OrganizeField.REGION -> seriesMetadata?.region.orEmpty()
      }
    val mapped = layer.mappings.entries.firstOrNull { it.key.equals(raw, ignoreCase = true) }?.value ?: raw
    val fallback = layer.fallback.ifBlank { layer.field.defaultFallback }
    return sanitizeSegment(mapped, fallback)
  }

  private fun sanitizeSegment(
    value: String,
    fallback: String,
  ): String {
    val cleaned =
      value
        .trim()
        .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        .trimEnd('.', ' ')
        .take(120)
    val result = cleaned.ifBlank { fallback }
    return if (Regex("""(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\..*)?$""").matches(result)) "_$result" else result
  }

  private fun resolveCandidate(
    candidate: Path,
    source: Path,
  ): Pair<Path, Boolean> {
    if (Files.notExists(candidate)) return candidate to false
    if (runCatching { Files.isSameFile(candidate, source) }.getOrDefault(false)) return candidate to false
    val fileName = candidate.fileName.toString()
    val base = fileName.substringBeforeLast('.', fileName)
    val ext = if (fileName.contains('.')) "." + fileName.substringAfterLast('.') else ""
    var index = 2
    while (true) {
      val alternative = candidate.resolveSibling("$base ($index)$ext")
      if (Files.notExists(alternative)) return alternative to true
      if (runCatching { Files.isSameFile(alternative, source) }.getOrDefault(false)) return alternative to false
      index++
    }
  }

  private fun sameStore(
    source: Path,
    target: Path,
  ): Boolean =
    runCatching {
      Files
        .getFileStore(source)
        .let { a ->
          Files.getFileStore(target).let { b -> a.name() == b.name() && a.type() == b.type() }
        }
    }.getOrDefault(false)

  private fun copyFile(
    source: Path,
    target: Path,
  ) {
    val temp = target.resolveSibling(".${target.fileName}.${UUID.randomUUID()}.tmp")
    try {
      Files.copy(source, temp, StandardCopyOption.COPY_ATTRIBUTES)
      if (Files.size(temp) != Files.size(source)) throw IOException("Copied file size mismatch: $target")
      try {
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
      } catch (e: Exception) {
        Files.move(temp, target)
      }
    } finally {
      runCatching { Files.deleteIfExists(temp) }
    }
  }

  private fun copySidecars(
    sourceFile: Path,
    targetFile: Path,
    targetDir: Path,
  ): List<Path> {
    val sourceName = sourceFile.fileName.toString()
    val targetName = targetFile.fileName.toString()
    val sourceBase = sourceName.substringBeforeLast('.', sourceName)
    val targetBase = targetName.substringBeforeLast('.', targetName)
    val transferred = mutableListOf<Path>()
    fileSystemScanner.scanBookSidecars(sourceFile).forEach { sidecar ->
      val sourceSidecar = sidecar.url.toURI().toPath()
      val sidecarName = sourceSidecar.fileName.toString()
      val targetSidecarName =
        if (sourceBase != targetBase && sidecarName.startsWith(sourceBase)) {
          targetBase + sidecarName.removePrefix(sourceBase)
        } else {
          sidecarName
        }
      val targetSidecar = targetDir.resolve(targetSidecarName)
      try {
        if (!Files.exists(targetSidecar)) {
          if (sameStore(sourceSidecar, targetDir)) {
            try {
              Files.createLink(targetSidecar, sourceSidecar)
            } catch (e: Exception) {
              copyFile(sourceSidecar, targetSidecar)
            }
          } else {
            copyFile(sourceSidecar, targetSidecar)
          }
        }
        if (Files.exists(targetSidecar)) transferred.add(sourceSidecar)
      } catch (e: Exception) {
        logger.warn(e) { "Failed to copy sidecar $sourceSidecar" }
      }
    }
    return transferred
  }

  private fun normalizeSeriesName(value: String): String = value.trim().lowercase().replace(Regex("\\s+"), " ")

  private fun validateLibraries(
    source: Library,
    target: Library,
  ) {
    require(source.id != target.id) { "Source and target libraries must be different" }
    require(source.type == Library.Type.LOCAL) { "Source library must be a local library" }
    require(target.type == Library.Type.LOCAL) { "Target library must be a local library" }
    val sourcePath = source.path.toAbsolutePath().normalize()
    val targetPath = target.path.toAbsolutePath().normalize()
    require(!sourcePath.startsWith(targetPath) && !targetPath.startsWith(sourcePath)) {
      "Source and target library roots must not be nested"
    }
  }
}
