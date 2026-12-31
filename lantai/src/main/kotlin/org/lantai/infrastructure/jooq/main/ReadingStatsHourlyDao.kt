package org.lantai.infrastructure.jooq.main

import org.lantai.domain.model.ReadingStatsHourly
import org.lantai.domain.persistence.ReadingStatsHourlyRepository
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.jooq.main.Tables
import org.lantai.jooq.main.tables.records.ReadingStatsHourlyRecord
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.jooq.DSLContext
import java.time.LocalDate

@Component
class ReadingStatsHourlyDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
) : SplitDslDaoBase(dslRW, dslRO),
  ReadingStatsHourlyRepository {
  private val h = Tables.READING_STATS_HOURLY

  override fun replaceRange(
    userId: String,
    from: LocalDate,
    to: LocalDate,
    rows: Collection<ReadingStatsHourly>,
  ) {
    dslRW.transaction { cfg ->
      cfg
        .dsl()
        .deleteFrom(h)
        .where(h.USER_ID.eq(userId))
        .and(h.DAY.between(from, to))
        .execute()

      if (rows.isNotEmpty()) {
        cfg
          .dsl()
          .batch(
            rows.map { row ->
              cfg
                .dsl()
                .insertInto(
                  h,
                  h.USER_ID,
                  h.DAY,
                  h.HOUR,
                  h.MODE,
                  h.DURATION_MS,
                  h.SESSION_COUNT,
                ).values(
                  row.userId,
                  row.day,
                  row.hour,
                  row.mode,
                  row.durationMs,
                  row.sessionCount,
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
  ): Collection<ReadingStatsHourly> =
    dslRO
      .selectFrom(h)
      .where(h.USER_ID.eq(userId))
      .and(h.DAY.between(from, to))
      .fetchInto(h)
      .map { it.toDomain() }

  override fun increment(
    userId: String,
    day: LocalDate,
    hour: Int,
    mode: String,
    durationMs: Long,
    sessionCount: Int,
  ) {
    dslRW.transaction { cfg ->
      val dsl = cfg.dsl()
      val updated =
        dsl
          .update(h)
          .set(h.DURATION_MS, h.DURATION_MS.plus(durationMs))
          .set(h.SESSION_COUNT, h.SESSION_COUNT.plus(sessionCount))
          .where(h.USER_ID.eq(userId))
          .and(h.DAY.eq(day))
          .and(h.HOUR.eq(hour))
          .and(h.MODE.eq(mode))
          .execute()
      if (updated == 0) {
        dsl
          .insertInto(
            h,
            h.USER_ID,
            h.DAY,
            h.HOUR,
            h.MODE,
            h.DURATION_MS,
            h.SESSION_COUNT,
          ).values(
            userId,
            day,
            hour,
            mode,
            durationMs,
            sessionCount,
          ).execute()
      }
    }
  }
}

private fun ReadingStatsHourlyRecord.toDomain() =
  ReadingStatsHourly(
    userId = userId,
    day = day,
    hour = hour,
    mode = mode ?: "read",
    durationMs = durationMs,
    sessionCount = sessionCount,
  )
