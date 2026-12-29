package org.lantai.infrastructure.jooq.main

import org.lantai.domain.model.Author
import org.lantai.domain.model.BookMetadata
import org.lantai.domain.model.NotableEntity
import org.lantai.domain.model.WebLink
import org.lantai.domain.persistence.BookMetadataRepository
import org.lantai.infrastructure.jooq.LantaiLibraryCategory
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.infrastructure.jooq.TempTable.Companion.withTempTable
import org.lantai.infrastructure.metadata.AuthorNameCleaner
import org.lantai.jooq.main.Tables
import org.lantai.jooq.main.tables.records.BookMetadataRecord
import org.lantai.language.toCurrentTimeZone
import org.jooq.DSLContext
import org.jooq.impl.DSL.multiset
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneId

@Component
class BookMetadataDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
  @param:Value("#{@lantaiProperties.database.batchChunkSize}") private val batchSize: Int,
) : SplitDslDaoBase(dslRW, dslRO),
  BookMetadataRepository {
  private val d = Tables.BOOK_METADATA
  private val a = Tables.BOOK_METADATA_AUTHOR
  private val bt = Tables.BOOK_METADATA_TAG
  private val bl = Tables.BOOK_METADATA_LINK
  private val ne = Tables.BOOK_METADATA_NOTABLE_ENTITIES
  private val bg = Tables.BOOK_METADATA_GENRE

  override fun findById(bookId: String): BookMetadata = dslRO.find(listOf(bookId)).first()

  override fun findByIdOrNull(bookId: String): BookMetadata? = dslRO.find(listOf(bookId)).firstOrNull()

  override fun findAllByIds(bookIds: Collection<String>): Collection<BookMetadata> = dslRO.find(bookIds)

  private fun DSLContext.find(
    bookIds: Collection<String>,
  ) = this
    .select(
      d,
      // authors
      multiset(
        select(a.NAME, a.ROLE)
          .from(a)
          .where(a.BOOK_ID.eq(d.BOOK_ID)),
      ).convertFrom { results ->
        results.into(a).mapNotNull {
          Author(
            name = it.name,
            role = it.role,
          )
        }
      },
      // tags
      multiset(
        select(bt.TAG)
          .from(bt)
          .where(bt.BOOK_ID.eq(d.BOOK_ID)),
      ).convertFrom { result -> result.into(bt).mapNotNull { it.tag }.toSet() },
      // links
      multiset(
        select(bl.LABEL, bl.URL)
          .from(bl)
          .where(bl.BOOK_ID.eq(d.BOOK_ID)),
      ).convertFrom { result -> result.into(bl).mapNotNull { WebLink(it.label, URI(it.url)) } },
      // notable entities
      multiset(
        select(ne.KIND, ne.NAME)
          .from(ne)
          .where(ne.BOOK_ID.eq(d.BOOK_ID)),
      ).convertFrom { result -> result.into(ne).mapNotNull { NotableEntity(it.kind, it.name) } },
      // genres
      multiset(
        select(bg.GENRE)
          .from(bg)
          .where(bg.BOOK_ID.eq(d.BOOK_ID)),
      ).convertFrom { result -> result.into(bg).mapNotNull { it.genre }.toSet() },
    ).from(d)
    .where(d.BOOK_ID.`in`(bookIds))
    .fetch { record ->
      record.value1().toDomain(record.value2(), record.value3(), record.value4(), record.value5(), record.value6())
    }

  @Transactional
  override fun insert(metadata: BookMetadata) {
    insert(listOf(metadata))
  }

  @Transactional
  override fun insert(metadatas: Collection<BookMetadata>) {
    if (metadatas.isNotEmpty()) {
      metadatas.chunked(batchSize).forEach { chunk ->
        dslRW
          .batch(
            dslRW
              .insertInto(
                d,
                d.BOOK_ID,
                d.TITLE,
                d.TITLE_LOCK,
                d.SUMMARY,
                d.SUMMARY_LOCK,
                d.NUMBER,
                d.NUMBER_LOCK,
                d.NUMBER_SORT,
                d.NUMBER_SORT_LOCK,
                d.RELEASE_DATE,
                d.RELEASE_DATE_LOCK,
                d.AUTHORS_LOCK,
                d.NOTABLE_ENTITIES_LOCK,
                d.TAGS_LOCK,
                d.ISBN,
                d.ISBN_LOCK,
                d.LINKS_LOCK,
                d.PUBLISHER,
                d.PUBLISHER_LOCK,
                d.GENRES_LOCK,
                d.LANGUAGE,
                d.LANGUAGE_LOCK,
              ).values(
                null as String?,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
              ),
          ).also { step ->
            chunk.forEach {
              step.bind(
                it.bookId,
                it.title,
                it.titleLock,
                it.summary,
                it.summaryLock,
                it.number,
                it.numberLock,
                it.numberSort,
                it.numberSortLock,
                it.releaseDate,
                it.releaseDateLock,
                it.authorsLock,
                it.notableEntitiesLock,
                it.tagsLock,
                it.isbn,
                it.isbnLock,
                it.linksLock,
                it.publisher,
                it.publisherLock,
                it.genresLock,
                it.language,
                it.languageLock,
              )
            }
          }.execute()
      }

      dslRW.insertAuthors(metadatas)
      dslRW.insertNotableEntities(metadatas)
      dslRW.insertTags(metadatas)
      dslRW.insertLinks(metadatas)
      dslRW.insertGenres(metadatas)
    }
  }

  @Transactional
  override fun update(metadata: BookMetadata) {
    updateMetadata(metadata)
  }

  @Transactional
  override fun update(metadatas: Collection<BookMetadata>) {
    metadatas.forEach { updateMetadata(it) }
  }

  private fun stripLibraryCategory(metadata: BookMetadata): BookMetadata {
    val category = LantaiLibraryCategory.categoryOfBook(dslRW, metadata.bookId) ?: return metadata
    val existing = dslRW.select(bg.GENRE).from(bg).where(bg.BOOK_ID.eq(metadata.bookId)).fetchSet(bg.GENRE)
    if (existing.contains(category)) return metadata
    return metadata.copy(genres = metadata.genres - category)
  }

  private fun updateMetadata(metadata: BookMetadata) {
    dslRW
      .update(d)
      .set(d.TITLE, metadata.title)
      .set(d.TITLE_LOCK, metadata.titleLock)
      .set(d.SUMMARY, metadata.summary)
      .set(d.SUMMARY_LOCK, metadata.summaryLock)
      .set(d.NUMBER, metadata.number)
      .set(d.NUMBER_LOCK, metadata.numberLock)
      .set(d.NUMBER_SORT, metadata.numberSort)
      .set(d.NUMBER_SORT_LOCK, metadata.numberSortLock)
      .set(d.RELEASE_DATE, metadata.releaseDate)
      .set(d.RELEASE_DATE_LOCK, metadata.releaseDateLock)
      .set(d.AUTHORS_LOCK, metadata.authorsLock)
      .set(d.NOTABLE_ENTITIES_LOCK, metadata.notableEntitiesLock)
      .set(d.TAGS_LOCK, metadata.tagsLock)
      .set(d.ISBN, metadata.isbn)
      .set(d.ISBN_LOCK, metadata.isbnLock)
      .set(d.LINKS_LOCK, metadata.linksLock)
      .set(d.PUBLISHER, metadata.publisher)
      .set(d.PUBLISHER_LOCK, metadata.publisherLock)
      .set(d.GENRES_LOCK, metadata.genresLock)
      .set(d.LANGUAGE, metadata.language)
      .set(d.LANGUAGE_LOCK, metadata.languageLock)
      .set(d.LAST_MODIFIED_DATE, LocalDateTime.now(ZoneId.of("Z")))
      .where(d.BOOK_ID.eq(metadata.bookId))
      .execute()

    dslRW
      .deleteFrom(a)
      .where(a.BOOK_ID.eq(metadata.bookId))
      .execute()
    dslRW
      .deleteFrom(ne)
      .where(ne.BOOK_ID.eq(metadata.bookId))
      .execute()
    dslRW
      .deleteFrom(bt)
      .where(bt.BOOK_ID.eq(metadata.bookId))
      .execute()
    dslRW
      .deleteFrom(bl)
      .where(bl.BOOK_ID.eq(metadata.bookId))
      .execute()
    dslRW
      .deleteFrom(bg)
      .where(bg.BOOK_ID.eq(metadata.bookId))
      .execute()

    dslRW.insertAuthors(listOf(metadata))
    dslRW.insertNotableEntities(listOf(metadata))
    dslRW.insertTags(listOf(metadata))
    dslRW.insertLinks(listOf(metadata))
    dslRW.insertGenres(listOf(stripLibraryCategory(metadata)))
  }

  private fun DSLContext.insertAuthors(metadatas: Collection<BookMetadata>) {
    if (metadatas.any { it.authors.isNotEmpty() }) {
      metadatas.chunked(batchSize).forEach { chunk ->
        this
          .batch(
            this
              .insertInto(a, a.BOOK_ID, a.NAME, a.ROLE)
              .values(null as String?, null, null),
          ).also { step ->
            chunk.forEach { metadata ->
              AuthorNameCleaner.cleanAuthors(metadata.authors).forEach {
                step.bind(metadata.bookId, it.name, it.role)
              }
            }
          }.execute()
      }
    }
  }

  private fun DSLContext.insertNotableEntities(metadatas: Collection<BookMetadata>) {
    if (metadatas.any { it.notableEntities.isNotEmpty() }) {
      metadatas.chunked(batchSize).forEach { chunk ->
        this
          .batch(
            this
              .insertInto(ne, ne.BOOK_ID, ne.NAME, ne.KIND)
              .values(null as String?, null, null),
          ).also { step ->
            chunk.forEach { metadata ->
              metadata.notableEntities.forEach {
                step.bind(metadata.bookId, it.name, it.kind)
              }
            }
          }.execute()
      }
    }
  }

  private fun DSLContext.insertTags(metadatas: Collection<BookMetadata>) {
    if (metadatas.any { it.tags.isNotEmpty() }) {
      metadatas.chunked(batchSize).forEach { chunk ->
        this
          .batch(
            this
              .insertInto(bt, bt.BOOK_ID, bt.TAG)
              .values(null as String?, null),
          ).also { step ->
            chunk.forEach { metadata ->
              metadata.tags.forEach {
                step.bind(metadata.bookId, it)
              }
            }
          }.execute()
      }
    }
  }

  private fun DSLContext.insertGenres(metadatas: Collection<BookMetadata>) {
    if (metadatas.any { it.genres.isNotEmpty() }) {
      metadatas.chunked(batchSize).forEach { chunk ->
        this
          .batch(
            this
              .insertInto(bg, bg.BOOK_ID, bg.GENRE)
              .values(null as String?, null),
          ).also { step ->
            chunk.forEach { metadata ->
              metadata.genres.forEach {
                step.bind(metadata.bookId, it)
              }
            }
          }.execute()
      }
    }
  }

  private fun DSLContext.insertLinks(metadatas: Collection<BookMetadata>) {
    if (metadatas.any { it.links.isNotEmpty() }) {
      metadatas.chunked(batchSize).forEach { chunk ->
        this
          .batch(
            this
              .insertInto(bl, bl.BOOK_ID, bl.LABEL, bl.URL)
              .values(null as String?, null, null),
          ).also { step ->
            chunk.forEach { metadata ->
              metadata.links.forEach {
                step.bind(metadata.bookId, it.label, it.url.toString())
              }
            }
          }.execute()
      }
    }
  }

  @Transactional
  override fun delete(bookId: String) {
    dslRW.deleteFrom(a).where(a.BOOK_ID.eq(bookId)).execute()
    dslRW.deleteFrom(ne).where(ne.BOOK_ID.eq(bookId)).execute()
    dslRW.deleteFrom(bt).where(bt.BOOK_ID.eq(bookId)).execute()
    dslRW.deleteFrom(bl).where(bl.BOOK_ID.eq(bookId)).execute()
    dslRW.deleteFrom(bg).where(bg.BOOK_ID.eq(bookId)).execute()
    dslRW.deleteFrom(d).where(d.BOOK_ID.eq(bookId)).execute()
  }

  @Transactional
  override fun delete(bookIds: Collection<String>) {
    dslRW.withTempTable(batchSize, bookIds).use { tempTable ->
      val dsl = tempTable.dsl
      dsl.deleteFrom(a).where(a.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
      dsl.deleteFrom(ne).where(ne.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
      dsl.deleteFrom(bt).where(bt.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
      dsl.deleteFrom(bl).where(bl.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
      dsl.deleteFrom(bg).where(bg.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
      dsl.deleteFrom(d).where(d.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
    }
  }

  override fun count(): Long = dslRO.fetchCount(d).toLong()

  private fun BookMetadataRecord.toDomain(
    authors: List<Author>,
    tags: Set<String>,
    links: List<WebLink>,
    notableEntities: List<NotableEntity>,
    genres: Set<String>,
  ) = BookMetadata(
    title = title,
    summary = summary,
    number = number,
    numberSort = numberSort,
    releaseDate = releaseDate,
    authors = authors,
    notableEntities = notableEntities,
    tags = tags,
    isbn = isbn,
    links = links,
    publisher = publisher,
    genres = genres,
    language = language,
    bookId = bookId,
    createdDate = createdDate.toCurrentTimeZone(),
    lastModifiedDate = lastModifiedDate.toCurrentTimeZone(),
    titleLock = titleLock,
    summaryLock = summaryLock,
    numberLock = numberLock,
    numberSortLock = numberSortLock,
    releaseDateLock = releaseDateLock,
    authorsLock = authorsLock,
    notableEntitiesLock = notableEntitiesLock,
    tagsLock = tagsLock,
    isbnLock = isbnLock,
    linksLock = linksLock,
    publisherLock = publisherLock,
    genresLock = genresLock,
    languageLock = languageLock,
  )
}
