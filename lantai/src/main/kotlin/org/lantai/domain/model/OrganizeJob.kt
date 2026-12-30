package org.lantai.domain.model

import com.github.f4b6a3.tsid.TsidCreator
import java.time.LocalDateTime

data class OrganizeJobError(
  val bookId: String,
  val sourcePath: String,
  val message: String,
)

data class OrganizeJob(
  val ruleId: String,
  val sourceLibraryId: String,
  val targetLibraryId: String,
  val deleteSource: Boolean = false,
  val bookIds: List<String>? = null,
  val state: String = STATE_PENDING,
  val total: Int = 0,
  val processed: Int = 0,
  val moved: Int = 0,
  val failed: Int = 0,
  val deletedSourceCount: Int = 0,
  val errors: List<OrganizeJobError> = emptyList(),
  val id: String = TsidCreator.getTsid256().toString(),
  override val createdDate: LocalDateTime = LocalDateTime.now(),
  override val lastModifiedDate: LocalDateTime = createdDate,
) : Auditable {
  companion object {
    const val STATE_PENDING = "PENDING"
    const val STATE_RUNNING = "RUNNING"
    const val STATE_SUCCEEDED = "SUCCEEDED"
    const val STATE_FAILED = "FAILED"
  }
}
