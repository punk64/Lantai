package org.lantai.infrastructure.jooq

import org.jooq.DSLContext
import org.lantai.jooq.main.Tables

object LantaiLibraryCategory {
  fun merge(
    genres: Set<String>,
    category: String?,
  ): Set<String> = if (category.isNullOrBlank() || genres.contains(category)) genres else genres + category

  fun categoriesByLibrary(
    dsl: DSLContext,
    libraryIds: Collection<String>,
  ): Map<String, String> {
    if (libraryIds.isEmpty()) return emptyMap()
    return dsl
      .select(Tables.LIBRARY.ID, Tables.LIBRARY.CATEGORY)
      .from(Tables.LIBRARY)
      .where(Tables.LIBRARY.ID.`in`(libraryIds))
      .and(Tables.LIBRARY.CATEGORY.isNotNull)
      .fetch()
      .mapNotNull { record ->
        val category = record.value2()?.trim()
        if (category.isNullOrEmpty()) null else record.value1() to category
      }.toMap()
  }

  fun categoryOfSeries(
    dsl: DSLContext,
    seriesId: String,
  ): String? =
    dsl
      .select(Tables.LIBRARY.CATEGORY)
      .from(Tables.SERIES)
      .join(Tables.LIBRARY)
      .on(Tables.LIBRARY.ID.eq(Tables.SERIES.LIBRARY_ID))
      .where(Tables.SERIES.ID.eq(seriesId))
      .fetchOne()
      ?.value1()
      ?.trim()
      ?.ifBlank { null }

  fun categoryOfBook(
    dsl: DSLContext,
    bookId: String,
  ): String? =
    dsl
      .select(Tables.LIBRARY.CATEGORY)
      .from(Tables.BOOK)
      .join(Tables.LIBRARY)
      .on(Tables.LIBRARY.ID.eq(Tables.BOOK.LIBRARY_ID))
      .where(Tables.BOOK.ID.eq(bookId))
      .fetchOne()
      ?.value1()
      ?.trim()
      ?.ifBlank { null }
}
