package org.lantai.domain.service

import io.github.oshai.kotlinlogging.KotlinLogging
import org.lantai.domain.model.ReadingSession
import org.lantai.domain.model.ReadingStatsDaily
import org.lantai.domain.model.ReadingStatsHourly
import org.lantai.domain.persistence.BookRepository
import org.lantai.domain.persistence.ReadingSessionRepository
import org.lantai.domain.persistence.ReadingStatsDailyRepository
import org.lantai.domain.persistence.ReadingStatsHourlyRepository
import org.lantai.infrastructure.configuration.ReadingStatsProperties
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.LocalDate

private val logger = KotlinLogging.logger {}

@Service
class ReadingStatsArchiver(
  private val readingSessionRepository: ReadingSessionRepository,
  private val readingStatsDailyRepository: ReadingStatsDailyRepository,
  private val readingStatsHourlyRepository: ReadingStatsHourlyRepository,
  private val bookRepository: BookRepository,
  private val properties: ReadingStatsProperties,
) {
  val enabled: Boolean
    get() = properties.rollupEnabled

  fun ensureUpToDate(userId: String): Int = if (enabled) rollupIncremental(userId) else 0

  fun watermark(userId: String): LocalDate? = readingStatsDailyRepository.maxDay(userId)

  fun rollupIncremental(userId: String): Int {
    val yesterday = LocalDate.now().minusDays(1)
    val watermark = readingStatsDailyRepository.maxDay(userId)
    val earliest = readingSessionRepository.earliestStartedAt(userId)?.toLocalDate()
    val from =
      when {
        watermark == null -> earliest ?: return 0
        earliest == null -> return 0
        earliest <= watermark -> watermark
        else -> watermark.plusDays(1)
      }
    val rows = rollup(userId, from, yesterday)
    readingSessionRepository.deleteByUserIdAndStartedAtBefore(userId, yesterday.atStartOfDay())
    return rows
  }

  fun reconcile(userId: String): Int = rollupIncremental(userId)

  fun summaries(
    userId: String,
    from: LocalDate,
    to: LocalDate,
  ): Collection<ReadingStatsDaily> {
    if (!enabled || to.isBefore(from)) return emptyList()
    return readingStatsDailyRepository.findAllByUserIdAndDayBetween(userId, from, to)
  }

  fun hourSummaries(
    userId: String,
    from: LocalDate,
    to: LocalDate,
  ): Collection<ReadingStatsHourly> {
    if (!enabled || to.isBefore(from)) return emptyList()
    return readingStatsHourlyRepository.findAllByUserIdAndDayBetween(userId, from, to)
  }

  fun addArchivedSession(userId: String, session: ReadingSession): Boolean {
    val watermark = readingStatsDailyRepository.maxDay(userId) ?: return false
    val day = session.startedAt.toLocalDate()
    if (!day.isBefore(watermark)) return false

    readingStatsDailyRepository.increment(
      userId = userId,
      day = day,
      bookId = session.bookId,
      bookName = bookRepository.findByIdOrNull(session.bookId)?.name.orEmpty(),
      seriesId = session.seriesId,
      libraryId = session.libraryId,
      mode = session.mode,
      incognito = session.incognito,
      durationMs = session.durationMs,
      pagesRead = session.pagesRead,
      sessionCount = 1,
      lastReadAt = session.lastHeartbeatAt,
    )
    if (!session.incognito) {
      readingStatsHourlyRepository.increment(
        userId = userId,
        day = day,
        hour = session.startedAt.hour,
        mode = session.mode,
        durationMs = session.durationMs,
        sessionCount = 1,
      )
    }
    readingSessionRepository.deleteById(session.id)
    return true
  }

  fun status(userId: String): ReadingArchiveStatus {
    val earliest = readingSessionRepository.earliestStartedAt(userId)?.toLocalDate()
    return ReadingArchiveStatus(
      enabled = enabled,
      retentionDays = properties.retentionDays,
      watermark = readingStatsDailyRepository.maxDay(userId)?.toString(),
      archivedRows = readingStatsDailyRepository.countByUserId(userId),
      earliestSessionDay = earliest?.toString(),
      pendingDays = pendingDays(userId),
    )
  }

  fun purge(): Int {
    var deleted = 0
    readingSessionRepository.distinctUserIds().forEach { userId ->
      runCatching {
        val watermark = readingStatsDailyRepository.maxDay(userId) ?: return@runCatching
        deleted += readingSessionRepository.deleteByUserIdAndStartedAtBefore(userId, watermark.atStartOfDay())
      }.onFailure { logger.warn(it) { "Failed to purge reading sessions of user $userId" } }
    }
    return deleted
  }

  @Scheduled(cron = "0 0 4 * * *")
  fun reconcileAll() {
    if (!enabled) return
    readingSessionRepository.distinctUserIds().forEach { userId ->
      runCatching { reconcile(userId) }
        .onFailure { logger.warn(it) { "Failed to reconcile reading stats of user $userId" } }
    }
  }

  @Scheduled(cron = "0 30 4 * * *")
  fun purgeScheduled() {
    val deleted = purge()
    if (deleted > 0) logger.info { "Purged $deleted reading sessions beyond retention" }
  }

  private fun pendingDays(userId: String): Int {
    val earliest = readingSessionRepository.earliestStartedAt(userId)?.toLocalDate() ?: return 0
    val watermark = readingStatsDailyRepository.maxDay(userId)
    val from = watermark?.plusDays(1) ?: earliest
    val to = LocalDate.now().minusDays(1)
    return if (to.isBefore(from)) 0 else (to.toEpochDay() - from.toEpochDay() + 1).toInt()
  }

  private fun rollup(
    userId: String,
    fromDay: LocalDate,
    toDay: LocalDate,
  ): Int {
    if (toDay.isBefore(fromDay)) return 0

    val sessions =
      readingSessionRepository.findAllByUserIdAndStartedAtBetween(
        userId,
        fromDay.atStartOfDay(),
        toDay.plusDays(1).atStartOfDay().minusNanos(1),
      )
    val books = mutableMapOf<String, String?>()
    val dailyRows =
      sessions
        .groupBy { DailyKey(it.startedAt.toLocalDate(), it.bookId, it.mode, it.incognito) }
        .map { (key, list) ->
          if (!books.containsKey(key.bookId)) books[key.bookId] = bookRepository.findByIdOrNull(key.bookId)?.name
          ReadingStatsDaily(
            userId = userId,
            day = key.day,
            bookId = key.bookId,
            bookName = books[key.bookId].orEmpty(),
            seriesId = list.first().seriesId,
            libraryId = list.first().libraryId,
            durationMs = list.sumOf { it.durationMs },
            pagesRead = list.sumOf { it.pagesRead },
            sessionCount = list.size,
            lastReadAt = list.maxOf { it.lastHeartbeatAt },
            mode = key.mode,
            incognito = key.incognito,
          )
        }
    val hourlyRows =
      sessions
        .filter { !it.incognito }
        .groupBy { HourKey(it.startedAt.toLocalDate(), it.startedAt.hour, it.mode) }
        .map { (key, list) ->
          ReadingStatsHourly(
            userId = userId,
            day = key.day,
            hour = key.hour,
            mode = key.mode,
            durationMs = list.sumOf { it.durationMs },
            sessionCount = list.size,
          )
        }
    readingStatsDailyRepository.replaceRange(userId, fromDay, toDay, dailyRows)
    readingStatsHourlyRepository.replaceRange(userId, fromDay, toDay, hourlyRows)
    return dailyRows.size
  }
}

private data class DailyKey(
  val day: LocalDate,
  val bookId: String,
  val mode: String,
  val incognito: Boolean,
)

private data class HourKey(
  val day: LocalDate,
  val hour: Int,
  val mode: String,
)

data class ReadingArchiveStatus(
  val enabled: Boolean,
  val retentionDays: Int,
  val watermark: String? = null,
  val archivedRows: Int = 0,
  val earliestSessionDay: String? = null,
  val pendingDays: Int = 0,
)
