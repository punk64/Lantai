package org.lantai.domain.persistence

import org.lantai.domain.model.OrganizeJob

interface OrganizeJobRepository {
  fun insert(job: OrganizeJob)

  fun update(job: OrganizeJob)

  fun findByIdOrNull(id: String): OrganizeJob?

  fun findRecent(limit: Int): List<OrganizeJob>

  fun findActive(): List<OrganizeJob>
}
