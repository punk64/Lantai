package org.lantai.infrastructure.jooq.main

import org.lantai.domain.persistence.HomeHiddenRepository
import org.lantai.infrastructure.jooq.SplitDslDaoBase
import org.lantai.infrastructure.jooq.TempTable.Companion.withTempTable
import org.lantai.jooq.main.Tables
import org.jooq.DSLContext
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.ZoneId

@Component
class HomeHiddenDao(
  dslRW: DSLContext,
  @Qualifier("dslContextRO") dslRO: DSLContext,
  @param:Value("#{@lantaiProperties.database.batchChunkSize}") private val batchSize: Int,
) : SplitDslDaoBase(dslRW, dslRO),
  HomeHiddenRepository {
  private val h = Tables.LANTAI_HOME_HIDDEN

  override fun findBookIdsByUserId(userId: String): Set<String> =
    dslRO
      .select(h.BOOK_ID)
      .from(h)
      .where(h.USER_ID.eq(userId))
      .fetch(h.BOOK_ID)
      .toSet()

  @Transactional
  override fun hide(
    bookId: String,
    userId: String,
  ) {
    dslRW
      .insertInto(h, h.BOOK_ID, h.USER_ID, h.CREATED_DATE)
      .values(bookId, userId, LocalDateTime.now(ZoneId.of("Z")))
      .onDuplicateKeyIgnore()
      .execute()
  }

  @Transactional
  override fun reveal(
    bookId: String,
    userId: String,
  ) {
    dslRW.deleteFrom(h).where(h.BOOK_ID.eq(bookId).and(h.USER_ID.eq(userId))).execute()
  }

  @Transactional
  override fun deleteByBookId(bookId: String) {
    dslRW.deleteFrom(h).where(h.BOOK_ID.eq(bookId)).execute()
  }

  @Transactional
  override fun deleteByBookIds(bookIds: Collection<String>) {
    if (bookIds.isEmpty()) return
    dslRW.withTempTable(batchSize, bookIds).use { tempTable ->
      tempTable.dsl.deleteFrom(h).where(h.BOOK_ID.`in`(tempTable.selectTempStrings())).execute()
    }
  }
}
