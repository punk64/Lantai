package org.lantai.domain.persistence

interface OrganizeTargetRepository {
  fun exists(libraryId: String): Boolean

  fun findAllLibraryIds(): List<String>

  fun add(libraryId: String)

  fun remove(libraryId: String)
}
