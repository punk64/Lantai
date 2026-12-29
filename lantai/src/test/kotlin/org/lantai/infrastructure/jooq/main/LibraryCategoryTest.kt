package org.lantai.infrastructure.jooq.main

import com.ninjasquad.springmockk.MockkBean
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import org.assertj.core.api.Assertions.assertThat
import org.lantai.domain.model.LantaiUser
import org.lantai.domain.model.Media
import org.lantai.domain.model.SearchCondition
import org.lantai.domain.model.SearchContext
import org.lantai.domain.model.SearchOperator
import org.lantai.domain.model.SeriesSearch
import org.lantai.domain.model.makeBook
import org.lantai.domain.model.makeLibrary
import org.lantai.domain.model.makeSeries
import org.lantai.domain.persistence.BookMetadataRepository
import org.lantai.domain.persistence.LibraryRepository
import org.lantai.domain.persistence.MediaRepository
import org.lantai.domain.persistence.SeriesMetadataRepository
import org.lantai.domain.service.LibraryLifecycle
import org.lantai.domain.service.SeriesLifecycle
import org.lantai.interfaces.api.persistence.BookDtoRepository
import org.lantai.interfaces.api.persistence.SeriesDtoRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Pageable
import java.nio.file.Path

@SpringBootTest
class LibraryCategoryTest(
  @Autowired private val libraryLifecycle: LibraryLifecycle,
  @Autowired private val libraryRepository: LibraryRepository,
  @Autowired private val seriesLifecycle: SeriesLifecycle,
  @Autowired private val seriesMetadataRepository: SeriesMetadataRepository,
  @Autowired private val bookMetadataRepository: BookMetadataRepository,
  @Autowired private val mediaRepository: MediaRepository,
  @Autowired private val seriesDtoRepository: SeriesDtoRepository,
  @Autowired private val bookDtoRepository: BookDtoRepository,
  @Autowired private val referentialDao: ReferentialDao,
  @Autowired private val facetDao: LantaiCatalogFacetDao,
) {
  @MockkBean
  private lateinit var mockEventPublisher: ApplicationEventPublisher

  private val user = LantaiUser("category@example.org", "p")

  @TempDir
  private lateinit var libraryDir: Path

  @BeforeEach
  fun setup() {
    every { mockEventPublisher.publishEvent(any()) } just Runs
  }

  @AfterEach
  fun tearDown() {
    libraryRepository.findAll().forEach { libraryLifecycle.deleteLibrary(it) }
  }

  @Test
  fun `library category defaults to name and resolves as read-time genre`() {
    val library = libraryLifecycle.addLibrary(makeLibrary(name = "国漫库", url = libraryDir.toUri().toURL()), scan = false)
    assertThat(library.category).isEqualTo("国漫库")

    val series = makeSeries("Series 1", libraryId = library.id)
    seriesLifecycle.createSeries(series)
    val book = makeBook("Book 1", libraryId = library.id, seriesId = series.id)
    seriesLifecycle.addBooks(series, listOf(book))
    mediaRepository.update(mediaRepository.findById(book.id).copy(status = Media.Status.READY))
    seriesMetadataRepository.update(seriesMetadataRepository.findById(series.id).copy(genres = setOf("热血")))
    bookMetadataRepository.update(bookMetadataRepository.findById(book.id).copy(genres = setOf("冒险")))

    assertThat(seriesDtoRepository.findByIdOrNull(series.id, user.id)?.metadata?.genres)
      .containsExactlyInAnyOrder("热血", "国漫库")
    assertThat(bookDtoRepository.findByIdOrNull(book.id, user.id)?.metadata?.genres)
      .containsExactlyInAnyOrder("冒险", "国漫库")
    assertThat(referentialDao.findGenres(SearchContext(user), null, null, Pageable.unpaged()).content)
      .containsExactlyInAnyOrder("热血", "国漫库")
    assertThat(
      facetDao.facets(library.id)["genres"] as List<Map<String, Any>>,
    ).containsExactlyInAnyOrder(mapOf("value" to "国漫库", "count" to 1), mapOf("value" to "热血", "count" to 1))
    assertThat(
      seriesDtoRepository
        .findAll(SeriesSearch(condition = SearchCondition.Genre(SearchOperator.Is("国漫库"))), SearchContext(user), Pageable.unpaged())
        .content
        .map { it.id },
    ).containsExactly(series.id)
  }

  @Test
  fun `category change replaces previous value and is stripped from metadata writes`() {
    val library = libraryLifecycle.addLibrary(makeLibrary(name = "国漫库", url = libraryDir.toUri().toURL()), scan = false)
    val series = makeSeries("Series 1", libraryId = library.id)
    seriesLifecycle.createSeries(series)
    val book = makeBook("Book 1", libraryId = library.id, seriesId = series.id)
    seriesLifecycle.addBooks(series, listOf(book))
    seriesMetadataRepository.update(seriesMetadataRepository.findById(series.id).copy(genres = setOf("热血")))

    libraryRepository.update(libraryRepository.findById(library.id).copy(category = "漫画"))
    assertThat(seriesDtoRepository.findByIdOrNull(series.id, user.id)?.metadata?.genres)
      .containsExactlyInAnyOrder("热血", "漫画")
    assertThat(referentialDao.findGenres(SearchContext(user), null, null, Pageable.unpaged()).content)
      .containsExactlyInAnyOrder("热血", "漫画")

    val current = seriesMetadataRepository.findById(series.id)
    seriesMetadataRepository.update(current.copy(genres = current.genres + "漫画"))
    assertThat(seriesMetadataRepository.findById(series.id).genres).containsExactlyInAnyOrder("热血")
    assertThat(seriesDtoRepository.findByIdOrNull(series.id, user.id)?.metadata?.genres)
      .containsExactlyInAnyOrder("热血", "漫画")

    libraryRepository.update(libraryRepository.findById(library.id).copy(category = null))
    assertThat(seriesDtoRepository.findByIdOrNull(series.id, user.id)?.metadata?.genres)
      .containsExactlyInAnyOrder("热血")
  }
}
