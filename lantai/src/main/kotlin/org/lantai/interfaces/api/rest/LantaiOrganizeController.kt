package org.lantai.interfaces.api.rest

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.lantai.application.tasks.TaskEmitter
import org.lantai.domain.service.OrganizePreview
import org.lantai.domain.service.OrganizeService
import org.lantai.interfaces.api.rest.dto.OrganizeJobDto
import org.lantai.interfaces.api.rest.dto.OrganizeRequest
import org.lantai.interfaces.api.rest.dto.OrganizeRuleDto
import org.lantai.interfaces.api.rest.dto.OrganizeRuleRequest
import org.lantai.interfaces.api.rest.dto.toDto
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("api/lantai/v1/organize", produces = [MediaType.APPLICATION_JSON_VALUE])
@Tag(name = "Lantai Organize")
class LantaiOrganizeController(
  private val organizeService: OrganizeService,
  private val taskEmitter: TaskEmitter,
) {
  @GetMapping("rules")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "List organize rules")
  fun rules(): List<OrganizeRuleDto> = organizeService.listRules().map { it.toDto() }

  @PostMapping("rules")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "Create an organize rule")
  fun createRule(
    @RequestBody request: OrganizeRuleRequest,
  ): OrganizeRuleDto =
    try {
      organizeService.createRule(request.name, request.layers.map { it.toModel() }).toDto()
    } catch (e: IllegalArgumentException) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
    }

  @PutMapping("rules/{id}")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "Update an organize rule")
  fun updateRule(
    @PathVariable id: String,
    @RequestBody request: OrganizeRuleRequest,
  ): OrganizeRuleDto =
    try {
      organizeService.updateRule(id, request.name, request.layers.map { it.toModel() }).toDto()
    } catch (e: NoSuchElementException) {
      throw ResponseStatusException(HttpStatus.NOT_FOUND, e.message, e)
    } catch (e: IllegalArgumentException) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
    }

  @DeleteMapping("rules/{id}")
  @PreAuthorize("hasRole('ADMIN')")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Delete an organize rule")
  fun deleteRule(
    @PathVariable id: String,
  ) {
    organizeService.deleteRule(id)
  }

  @GetMapping("targets")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "List libraries marked as organize targets")
  fun targets(): List<String> = organizeService.listTargets()

  @PostMapping("targets/{libraryId}")
  @PreAuthorize("hasRole('ADMIN')")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Mark a library as an organize target")
  fun markTarget(
    @PathVariable libraryId: String,
  ) {
    try {
      organizeService.markTarget(libraryId)
    } catch (e: NoSuchElementException) {
      throw ResponseStatusException(HttpStatus.NOT_FOUND, e.message, e)
    }
  }

  @DeleteMapping("targets/{libraryId}")
  @PreAuthorize("hasRole('ADMIN')")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Unmark a library as an organize target")
  fun unmarkTarget(
    @PathVariable libraryId: String,
  ) {
    organizeService.unmarkTarget(libraryId)
  }

  @PostMapping("preview")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "Preview an organize run")
  fun preview(
    @RequestBody request: OrganizeRequest,
  ): OrganizePreview =
    try {
      organizeService.preview(request.sourceLibraryId, request.targetLibraryId, request.ruleId, request.bookIds)
    } catch (e: NoSuchElementException) {
      throw ResponseStatusException(HttpStatus.NOT_FOUND, e.message, e)
    } catch (e: IllegalArgumentException) {
      throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
    }

  @PostMapping("jobs")
  @PreAuthorize("hasRole('ADMIN')")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(summary = "Queue an organize run")
  fun createJob(
    @RequestBody request: OrganizeRequest,
  ): OrganizeJobDto {
    val job =
      try {
        organizeService.createJob(
          request.sourceLibraryId,
          request.targetLibraryId,
          request.ruleId,
          request.deleteSource,
          request.bookIds,
        )
      } catch (e: NoSuchElementException) {
        throw ResponseStatusException(HttpStatus.NOT_FOUND, e.message, e)
      } catch (e: IllegalArgumentException) {
        throw ResponseStatusException(HttpStatus.BAD_REQUEST, e.message, e)
      } catch (e: IllegalStateException) {
        throw ResponseStatusException(HttpStatus.CONFLICT, e.message, e)
      }
    taskEmitter.organizeLibrary(job.id, job.sourceLibraryId, job.targetLibraryId, job.ruleId, job.deleteSource)
    return job.toDto()
  }

  @GetMapping("jobs")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "List recent organize jobs")
  fun jobs(): List<OrganizeJobDto> = organizeService.listJobs().map { it.toDto() }

  @GetMapping("jobs/{id}")
  @PreAuthorize("hasRole('ADMIN')")
  @Operation(summary = "Get an organize job")
  fun job(
    @PathVariable id: String,
  ): OrganizeJobDto =
    try {
      organizeService.getJob(id).toDto()
    } catch (e: NoSuchElementException) {
      throw ResponseStatusException(HttpStatus.NOT_FOUND, e.message, e)
    }
}
