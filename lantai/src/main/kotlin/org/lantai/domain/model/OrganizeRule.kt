package org.lantai.domain.model

import com.github.f4b6a3.tsid.TsidCreator
import java.time.LocalDateTime

enum class OrganizeField(val defaultFallback: String) {
  GENRE("未分类"),
  YEAR("未知年份"),
  SERIES("未分系列"),
  AUTHOR("未知作者"),
  PUBLISHER("未知出版社"),
  LANGUAGE("未知语言"),
  REGION("未知地区"),
}

data class OrganizeLayer(
  val field: OrganizeField,
  val fallback: String = field.defaultFallback,
  val mappings: Map<String, String> = emptyMap(),
)

data class OrganizeRule(
  val name: String,
  val layers: List<OrganizeLayer>,
  val preset: String? = null,
  val id: String = TsidCreator.getTsid256().toString(),
  override val createdDate: LocalDateTime = LocalDateTime.now(),
  override val lastModifiedDate: LocalDateTime = createdDate,
) : Auditable {
  companion object {
    const val PRESET_TYPE_YEAR = "TYPE_YEAR"
    const val PRESET_TYPE_SERIES = "TYPE_SERIES"

    fun typeYear(): OrganizeRule =
      OrganizeRule(
        name = "类型-年份",
        preset = PRESET_TYPE_YEAR,
        layers =
          listOf(
            OrganizeLayer(OrganizeField.GENRE),
            OrganizeLayer(OrganizeField.YEAR),
          ),
      )

    fun typeSeries(): OrganizeRule =
      OrganizeRule(
        name = "类型-系列",
        preset = PRESET_TYPE_SERIES,
        layers =
          listOf(
            OrganizeLayer(OrganizeField.GENRE),
            OrganizeLayer(OrganizeField.SERIES),
          ),
      )
  }
}
