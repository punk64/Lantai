package org.lantai.infrastructure.jooq.main

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.lantai.domain.model.OrganizeJob
import org.lantai.domain.model.OrganizeJobError
import org.lantai.domain.persistence.OrganizeJobRepository
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.jooq.main.Tables
import org.lantai.jooq.main.tables.records.LantaiOrganizeJobRecord
import org.lantai.language.toCurrentTimeZone
import org.lantai.language.toUTC
import org.jooq.DSLContext
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Component
class OrganizeJobDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
  private val objectMapper: ObjectMapper,
) : SplitDslDaoBase(dslRW, dslRO),
  OrganizeJobRepository {
  private val j = Tables.LANTAI_ORGANIZE_JOB

  override fun findByIdOrNull(id: String): OrganizeJob? =
    dslRO
      .selectFrom(j)
      .where(j.ID.eq(id))
      .fetchOneInto(j)
      ?.toDomain()

  override fun findRecent(limit: Int): List<OrganizeJob> =
    dslRO
      .selectFrom(j)
      .orderBy(j.CREATED_DATE.desc(), j.ID.desc())
      .limit(limit)
      .fetchInto(j)
      .map { it.toDomain() }

  override fun findActive(): List<OrganizeJob> =
    dslRO
      .selectFrom(j)
      .where(j.STATE.`in`(OrganizeJob.STATE_PENDING, OrganizeJob.STATE_RUNNING))
      .fetchInto(j)
      .map { it.toDomain() }

  @Transactional
  override fun insert(job: OrganizeJob) {
    dslRW
      .insertInto(
        j,
        j.ID,
        j.RULE_ID,
        j.SOURCE_LIBRARY_ID,
        j.TARGET_LIBRARY_ID,
        j.DELETE_SOURCE,
        j.BOOK_IDS,
        j.STATE,
        j.TOTAL,
        j.PROCESSED,
        j.MOVED,
        j.FAILED,
        j.DELETED_SOURCE,
        j.ERRORS,
        j.CREATED_DATE,
        j.LAST_MODIFIED_DATE,
      ).values(
        job.id,
        job.ruleId,
        job.sourceLibraryId,
        job.targetLibraryId,
        job.deleteSource,
        job.bookIds?.let { objectMapper.writeValueAsString(it) },
        job.state,
        job.total,
        job.processed,
        job.moved,
        job.failed,
        job.deletedSourceCount,
        objectMapper.writeValueAsString(job.errors),
        job.createdDate.toUTC(),
        job.lastModifiedDate.toUTC(),
      ).execute()
  }

  @Transactional
  override fun update(job: OrganizeJob) {
    dslRW
      .update(j)
      .set(j.STATE, job.state)
      .set(j.TOTAL, job.total)
      .set(j.PROCESSED, job.processed)
      .set(j.MOVED, job.moved)
      .set(j.FAILED, job.failed)
      .set(j.DELETED_SOURCE, job.deletedSourceCount)
      .set(j.ERRORS, objectMapper.writeValueAsString(job.errors))
      .set(j.LAST_MODIFIED_DATE, LocalDateTime.now().toUTC())
      .where(j.ID.eq(job.id))
      .execute()
  }

  private fun LantaiOrganizeJobRecord.toDomain(): OrganizeJob =
    OrganizeJob(
      ruleId = ruleId,
      sourceLibraryId = sourceLibraryId,
      targetLibraryId = targetLibraryId,
      deleteSource = deleteSource ?: false,
      bookIds = bookIds?.takeIf { it.isNotBlank() }?.let { objectMapper.readValue<List<String>>(it) },
      state = state,
      total = total ?: 0,
      processed = processed ?: 0,
      moved = moved ?: 0,
      failed = failed ?: 0,
      deletedSourceCount = deletedSource ?: 0,
      errors = errors?.takeIf { it.isNotBlank() }?.let { objectMapper.readValue<List<OrganizeJobError>>(it) } ?: emptyList(),
      id = id,
      createdDate = createdDate.toCurrentTimeZone(),
      lastModifiedDate = lastModifiedDate.toCurrentTimeZone(),
    )
}
