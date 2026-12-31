package org.lantai.infrastructure.jooq.main

import org.jooq.DSLContext
import org.jooq.impl.DSL.max
import org.lantai.domain.model.ReadingStatsDaily
import org.lantai.domain.persistence.ReadingStatsDailyRepository
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.jooq.main.Tables
import org.lantai.jooq.main.tables.records.ReadingStatsDailyRecord
import org.lantai.language.toCurrentTimeZone
import org.lantai.language.toUTC
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.LocalDateTime

@Component
class ReadingStatsDailyDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
) : SplitDslDaoBase(dslRW, dslRO),
  ReadingStatsDailyRepository {
  private val d = Tables.READING_STATS_DAILY

  override fun replaceRange(
    userId: String,
    from: LocalDate,
    to: LocalDate,
    rows: Collection<ReadingStatsDaily>,
  ) {
    dslRW.transaction { cfg ->
      cfg
        .dsl()
        .deleteFrom(d)
        .where(d.USER_ID.eq(userId))
        .and(d.DAY.between(from, to))
        .execute()

      if (rows.isNotEmpty()) {
        val now = LocalDateTime.now().toUTC()
        cfg
          .dsl()
          .batch(
            rows.map { row ->
              cfg
                .dsl()
                .insertInto(
                  d,
                  d.USER_ID,
                  d.DAY,
                  d.BOOK_ID,
                  d.MODE,
                  d.INCOGNITO,
                  d.BOOK_NAME,
                  d.SERIES_ID,
                  d.LIBRARY_ID,
                  d.DURATION_MS,
                  d.PAGES_READ,
                  d.SESSION_COUNT,
                  d.LAST_READ_AT,
                  d.LAST_MODIFIED_DATE,
                ).values(
                  row.userId,
                  row.day,
                  row.bookId,
                  row.mode,
                  if (row.incognito) 1 else 0,
                  row.bookName,
                  row.seriesId,
                  row.libraryId,
                  row.durationMs,
                  row.pagesRead,
                  row.sessionCount,
                  row.lastReadAt?.toUTC(),
                  now,
                )
            },
          ).execute()
      }
    }
  }

  override fun findAllByUserIdAndDayBetween(
    userId: String,
    from: LocalDate,
    to: LocalDate,
  ): Collection<ReadingStatsDaily> =
    dslRO
      .selectFrom(d)
      .where(d.USER_ID.eq(userId))
      .and(d.DAY.between(from, to))
      .fetchInto(d)
      .map { it.toDomain() }

  override fun maxDay(userId: String): LocalDate? =
    dslRO
      .select(max(d.DAY))
      .from(d)
      .where(d.USER_ID.eq(userId))
      .fetchOne(0, LocalDate::class.java)

  override fun countByUserId(userId: String): Int =
    dslRO
      .selectCount()
      .from(d)
      .where(d.USER_ID.eq(userId))
      .fetchOne(0, Int::class.java) ?: 0

  override fun increment(
    userId: String,
    day: LocalDate,
    bookId: String,
    bookName: String,
    seriesId: String,
    libraryId: String,
    mode: String,
    incognito: Boolean,
    durationMs: Long,
    pagesRead: Int,
    sessionCount: Int,
    lastReadAt: LocalDateTime?,
  ) {
    val flag = if (incognito) 1 else 0
    dslRW.transaction { cfg ->
      val dsl = cfg.dsl()
      val existing =
        dsl
          .selectFrom(d)
          .where(d.USER_ID.eq(userId))
          .and(d.DAY.eq(day))
          .and(d.BOOK_ID.eq(bookId))
          .and(d.MODE.eq(mode))
          .and(d.INCOGNITO.eq(flag))
          .fetchOne()
      val now = LocalDateTime.now().toUTC()
      if (existing == null) {
        dsl
          .insertInto(
            d,
            d.USER_ID,
            d.DAY,
            d.BOOK_ID,
            d.MODE,
            d.INCOGNITO,
            d.BOOK_NAME,
            d.SERIES_ID,
            d.LIBRARY_ID,
            d.DURATION_MS,
            d.PAGES_READ,
            d.SESSION_COUNT,
            d.LAST_READ_AT,
            d.LAST_MODIFIED_DATE,
          ).values(
            userId,
            day,
            bookId,
            mode,
            flag,
            bookName,
            seriesId,
            libraryId,
            durationMs,
            pagesRead,
            sessionCount,
            lastReadAt?.toUTC(),
            now,
          ).execute()
      } else {
        val existingLast = existing.lastReadAt?.toCurrentTimeZone()
        val mergedLast =
          when {
            existingLast == null -> lastReadAt
            lastReadAt == null -> existingLast
            lastReadAt.isAfter(existingLast) -> lastReadAt
            else -> existingLast
          }
        dsl
          .update(d)
          .set(d.DURATION_MS, existing.durationMs + durationMs)
          .set(d.PAGES_READ, existing.pagesRead + pagesRead)
          .set(d.SESSION_COUNT, existing.sessionCount + sessionCount)
          .set(d.LAST_READ_AT, mergedLast?.toUTC())
          .set(d.LAST_MODIFIED_DATE, now)
          .where(d.USER_ID.eq(userId))
          .and(d.DAY.eq(day))
          .and(d.BOOK_ID.eq(bookId))
          .and(d.MODE.eq(mode))
          .and(d.INCOGNITO.eq(flag))
          .execute()
      }
    }
  }
}

private fun ReadingStatsDailyRecord.toDomain() =
  ReadingStatsDaily(
    userId = userId,
    day = day,
    bookId = bookId,
    bookName = bookName ?: "",
    seriesId = seriesId ?: "",
    libraryId = libraryId ?: "",
    durationMs = durationMs,
    pagesRead = pagesRead,
    sessionCount = sessionCount,
    lastReadAt = lastReadAt?.toCurrentTimeZone(),
    mode = mode ?: "read",
    incognito = (incognito ?: 0) != 0,
  )
