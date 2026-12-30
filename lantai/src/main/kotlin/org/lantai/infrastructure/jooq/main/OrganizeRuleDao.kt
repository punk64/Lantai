package org.lantai.infrastructure.jooq.main

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.lantai.domain.model.OrganizeLayer
import org.lantai.domain.model.OrganizeRule
import org.lantai.domain.persistence.OrganizeRuleRepository
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.jooq.main.Tables
import org.lantai.jooq.main.tables.records.LantaiOrganizeRuleRecord
import org.lantai.language.toCurrentTimeZone
import org.lantai.language.toUTC
import org.jooq.DSLContext
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Component
class OrganizeRuleDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
  private val objectMapper: ObjectMapper,
) : SplitDslDaoBase(dslRW, dslRO),
  OrganizeRuleRepository {
  private val r = Tables.LANTAI_ORGANIZE_RULE

  override fun findByIdOrNull(id: String): OrganizeRule? =
    dslRO
      .selectFrom(r)
      .where(r.ID.eq(id))
      .fetchOneInto(r)
      ?.toDomain()

  override fun findAll(): List<OrganizeRule> =
    dslRO
      .selectFrom(r)
      .orderBy(r.CREATED_DATE.asc(), r.ID.asc())
      .fetchInto(r)
      .map { it.toDomain() }

  @Transactional
  override fun insert(rule: OrganizeRule) {
    dslRW
      .insertInto(r, r.ID, r.NAME, r.PRESET, r.LAYERS, r.CREATED_DATE, r.LAST_MODIFIED_DATE)
      .values(
        rule.id,
        rule.name,
        rule.preset,
        objectMapper.writeValueAsString(rule.layers),
        rule.createdDate.toUTC(),
        rule.lastModifiedDate.toUTC(),
      ).execute()
  }

  @Transactional
  override fun update(rule: OrganizeRule) {
    dslRW
      .update(r)
      .set(r.NAME, rule.name)
      .set(r.PRESET, rule.preset)
      .set(r.LAYERS, objectMapper.writeValueAsString(rule.layers))
      .set(r.LAST_MODIFIED_DATE, LocalDateTime.now().toUTC())
      .where(r.ID.eq(rule.id))
      .execute()
  }

  @Transactional
  override fun delete(id: String) {
    dslRW.deleteFrom(r).where(r.ID.eq(id)).execute()
  }

  override fun count(): Long =
    dslRO
      .selectCount()
      .from(r)
      .fetchOne()
      ?.value1()
      ?.toLong() ?: 0L

  private fun LantaiOrganizeRuleRecord.toDomain(): OrganizeRule =
    OrganizeRule(
      name = name,
      layers = objectMapper.readValue<List<OrganizeLayer>>(layers),
      preset = preset,
      id = id,
      createdDate = createdDate.toCurrentTimeZone(),
      lastModifiedDate = lastModifiedDate.toCurrentTimeZone(),
    )
}
