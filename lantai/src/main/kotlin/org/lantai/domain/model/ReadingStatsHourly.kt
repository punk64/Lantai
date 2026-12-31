package org.lantai.domain.model

import java.time.LocalDate

data class ReadingStatsHourly(
  val userId: String,
  val day: LocalDate,
  val hour: Int,
  val mode: String = "read",
  val durationMs: Long = 0,
  val sessionCount: Int = 0,
)
