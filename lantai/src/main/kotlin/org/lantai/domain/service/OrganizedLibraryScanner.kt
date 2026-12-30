package org.lantai.domain.service

import io.github.oshai.kotlinlogging.KotlinLogging
import org.lantai.domain.model.DirectoryNotFoundException
import org.lantai.domain.model.DomainEvent
import org.lantai.domain.model.Library
import org.lantai.domain.model.Series
import org.lantai.domain.persistence.BookRepository
import org.lantai.domain.persistence.LibraryRepository
import org.lantai.domain.persistence.SeriesRepository
import org.lantai.infrastructure.metadata.SeriesTitleCleaner
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.io.path.toPath

private val logger = KotlinLogging.logger {}

@Service
class OrganizedLibraryScanner(
  private val fileSystemScanner: FileSystemScanner,
  private val bookRepository: BookRepository,
  private val seriesRepository: SeriesRepository,
  private val seriesLifecycle: SeriesLifecycle,
  private val bookLifecycle: BookLifecycle,
  private val libraryRepository: LibraryRepository,
  private val eventPublisher: ApplicationEventPublisher,
) {
  fun scan(
    library: Library,
    scanDeep: Boolean = false,
  ) {
    logger.info { "Scan organized library: ${library.name} (${library.id})" }
    val root = Paths.get(library.root.toURI())
    val scanResult =
      try {
        fileSystemScanner.scanRootFolder(
          root,
          library.scanForceModifiedTime,
          library.oneshotsDirectory,
          library.scanCbx,
          library.scanPdf,
          library.scanEpub,
          library.scanTxt,
          library.scanDirectoryExclusions,
          volumeGrouping = library.volumeGrouping,
        )
      } catch (e: DirectoryNotFoundException) {
        library.copy(unavailableDate = LocalDateTime.now()).let {
          libraryRepository.update(it)
          eventPublisher.publishEvent(DomainEvent.LibraryUpdated(it))
        }
        throw e
      }

    if (library.unavailableDate != null) {
      library.copy(unavailableDate = null).let {
        libraryRepository.update(it)
        eventPublisher.publishEvent(DomainEvent.LibraryUpdated(it))
      }
    }

    val scannedBooks = scanResult.series.values.flatten().map { it.copy(libraryId = library.id) }
    val scannedUrls = scannedBooks.map { it.url }.toSet()
    val touchedSeriesIds = linkedSetOf<String>()

    scannedBooks.forEach { newBook ->
      val existing = bookRepository.findNotDeletedByLibraryIdAndUrlOrNull(library.id, newBook.url)
      if (existing != null) {
        val sizeChanged = existing.fileSize != newBook.fileSize
        if (existing.fileLastModified != newBook.fileLastModified || sizeChanged || existing.name != newBook.name) {
          bookRepository.update(
            existing.copy(
              name = newBook.name,
              fileLastModified = newBook.fileLastModified,
              fileSize = newBook.fileSize,
              fileHash = if (sizeChanged) "" else existing.fileHash,
              fileHashKoreader = if (sizeChanged) "" else existing.fileHashKoreader,
            ),
          )
        }
      } else {
        val depth = root.relativize(newBook.path).nameCount - 1
        val oneshot = depth <= 1
        val series =
          if (oneshot) {
            seriesLifecycle.createSeries(
              Series(
                name = newBook.name,
                url = newBook.url,
                fileLastModified = newBook.fileLastModified,
                libraryId = library.id,
                oneshot = true,
              ),
            )
          } else {
            val parent = newBook.path.parent
            val parentUrl = parent.toUri().toURL()
            seriesRepository.findNotDeletedByLibraryIdAndUrlOrNull(library.id, parentUrl)
              ?: seriesLifecycle.createSeries(
                Series(
                  name =
                    SeriesTitleCleaner.clean(parent.fileName?.toString().orEmpty())
                      ?: parent.fileName?.toString().orEmpty().ifBlank { parent.toString() },
                  url = parentUrl,
                  fileLastModified = newBook.fileLastModified,
                  libraryId = library.id,
                ),
              )
          }
        seriesLifecycle.addBooks(series, listOf(newBook.copy(oneshot = oneshot)))
        touchedSeriesIds += series.id
      }
    }

    val removed = bookRepository.findAllNotDeletedByLibraryIdAndUrlNotIn(library.id, scannedUrls)
    if (removed.isNotEmpty()) {
      logger.info { "Soft deleting books not on disk anymore: ${removed.size}" }
      bookLifecycle.softDeleteMany(removed)
      removed.map { it.seriesId }.filter { it.isNotBlank() }.forEach { touchedSeriesIds += it }
    }

    touchedSeriesIds.forEach { seriesId ->
      seriesRepository.findByIdOrNull(seriesId)?.let { series ->
        if (series.deletedDate == null) seriesLifecycle.sortBooks(series)
      }
    }

    seriesRepository
      .findAllByLibraryId(library.id)
      .filter { it.deletedDate == null }
      .forEach { series ->
        val remaining = bookRepository.findAllBySeriesId(series.id).count { it.deletedDate == null }
        if (remaining == 0) {
          logger.info { "Soft deleting empty series: ${series.id}" }
          seriesLifecycle.softDeleteMany(listOf(series))
        }
      }

    eventPublisher.publishEvent(DomainEvent.LibraryScanned(library))
  }
}
