package lol.pbu.kaiju.audit

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRole
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.sql.Types
import java.time.OffsetDateTime
import java.util.UUID

@MicronautTest(transactional = false)
class ProjectAuditLogControllerSpec extends BaseControllerSpec {

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    ProjectAuditLogController projectAuditLogController

    @Inject
    AuditService auditService

    private Project testProject
    private User testAdmin
    private UUID createdLogId
    private UUID escalatedLogId
    private List<UUID> createdLogIds = []

    def setup() {
        createdLogIds = []
        testProject = dataBuilder.project()
                .withTitle("Audit Test Proj")
                .withDescription("Test project description exceeding 20 chars")
                .persist()
        testAdmin = dataBuilder.user().asAdmin().persist()
        def log1 = projectAuditLogRepository.save(new ProjectAuditLog(null, testProject, testAdmin, AuditAction.CREATED, OffsetDateTime.now()))
        def log2 = projectAuditLogRepository.save(new ProjectAuditLog(null, testProject, testAdmin, AuditAction.REJECTED, "Needs clearer meeting address", OffsetDateTime.now()))
        def log3 = auditService.recordSystemProjectAudit(testProject, AuditAction.ESCALATED, "Escalated from TIER_1 to HQ")
        createdLogId = log1.id()
        escalatedLogId = log3.id()
        createdLogIds = [log1.id(), log2.id(), log3.id()]
    }

    def cleanup() {
        createdLogIds.each { projectAuditLogRepository.removeById(it) }
        createdLogIds.clear()
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing project audit log by ID including optional reason"() {
        given: "existing project audit logs with and without a reason"
        UUID idWithoutReason = createdLogIds[0]
        UUID idWithReason = createdLogIds[1]

        when: "both project audit logs are requested by ID via HTTP GET"
        def respWithout = client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs/${idWithoutReason}")), ProjectAuditLog)
        def respWith = client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs/${idWithReason}")), ProjectAuditLog)
        ProjectAuditLog logWithout = respWithout.body()
        ProjectAuditLog logWith = respWith.body()

        then: "200 OK is returned with expected reason values"
        verifyAll {
            respWithout.status == HttpStatus.OK
            logWithout.id() == idWithoutReason
            logWithout.reason() == null
            respWith.status == HttpStatus.OK
            logWith.id() == idWithReason
            logWith.action() == AuditAction.REJECTED
            logWith.reason() == "Needs clearer meeting address"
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

        then: "collected logs have no duplicates, respect cursor order, and include all created logs including ESCALATED"
        List<UUID> collectedIds = allLogs.collect { it.id() }
        List<String> collectedIdStrings = collectedIds.collect { it.toString() }
        ProjectAuditLog escalatedRow = allLogs.find { it.id() == escalatedLogId }
        verifyAll {
            collectedIds.size() == collectedIds.toSet().size()
            collectedIdStrings == collectedIdStrings.toSorted()
            collectedIds.containsAll(createdLogIds)
            allLogs.size() >= createdLogIds.size()
            escalatedRow != null
            escalatedRow.action() == AuditAction.ESCALATED
            escalatedRow.actor() == null
            escalatedRow.reason() == "Escalated from TIER_1 to HQ"
        }
    }

    def "READ | should retrieve ESCALATED project audit log with null actor via HTTP GET"() {
        when: "requesting the ESCALATED audit log by ID"
        def resp = client.exchange(asGlobalAdmin(HttpRequest.GET("/project-audit-logs/${escalatedLogId}")), ProjectAuditLog)
        ProjectAuditLog body = resp.body()

        then: "200 OK is returned with null actor and ESCALATED details"
        verifyAll(body) {
            resp.status == HttpStatus.OK
            id() == escalatedLogId
            action() == AuditAction.ESCALATED
            actor() == null
            reason() == "Escalated from TIER_1 to HQ"
            project().id() == testProject.id()
        }
    }

    @Unroll
    def "AUTH | rejects non-admin role #role with 403 FORBIDDEN on project audit log endpoints"() {
        given: "a non-admin caller with role #role"
        User caller = dataBuilder.user().withRole(role).persist()

        when: "requesting GET /project-audit-logs"
        client.exchange(authenticated(HttpRequest.GET("/project-audit-logs"), caller.id().toString(), [role.name()]), Map)

        then: "403 FORBIDDEN is returned"
        def listEx = thrown(HttpClientResponseException)
        listEx.status == HttpStatus.FORBIDDEN

        when: "requesting GET /project-audit-logs/{id}"
        client.exchange(authenticated(HttpRequest.GET("/project-audit-logs/${escalatedLogId}"), caller.id().toString(), [role.name()]), ProjectAuditLog)

        then: "403 FORBIDDEN is returned"
        def getEx = thrown(HttpClientResponseException)
        getEx.status == HttpStatus.FORBIDDEN

        where:
        role << [UserRole.STANDARD_USER, UserRole.REGION_AGENT, UserRole.REGION_DIRECTOR]
    }

    @Unroll
    def "CHECK CONSTRAINT | rejects #scenario with SQLState 23514"() {
        when: "inserting an invalid actor_id / action pair directly into project_audit_logs"
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "INSERT INTO project_audit_logs (project_id, actor_id, action, reason) VALUES (?, ?, ?, ?)"
             )) {
            stmt.setObject(1, testProject.id())
            if (useActor) {
                stmt.setObject(2, testAdmin.id())
            } else {
                stmt.setNull(2, Types.OTHER)
            }
            stmt.setString(3, action.name())
            stmt.setString(4, "Constraint test")
            stmt.executeUpdate()
        }

        then: "PostgreSQL rejects the row with CHECK violation 23514"
        SQLException sqlEx = thrown()
        sqlEx.SQLState == "23514"

        where:
        scenario                     | useActor | action
        "null actor on CREATED"      | false    | AuditAction.CREATED
        "null actor on APPROVED"     | false    | AuditAction.APPROVED
        "null actor on REJECTED"     | false    | AuditAction.REJECTED
        "null actor on EDITED"       | false    | AuditAction.EDITED
        "non-null actor on ESCALATED"| true     | AuditAction.ESCALATED
    }

    @Unroll
    def "SERVICE GUARD | DefaultAuditService rejects invalid system/actor audit call (#scenario)"() {
        when: "calling the mismatched audit recording method"
        if (callSystemMethod) {
            auditService.recordSystemProjectAudit(testProject, action, "Invalid")
        } else {
            auditService.recordProjectAudit(testProject, testAdmin, action, "Invalid")
        }

        then: "IllegalArgumentException is thrown"
        thrown(IllegalArgumentException)

        where:
        scenario                              | callSystemMethod | action
        "recordProjectAudit with ESCALATED"   | false            | AuditAction.ESCALATED
        "recordSystemProjectAudit with CREATED"| true            | AuditAction.CREATED
        "recordSystemProjectAudit with APPROVED"| true           | AuditAction.APPROVED
        "recordSystemProjectAudit with REJECTED"| true           | AuditAction.REJECTED
        "recordSystemProjectAudit with EDITED"| true             | AuditAction.EDITED
    }
}
