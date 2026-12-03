package lol.pbu.kaiju.controller

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.ProjectAuditLog
import lol.pbu.kaiju.model.AuditAction
import lol.pbu.kaiju.repository.ProjectAuditLogRepository

import java.time.OffsetDateTime
import java.util.UUID

@MicronautTest(transactional = false)
class ProjectAuditLogControllerSpec extends BaseControllerSpec {

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    ProjectAuditLogController projectAuditLogController

    private UUID createdLogId
    private List<UUID> createdLogIds = []

    def setup() {
        createdLogIds = []
        def project = dataBuilder.project()
                .withTitle("Audit Test Proj")
                .withDescription("Test project description exceeding 20 chars")
                .persist()
        def user = dataBuilder.user().asAdmin().persist()
        def log1 = projectAuditLogRepository.save(new ProjectAuditLog(null, project, user, AuditAction.CREATED, OffsetDateTime.now()))
        def log2 = projectAuditLogRepository.save(new ProjectAuditLog(null, project, user, AuditAction.EDITED, OffsetDateTime.now()))
        createdLogId = log1.id()
        createdLogIds = [log1.id(), log2.id()]
    }

    def cleanup() {
        createdLogIds.each { projectAuditLogRepository.removeById(it) }
        createdLogIds.clear()
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing project audit log by ID"() {
        given: "an existing project audit log"
        UUID id = createdLogId

        when: "the project audit log is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs/${id}")), ProjectAuditLog)
        ProjectAuditLog result = response.body()

        then: "200 OK is returned with the correct project audit log"
        verifyAll {
            response.status == HttpStatus.OK
            result.id() == id
        }
    }

    def "READ | should return 404 for a non-existent project audit log ID"() {
        when: "a non-existent project audit log is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs/${UUID.randomUUID()}")), ProjectAuditLog)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /project-audit-logs/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to read an audit log"
        client.exchange(HttpRequest.GET("/project-audit-logs/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve project audit logs with pagination"() {
        when: "requesting project audit logs via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
        }
    }

    def "LIST | should fully drain all project audit logs sequentially using cursors"() {
        setup:
        List<ProjectAuditLog> allLogs = []
        int pageSize = 1
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("id")))

        when: "iterating through pages until no more data remains"
        while (pageable != null) {
            CursoredPage<ProjectAuditLog> page = projectAuditLogController.getProjectAuditLogs(pageable)
            allLogs.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "collected logs have no duplicates, respect cursor order, and include all created logs"
        List<UUID> collectedIds = allLogs.collect { it.id() }
        List<String> collectedIdStrings = collectedIds.collect { it.toString() }
        verifyAll {
            collectedIds.size() == collectedIds.toSet().size()
            collectedIdStrings == collectedIdStrings.toSorted()
            collectedIds.containsAll(createdLogIds)
            allLogs.size() >= createdLogIds.size()
        }
    }
}
