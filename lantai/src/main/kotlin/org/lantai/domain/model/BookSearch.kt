package org.lantai.domain.model

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude

@JsonInclude(JsonInclude.Include.NON_NULL)
data class BookSearch(
  val condition: SearchCondition.Book? = null,
  val fullTextSearch: String? = null,
  val collapseOnlineSeries: Boolean = false,
  @JsonIgnore
  val excludedBookIds: Set<String> = emptySet(),
)
