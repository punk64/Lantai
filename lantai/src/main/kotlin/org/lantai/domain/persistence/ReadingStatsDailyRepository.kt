package org.lantai.domain.persistence

import org.lantai.domain.model.ReadingStatsDaily
import java.time.LocalDate
import java.time.LocalDateTime

interface ReadingStatsDailyRepository {
  fun replaceRange(
    userId: String,
    from: LocalDate,
    to: LocalDate,
    rows: Collection<ReadingStatsDaily>,
  )

  fun findAllByUserIdAndDayBetween(
    userId: String,
    from: LocalDate,
    to: LocalDate,
  ): Collection<ReadingStatsDaily>

  fun maxDay(userId: String): LocalDate?

  fun countByUserId(userId: String): Int

  fun increment(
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
  )
}
