package org.lantai.domain.persistence

import org.lantai.domain.model.OrganizeRule

interface OrganizeRuleRepository {
  fun findByIdOrNull(id: String): OrganizeRule?

  fun findAll(): List<OrganizeRule>

  fun insert(rule: OrganizeRule)

  fun update(rule: OrganizeRule)

  fun delete(id: String)

  fun count(): Long
}
