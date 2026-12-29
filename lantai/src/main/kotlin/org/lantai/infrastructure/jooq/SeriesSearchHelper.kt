package org.lantai.infrastructure.jooq

import io.github.oshai.kotlinlogging.KotlinLogging
import org.lantai.domain.model.Media
import org.lantai.domain.model.MediaType
import org.lantai.domain.model.ReadStatus
import org.lantai.domain.model.SearchCondition
import org.lantai.domain.model.SearchContext
import org.lantai.domain.model.SearchOperator
import org.lantai.domain.model.SeriesMetadata
import org.lantai.jooq.main.Tables
import org.jooq.Condition
import org.jooq.impl.DSL

private val logger = KotlinLogging.logger {}

/**
 * Helper class to generate a Jooq Condition from a [SearchCondition.Series] and [SearchContext]
 */
class SeriesSearchHelper(
  val context: SearchContext,
) {
  fun toCondition(searchCondition: SearchCondition.Series?): Pair<Condition, Set<RequiredJoin>> {
    val base = toCondition()
    val search = toConditionInternal(searchCondition)
    return search.first.and(base.first) to (search.second + base.second)
  }

  fun toCondition(): Pair<Condition, Set<RequiredJoin>> {
    val restrictions = ContentRestrictionsSearchHelper(context.restrictions).toCondition()
    val authorizedLibraries = toConditionInternal(context.libraryIds)
    val visible = notHiddenOnlineSeries(Tables.SERIES.ID)
    val readable = readableSeriesCondition()
    return restrictions.first
      .and(authorizedLibraries.first)
      .and(visible)
      .and(readable) to (restrictions.second + authorizedLibraries.second)
  }

  private fun readableSeriesCondition(): Condition =
    if (!context.readerView) {
      DSL.noCondition()
    } else {
      DSL.exists(
        DSL
          .select(DSL.one())
          .from(Tables.BOOK)
          .join(Tables.MEDIA)
          .on(Tables.MEDIA.BOOK_ID.eq(Tables.BOOK.ID))
          .where(Tables.BOOK.SERIES_ID.eq(Tables.SERIES.ID))
          .and(Tables.MEDIA.STATUS.`in`(Media.Status.READY.name, Media.Status.UNSUPPORTED.name)),
      )
    }

  private fun toConditionInternal(libraryIds: Collection<String>?): Pair<Condition, Set<RequiredJoin>> {
    if (libraryIds == null) return DSL.noCondition() to emptySet()
    if (libraryIds.isEmpty()) return DSL.falseCondition() to emptySet()
    return toConditionInternal(SearchCondition.AnyOfSeries(libraryIds.map { SearchCondition.LibraryId(SearchOperator.Is(it)) }))
  }

  private fun toConditionInternal(searchCondition: SearchCondition.Series?): Pair<Condition, Set<RequiredJoin>> =
    when (searchCondition) {
      is SearchCondition.AllOfSeries ->
        searchCondition.conditions.fold(DSL.noCondition() to emptySet()) { acc: Pair<Condition, Set<RequiredJoin>>, cond: SearchCondition.Series ->
          val seriesCondition = toConditionInternal(cond)
          acc.first.and(seriesCondition.first) to (acc.second + seriesCondition.second)
        }

      is SearchCondition.AnyOfSeries ->
        searchCondition.conditions.fold(DSL.noCondition() to emptySet()) { acc: Pair<Condition, Set<RequiredJoin>>, cond: SearchCondition.Series ->
          val seriesCondition = toConditionInternal(cond)
          acc.first.or(seriesCondition.first) to (acc.second + seriesCondition.second)
        }

      is SearchCondition.LibraryId -> searchCondition.operator.toCondition(Tables.SERIES.LIBRARY_ID) to emptySet()

      is SearchCondition.Deleted ->
        Tables.SERIES.DELETED_DATE.let {
          when (searchCondition.operator) {
            SearchOperator.IsFalse -> it.isNull.and(Tables.SERIES.EXCLUDED_DATE.isNull)
            SearchOperator.IsTrue -> it.isNotNull
          }
        } to emptySet()

      is SearchCondition.ReleaseDate ->
        searchCondition.operator.toCondition(Tables.BOOK_METADATA_AGGREGATION.RELEASE_DATE) to setOf(RequiredJoin.BookMetadataAggregation)

      is SearchCondition.ReadStatus ->
        if (context.userId == null) {
          logger.warn { "SearchCondition.ReadStatus without userId in search context" }
          DSL.falseCondition() to emptySet()
        } else {
          Tables.READ_PROGRESS_SERIES.READ_COUNT.let { field ->
            when (searchCondition.operator) {
              is SearchOperator.Is -> {
                when (searchCondition.operator.value) {
                  ReadStatus.UNREAD -> field.isNull
                  ReadStatus.READ -> field.eq(Tables.SERIES.BOOK_COUNT)
                  ReadStatus.IN_PROGRESS -> field.ne(Tables.SERIES.BOOK_COUNT)
                }
              }

              is SearchOperator.IsNot ->
                when (searchCondition.operator.value) {
                  ReadStatus.UNREAD -> field.isNotNull
                  ReadStatus.READ -> field.ne(Tables.SERIES.BOOK_COUNT).or(field.isNull)
                  ReadStatus.IN_PROGRESS -> field.eq(Tables.SERIES.BOOK_COUNT).or(field.isNull)
                }
            }
          } to setOf(RequiredJoin.ReadProgress(context.userId))
        }

      is SearchCondition.SeriesStatus ->
        searchCondition.operator.toCondition(Tables.SERIES_METADATA.STATUS, SeriesMetadata.Status::name) to
          setOf(
            RequiredJoin.SeriesMetadata,
          )

      is SearchCondition.Tag ->
        Tables.SERIES.ID.let { field ->
          val innerEquals = { tag: String ->
            DSL
              .select(Tables.SERIES_METADATA_TAG.SERIES_ID)
              .from(Tables.SERIES_METADATA_TAG)
              .where(
                Tables.SERIES_METADATA_TAG.TAG
                  .unicode1()
                  .equal(tag),
              ).union(
                DSL
                  .select(Tables.BOOK_METADATA_AGGREGATION_TAG.SERIES_ID)
                  .from(Tables.BOOK_METADATA_AGGREGATION_TAG)
                  .where(
                    Tables.BOOK_METADATA_AGGREGATION_TAG.TAG
                      .unicode1()
                      .equal(tag),
                  ),
              )
          }
          val innerAny = {
            DSL
              .select(Tables.SERIES_METADATA_TAG.SERIES_ID)
              .from(Tables.SERIES_METADATA_TAG)
              .where(Tables.SERIES_METADATA_TAG.TAG.isNotNull)
              .union(
                DSL
                  .select(Tables.BOOK_METADATA_AGGREGATION_TAG.SERIES_ID)
                  .from(Tables.BOOK_METADATA_AGGREGATION_TAG)
                  .where(Tables.BOOK_METADATA_AGGREGATION_TAG.TAG.isNotNull),
              )
          }

          when (searchCondition.operator) {
            is SearchOperator.Is -> field.`in`(innerEquals(searchCondition.operator.value))
            is SearchOperator.IsNot -> field.notIn(innerEquals(searchCondition.operator.value))
            is SearchOperator.IsNullT<*> -> field.notIn(innerAny())
            is SearchOperator.IsNotNullT<*> -> field.`in`(innerAny())
          }
        } to emptySet()

      is SearchCondition.Author ->
        Tables.SERIES.ID.let { field ->
          val inner = { name: String?, role: String? ->
            DSL
              .select(Tables.BOOK_METADATA_AGGREGATION_AUTHOR.SERIES_ID)
              .from(Tables.BOOK_METADATA_AGGREGATION_AUTHOR)
              .where(DSL.noCondition())
              .apply {
                if (name != null)
                  and(
                    Tables.BOOK_METADATA_AGGREGATION_AUTHOR.NAME
                      .unicode1()
                      .equal(name),
                  )
              }.apply {
                if (role != null)
                  and(
                    Tables.BOOK_METADATA_AGGREGATION_AUTHOR.ROLE
                      .unicode1()
                      .equal(role),
                  )
              }
          }
          when (searchCondition.operator) {
            is SearchOperator.Is -> {
              field.`in`(inner(searchCondition.operator.value.name, searchCondition.operator.value.role))
            }

            is SearchOperator.IsNot -> {
              field.notIn(inner(searchCondition.operator.value.name, searchCondition.operator.value.role))
            }
          } to emptySet()
        }

      is SearchCondition.NotableEntity ->
        Tables.SERIES.ID.let { field ->
          val inner = { name: String?, kind: String? ->
            DSL
              .select(Tables.BOOK_METADATA_AGGREGATION_NOTABLE_ENTITIES.SERIES_ID)
              .from(Tables.BOOK_METADATA_AGGREGATION_NOTABLE_ENTITIES)
              .where(DSL.noCondition())
              .apply {
                if (name != null)
                  and(
                    Tables.BOOK_METADATA_AGGREGATION_NOTABLE_ENTITIES.NAME
                      .unicode1()
                      .equal(name),
                  )
              }.apply {
                if (kind != null)
                  and(
                    Tables.BOOK_METADATA_AGGREGATION_NOTABLE_ENTITIES.KIND
                      .unicode1()
                      .equal(kind),
                  )
              }
          }
          when (searchCondition.operator) {
            is SearchOperator.Is -> {
              field.`in`(inner(searchCondition.operator.value.name, searchCondition.operator.value.kind))
            }

            is SearchOperator.IsNot -> {
              field.notIn(inner(searchCondition.operator.value.name, searchCondition.operator.value.kind))
            }
          } to emptySet()
        }

      is SearchCondition.OneShot -> searchCondition.operator.toCondition(Tables.SERIES.ONESHOT) to emptySet()

      is SearchCondition.AgeRating -> searchCondition.operator.toCondition(Tables.SERIES_METADATA.AGE_RATING) to setOf(RequiredJoin.SeriesMetadata)

      is SearchCondition.CollectionId ->
        when (searchCondition.operator) {
          // for IS condition we have to do a join, so as to order the series by collection number
          is SearchOperator.Is ->
            csAlias(searchCondition.operator.value)
              .COLLECTION_ID
              .eq(searchCondition.operator.value) to setOf(RequiredJoin.Collection(searchCondition.operator.value))

          is SearchOperator.IsNot -> {
            val inner = { collectionId: String ->
              DSL
                .select(Tables.COLLECTION_SERIES.SERIES_ID)
                .from(Tables.COLLECTION_SERIES)
                .where(Tables.COLLECTION_SERIES.COLLECTION_ID.eq(collectionId))
            }
            Tables.SERIES.ID.notIn(inner(searchCondition.operator.value)) to emptySet()
          }
        }

      is SearchCondition.Complete ->
        Tables.SERIES_METADATA.TOTAL_BOOK_COUNT.let { field ->
          when (searchCondition.operator) {
            SearchOperator.IsTrue -> field.isNotNull.and(field.eq(Tables.SERIES.BOOK_COUNT))
            SearchOperator.IsFalse -> field.isNotNull.and(field.ne(Tables.SERIES.BOOK_COUNT))
          } to setOf(RequiredJoin.SeriesMetadata)
        }

      is SearchCondition.Genre ->
        Tables.SERIES.ID.let { field ->
          val innerEquals = { genre: String ->
            DSL
              .select(Tables.SERIES_METADATA_GENRE.SERIES_ID)
              .from(Tables.SERIES_METADATA_GENRE)
              .where(
                Tables.SERIES_METADATA_GENRE.GENRE
                  .unicode1()
                  .equal(genre),
              )
          }
          val innerAny = {
            DSL
              .select(Tables.SERIES_METADATA_GENRE.SERIES_ID)
              .from(Tables.SERIES_METADATA_GENRE)
              .where(Tables.SERIES_METADATA_GENRE.GENRE.isNotNull)
          }
          val libraryEquals = { genre: String ->
            DSL
              .select(Tables.LIBRARY.ID)
              .from(Tables.LIBRARY)
              .where(
                Tables.LIBRARY.CATEGORY
                  .unicode1()
                  .equal(genre),
              )
          }
          val libraryAny = {
            DSL
              .select(Tables.LIBRARY.ID)
              .from(Tables.LIBRARY)
              .where(Tables.LIBRARY.CATEGORY.isNotNull)
              .and(Tables.LIBRARY.CATEGORY.ne(""))
          }

          when (searchCondition.operator) {
            is SearchOperator.Is -> field.`in`(innerEquals(searchCondition.operator.value)).or(Tables.SERIES.LIBRARY_ID.`in`(libraryEquals(searchCondition.operator.value)))
            is SearchOperator.IsNot -> field.notIn(innerEquals(searchCondition.operator.value)).and(Tables.SERIES.LIBRARY_ID.notIn(libraryEquals(searchCondition.operator.value)))
            is SearchOperator.IsNullT<*> -> field.notIn(innerAny()).and(Tables.SERIES.LIBRARY_ID.notIn(libraryAny()))
            is SearchOperator.IsNotNullT<*> -> field.`in`(innerAny()).or(Tables.SERIES.LIBRARY_ID.`in`(libraryAny()))
          }
        } to emptySet()

      is SearchCondition.Language -> searchCondition.operator.toCondition(Tables.SERIES_METADATA.LANGUAGE, true) to setOf(RequiredJoin.SeriesMetadata)

      is SearchCondition.Publisher -> searchCondition.operator.toCondition(Tables.SERIES_METADATA.PUBLISHER, true) to setOf(RequiredJoin.SeriesMetadata)

      is SearchCondition.FirstLetter ->
        searchCondition.operator.toCondition(Tables.SERIES_METADATA.FIRST_LETTER, true) to setOf(RequiredJoin.SeriesMetadata)

      is SearchCondition.Region ->
        Tables.SERIES_METADATA.REGION.let { field ->
          when (val op = searchCondition.operator) {
            is SearchOperator.Is -> field.eq(op.value)
            is SearchOperator.IsNot -> field.ne(op.value)
            is SearchOperator.IsNullT<*> -> field.eq("")
            is SearchOperator.IsNotNullT<*> -> field.ne("")
          }
        } to setOf(RequiredJoin.SeriesMetadata)

      is SearchCondition.SeriesMediaProfile ->
        Tables.SERIES.ID.let { seriesField ->
          val profile =
            when (val op = searchCondition.operator) {
              is SearchOperator.Is -> op.value
              is SearchOperator.IsNot -> op.value
            }
          val types = MediaType.matchingMediaProfile(profile).map { it.type }.toSet()
          val inner =
            DSL
              .select(DSL.one())
              .from(Tables.BOOK)
              .join(Tables.MEDIA)
              .on(Tables.MEDIA.BOOK_ID.eq(Tables.BOOK.ID))
              .where(Tables.BOOK.SERIES_ID.eq(seriesField))
              .and(Tables.MEDIA.MEDIA_TYPE.`in`(types))
          when (searchCondition.operator) {
            is SearchOperator.Is -> DSL.exists(inner)
            is SearchOperator.IsNot -> DSL.notExists(inner)
          }
        } to emptySet()

      is SearchCondition.ScrapeState ->
        Tables.SERIES.ID.let { seriesField ->
          val mediaBad =
            DSL
              .select(DSL.one())
              .from(Tables.BOOK)
              .join(Tables.MEDIA)
              .on(Tables.MEDIA.BOOK_ID.eq(Tables.BOOK.ID))
              .where(Tables.BOOK.SERIES_ID.eq(seriesField))
              .and(Tables.MEDIA.STATUS.notIn(Media.Status.READY.name, Media.Status.OUTDATED.name))
          val bad = DSL.exists(mediaBad)
          val filled =
            Tables.SERIES_METADATA.PUBLISHER
              .ne("")
              .or(Tables.SERIES_METADATA.REGION.ne(""))
              .or(Tables.SERIES_METADATA.LANGUAGE.ne(""))
              .or(Tables.SERIES_METADATA.SUMMARY.ne(""))
              .or(
                DSL.exists(
                  DSL
                    .select(DSL.one())
                    .from(Tables.SERIES_METADATA_GENRE)
                    .where(Tables.SERIES_METADATA_GENRE.SERIES_ID.eq(seriesField)),
                ),
              )
          val done = bad.not().and(filled)
          val state =
            when (val op = searchCondition.operator) {
              is SearchOperator.Is -> op.value
              is SearchOperator.IsNot -> op.value
            }
          when (state) {
            "bad" -> bad
            "done" -> done
            "none" -> done.not().and(bad.not())
            else -> DSL.noCondition()
          }
        } to setOf(RequiredJoin.SeriesMetadata)

      is SearchCondition.SharingLabel ->
        Tables.SERIES.ID.let { field ->
          val innerEquals = { label: String ->
            DSL
              .select(Tables.SERIES_METADATA_SHARING.SERIES_ID)
              .from(Tables.SERIES_METADATA_SHARING)
              .where(
                Tables.SERIES_METADATA_SHARING.LABEL
                  .unicode1()
                  .equal(label),
              )
          }
          val innerAny = {
            DSL
              .select(Tables.SERIES_METADATA_SHARING.SERIES_ID)
              .from(Tables.SERIES_METADATA_SHARING)
              .where(Tables.SERIES_METADATA_SHARING.LABEL.isNotNull)
          }

          when (searchCondition.operator) {
            is SearchOperator.Is -> field.`in`(innerEquals(searchCondition.operator.value))
            is SearchOperator.IsNot -> field.notIn(innerEquals(searchCondition.operator.value))
            is SearchOperator.IsNullT<*> -> field.notIn(innerAny())
            is SearchOperator.IsNotNullT<*> -> field.`in`(innerAny())
          }
        } to emptySet()

      is SearchCondition.Title ->
        searchCondition.operator.toCondition(Tables.SERIES_METADATA.TITLE) to
          setOf(
            RequiredJoin.SeriesMetadata,
          )

      is SearchCondition.TitleSort ->
        searchCondition.operator.toCondition(Tables.SERIES_METADATA.TITLE_SORT) to
          setOf(
            RequiredJoin.SeriesMetadata,
          )

      null -> DSL.noCondition() to emptySet()
    }
}
