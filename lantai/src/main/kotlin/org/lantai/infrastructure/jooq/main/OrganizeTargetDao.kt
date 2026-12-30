package org.lantai.infrastructure.jooq.main

import org.lantai.domain.persistence.OrganizeTargetRepository
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.jooq.main.Tables
import org.lantai.language.toUTC
import org.jooq.DSLContext
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Component
class OrganizeTargetDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
) : SplitDslDaoBase(dslRW, dslRO),
  OrganizeTargetRepository {
  private val t = Tables.LANTAI_ORGANIZE_TARGET

  override fun exists(libraryId: String): Boolean =
    dslRO
      .selectCount()
      .from(t)
      .where(t.LIBRARY_ID.eq(libraryId))
      .fetchOne()
      ?.value1()
      ?.toInt() ?: 0 > 0

  override fun findAllLibraryIds(): List<String> = dslRO.select(t.LIBRARY_ID).from(t).fetch(t.LIBRARY_ID)

  @Transactional
  override fun add(libraryId: String) {
    dslRW
      .insertInto(t, t.LIBRARY_ID, t.CREATED_DATE)
      .values(libraryId, LocalDateTime.now().toUTC())
      .onDuplicateKeyIgnore()
      .execute()
  }

  @Transactional
  override fun remove(libraryId: String) {
    dslRW.deleteFrom(t).where(t.LIBRARY_ID.eq(libraryId)).execute()
  }
}
