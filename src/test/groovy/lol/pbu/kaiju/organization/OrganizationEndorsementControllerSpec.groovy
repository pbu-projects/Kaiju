package lol.pbu.kaiju.organization

import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

@MicronautTest(transactional = false)
class OrganizationEndorsementControllerSpec extends BaseControllerSpec {

    @Inject
    OrganizationEndorsementRepository endorsementRepository

    @Inject
    OrganizationRepository organizationRepository

    private Map setupPartnerPair() {
        def endorsingOrg = dataBuilder.organization()
                .withName("Endorsing Org ${UUID.randomUUID().toString().take(6)}")
                .asPublic()
                .verified()
                .persist()
        def endorsedOrg = dataBuilder.organization()
                .withName("Endorsed Org ${UUID.randomUUID().toString().take(6)}")
                .asPublic()
                .verified()
                .persist()

        def endorsingAdmin = dataBuilder.user().asStandardUser().persist()
        def endorsedAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(endorsingAdmin, endorsingOrg).persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(endorsedAdmin, endorsedOrg).persist()

        return [
                endorsingOrg  : endorsingOrg,
                endorsedOrg   : endorsedOrg,
                endorsingAdmin: endorsingAdmin,
                endorsedAdmin : endorsedAdmin
        ]
    }

    def "ENDORSEMENT | full lifecycle request, approve, revoke, and re-request"() {
        given: "two partner organizations with lead admins"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsingAdmin = ctx.endorsingAdmin
        def endorsedAdmin = ctx.endorsedAdmin

        when: "endorsed org admin requests endorsement"
        def reqResp = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "  Please endorse us  ")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        )
        OrganizationEndorsement pending = reqResp.body()

        then: "PENDING endorsement is created"
        verifyAll {
            reqResp.status == HttpStatus.OK
            pending.status() == OrganizationEndorsementStatus.PENDING
            pending.message() == "Please endorse us"
            pending.endorsingOrganizationId() == endorsingOrg.id()
            pending.endorsedOrganizationId() == endorsedOrg.id()
        }

        when: "endorsing org admin approves the endorsement"
        def approveResp = client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organizations/${endorsingOrg.id()}/endorsements/${pending.id()}",
                                new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.APPROVED, "Trusted partner")
                        ),
                        endorsingAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "endorsement transitions to APPROVED"
        def approved = approveResp.body()
        verifyAll {
            approveResp.status == HttpStatus.OK
            approved.status() == OrganizationEndorsementStatus.APPROVED
            approved.decisionReason() == "Trusted partner"
            approved.decidedByUserId() == endorsingAdmin.id()
            approved.decidedAt() != null
        }

        when: "endorsing org admin revokes the approved endorsement"
        def revokeResp = client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organizations/${endorsingOrg.id()}/endorsements/${pending.id()}",
                                new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.REVOKED, "Partnership ended")
                        ),
                        endorsingAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "endorsement transitions to REVOKED"
        def revoked = revokeResp.body()
        verifyAll {
            revokeResp.status == HttpStatus.OK
            revoked.status() == OrganizationEndorsementStatus.REVOKED
            revoked.decisionReason() == "Partnership ended"
        }

        when: "endorsed org admin re-requests endorsement after revocation"
        def reopenResp = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Renewing partnership")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "existing record is reset to PENDING and prior decision fields are cleared"
        def reopened = reopenResp.body()
        verifyAll {
            reopenResp.status == HttpStatus.OK
            reopened.id() == pending.id()
            reopened.status() == OrganizationEndorsementStatus.PENDING
            reopened.message() == "Renewing partnership"
            reopened.decisionReason() == null
            reopened.decidedByUserId() == null
            reopened.decidedAt() == null
        }
    }

    def "ENDORSEMENT | resets prior decision fields when re-requesting after REJECTED"() {
        given: "a rejected endorsement"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsingAdmin = ctx.endorsingAdmin
        def endorsedAdmin = ctx.endorsedAdmin
        def created = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Initial pitch")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        ).body()
        client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.REJECTED, "Needs more detail")
                        ),
                        endorsingAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        when: "endorsed org admin re-requests endorsement"
        def reopenResp = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Updated pitch")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "the existing endorsement resets to PENDING with cleared decision fields"
        def reopened = reopenResp.body()
        verifyAll {
            reopenResp.status == HttpStatus.OK
            reopened.id() == created.id()
            reopened.status() == OrganizationEndorsementStatus.PENDING
            reopened.message() == "Updated pitch"
            reopened.decisionReason() == null
            reopened.decidedByUserId() == null
            reopened.decidedAt() == null
        }
    }

    @Unroll
    def "ENDORSEMENT | rejects duplicate #existingStatus endorsement with 409 CONFLICT"() {
        given: "an endorsement in #existingStatus state"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsingAdmin = ctx.endorsingAdmin
        def endorsedAdmin = ctx.endorsedAdmin
        def created = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "First request")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        ).body()
        if (existingStatus == OrganizationEndorsementStatus.APPROVED) {
            client.exchange(
                    asStandardUser(
                            HttpRequest.PUT(
                                    "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                    new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.APPROVED, "Approved")
                            ),
                            endorsingAdmin.id().toString()
                    ),
                    OrganizationEndorsement
            )
        }

        when: "requesting the same endorsement again while #existingStatus"
        client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Duplicate request")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "409 CONFLICT is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.CONFLICT

        where:
        existingStatus << [OrganizationEndorsementStatus.PENDING, OrganizationEndorsementStatus.APPROVED]
    }

    @Unroll
    def "ENDORSEMENT | rejects request with 400 BAD_REQUEST when #scenario"() {
        given: "organizations configured for #scenario"
        def endorsedBuilder = dataBuilder.organization().withName("Endorsed Bad ${scenario}")
        if (endorsedWorkspace) {
            endorsedBuilder.asPersonalWorkspace()
        } else {
            endorsedBuilder.asPublic().unverified()
        }
        def endorsedOrg = endorsedBuilder.persist()
        def endorsedAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(endorsedAdmin, endorsedOrg).persist()

        UUID endorsingId
        if (selfEndorse) {
            endorsingId = endorsedOrg.id()
        } else {
            def endorsingBuilder = dataBuilder.organization().withName("Endorsing Bad ${scenario}")
            switch (endorsingMode) {
                case "unverified" -> endorsingBuilder.asPublic().unverified()
                case "expired" -> endorsingBuilder.asPublic().verified()
                        .withVerificationExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))
                case "workspace" -> endorsingBuilder.asPersonalWorkspace()
                default -> endorsingBuilder.asPublic().verified()
            }
            endorsingId = endorsingBuilder.persist().id()
        }

        when: "requesting endorsement"
        client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingId, "Please endorse")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "400 BAD_REQUEST is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario                     | selfEndorse | endorsedWorkspace | endorsingMode
        "self endorsement"           | true        | false             | "verified"
        "unverified endorsing org"   | false       | false             | "unverified"
        "expired endorsing org"      | false       | false             | "expired"
        "workspace as endorsing org" | false       | false             | "workspace"
        "workspace as endorsed org"  | false       | true              | "verified"
    }

    def "ENDORSEMENT | prevents endorsed org admin from deciding their own endorsement request"() {
        given: "a pending endorsement"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsedAdmin = ctx.endorsedAdmin
        def created = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Please approve")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        ).body()

        when: "the endorsed org admin tries to approve via endorsing org endpoint"
        client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.APPROVED, "Self-approve")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "403 FORBIDDEN is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.FORBIDDEN
    }

    @Unroll
    def "ENDORSEMENT | rejects invalid decision transition from #initialDecision to #nextDecision with 400 BAD_REQUEST"() {
        given: "an endorsement in #initialDecision state"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsingAdmin = ctx.endorsingAdmin
        def endorsedAdmin = ctx.endorsedAdmin

        def created = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Review please")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        ).body()

        if (initialDecision != OrganizationEndorsementStatus.PENDING) {
            client.exchange(
                    asStandardUser(
                            HttpRequest.PUT(
                                    "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                    new UpdateOrganizationEndorsementRequest(initialDecision, "Initial decision")
                            ),
                            endorsingAdmin.id().toString()
                    ),
                    OrganizationEndorsement
            )
        }

        when: "attempting invalid transition to #nextDecision"
        client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                new UpdateOrganizationEndorsementRequest(nextDecision, "Bad transition")
                        ),
                        endorsingAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "400 BAD_REQUEST is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.BAD_REQUEST

        where:
        initialDecision                       | nextDecision
        OrganizationEndorsementStatus.PENDING | OrganizationEndorsementStatus.REVOKED
        OrganizationEndorsementStatus.PENDING | OrganizationEndorsementStatus.PENDING
        OrganizationEndorsementStatus.REJECTED | OrganizationEndorsementStatus.APPROVED
        OrganizationEndorsementStatus.APPROVED | OrganizationEndorsementStatus.REJECTED
    }

    @Unroll
    def "ENDORSEMENT READ | #viewerType viewing #orgState org receives #expectedStatus with #expectedCount visible items"() {
        given: "an endorsed organization with one APPROVED and one PENDING endorsement"
        def endorsedBuilder = dataBuilder.organization().withName("Read Endorsements Org ${viewerType} ${orgState}")
        if (orgState == "public-verified") {
            endorsedBuilder.asPublic().verified()
        } else {
            endorsedBuilder.asPrivate().unverified()
        }
        def endorsedOrg = endorsedBuilder.persist()
        def endorsingApproved = dataBuilder.organization().withName("Approved Endorser ${UUID.randomUUID().toString().take(6)}").asPublic().verified().persist()
        def endorsingPending = dataBuilder.organization().withName("Pending Endorser ${UUID.randomUUID().toString().take(6)}").asPublic().verified().persist()

        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, endorsedOrg).persist()
        def now = OffsetDateTime.now(ZoneOffset.UTC)
        endorsementRepository.save(new OrganizationEndorsement(
                null, endorsingApproved.id(), endorsedOrg.id(), OrganizationEndorsementStatus.APPROVED,
                "Approved", "Good", member.id(), TestPersonas.SARAH_ADMIN.id, now, now, now
        ))
        endorsementRepository.save(new OrganizationEndorsement(
                null, endorsingPending.id(), endorsedOrg.id(), OrganizationEndorsementStatus.PENDING,
                "Pending", null, member.id(), null, now, now, null
        ))

        def request = HttpRequest.GET("/organizations/${endorsedOrg.id()}/endorsements")
        def authedRequest = switch (viewerType) {
            case "globalAdmin" -> asGlobalAdmin(request)
            case "orgMember" -> asStandardUser(request, member.id().toString())
            default -> asVolunteer(request, TestPersonas.VICTOR_VOLUNTEER)
        }

        when: "requesting endorsements"
        HttpStatus actualStatus
        List<OrganizationEndorsement> body = []
        try {
            def resp = client.exchange(authedRequest, Argument.listOf(OrganizationEndorsement))
            actualStatus = resp.status
            body = resp.body()
        } catch (HttpClientResponseException ex) {
            if (ex.status == HttpStatus.OK) {
                throw ex
            }
            actualStatus = ex.status
        }

        then: "status and visible endorsement count match visibility rules"
        verifyAll {
            actualStatus == expectedStatus
            expectedStatus != HttpStatus.OK || body.size() == expectedCount
        }

        where:
        [viewerType, orgState] << [["globalAdmin", "orgMember", "outsider"], ["public-verified", "private-unverified"]].combinations()
        expectedStatus = (viewerType == "outsider" && orgState == "private-unverified") ? HttpStatus.FORBIDDEN : HttpStatus.OK
        expectedCount = (viewerType == "outsider") ? 1 : 2
    }

    def "ENDORSEMENT | returns 404 NOT_FOUND when deciding endorsement under wrong endorsingOrgId"() {
        given: "a pending endorsement and an unrelated organization"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsedAdmin = ctx.endorsedAdmin
        def otherOrg = dataBuilder.organization().withName("Other Partner Org").asPublic().verified().persist()
        def otherAdmin = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asLeadOrgAdmin(otherAdmin, otherOrg).persist()

        def created = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Review please")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        ).body()

        when: "an admin of an unrelated org calls decide with the wrong endorsingOrgId"
        client.exchange(
                asStandardUser(
                        HttpRequest.PUT(
                                "/organizations/${otherOrg.id()}/endorsements/${created.id()}",
                                new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.APPROVED, "Wrong org")
                        ),
                        otherAdmin.id().toString()
                ),
                OrganizationEndorsement
        )

        then: "404 NOT_FOUND is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "ENDORSEMENT | #endorserState endorser gets #expectedStatus when deciding #decision"() {
        given: "an endorsement whose endorsing org later becomes #endorserState"
        def ctx = setupPartnerPair()
        Organization endorsingOrg = ctx.endorsingOrg
        Organization endorsedOrg = ctx.endorsedOrg
        def endorsingAdmin = ctx.endorsingAdmin
        def endorsedAdmin = ctx.endorsedAdmin

        def created = client.exchange(
                asStandardUser(
                        HttpRequest.POST(
                                "/organizations/${endorsedOrg.id()}/endorsement-requests",
                                new CreateOrganizationEndorsementRequest(endorsingOrg.id(), "Review please")
                        ),
                        endorsedAdmin.id().toString()
                ),
                OrganizationEndorsement
        ).body()

        if (decision == OrganizationEndorsementStatus.REVOKED) {
            client.exchange(
                    asStandardUser(
                            HttpRequest.PUT(
                                    "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                    new UpdateOrganizationEndorsementRequest(OrganizationEndorsementStatus.APPROVED, "Initially approved")
                            ),
                            endorsingAdmin.id().toString()
                    ),
                    OrganizationEndorsement
            )
        }

        Organization updatedEndorser = endorserState == "expired"
                ? new Organization(
                        endorsingOrg.id(),
                        endorsingOrg.name(),
                        endorsingOrg.websiteUrl(),
                        endorsingOrg.logoUrl(),
                        endorsingOrg.parentId(),
                        endorsingOrg.isPublic(),
                        VerificationStatus.VERIFIED,
                        OffsetDateTime.now(ZoneOffset.UTC).minusDays(1),
                        endorsingOrg.slug(),
                        endorsingOrg.description(),
                        endorsingOrg.contactEmail(),
                        endorsingOrg.contactPhone(),
                        endorsingOrg.organizationType(),
                        endorsingOrg.locations()
                )
                : endorsingOrg.withVerificationStatus(VerificationStatus.SUSPENDED)
        organizationRepository.update(updatedEndorser)

        when: "endorsing org admin decides #decision"
        HttpStatus actualStatus
        OrganizationEndorsement body = null
        try {
            def resp = client.exchange(
                    asStandardUser(
                            HttpRequest.PUT(
                                    "/organizations/${endorsingOrg.id()}/endorsements/${created.id()}",
                                    new UpdateOrganizationEndorsementRequest(decision, "Decision while ${endorserState}")
                            ),
                            endorsingAdmin.id().toString()
                    ),
                    OrganizationEndorsement
            )
            actualStatus = resp.status
            body = resp.body()
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "expected status and decision state match"
        verifyAll {
            actualStatus == expectedStatus
            expectedStatus != HttpStatus.OK || body?.status() == decision
        }

        where:
        [endorserState, decision] << [
                ["expired", "suspended"],
                [OrganizationEndorsementStatus.APPROVED, OrganizationEndorsementStatus.REJECTED, OrganizationEndorsementStatus.REVOKED]
        ].combinations()
        expectedStatus = (decision == OrganizationEndorsementStatus.APPROVED) ? HttpStatus.BAD_REQUEST : HttpStatus.OK
    }

    def "ENDORSEMENT | rejects unauthenticated requests with 401 UNAUTHORIZED"() {
        when: "calling GET /organizations/{id}/endorsements without auth"
        client.exchange(HttpRequest.GET("/organizations/${UUID.randomUUID()}/endorsements"))

        then: "401 UNAUTHORIZED is returned"
        def ex = thrown(HttpClientResponseException)
        ex.status == HttpStatus.UNAUTHORIZED
    }
}
