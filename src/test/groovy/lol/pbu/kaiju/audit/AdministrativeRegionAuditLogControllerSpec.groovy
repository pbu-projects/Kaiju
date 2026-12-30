package lol.pbu.kaiju.audit

import io.micronaut.context.annotation.Property
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.serde.ObjectMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.user.User
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.time.OffsetDateTime
import java.util.UUID

@Property(name = "micronaut.security.reject-not-found", value = "false")
@MicronautTest(transactional = false)
class AdministrativeRegionAuditLogControllerSpec extends BaseControllerSpec {

    @Inject
    AdministrativeRegionAuditLogRepository auditLogRepository

    @Inject
    AdministrativeRegionAuditLogController auditLogController

    @Inject
    AuditService auditService

    @Inject
    ObjectMapper objectMapper

    private User testAdmin
    private UUID createdLogId
    private UUID systemLogId
    private UUID testRegionId
    private UUID otherRegionId
    private List<UUID> testRegionLogIds = []
    private List<UUID> createdLogIds = []

    def setup() {
        testRegionId = UUID.randomUUID()
        otherRegionId = UUID.randomUUID()
        testRegionLogIds = []
        createdLogIds = []
        testAdmin = dataBuilder.user().asAdmin().persist()

        def log1 = auditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                testRegionId,
                testAdmin,
                RegionAuditAction.CREATE,
                '{"name":"Test Region"}',
                OffsetDateTime.now()
        ))
        def log2 = auditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                testRegionId,
                testAdmin,
                RegionAuditAction.UPDATE,
                '{"previousName":"Test Region","newName":"Updated Region"}',
                OffsetDateTime.now()
        ))
        def systemLog = auditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                testRegionId,
                null,
                RegionAuditAction.BOUNDARY_INGEST,
                '{"scope":"US_STATES","stateCode":"CO","geoid":"08","level":1,"outcome":"UPDATED"}',
                OffsetDateTime.now()
        ))
        def log3 = auditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                otherRegionId,
                testAdmin,
                RegionAuditAction.DELETE,
                '{"deletedName":"Other Region"}',
                OffsetDateTime.now()
        ))

        createdLogId = log1.id()
        systemLogId = systemLog.id()
        testRegionLogIds = [log1.id(), log2.id(), systemLog.id()]
        createdLogIds = [log1.id(), log2.id(), systemLog.id(), log3.id()]
    }

    def cleanup() {
        createdLogIds.each { auditLogRepository.removeById(it) }
        createdLogIds.clear()
        testRegionLogIds.clear()
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing administrative region audit log by ID"() {
        given: "an existing administrative region audit log"
        UUID id = createdLogId

        when: "the audit log is requested by its ID via HTTP GET"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs/${id}")),
                AdministrativeRegionAuditLog
        )
        AdministrativeRegionAuditLog result = response.body()

        then: "200 OK is returned with the correct audit log details"
        verifyAll {
            response.status == HttpStatus.OK
            result.id() == id
            result.regionId() == testRegionId
            result.action() == RegionAuditAction.CREATE
            result.actor() != null
            result.metadata() != null
        }
    }

    def "READ | admin fetches a system boundary ingest audit log by ID with null actor"() {
        when: "requesting the system audit log by ID"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs/${systemLogId}")),
                AdministrativeRegionAuditLog
        )
        AdministrativeRegionAuditLog result = response.body()

        then: "200 OK is returned with null actor and boundary ingest details"
        Map parsedMeta = objectMapper.readValue(result.metadata(), Map)
        verifyAll {
            response.status == HttpStatus.OK
            result.id() == systemLogId
            result.regionId() == testRegionId
            result.action() == RegionAuditAction.BOUNDARY_INGEST
            result.actor() == null
            parsedMeta.stateCode == "CO"
            parsedMeta.scope == "US_STATES"
        }
    }

    def "READ | admin can still read a system audit log after its region is deleted"() {
        given: "a region with a system audit log that is later deleted"
        def tempRegion = dataBuilder.region()
                .withName("Temp Deleted Region ${UUID.randomUUID().toString().take(6)}")
                .persist()
        UUID deletedRegionId = tempRegion.id()
        def orphanLog = auditLogRepository.save(new AdministrativeRegionAuditLog(
                null,
                deletedRegionId,
                null,
                RegionAuditAction.BOUNDARY_INGEST,
                '{"scope":"US_STATES","stateCode":"WY","geoid":"56","level":1,"outcome":"CREATED"}',
                OffsetDateTime.now()
        ))
        createdLogIds.add(orphanLog.id())
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("DELETE FROM administrative_regions WHERE id = ?")) {
            stmt.setObject(1, deletedRegionId)
            stmt.executeUpdate()
        }

        when: "fetching the audit log by ID and filtering by the deleted region ID"
        def byIdResp = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs/${orphanLog.id()}")),
                AdministrativeRegionAuditLog
        )
        def listResp = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs?regionId=${deletedRegionId}")),
                Map
        )

        then: "both requests succeed and return the null-actor audit log"
        List<Map> listContent = (List<Map>) listResp.body().content
        verifyAll {
            byIdResp.status == HttpStatus.OK
            byIdResp.body().id() == orphanLog.id()
            byIdResp.body().regionId() == deletedRegionId
            byIdResp.body().actor() == null
            listResp.status == HttpStatus.OK
            listContent.size() == 1
            listContent[0].id == orphanLog.id().toString()
            listContent[0].actor == null
        }
    }

    def "READ | should return 404 for a non-existent audit log ID"() {
        when: "a non-existent audit log is requested via HTTP GET"
        client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs/${UUID.randomUUID()}")),
                AdministrativeRegionAuditLog
        )

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** AUTH Tests **********/

    @Unroll
    def "AUTH | #callerRole gets #expectedStatus on #endpointName"() {
        given: "a request as #callerRole to #endpointName"
        String path = switch (endpointName) {
            case "list all" -> "/administrative-region-audit-logs"
            case "list by regionId" -> "/administrative-region-audit-logs?regionId=${testRegionId}"
            case "get system log" -> "/administrative-region-audit-logs/${systemLogId}"
            case "get actor log" -> "/administrative-region-audit-logs/${createdLogId}"
            default -> throw new IllegalArgumentException(endpointName)
        }
        MutableHttpRequest<?> baseReq = HttpRequest.GET(path)
        MutableHttpRequest<?> request = switch (callerRole) {
            case "unauthenticated" -> baseReq
            case "STANDARD_USER" -> asStandardUser(baseReq, TestPersonas.VICTOR_VOLUNTEER)
            case "REGION_AGENT" -> asRegionAgent(baseReq, TestPersonas.CONNIE_COUNTY_AGENT)
            case "REGION_DIRECTOR" -> asRegionDirector(baseReq, TestPersonas.DANIEL_COUNTY_DIRECTOR)
            case "GLOBAL_ADMIN" -> asGlobalAdmin(baseReq, TestPersonas.SARAH_ADMIN)
            default -> throw new IllegalArgumentException(callerRole)
        }

        when: "sending the HTTP GET request"
        HttpStatus actualStatus
        try {
            actualStatus = client.exchange(request, Map).status
        } catch (HttpClientResponseException e) {
            actualStatus = e.status
        }

        then: "the HTTP status matches #expectedStatus"
        actualStatus == expectedStatus

        where:
        [roleCase, endpointName] << [
                [
                        [role: "unauthenticated", status: HttpStatus.UNAUTHORIZED],
                        [role: "STANDARD_USER", status: HttpStatus.FORBIDDEN],
                        [role: "REGION_AGENT", status: HttpStatus.FORBIDDEN],
                        [role: "REGION_DIRECTOR", status: HttpStatus.FORBIDDEN],
                        [role: "GLOBAL_ADMIN", status: HttpStatus.OK]
                ],
                ["list all", "list by regionId", "get system log", "get actor log"]
        ].combinations()
        callerRole = roleCase.role
        expectedStatus = roleCase.status
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve audit logs with pagination"() {
        when: "requesting audit logs via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
        }
    }

    def "LIST | admin lists both human and system audit logs for a region"() {
        when: "requesting audit logs filtered by test region ID"
        def response = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs?regionId=${testRegionId}")),
                Map
        )

        then: "both human-actor rows and the null-actor system row are returned"
        Map body = response.body()
        List<Map> content = (List<Map>) body.content
        verifyAll {
            response.status == HttpStatus.OK
            content.size() == 3
            content.every { it.regionId == testRegionId.toString() }
            content.any { it.id == systemLogId.toString() && it.actor == null && it.action == "BOUNDARY_INGEST" }
            content.any { it.id == createdLogId.toString() && it.actor != null }
        }
    }

    def "LIST | should drain mixed human and system audit logs sequentially using cursors"() {
        setup:
        List<AdministrativeRegionAuditLog> allLogs = []
        int pageSize = 1
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("id")))

        when: "iterating through pages for the test region until no more data remains"
        while (pageable != null) {
            CursoredPage<AdministrativeRegionAuditLog> page = auditLogController.getAdministrativeRegionAuditLogs(testRegionId, pageable)
            allLogs.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "collected logs have no duplicates, respect cursor order, and include the null-actor system log"
        List<UUID> collectedIds = allLogs.collect { it.id() }
        List<String> collectedIdStrings = collectedIds.collect { it.toString() }
        AdministrativeRegionAuditLog systemRow = allLogs.find { it.id() == systemLogId }
        verifyAll {
            collectedIds.size() == collectedIds.toSet().size()
            collectedIdStrings == collectedIdStrings.toSorted()
            collectedIds.toSet() == testRegionLogIds.toSet()
            systemRow != null
            systemRow.actor() == null
            systemRow.action() == RegionAuditAction.BOUNDARY_INGEST
        }
    }

    @Unroll
    def "LIST | HTTP cursor pagination handles null actors for sort=#sortField,#direction (filtered=#filtered)"() {
        given: "query parameters for HTTP cursor navigation"
        String filterParam = filtered ? "&regionId=${testRegionId}" : ""
        String sortParam = sortField == "id"
                ? "sort=id,${direction}"
                : "sort=${sortField},${direction}&sort=id,${direction}"

        when: "fetching page 1 and advancing to page 2 using the returned cursor"
        def page1 = client.exchange(
                asGlobalAdmin(HttpRequest.GET("/administrative-region-audit-logs?size=2&${sortParam}${filterParam}")),
                Map
        )
        List<Map> page1Content = (List<Map>) page1.body().content
        List<Map> page1Cursors = (List<Map>) page1.body().cursors
        String cursorQuery = (page1Cursors.last().elements as List)
                .collect { "cursor=${URLEncoder.encode(it.toString(), 'UTF-8')}" }
                .join("&")
        def page2 = client.exchange(
                asGlobalAdmin(HttpRequest.GET(
                        "/administrative-region-audit-logs?size=2&${sortParam}${filterParam}&${cursorQuery}&mode=CURSOR_NEXT"
                )),
                Map
        )
        List<Map> page2Content = (List<Map>) page2.body().content
        List<Map> combined = page1Content + page2Content

        then: "both pages return cleanly without duplicates and include the null-actor row when filtered"
        verifyAll {
            page1.status == HttpStatus.OK
            page2.status == HttpStatus.OK
            page1Content.size() == 2
            !page2Content.isEmpty()
            (page1Content*.id).intersect(page2Content*.id).isEmpty()
            !filtered || combined.every { it.regionId == testRegionId.toString() }
            !filtered || combined.any { it.id == systemLogId.toString() && it.actor == null }
        }

        where:
        [sortField, direction, filtered] << [
                ["id", "regionId", "action", "createdAt"],
                ["asc", "desc"],
                [false, true]
        ].combinations()
    }

    /********** INTEGRITY & SERVICE GUARD Tests **********/

    @Unroll
    def "DB CONSTRAINT | #action with actor=#hasActor is #outcomeLabel"() {
        when: "inserting directly into administrative_region_audit_logs"
        UUID insertedId = null
        SQLException caught = null
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "INSERT INTO administrative_region_audit_logs (region_id, actor_id, action, metadata) VALUES (?, ?, ?, '{}'::jsonb) RETURNING id"
             )) {
            stmt.setObject(1, testRegionId)
            if (hasActor) {
                stmt.setObject(2, testAdmin.id())
            } else {
                stmt.setNull(2, Types.OTHER)
            }
            stmt.setString(3, action.name())
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    insertedId = rs.getObject(1, UUID.class)
                    createdLogIds.add(insertedId)
                }
            }
        } catch (SQLException e) {
            caught = e
        }

        then: "PostgreSQL enforces the actor requirement only for non-ingest actions"
        verifyAll {
            if (shouldSucceed) {
                caught == null
                insertedId != null
            } else {
                caught != null
                caught.SQLState == "23514"
                insertedId == null
            }
        }

        where:
        [action, hasActor] << [RegionAuditAction.values().toList(), [false, true]].combinations()
        shouldSucceed = hasActor || action == RegionAuditAction.BOUNDARY_INGEST
        outcomeLabel = shouldSucceed ? "allowed" : "rejected"
    }

    @Unroll
    def "SERVICE | DefaultAuditService records #expectedAction audit log when actor is provided"() {
        when: "recording an administrative region audit log through AuditService"
        AdministrativeRegionAuditLog saved = auditService.recordAdministrativeRegionAudit(
                testRegionId,
                testAdmin,
                expectedAction,
                '{"source":"service-spec"}'
        )
        createdLogIds.add(saved.id())

        then: "the audit log is persisted with the expected fields"
        verifyAll(saved) {
            id() != null
            regionId() == testRegionId
            actor().id() == testAdmin.id()
            action() == expectedAction
            metadata() == '{"source":"service-spec"}'
        }

        where:
        expectedAction << RegionAuditAction.values().toList()
    }

    @Unroll
    def "SERVICE | DefaultAuditService rejects null #missingField on recordAdministrativeRegionAudit"() {
        when: "calling recordAdministrativeRegionAudit with null #missingField"
        auditService.recordAdministrativeRegionAudit(
                missingField == "regionId" ? null : testRegionId,
                missingField == "actor" ? null : testAdmin,
                missingField == "action" ? null : RegionAuditAction.CREATE,
                '{}'
        )

        then: "NullPointerException is thrown"
        thrown(NullPointerException)

        where:
        missingField << ["regionId", "actor", "action"]
    }

    /********** IMMUTABILITY Tests **********/

    def "IMMUTABILITY | should reject POST /administrative-region-audit-logs"() {
        when: "attempting to create an audit log directly over HTTP"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/administrative-region-audit-logs", [:])))

        then: "HTTP 405 or 404 is returned"
        def e = thrown(HttpClientResponseException)
        e.status in [HttpStatus.METHOD_NOT_ALLOWED, HttpStatus.NOT_FOUND]
    }

    def "IMMUTABILITY | should reject PUT /administrative-region-audit-logs/{id}"() {
        when: "attempting to edit an audit log directly over HTTP"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/administrative-region-audit-logs/${createdLogId}", [:])))

        then: "HTTP 405 or 404 is returned"
        def e = thrown(HttpClientResponseException)
        e.status in [HttpStatus.METHOD_NOT_ALLOWED, HttpStatus.NOT_FOUND]
    }

    def "IMMUTABILITY | should reject DELETE /administrative-region-audit-logs/{id}"() {
        when: "attempting to delete an audit log directly over HTTP"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/administrative-region-audit-logs/${createdLogId}")))

        then: "HTTP 405 or 404 is returned"
        def e = thrown(HttpClientResponseException)
        e.status in [HttpStatus.METHOD_NOT_ALLOWED, HttpStatus.NOT_FOUND]
    }
}
