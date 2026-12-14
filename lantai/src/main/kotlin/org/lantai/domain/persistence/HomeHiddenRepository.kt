package org.lantai.domain.persistence

interface HomeHiddenRepository {
  fun findBookIdsByUserId(userId: String): Set<String>

  fun hide(
    bookId: String,
    userId: String,
  )

  fun reveal(
    bookId: String,
    userId: String,
  )

  fun deleteByBookId(bookId: String)

  fun deleteByBookIds(bookIds: Collection<String>)
}
