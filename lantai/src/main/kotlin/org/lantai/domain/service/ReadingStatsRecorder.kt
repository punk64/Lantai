package org.lantai.domain.service

import com.github.f4b6a3.tsid.TsidCreator
import io.github.oshai.kotlinlogging.KotlinLogging
import org.lantai.domain.model.ReadingSession
import org.lantai.domain.persistence.BookRepository
import org.lantai.domain.persistence.MediaRepository
import org.lantai.domain.persistence.ReadingSessionRepository
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

private const val MODE_READ = "read"
private const val MODE_LISTEN = "listen"
private const val IDLE_SESSION_TIMEOUT_MINUTES = 10L
private const val MAX_SYNC_BATCH = 500
private const val MAX_OFFLINE_SESSION_MS = 86_400_000L
private const val MAX_DURATION_OVERSHOOT_RATIO = 0.05
private const val MAX_FUTURE_SKEW_MINUTES = 5L

private const val SYNC_REASON_MISSING_ID = "missing_client_session_id"
private const val SYNC_REASON_DUPLICATE_IN_REQUEST = "duplicate_in_request"
private const val SYNC_REASON_INVALID_RANGE = "invalid_time_range"
private const val SYNC_REASON_DURATION_RANGE = "duration_out_of_range"
private const val SYNC_REASON_DURATION_MISMATCH = "duration_mismatch"
private const val SYNC_REASON_FUTURE = "future_timestamp"
private const val SYNC_REASON_BOOK_NOT_FOUND = "book_not_found"
private const val SYNC_REASON_TOO_MANY = "too_many_sessions"
private const val SYNC_REASON_INVALID_MODE = "invalid_mode"

private fun normalizeMode(mode: String?): String = if (mode == MODE_LISTEN) MODE_LISTEN else MODE_READ

private fun validStartedAt(
  startedAt: LocalDateTime?,
  now: LocalDateTime,
): LocalDateTime {
  if (startedAt == null) return now
  if (startedAt.isAfter(now.plusMinutes(MAX_FUTURE_SKEW_MINUTES))) return now
  if (startedAt.isBefore(now.minusDays(1))) return now
  return startedAt
}

private fun validEndedAt(
  endedAt: LocalDateTime?,
  startedAt: LocalDateTime,
  now: LocalDateTime,
): LocalDateTime {
  if (endedAt == null) return now
  if (endedAt.isBefore(startedAt)) return now
  if (endedAt.isAfter(now.plusMinutes(MAX_FUTURE_SKEW_MINUTES))) return now
  return endedAt
}

@Service
class ReadingStatsRecorder(
  private val readingSessionRepository: ReadingSessionRepository,
  private val bookRepository: BookRepository,
  private val mediaRepository: MediaRepository,
  private val archiver: ReadingStatsArchiver,
) {
  private val live = ConcurrentHashMap<String, LiveSession>()

  fun heartbeat(
    userId: String,
    bookId: String,
    page: Int,
    deviceId: String,
    deviceName: String,
    client: String,
    mode: String? = null,
    elapsedMs: Long = 0,
    startedAt: LocalDateTime? = null,
    incognito: Boolean = false,
  ): ReadingSessionSnapshot? {
    val book = bookRepository.findByIdOrNull(bookId) ?: return null
    val now = LocalDateTime.now()
    val normalizedMode = normalizeMode(mode)
    val session =
      live.compute(sessionKey(userId, deviceId, bookId, normalizedMode)) { _, existing ->
        if (existing != null) {
          existing.advance(now, page, elapsedMs)
          existing
        } else {
          LiveSession(
            id = TsidCreator.getTsid256().toString(),
            userId = userId,
            bookId = bookId,
            seriesId = book.seriesId,
            libraryId = book.libraryId,
            deviceId = deviceId,
            deviceName = deviceName,
            client = client,
            startedAt = validStartedAt(startedAt, now),
            startPage = page,
            mode = normalizedMode,
            incognito = incognito,
          ).apply { advance(now, page, elapsedMs) }
        }
      }!!
    return session.snapshot()
  }

  fun notePage(
    userId: String,
    bookId: String,
    page: Int,
    deviceId: String,
    deviceName: String,
  ) {
    val book = bookRepository.findByIdOrNull(bookId) ?: return
    val now = LocalDateTime.now()
    val key = findKey(userId, deviceId, bookId, MODE_READ)
    live.compute(key) { _, existing ->
      if (existing != null) {
        existing.notePage(page, now)
        existing
      } else {
        LiveSession(
          id = TsidCreator.getTsid256().toString(),
          userId = userId,
          bookId = bookId,
          seriesId = book.seriesId,
          libraryId = book.libraryId,
          deviceId = deviceId,
          deviceName = deviceName,
          client = "",
          startedAt = now,
          startPage = page,
          mode = MODE_READ,
        )
      }
    }
  }

  fun stop(
    userId: String,
    bookId: String,
    deviceId: String,
    mode: String? = null,
    endedAt: LocalDateTime? = null,
  ): ReadingSessionSnapshot? {
    val key = findKey(userId, deviceId, bookId, normalizeMode(mode))
    val session = live.remove(key) ?: return null
    session.close(validEndedAt(endedAt, session.startedAtSnapshot(), LocalDateTime.now()))
    persist(session)
    return session.snapshot()
  }

  fun activeSessions(userId: String): List<ReadingSessionSnapshot> = live.values.filter { it.userId == userId }.map { it.snapshot() }

  @Scheduled(fixedDelay = 30_000)
  fun flush() {
    val now = LocalDateTime.now()
    live.entries.toList().forEach { (key, session) ->
      if (session.isDirty()) persist(session)
      if (session.isIdle(now)) {
        live.remove(key)
        session.close(now)
        persist(session)
      }
    }
  }

  fun flushAll() {
    live.values.forEach { persist(it) }
  }

  fun stats(
    userId: String,
    from: LocalDateTime,
    to: LocalDateTime,
  ): ReadingStats {
    flushAll()
    archiver.ensureUpToDate(userId)

    val fromDay = from.toLocalDate()
    val toDay = to.toLocalDate()
    val watermark = if (archiver.enabled) archiver.watermark(userId) else null
    val archivedTo = watermark?.let { minOf(it, toDay) }
    val archived =
      if (archivedTo != null && !archivedTo.isBefore(fromDay)) {
        archiver.summaries(userId, fromDay, archivedTo)
      } else {
        emptyList()
      }
    val archivedHours =
      if (archivedTo != null && !archivedTo.isBefore(fromDay)) {
        archiver.hourSummaries(userId, fromDay, archivedTo)
      } else {
        emptyList()
      }
    val liveFrom =
      if (watermark != null && from.isBefore(watermark.plusDays(1).atStartOfDay())) {
        watermark.plusDays(1).atStartOfDay()
      } else {
        from
      }
    val liveSessions =
      if (to.isBefore(liveFrom)) {
        emptyList()
      } else {
        readingSessionRepository.findAllByUserIdAndStartedAtBetween(userId, liveFrom, to).filter { !it.incognito }
      }

    val accumulator = StatsAccumulator()
    archived.forEach {
      if (!it.incognito) {
        accumulator.add(it.day, it.bookId, it.bookName, it.seriesId, it.libraryId, it.mode, it.durationMs, it.pagesRead, it.sessionCount, it.lastReadAt)
      }
    }
    val names = mutableMapOf<String, String>()
    liveSessions.forEach {
      val name = names.getOrPut(it.bookId) { bookRepository.findByIdOrNull(it.bookId)?.name.orEmpty() }
      accumulator.add(it.startedAt.toLocalDate(), it.bookId, name, it.seriesId, it.libraryId, it.mode, it.durationMs, it.pagesRead, 1, it.lastHeartbeatAt)
    }
    val hourBuckets = Array(24) { LongArray(3) }
    val hourDayMs = Array(24) { mutableMapOf<LocalDate, Long>() }
    archivedHours.forEach {
      hourBuckets[it.hour][if (it.mode == MODE_LISTEN) 2 else 1] += it.durationMs
      hourDayMs[it.hour].merge(it.day, it.durationMs, Long::plus)
    }
    liveSessions.forEach {
      hourBuckets[it.startedAt.hour][if (it.mode == MODE_LISTEN) 2 else 1] += it.durationMs
      hourDayMs[it.startedAt.hour].merge(it.startedAt.toLocalDate(), it.durationMs, Long::plus)
    }
    val byHour =
      (0..23).map { h ->
        val bucket = hourBuckets[h]
        val dayCount = hourDayMs[h].size
        ReadingHourStats(
          hour = h,
          durationMs = bucket[1] + bucket[2],
          readDurationMs = bucket[1],
          listenDurationMs = bucket[2],
          days = dayCount,
          avgDurationMs = if (dayCount == 0) 0 else (bucket[1] + bucket[2]) / dayCount,
        )
      }

    val byBook =
      accumulator
        .books()
        .map {
          val book = bookRepository.findByIdOrNull(it.bookId)
          ReadingBookStats(
            bookId = it.bookId,
            bookName = book?.name ?: it.bookName.orEmpty(),
            seriesId = book?.seriesId ?: it.seriesId,
            libraryId = book?.libraryId ?: it.libraryId,
            pageCount = mediaRepository.findByIdOrNull(it.bookId)?.pageCount ?: 0,
            durationMs = it.durationMs,
            readDurationMs = it.readDurationMs,
            listenDurationMs = it.listenDurationMs,
            pagesRead = it.pagesRead,
            readPagesRead = it.readPagesRead,
            listenPagesRead = it.listenPagesRead,
            sessionCount = it.sessionCount,
            readSessionCount = it.readSessionCount,
            listenSessionCount = it.listenSessionCount,
            lastReadAt = it.lastReadAt?.toString().orEmpty(),
          )
        }.sortedByDescending { it.durationMs }

    val byDay =
      accumulator
        .days()
        .map {
          ReadingDailyStats(
            date = it.date.toString(),
            durationMs = it.durationMs,
            readDurationMs = it.readDurationMs,
            listenDurationMs = it.listenDurationMs,
            pagesRead = it.pagesRead,
            readPagesRead = it.readPagesRead,
            listenPagesRead = it.listenPagesRead,
            sessionCount = it.sessionCount,
            readSessionCount = it.readSessionCount,
            listenSessionCount = it.listenSessionCount,
          )
        }.sortedBy { it.date }

    return ReadingStats(
      from = from.toString(),
      to = to.toString(),
      totalDurationMs = accumulator.totalDurationMs,
      totalReadDurationMs = accumulator.totalReadDurationMs,
      totalListenDurationMs = accumulator.totalListenDurationMs,
      totalPagesRead = accumulator.totalPagesRead,
      readPagesRead = accumulator.readPagesRead,
      listenPagesRead = accumulator.listenPagesRead,
      sessionCount = accumulator.sessionCount,
      readSessionCount = accumulator.readSessionCount,
      listenSessionCount = accumulator.listenSessionCount,
      bookCount = byBook.size,
      readBookCount = accumulator.readBooks.size,
      listenBookCount = accumulator.listenBooks.size,
      books = byBook,
      days = byDay,
      hours = byHour,
    )
  }

  fun bookStats(
    userId: String,
    bookId: String,
    from: LocalDateTime,
    to: LocalDateTime,
  ): BookReadingStats {
    flushAll()
    archiver.ensureUpToDate(userId)

    val fromDay = from.toLocalDate()
    val toDay = to.toLocalDate()
    val watermark = if (archiver.enabled) archiver.watermark(userId) else null
    val archivedTo = watermark?.let { minOf(it, toDay) }
    val archived =
      if (archivedTo != null && !archivedTo.isBefore(fromDay)) {
        archiver.summaries(userId, fromDay, archivedTo).filter { it.bookId == bookId }
      } else {
        emptyList()
      }
    val liveFrom =
      if (watermark != null && from.isBefore(watermark.plusDays(1).atStartOfDay())) {
        watermark.plusDays(1).atStartOfDay()
      } else {
        from
      }
    val liveSessions =
      if (to.isBefore(liveFrom)) {
        emptyList()
      } else {
        readingSessionRepository.findAllByUserIdAndStartedAtBetween(userId, liveFrom, to).filter { it.bookId == bookId }
      }

    val days = mutableMapOf<LocalDate, DayAcc>()
    var duration = 0L
    var readDuration = 0L
    var listenDuration = 0L
    var pages = 0
    var readPages = 0
    var listenPages = 0
    var sessions = 0
    var readSessions = 0
    var listenSessions = 0
    var lastReadAt: LocalDateTime? = null
    var archivedName = ""

    archived.forEach {
      val day = days.getOrPut(it.day) { DayAcc(it.day) }
      day.durationMs += it.durationMs
      day.addMode(it.mode, it.durationMs, it.pagesRead, it.sessionCount)
      day.pagesRead += it.pagesRead
      day.sessionCount += it.sessionCount
      duration += it.durationMs
      pages += it.pagesRead
      sessions += it.sessionCount
      if (it.mode == MODE_LISTEN) {
        listenDuration += it.durationMs
        listenPages += it.pagesRead
        listenSessions += it.sessionCount
      } else {
        readDuration += it.durationMs
        readPages += it.pagesRead
        readSessions += it.sessionCount
      }
      if (it.bookName.isNotBlank()) archivedName = it.bookName
      if (it.lastReadAt != null && (lastReadAt == null || it.lastReadAt.isAfter(lastReadAt))) lastReadAt = it.lastReadAt
    }

    liveSessions.forEach {
      val date = it.startedAt.toLocalDate()
      val day = days.getOrPut(date) { DayAcc(date) }
      day.durationMs += it.durationMs
      day.addMode(it.mode, it.durationMs, it.pagesRead, 1)
      day.pagesRead += it.pagesRead
      day.sessionCount += 1
      duration += it.durationMs
      pages += it.pagesRead
      sessions += 1
      if (it.mode == MODE_LISTEN) {
        listenDuration += it.durationMs
        listenPages += it.pagesRead
        listenSessions += 1
      } else {
        readDuration += it.durationMs
        readPages += it.pagesRead
        readSessions += 1
      }
      if (lastReadAt == null || it.lastHeartbeatAt.isAfter(lastReadAt)) lastReadAt = it.lastHeartbeatAt
    }

    return BookReadingStats(
      bookId = bookId,
      bookName = bookRepository.findByIdOrNull(bookId)?.name ?: archivedName,
      from = fromDay.toString(),
      to = toDay.toString(),
      totalDurationMs = duration,
      readDurationMs = readDuration,
      listenDurationMs = listenDuration,
      totalPagesRead = pages,
      readPagesRead = readPages,
      listenPagesRead = listenPages,
      sessionCount = sessions,
      readSessionCount = readSessions,
      listenSessionCount = listenSessions,
      lastReadAt = lastReadAt?.toString().orEmpty(),
      days =
        days.values
          .map { ReadingDailyStats(it.date.toString(), it.durationMs, it.readDurationMs, it.listenDurationMs, it.pagesRead, it.readPagesRead, it.listenPagesRead, it.sessionCount, it.readSessionCount, it.listenSessionCount) }
          .sortedBy { it.date },
    )
  }

  fun syncOfflineSessions(
    userId: String,
    deviceId: String,
    deviceName: String,
    inputs: List<OfflineSessionInput>,
  ): ReadingSyncResult {
    if (inputs.size > MAX_SYNC_BATCH) {
      return ReadingSyncResult(
        confirmed = emptyList(),
        duplicateCount = 0,
        rejected = listOf(ReadingSyncRejection(null, null, SYNC_REASON_TOO_MANY)),
      )
    }

    val now = LocalDateTime.now()
    val confirmed = mutableListOf<String>()
    val rejected = mutableListOf<ReadingSyncRejection>()
    val seen = mutableSetOf<String>()
    var duplicates = 0

    inputs.forEach { input ->
      val spanMs = Duration.between(input.startedAt, input.endedAt).toMillis()
      val reason =
        when {
          input.clientSessionId.isBlank() || input.clientSessionId.length > 64 -> SYNC_REASON_MISSING_ID
          !seen.add(input.clientSessionId) -> SYNC_REASON_DUPLICATE_IN_REQUEST
          input.mode != MODE_READ && input.mode != MODE_LISTEN -> SYNC_REASON_INVALID_MODE
          !input.endedAt.isAfter(input.startedAt) -> SYNC_REASON_INVALID_RANGE
          input.durationMs <= 0 || input.durationMs > MAX_OFFLINE_SESSION_MS -> SYNC_REASON_DURATION_RANGE
          input.durationMs > (spanMs * (1.0 + MAX_DURATION_OVERSHOOT_RATIO)).toLong() -> SYNC_REASON_DURATION_MISMATCH
          input.endedAt.isAfter(now.plusMinutes(MAX_FUTURE_SKEW_MINUTES)) -> SYNC_REASON_FUTURE
          else -> null
        }

      if (reason != null) {
        rejected += ReadingSyncRejection(input.clientSessionId, input.bookId, reason)
        return@forEach
      }

      val book = bookRepository.findByIdOrNull(input.bookId)
      if (book == null) {
        rejected += ReadingSyncRejection(input.clientSessionId, input.bookId, SYNC_REASON_BOOK_NOT_FOUND)
        return@forEach
      }

      val session =
        ReadingSession(
          id = TsidCreator.getTsid256().toString(),
          userId = userId,
          bookId = input.bookId,
          seriesId = book.seriesId,
          libraryId = book.libraryId,
          startedAt = input.startedAt,
          lastHeartbeatAt = input.endedAt,
          endedAt = input.endedAt,
          durationMs = input.durationMs,
          startPage = input.startPage,
          lastPage = input.lastPage,
          pagesRead = if (input.mode == MODE_LISTEN) 0 else (if (input.pagesRead > 0) input.pagesRead else (input.lastPage - input.startPage).coerceAtLeast(0)),
          deviceId = deviceId,
          deviceName = deviceName,
          client = input.client,
          clientSessionId = input.clientSessionId,
          syncedAt = now,
          mode = input.mode,
          incognito = input.incognito,
        )
      val inserted = readingSessionRepository.insertIfAbsent(session)

      if (inserted) {
        archiver.addArchivedSession(userId, session)
      } else {
        duplicates++
      }
      confirmed += input.clientSessionId
    }

    return ReadingSyncResult(confirmed = confirmed, duplicateCount = duplicates, rejected = rejected)
  }

  private fun persist(session: LiveSession) {
    runCatching { readingSessionRepository.upsert(session.toDomain()) }
      .onSuccess { session.markClean() }
      .onFailure { logger.warn(it) { "Failed to persist reading session ${session.id}" } }
  }

  private fun sessionKey(
    userId: String,
    deviceId: String,
    bookId: String,
    mode: String,
  ) = "$userId|$deviceId|$bookId|$mode"

  private fun findKey(
    userId: String,
    deviceId: String,
    bookId: String,
    mode: String,
  ): String {
    val exact = sessionKey(userId, deviceId, bookId, mode)
    if (live.containsKey(exact)) return exact
    return live.keys.firstOrNull { it.startsWith("$userId|") && it.endsWith("|$bookId|$mode") } ?: exact
  }
}

private class LiveSession(
  val id: String,
  val userId: String,
  val bookId: String,
  val seriesId: String,
  val libraryId: String,
  val deviceId: String,
  val deviceName: String,
  val client: String,
  val startedAt: LocalDateTime,
  val startPage: Int,
  val mode: String,
  val incognito: Boolean = false,
) {
  private var lastHeartbeatAt: LocalDateTime = startedAt
  private var endedAt: LocalDateTime? = null
  private var durationMs = 0L
  private var lastPage: Int = startPage
  private var pagesRead = 0
  private var dirty = true

  @Synchronized
  fun advance(
    now: LocalDateTime,
    page: Int,
    elapsedMs: Long,
  ) {
    durationMs = maxOf(durationMs, elapsedMs.coerceAtLeast(0))
    lastHeartbeatAt = now
    if (mode == MODE_READ && page > lastPage) lastPage = page
    pagesRead = if (mode == MODE_LISTEN) 0 else (lastPage - startPage).coerceAtLeast(0)
    dirty = true
  }

  @Synchronized
  fun notePage(
    page: Int,
    now: LocalDateTime,
  ) {
    if (page > lastPage) {
      lastPage = page
      lastHeartbeatAt = now
    }
    pagesRead = (lastPage - startPage).coerceAtLeast(0)
    dirty = true
  }

  @Synchronized
  fun close(at: LocalDateTime) {
    endedAt = at
    dirty = true
  }

  @Synchronized
  fun startedAtSnapshot(): LocalDateTime = startedAt

  @Synchronized
  fun isIdle(now: LocalDateTime) = Duration.between(lastHeartbeatAt, now).toMinutes() >= IDLE_SESSION_TIMEOUT_MINUTES

  @Synchronized
  fun isDirty() = dirty

  @Synchronized
  fun markClean() {
    dirty = false
  }

  @Synchronized
  fun toDomain() =
    ReadingSession(
      id = id,
      userId = userId,
      bookId = bookId,
      seriesId = seriesId,
      libraryId = libraryId,
      startedAt = startedAt,
      lastHeartbeatAt = lastHeartbeatAt,
      endedAt = endedAt,
      durationMs = durationMs,
      startPage = startPage,
      lastPage = lastPage,
      pagesRead = pagesRead,
      deviceId = deviceId,
      deviceName = deviceName,
      client = client,
      mode = mode,
      incognito = incognito,
    )

  @Synchronized
  fun snapshot() =
    ReadingSessionSnapshot(
      id = id,
      bookId = bookId,
      startedAt = startedAt.toString(),
      lastHeartbeatAt = lastHeartbeatAt.toString(),
      endedAt = endedAt?.toString(),
      durationMs = durationMs,
      startPage = startPage,
      lastPage = lastPage,
      pagesRead = pagesRead,
      active = endedAt == null,
      mode = mode,
    )
}

data class ReadingSessionSnapshot(
  val id: String,
  val bookId: String,
  val startedAt: String,
  val lastHeartbeatAt: String,
  val endedAt: String? = null,
  val durationMs: Long = 0,
  val startPage: Int = 0,
  val lastPage: Int = 0,
  val pagesRead: Int = 0,
  val active: Boolean = true,
  val mode: String = MODE_READ,
)

data class ReadingStats(
  val from: String,
  val to: String,
  val totalDurationMs: Long = 0,
  val totalReadDurationMs: Long = 0,
  val totalListenDurationMs: Long = 0,
  val totalPagesRead: Int = 0,
  val readPagesRead: Int = 0,
  val listenPagesRead: Int = 0,
  val sessionCount: Int = 0,
  val readSessionCount: Int = 0,
  val listenSessionCount: Int = 0,
  val bookCount: Int = 0,
  val readBookCount: Int = 0,
  val listenBookCount: Int = 0,
  val books: List<ReadingBookStats> = emptyList(),
  val days: List<ReadingDailyStats> = emptyList(),
  val hours: List<ReadingHourStats> = emptyList(),
)

data class ReadingHourStats(
  val hour: Int,
  val durationMs: Long = 0,
  val readDurationMs: Long = 0,
  val listenDurationMs: Long = 0,
  val days: Int = 0,
  val avgDurationMs: Long = 0,
)

data class BookReadingStats(
  val bookId: String,
  val bookName: String = "",
  val from: String,
  val to: String,
  val totalDurationMs: Long = 0,
  val readDurationMs: Long = 0,
  val listenDurationMs: Long = 0,
  val totalPagesRead: Int = 0,
  val readPagesRead: Int = 0,
  val listenPagesRead: Int = 0,
  val sessionCount: Int = 0,
  val readSessionCount: Int = 0,
  val listenSessionCount: Int = 0,
  val lastReadAt: String = "",
  val days: List<ReadingDailyStats> = emptyList(),
)

data class ReadingBookStats(
  val bookId: String,
  val bookName: String,
  val seriesId: String,
  val libraryId: String,
  val pageCount: Int,
  val durationMs: Long,
  val readDurationMs: Long,
  val listenDurationMs: Long,
  val pagesRead: Int,
  val readPagesRead: Int,
  val listenPagesRead: Int,
  val sessionCount: Int,
  val readSessionCount: Int,
  val listenSessionCount: Int,
  val lastReadAt: String,
)

data class ReadingDailyStats(
  val date: String,
  val durationMs: Long,
  val readDurationMs: Long,
  val listenDurationMs: Long,
  val pagesRead: Int,
  val readPagesRead: Int,
  val listenPagesRead: Int,
  val sessionCount: Int,
  val readSessionCount: Int,
  val listenSessionCount: Int,
)

data class OfflineSessionInput(
  val clientSessionId: String,
  val bookId: String,
  val startedAt: LocalDateTime,
  val endedAt: LocalDateTime,
  val durationMs: Long,
  val startPage: Int = 0,
  val lastPage: Int = 0,
  val pagesRead: Int = 0,
  val client: String = "",
  val mode: String = MODE_READ,
  val incognito: Boolean = false,
)

data class ReadingSyncResult(
  val confirmed: List<String>,
  val duplicateCount: Int,
  val rejected: List<ReadingSyncRejection>,
)

data class ReadingSyncRejection(
  val clientSessionId: String?,
  val bookId: String?,
  val reason: String,
)

private class StatsAccumulator {
  private val books = mutableMapOf<String, BookAcc>()
  private val days = mutableMapOf<LocalDate, DayAcc>()
  val readBooks = mutableSetOf<String>()
  val listenBooks = mutableSetOf<String>()

  var totalDurationMs: Long = 0
    private set
  var totalReadDurationMs: Long = 0
    private set
  var totalListenDurationMs: Long = 0
    private set
  var totalPagesRead: Int = 0
    private set
  var readPagesRead: Int = 0
    private set
  var listenPagesRead: Int = 0
    private set
  var sessionCount: Int = 0
    private set
  var readSessionCount: Int = 0
    private set
  var listenSessionCount: Int = 0
    private set

  fun add(
    day: LocalDate,
    bookId: String,
    bookName: String,
    seriesId: String,
    libraryId: String,
    mode: String,
    durationMs: Long,
    pagesRead: Int,
    sessions: Int,
    lastReadAt: LocalDateTime?,
  ) {
    val listen = mode == MODE_LISTEN
    val book =
      books.getOrPut(bookId) {
        BookAcc(bookId)
      }
    if (bookName.isNotBlank()) book.bookName = bookName
    if (seriesId.isNotBlank()) book.seriesId = seriesId
    if (libraryId.isNotBlank()) book.libraryId = libraryId
    book.durationMs += durationMs
    book.addMode(mode, durationMs, pagesRead, sessions)
    book.pagesRead += pagesRead
    book.sessionCount += sessions
    if (lastReadAt != null && (book.lastReadAt == null || lastReadAt.isAfter(book.lastReadAt))) book.lastReadAt = lastReadAt

    val dayAcc =
      days.getOrPut(day) {
        DayAcc(day)
      }
    dayAcc.durationMs += durationMs
    dayAcc.addMode(mode, durationMs, pagesRead, sessions)
    dayAcc.pagesRead += pagesRead
    dayAcc.sessionCount += sessions

    totalDurationMs += durationMs
    totalPagesRead += pagesRead
    sessionCount += sessions
    if (listen) {
      listenBooks.add(bookId)
      totalListenDurationMs += durationMs
      listenPagesRead += pagesRead
      listenSessionCount += sessions
    } else {
      readBooks.add(bookId)
      totalReadDurationMs += durationMs
      readPagesRead += pagesRead
      readSessionCount += sessions
    }
  }

  fun books(): Collection<BookAcc> = books.values

  fun days(): Collection<DayAcc> = days.values
}

private class BookAcc(
  val bookId: String,
) {
  var bookName: String? = null
  var seriesId: String = ""
  var libraryId: String = ""
  var durationMs: Long = 0
  var readDurationMs: Long = 0
  var listenDurationMs: Long = 0
  var pagesRead: Int = 0
  var readPagesRead: Int = 0
  var listenPagesRead: Int = 0
  var sessionCount: Int = 0
  var readSessionCount: Int = 0
  var listenSessionCount: Int = 0
  var lastReadAt: LocalDateTime? = null

  fun addMode(mode: String, durationMs: Long, pagesRead: Int, sessions: Int) {
    if (mode == MODE_LISTEN) {
      listenDurationMs += durationMs
      listenPagesRead += pagesRead
      listenSessionCount += sessions
    } else {
      readDurationMs += durationMs
      readPagesRead += pagesRead
      readSessionCount += sessions
    }
  }
}

private class DayAcc(
  val date: LocalDate,
) {
  var durationMs: Long = 0
  var readDurationMs: Long = 0
  var listenDurationMs: Long = 0
  var pagesRead: Int = 0
  var readPagesRead: Int = 0
  var listenPagesRead: Int = 0
  var sessionCount: Int = 0
  var readSessionCount: Int = 0
  var listenSessionCount: Int = 0

  fun addMode(mode: String, durationMs: Long, pagesRead: Int, sessions: Int) {
    if (mode == MODE_LISTEN) {
      listenDurationMs += durationMs
      listenPagesRead += pagesRead
      listenSessionCount += sessions
    } else {
      readDurationMs += durationMs
      readPagesRead += pagesRead
      readSessionCount += sessions
    }
  }
}
