package org.lantai.interfaces.api.rest.dto

import org.lantai.domain.model.OrganizeField
import org.lantai.domain.model.OrganizeJob
import org.lantai.domain.model.OrganizeJobError
import org.lantai.domain.model.OrganizeLayer
import org.lantai.domain.model.OrganizeRule
import java.time.LocalDateTime

data class OrganizeLayerDto(
  val field: OrganizeField,
  val fallback: String? = null,
  val mappings: Map<String, String> = emptyMap(),
) {
  fun toModel(): OrganizeLayer =
    OrganizeLayer(
      field = field,
      fallback = fallback?.takeIf { it.isNotBlank() } ?: field.defaultFallback,
      mappings = mappings,
    )
}

data class OrganizeRuleDto(
  val id: String,
  val name: String,
  val preset: String? = null,
  val layers: List<OrganizeLayerDto>,
)

data class OrganizeRuleRequest(
  val name: String,
  val layers: List<OrganizeLayerDto>,
)

data class OrganizeRequest(
  val sourceLibraryId: String,
  val targetLibraryId: String,
  val ruleId: String,
  val deleteSource: Boolean = false,
  val bookIds: List<String>? = null,
)

data class OrganizeJobDto(
  val id: String,
  val ruleId: String,
  val sourceLibraryId: String,
  val targetLibraryId: String,
  val deleteSource: Boolean,
  val state: String,
  val total: Int,
  val processed: Int,
  val moved: Int,
  val failed: Int,
  val deletedSourceCount: Int,
  val errors: List<OrganizeJobError>,
  val createdDate: LocalDateTime,
  val lastModifiedDate: LocalDateTime,
)

fun OrganizeJob.toDto(): OrganizeJobDto =
  OrganizeJobDto(
    id = id,
    ruleId = ruleId,
    sourceLibraryId = sourceLibraryId,
    targetLibraryId = targetLibraryId,
    deleteSource = deleteSource,
    state = state,
    total = total,
    processed = processed,
    moved = moved,
    failed = failed,
    deletedSourceCount = deletedSourceCount,
    errors = errors,
    createdDate = createdDate,
    lastModifiedDate = lastModifiedDate,
  )

fun OrganizeRule.toDto(): OrganizeRuleDto =
  OrganizeRuleDto(
    id = id,
    name = name,
    preset = preset,
    layers = layers.map { OrganizeLayerDto(it.field, it.fallback, it.mappings) },
  )
