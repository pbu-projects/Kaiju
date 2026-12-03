package lol.pbu.kaiju.controller

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.OrganizationAuditLog
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.repository.OrganizationAuditLogRepository
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.util.UUID

@MicronautTest(transactional = false)
class OrganizationAuditLogControllerSpec extends BaseControllerSpec {

    @Inject
    OrganizationAuditLogRepository organizationAuditLogRepository

    @Inject
    OrganizationAuditLogController organizationAuditLogController

    private List<UUID> createdLogIds = []

    def cleanup() {
        createdLogIds.each { organizationAuditLogRepository.removeById(it) }
        createdLogIds.clear()
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing organization audit log by ID"() {
        given: "seed an organization audit log"
        def org = dataBuilder.organization().persist()
        def actor = dataBuilder.user().persist()
        def log = organizationAuditLogRepository.save(new OrganizationAuditLog(null, org, actor, "UNVERIFIED", "VERIFIED", "Reason", OffsetDateTime.now()))
        UUID id = log.id()
        createdLogIds << id

        when: "the organization audit log is requested by its ID via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-audit-logs/${id}")), OrganizationAuditLog)
        OrganizationAuditLog result = response.body()

        then: "200 OK is returned with the correct organization audit log"
        verifyAll {
            response.status == HttpStatus.OK
            result.id() == id
        }
    }

    def "READ | should return 404 for a non-existent organization audit log ID"() {
        when: "a non-existent organization audit log is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-audit-logs/${UUID.randomUUID()}")), OrganizationAuditLog)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "READ | should reject unauthenticated GET /organization-audit-logs/{id} with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to read an audit log"
        client.exchange(HttpRequest.GET("/organization-audit-logs/${UUID.randomUUID()}"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve organization audit logs with pagination"() {
        when: "requesting organization audit logs via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/organization-audit-logs?size=5")), Map)

        then: "the response is 200 OK with content list"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
        }
    }

    def "LIST | should fully drain all organization audit logs sequentially using cursors"() {
        given: "seeded organization audit logs"
        def org = dataBuilder.organization().persist()
        def actor = dataBuilder.user().persist()
        List<UUID> expectedLogIds = (1..3).collect { idx ->
            def log = organizationAuditLogRepository.save(
                    new OrganizationAuditLog(null, org, actor, "UNVERIFIED", "VERIFIED", "Reason ${idx}", OffsetDateTime.now())
            )
            createdLogIds << log.id()
            return log.id()
        }
        List<OrganizationAuditLog> allLogs = []
        int pageSize = 2
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("id")))

        when: "iterating through pages until no more data remains"
        while (pageable != null) {
            CursoredPage<OrganizationAuditLog> page = organizationAuditLogController.getOrganizationAuditLogs(pageable)
            allLogs.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "collected logs have no duplicates, respect cursor order, and include all created logs"
        List<UUID> collectedIds = allLogs.collect { it.id() }
        List<String> collectedIdStrings = collectedIds.collect { it.toString() }
        verifyAll {
            collectedIds.size() == collectedIds.toSet().size()
            collectedIdStrings == collectedIdStrings.toSorted()
            collectedIds.containsAll(expectedLogIds)
            allLogs.size() >= expectedLogIds.size()
        }
    }

    @Unroll
    def "LIST | GET /organization-audit-logs for #personaLabel should return #expectedOutcome"(
            String personaLabel,
            TestPersonas.Persona persona,
            boolean shouldSucceed,
            String expectedOutcome
    ) {
        given: "populated organization audit log rows in the database"
        def org = dataBuilder.organization().persist()
        def actor = dataBuilder.user().persist()
        List<UUID> expectedLogIds = (1..3).collect { idx ->
            def auditLog = organizationAuditLogRepository.save(
                    new OrganizationAuditLog(null, org, actor, "UNVERIFIED", "VERIFIED", "Audit reason ${idx}", OffsetDateTime.now())
            )
            createdLogIds << auditLog.id()
            return auditLog.id()
        }

        when: "requesting GET /organization-audit-logs and each seeded log as #personaLabel"
        HttpResponse<Map> response = null
        HttpClientResponseException listAuthFailure = null
        List<HttpResponse<OrganizationAuditLog>> readResponses = []
        List<HttpClientResponseException> readAuthFailures = []
        if (shouldSucceed) {
            response = client.exchange(asPersona(HttpRequest.GET("/organization-audit-logs"), persona), Map)
            readResponses = expectedLogIds.collect { id ->
                client.exchange(asPersona(HttpRequest.GET("/organization-audit-logs/${id}"), persona), OrganizationAuditLog)
            }
        } else {
            try {
                client.exchange(asPersona(HttpRequest.GET("/organization-audit-logs"), persona), Map)
            } catch (HttpClientResponseException ex) {
                listAuthFailure = ex
            }
            expectedLogIds.each { id ->
                try {
                    client.exchange(asPersona(HttpRequest.GET("/organization-audit-logs/${id}"), persona), OrganizationAuditLog)
                } catch (HttpClientResponseException ex) {
                    readAuthFailures << ex
                }
            }
        }

        then: "global admin retrieves an audit log page and each seeded log while non-global-admin personas receive 403 FORBIDDEN"
        if (shouldSucceed) {
            Map body = response?.body()
            List content = body?.content instanceof List ? (List) body.content : []
            List<String> returnedIds = content.collect { (it as Map)?.id?.toString() }
            verifyAll {
                response.status == HttpStatus.OK
                body?.content instanceof List
                !body.content.isEmpty()
                returnedIds.size() == returnedIds.toSet().size()
                readResponses.size() == expectedLogIds.size()
                readResponses.every { it.status == HttpStatus.OK }
                readResponses.collect { it.body()?.id() } == expectedLogIds
            }
        } else {
            verifyAll {
                listAuthFailure != null
                listAuthFailure.status == HttpStatus.FORBIDDEN
                readAuthFailures.size() == expectedLogIds.size()
                readAuthFailures.every { it.status == HttpStatus.FORBIDDEN }
            }
        }

        where:
        personaLabel      | persona                            | shouldSucceed | expectedOutcome
        "GLOBAL_ADMIN"    | TestPersonas.GARY_ADMIN            | true          | "200 OK with audit log page"
        "STANDARD_USER"   | TestPersonas.VICTOR_VOLUNTEER      | false         | "403 FORBIDDEN"
        "ORG_ADMIN"       | TestPersonas.LEO_LOCAL_ADMIN       | false         | "403 FORBIDDEN"
        "REGION_DIRECTOR" | TestPersonas.RACHEL_STATE_DIRECTOR | false         | "403 FORBIDDEN"
    }
}
