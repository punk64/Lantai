package org.lantai.domain.persistence

import org.lantai.domain.model.ReadingStatsHourly
import java.time.LocalDate

interface ReadingStatsHourlyRepository {
  fun replaceRange(
    userId: String,
    from: LocalDate,
    to: LocalDate,
    rows: Collection<ReadingStatsHourly>,
  )

  fun findAllByUserIdAndDayBetween(
    userId: String,
    from: LocalDate,
    to: LocalDate,
  ): Collection<ReadingStatsHourly>

  fun increment(
    userId: String,
    day: LocalDate,
    hour: Int,
    mode: String,
    durationMs: Long,
    sessionCount: Int,
  )
}
