package lol.pbu.kaiju.moderation

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AuditAction
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.audit.OrganizationAuditLog
import lol.pbu.kaiju.audit.OrganizationAuditLogRepository
import lol.pbu.kaiju.audit.ProjectAuditLog
import lol.pbu.kaiju.audit.ProjectAuditLogRepository
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.notification.EmailMessage
import lol.pbu.kaiju.notification.EmailSender
import lol.pbu.kaiju.notification.NotificationOutbox
import lol.pbu.kaiju.notification.NotificationOutboxRepository
import lol.pbu.kaiju.notification.NotificationService
import lol.pbu.kaiju.notification.NotificationStatus
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectBoundaryRequest
import lol.pbu.kaiju.project.ProjectRepository
import lol.pbu.kaiju.project.ProjectService
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.project.RejectProjectRequest
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.region.AdministrativeRegionRepository
import lol.pbu.kaiju.region.AdministrativeRegionService
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.shared.Coordinates
import lol.pbu.kaiju.shared.SpatialMappingService
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.signup.CreateShiftSignupRequest
import lol.pbu.kaiju.signup.ShiftSignup
import lol.pbu.kaiju.signup.ShiftSignupRepository
import lol.pbu.kaiju.signup.SignupService
import lol.pbu.kaiju.signup.SignupStatus
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future

@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class ModerationServiceSpec extends BaseControllerSpec {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326)

    @Inject
    ModerationService moderationService

    @Inject
    ProjectService projectService

    @Inject
    ProjectRepository projectRepository

    @Inject
    AdministrativeRegionRepository regionRepository

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    OrganizationAuditLogRepository organizationAuditLogRepository

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    NotificationService notificationService

    @Inject
    ModerationRepository moderationRepository

    @Inject
    SpatialMappingService spatialMappingService

    @Inject
    TransactionOperations<Connection> transactionOperations

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    SignupService signupService

    RecordingSender recordingSender = new RecordingSender()

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return new RecordingSender(recordingSender.sent)
    }

    def setup() {
        recordingSender.sent.clear()
    }

    def cleanup() {
        awaitOutboxIdle()
    }

    private void awaitOutboxIdle() {
        new PollingConditions(timeout: 5, initialDelay: 0.01, delay: 0.02).eventually {
            assert countActiveOutboxRows() == 0
        }
    }

    private int countActiveOutboxRows() {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT COUNT(*) FROM notification_outbox WHERE status IN ('PENDING', 'PROCESSING')"
             );
             ResultSet rs = stmt.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0
        }
    }

    private Polygon boxPolygon(double minLon, double minLat, double maxLon, double maxLat) {
        Polygon polygon = GEOMETRY_FACTORY.createPolygon([
                new Coordinate(minLon, minLat),
                new Coordinate(maxLon, minLat),
                new Coordinate(maxLon, maxLat),
                new Coordinate(minLon, maxLat),
                new Coordinate(minLon, minLat)
        ] as Coordinate[])
        polygon.setSRID(4326)
        return polygon
    }

    private AdministrativeRegion persistRegion(String name, UUID parentId, Polygon geom, int level) {
        AdministrativeRegion saved = regionRepository.save(
                new AdministrativeRegion(null, name, parentId, geom, level, "US", "ZZ", "UTC", null)
        )
        trackRegion(saved.id())
        return saved
    }

    private static List<ProjectBoundaryRequest> defaultBoundaryRequests() {
        return boundaryRequestsInBox(10.0d, 10.0d, 11.0d, 11.0d)
    }

    private static List<ProjectBoundaryRequest> boundaryRequestsInBox(
            double minLon,
            double minLat,
            double maxLon,
            double maxLat
    ) {
        return [
                new ProjectBoundaryRequest(
                        "Area",
                        [
                                new Coordinates(minLon, minLat),
                                new Coordinates(maxLon, minLat),
                                new Coordinates(maxLon, maxLat),
                                new Coordinates(minLon, maxLat),
                                new Coordinates(minLon, minLat)
                        ]
                )
        ]
    }

    private void trackOutboxForRecipients(Collection<String> recipients) {
        findAndTrackOutboxByRecipients(recipients)
    }

    private List<NotificationOutbox> findAndTrackOutboxByRecipients(Collection<String> recipients) {
        if (recipients.isEmpty()) {
            return []
        }
        String placeholders = recipients.collect { "?" }.join(", ")
        String sql = "SELECT id FROM notification_outbox WHERE recipient_email IN (${placeholders})"
        List<UUID> ids = []
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            recipients.eachWithIndex { String email, int idx ->
                stmt.setString(idx + 1, email)
            }
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getObject("id", UUID))
                }
            }
        }
        ids.each { dataBuilder.trackNotificationOutbox(it) }
        return ids.collect { outboxRepository.findById(it).orElseThrow() }
    }

    private ProjectAuditLog findProjectAuditLog(UUID projectId, AuditAction action) {
        UUID auditId = null
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT id FROM project_audit_logs WHERE project_id = ? AND action = ? ORDER BY created_at DESC LIMIT 1"
             )) {
            stmt.setObject(1, projectId)
            stmt.setString(2, action.name())
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    auditId = rs.getObject("id", UUID)
                }
            }
        }
        return auditId != null ? projectAuditLogRepository.findById(auditId).orElse(null) : null
    }

    private OrganizationAuditLog findOrgAuditLog(UUID organizationId) {
        UUID auditId = null
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT id FROM organization_audit_logs WHERE organization_id = ? ORDER BY created_at DESC LIMIT 1"
             )) {
            stmt.setObject(1, organizationId)
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    auditId = rs.getObject("id", UUID)
                }
            }
        }
        return auditId != null ? organizationAuditLogRepository.findById(auditId).orElse(null) : null
    }

    @Unroll
    def "APPROVE & REJECT | #actorRole on #targetKind (#initialStatus) returns #expectedOutcome"() {
        given: "an in-region polygon, an out-of-region polygon, an organization, and a pending project"
        AdministrativeRegion regionIn = persistRegion("InReg ${UUID.randomUUID().toString().take(6)}", null, boxPolygon(10.0, 10.0, 12.0, 12.0), 2)
        AdministrativeRegion regionOut = persistRegion("OutReg ${UUID.randomUUID().toString().take(6)}", null, boxPolygon(30.0, 30.0, 32.0, 32.0), 2)
        Organization org = dataBuilder.organization().withName("Mod Matrix Org ${UUID.randomUUID().toString().take(6)}").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, regionIn)

        User actor = switch (actorRole) {
            case "GLOBAL_ADMIN" -> dataBuilder.user().asAdmin().persist()
            case "DIR_IN" -> {
                User u = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(u, regionIn).persist()
                yield u
            }
            case "DIR_OUT" -> {
                User u = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(u, regionOut).persist()
                yield u
            }
            case "AGENT_IN" -> {
                User u = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(u, regionIn).persist()
                yield u
            }
            case "AGENT_OUT" -> {
                User u = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(u, regionOut).persist()
                yield u
            }
            default -> dataBuilder.user().asStandardUser().persist()
        }

        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .inRegion(regionIn)
                .withTitle("Matrix Project ${UUID.randomUUID().toString().take(6)}")
                .withDescription("Description long enough for matrix validation checks.")
                .withStatus(initialStatus)
        if (targetKind == "physical") {
            Location loc = dataBuilder.location()
                    .withName("In Site")
                    .withAddress("100 Test Way", "TestCity", "ZZ", "00001", "US")
                    .atPoint(11.0d, 11.0d)
                    .persist()
            projectBuilder.atLocation(loc)
        }
        Project approveTarget = projectBuilder.persist()

        def rejectBuilder = dataBuilder.project()
                .forOrg(org)
                .inRegion(regionIn)
                .withTitle("Matrix Reject ${UUID.randomUUID().toString().take(6)}")
                .withDescription("Description long enough for reject matrix checks.")
                .withStatus(initialStatus)
        if (targetKind == "physical") {
            Location loc2 = dataBuilder.location()
                    .withName("In Site 2")
                    .withAddress("101 Test Way", "TestCity", "ZZ", "00001", "US")
                    .atPoint(11.1d, 11.1d)
                    .persist()
            rejectBuilder.atLocation(loc2)
        }
        Project rejectTarget = rejectBuilder.persist()

        boolean shouldAllow = actorRole == "GLOBAL_ADMIN"
                || actorRole == "DIR_IN"
                || (actorRole == "AGENT_IN" && targetKind == "physical")

        when: "approving and rejecting via HTTP endpoints"
        HttpStatus approveStatus = null
        Project approvedBody = null
        try {
            def resp = client.exchange(
                    authenticated(HttpRequest.PUT("/projects/${approveTarget.id()}/status", ""), actor.id().toString(), [actor.role().name()]),
                    Project
            )
            approveStatus = resp.status
            approvedBody = resp.body()
        } catch (HttpClientResponseException ex) {
            approveStatus = ex.status
        }

        HttpStatus rejectStatus = null
        Project rejectedBody = null
        try {
            def resp = client.exchange(
                    authenticated(HttpRequest.POST("/projects/${rejectTarget.id()}/reject", new RejectProjectRequest("  Missing volunteer schedule  ")), actor.id().toString(), [actor.role().name()]),
                    Project
            )
            rejectStatus = resp.status
            rejectedBody = resp.body()
        } catch (HttpClientResponseException ex) {
            rejectStatus = ex.status
        }

        then: "access control, status, moderation fields, and audit logs match expectations"
        if (shouldAllow) {
            def approveAudit = findProjectAuditLog(approveTarget.id(), AuditAction.APPROVED)
            def rejectAudit = findProjectAuditLog(rejectTarget.id(), AuditAction.REJECTED)
            verifyAll {
                approveStatus == HttpStatus.OK
                approvedBody.status() == ProjectStatus.ACTIVE
                approvedBody.rejectionReason() == null
                approvedBody.moderationTier() == null
                approvedBody.escalationDeadlineAt() == null
                approvedBody.escalatedAt() == null
                approveAudit != null
                approveAudit.actor().id() == actor.id()
                rejectStatus == HttpStatus.OK
                rejectedBody.status() == ProjectStatus.REJECTED
                rejectedBody.rejectionReason() == "Missing volunteer schedule"
                rejectedBody.moderationTier() == null
                rejectedBody.escalationDeadlineAt() == null
                rejectedBody.escalatedAt() == null
                rejectAudit != null
                rejectAudit.actor().id() == actor.id()
                rejectAudit.reason() == "Missing volunteer schedule"
            }
        } else {
            verifyAll {
                approveStatus == HttpStatus.FORBIDDEN
                rejectStatus == HttpStatus.FORBIDDEN
                projectRepository.findById(approveTarget.id()).get().status() == initialStatus
                projectRepository.findById(rejectTarget.id()).get().status() == initialStatus
            }
        }

        where:
        [actorRole, targetKind, initialStatus] << [
                ["GLOBAL_ADMIN", "DIR_IN", "DIR_OUT", "AGENT_IN", "AGENT_OUT", "STANDARD_USER"],
                ["physical", "virtual"],
                [ProjectStatus.PENDING, ProjectStatus.PENDING_UPDATE]
        ].combinations()
        expectedOutcome = (actorRole == "GLOBAL_ADMIN" || actorRole == "DIR_IN" || (actorRole == "AGENT_IN" && targetKind == "physical")) ? "200 OK" : "403 FORBIDDEN"
    }

    @Unroll
    def "REJECT | rejects invalid reason '#scenario' with 400 BAD_REQUEST"() {
        given: "a global admin and a pending project"
        User admin = dataBuilder.user().asAdmin().persist()
        Organization org = dataBuilder.organization().withName("Reject Validation Org ${UUID.randomUUID().toString().take(6)}").asPublic().unverified().persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Reject Validation Proj")
                .withDescription("Description long enough for validation tests.")
                .withStatus(ProjectStatus.PENDING)
                .persist()

        when: "rejecting via service with invalid reason"
        moderationService.rejectProject(project.id(), badReason, admin.id())

        then: "BAD_REQUEST is thrown and project remains PENDING"
        HttpStatusException serviceEx = thrown()
        verifyAll {
            serviceEx.status == HttpStatus.BAD_REQUEST
            projectRepository.findById(project.id()).get().status() == ProjectStatus.PENDING
        }

        when: "rejecting via HTTP POST /projects/{id}/reject with invalid reason"
        client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects/${project.id()}/reject", [reason: badReason]), admin.id().toString()),
                Project
        )

        then: "400 BAD_REQUEST is returned"
        HttpClientResponseException httpEx = thrown()
        httpEx.status == HttpStatus.BAD_REQUEST

        where:
        scenario            | badReason
        "null"              | null
        "empty"             | ""
        "whitespace"        | "    "
        "control tabs/nl"   | "\t\r\n"
        "control nulls"     | "\u0000\u0007"
        "c1 controls only"  | "\u0085\u009F"
        "over 1000 chars"   | "a" * 1001
    }

    @Unroll
    def "REJECT | accepts valid reason '#scenario' and stores normalized text"() {
        given: "a global admin and a pending project"
        User admin = dataBuilder.user().asAdmin().persist()
        Organization org = dataBuilder.organization().withName("Reject Accept Org ${UUID.randomUUID().toString().take(6)}").asPublic().unverified().persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Reject Accept Proj")
                .withDescription("Description long enough for accept tests.")
                .withStatus(ProjectStatus.PENDING)
                .persist()

        when: "rejecting via HTTP POST /projects/{id}/reject"
        def resp = client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects/${project.id()}/reject", [reason: rawReason]), admin.id().toString()),
                Project
        )

        then: "project is REJECTED with normalized reason"
        def auditLog = findProjectAuditLog(project.id(), AuditAction.REJECTED)
        verifyAll(resp.body()) {
            resp.status == HttpStatus.OK
            status() == ProjectStatus.REJECTED
            rejectionReason() == expectedNormalized
            auditLog?.reason() == expectedNormalized
        }

        where:
        scenario              | rawReason                       || expectedNormalized
        "padded reason"       | "  Missing safety waiver  "     || "Missing safety waiver"
        "max 1000 chars"      | "x" * 1000                      || "x" * 1000
        "strips c0 and c1"    | "Line 1\u0000\u0085Line 2"      || "Line 1Line 2"
        "normalizes cr"       | "First\rSecond"                 || "First\nSecond"
        "normalizes tab"      | "Word1\tWord2"                  || "Word1 Word2"
        "preserves newlines"  | "Line 1\nLine 2"                || "Line 1\nLine 2"
    }

    @Unroll
    def "ORG VERIFICATION | transition #fromStatus -> #toStatus is #outcome"() {
        given: "a global admin and an organization in #fromStatus status"
        User admin = dataBuilder.user().asAdmin().persist()
        Organization org = dataBuilder.organization()
                .withName("Org Transition ${UUID.randomUUID().toString().take(6)}")
                .asPublic()
                .withVerificationStatus(fromStatus)
                .persist()

        Map<VerificationStatus, Set<VerificationStatus>> valid = [
                (VerificationStatus.UNVERIFIED)    : [VerificationStatus.PENDING_REVIEW, VerificationStatus.VERIFIED, VerificationStatus.SUSPENDED, VerificationStatus.REVOKED] as Set,
                (VerificationStatus.PENDING_REVIEW): [VerificationStatus.UNVERIFIED, VerificationStatus.VERIFIED, VerificationStatus.SUSPENDED, VerificationStatus.REVOKED] as Set,
                (VerificationStatus.VERIFIED)      : [VerificationStatus.PENDING_REVIEW, VerificationStatus.SUSPENDED, VerificationStatus.REVOKED] as Set,
                (VerificationStatus.SUSPENDED)     : [VerificationStatus.PENDING_REVIEW, VerificationStatus.VERIFIED, VerificationStatus.REVOKED] as Set,
                (VerificationStatus.REVOKED)       : [] as Set
        ]
        boolean allowed = valid[fromStatus].contains(toStatus)

        when: "updating verification status"
        Organization updated = null
        HttpStatusException err = null
        try {
            updated = moderationService.updateOrganizationVerificationStatus(org.id(), toStatus, "  Checked documents  ", admin.id())
        } catch (HttpStatusException ex) {
            err = ex
        }

        then: "transition succeeds or fails with BAD_REQUEST"
        if (allowed) {
            def audit = findOrgAuditLog(org.id())
            verifyAll {
                err == null
                updated.verificationStatus() == toStatus
                audit != null
                audit.previousStatus() == fromStatus.name()
                audit.newStatus() == toStatus.name()
                audit.reason() == "Checked documents"
            }
        } else {
            verifyAll {
                err != null
                err.status == HttpStatus.BAD_REQUEST
                organizationRepository.findById(org.id()).get().verificationStatus() == fromStatus
            }
        }

        where:
        [fromStatus, toStatus] << [VerificationStatus.values() as List, VerificationStatus.values() as List].combinations()
        outcome = (fromStatus != VerificationStatus.REVOKED && fromStatus != toStatus && !(fromStatus == VerificationStatus.VERIFIED && toStatus == VerificationStatus.UNVERIFIED) && !(fromStatus == VerificationStatus.SUSPENDED && toStatus == VerificationStatus.UNVERIFIED)) ? "allowed" : "rejected"
    }

    @Unroll
    def "ORG VERIFICATION | #actorRole with org #jurisdiction returns #expectedStatus"() {
        given: "two regions and an organization linked according to #jurisdiction"
        AdministrativeRegion regionIn = persistRegion("OrgVerIn ${UUID.randomUUID().toString().take(6)}", null, boxPolygon(14.0, 14.0, 15.0, 15.0), 2)
        AdministrativeRegion regionOut = persistRegion("OrgVerOut ${UUID.randomUUID().toString().take(6)}", null, boxPolygon(34.0, 34.0, 35.0, 35.0), 2)
        Organization org = dataBuilder.organization()
                .withName("OrgVer Role ${UUID.randomUUID().toString().take(6)}")
                .asPublic()
                .unverified()
                .persist()
        if (jurisdiction == "in region") {
            dataBuilder.linkOrganizationToRegion(org, regionIn)
        } else {
            dataBuilder.linkOrganizationToRegion(org, regionOut)
        }

        User actor = switch (actorRole) {
            case "GLOBAL_ADMIN" -> dataBuilder.user().asAdmin().persist()
            case "REGION_DIRECTOR" -> {
                User u = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                dataBuilder.regionUser().asRegionDirector(u, regionIn).persist()
                yield u
            }
            case "REGION_AGENT" -> {
                User u = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
                dataBuilder.regionUser().asRegionAgent(u, regionIn).persist()
                yield u
            }
            case "ORG_ADMIN" -> {
                User u = dataBuilder.user().asStandardUser().persist()
                dataBuilder.organizationUser().asOrgAdmin(u, org).persist()
                yield u
            }
            default -> dataBuilder.user().asStandardUser().persist()
        }

        when: "calling PUT /organizations/{id}/verification"
        HttpStatus actualStatus
        try {
            def resp = client.exchange(
                    authenticated(HttpRequest.PUT("/organizations/${org.id()}/verification", [status: VerificationStatus.VERIFIED, reason: "Verified"]), actor.id().toString(), [actor.role().name()]),
                    Organization
            )
            actualStatus = resp.status
        } catch (HttpClientResponseException ex) {
            actualStatus = ex.status
        }

        then: "expected HTTP status is returned"
        actualStatus == expectedStatus

        where:
        [actorRole, jurisdiction] << [
                ["GLOBAL_ADMIN", "REGION_DIRECTOR", "REGION_AGENT", "ORG_ADMIN", "STANDARD_USER"],
                ["in region", "outside region"]
        ].combinations()
        expectedStatus = (actorRole == "GLOBAL_ADMIN" || ((actorRole == "REGION_DIRECTOR" || actorRole == "REGION_AGENT") && jurisdiction == "in region"))
                ? HttpStatus.OK
                : HttpStatus.FORBIDDEN
    }

    def "ORG VERIFICATION | defaults null current verification status to UNVERIFIED"() {
        given: "a unit-tested ModerationService whose org has null verificationStatus"
        OrganizationRepository mockOrgRepo = Mock(OrganizationRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        AuthorizationService unitAuth = new AuthorizationService(
                Mock(PermissionQueryRepository),
                mockUserRepo,
                Mock(LocationRepository),
                Mock(BoundaryRepository),
                new GeometryFactory()
        )
        AuditService mockAudit = Mock(AuditService)
        ModerationService unitModeration = new ModerationService(
                ModerationProperties.defaults(),
                moderationRepository,
                projectRepository,
                mockOrgRepo,
                regionRepository,
                Mock(AdministrativeRegionService),
                unitAuth,
                spatialMappingService,
                mockAudit,
                notificationService,
                transactionOperations
        )

        UUID actorId = UUID.randomUUID()
        UUID orgId = UUID.randomUUID()
        User admin = new User(actorId, "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        Organization nullStatusOrg = new Organization(orgId, "Null Status Org", null, null, null, true, null, null, [])

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockOrgRepo.findById(orgId) >> Optional.of(nullStatusOrg)
        mockOrgRepo.update(_ as Organization) >> { Organization o -> o }

        when: "updating verification status to VERIFIED"
        Organization result = unitModeration.updateOrganizationVerificationStatus(orgId, VerificationStatus.VERIFIED, "  Defaulted  ", actorId)

        then: "status transitions from UNVERIFIED to VERIFIED and audit receives normalized reason"
        verifyAll(result) {
            id() == orgId
            verificationStatus() == VerificationStatus.VERIFIED
        }
        1 * mockAudit.recordOrganizationAudit(
                { Organization o -> o.id() == orgId && o.verificationStatus() == VerificationStatus.VERIFIED },
                admin,
                "UNVERIFIED",
                "VERIFIED",
                "Defaulted"
        )
    }

    def "AUTO-ASSIGN | routes nested physical locations to highest-level staffed region or enclosing parent"() {
        given: "nested State (L1) -> County (L2) -> City (L3) regions with an unstaffed city and staffed county and state"
        AdministrativeRegion state = persistRegion("Auto State ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(16.0, 16.0, 20.0, 20.0), 1)
        AdministrativeRegion countyA = persistRegion("Auto County A ${UUID.randomUUID().toString().take(5)}", state.id(), boxPolygon(16.5, 16.5, 18.0, 18.0), 2)
        persistRegion("Auto County B ${UUID.randomUUID().toString().take(5)}", state.id(), boxPolygon(18.1, 16.5, 19.5, 18.0), 2)
        AdministrativeRegion cityStaffed = persistRegion("Auto City Staffed ${UUID.randomUUID().toString().take(5)}", countyA.id(), boxPolygon(17.0, 17.0, 17.5, 17.5), 3)
        persistRegion("Auto City Unstaffed ${UUID.randomUUID().toString().take(5)}", countyA.id(), boxPolygon(16.6, 16.6, 16.9, 16.9), 3)

        User stateReviewer = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User countyReviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User cityReviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionDirector(stateReviewer, state).persist()
        dataBuilder.regionUser().asRegionAgent(countyReviewer, countyA).persist()
        dataBuilder.regionUser().asRegionAgent(cityReviewer, cityStaffed).persist()

        Organization org = dataBuilder.organization().withName("Auto Physical Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()

        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "submitting a PENDING project inside the staffed city"
        Project inCity = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "In City Project ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Physical project located inside the staffed city boundary.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [[name: "City Site", addressLine: "1 Main", city: "City", countryCode: "US", longitude: 17.2d, latitude: 17.2d]],
                        boundaries    : boundaryRequestsInBox(17.1d, 17.1d, 17.4d, 17.4d)
                ]), submitter.id().toString()),
                Project
        ).body())
        inCity.locations().each { trackLocation(it.id()) }
        inCity.boundaries().each { trackBoundary(it.id()) }

        and: "submitting a PENDING project inside the unstaffed city (covered by staffed county)"
        Project inUnstaffedCity = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Unstaffed City Proj ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Physical project located in unstaffed city falls back to staffed county.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [[name: "Unstaffed Site", addressLine: "2 Main", city: "City2", countryCode: "US", longitude: 16.75d, latitude: 16.75d]],
                        boundaries    : boundaryRequestsInBox(16.6d, 16.6d, 16.9d, 16.9d)
                ]), submitter.id().toString()),
                Project
        ).body())
        inUnstaffedCity.locations().each { trackLocation(it.id()) }
        inUnstaffedCity.boundaries().each { trackBoundary(it.id()) }

        and: "submitting a multi-location PENDING project spanning countyA and countyB (covered only by state)"
        Project multiLoc = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Statewide Multi Loc ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Multi-location project spanning two counties routes to enclosing state.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [
                                [name: "West Site", addressLine: "3 Main", city: "West", countryCode: "US", longitude: 17.2d, latitude: 17.2d],
                                [name: "East Site", addressLine: "4 Main", city: "East", countryCode: "US", longitude: 18.8d, latitude: 17.2d]
                        ],
                        boundaries    : boundaryRequestsInBox(17.0d, 17.0d, 19.0d, 17.5d)
                ]), submitter.id().toString()),
                Project
        ).body())
        multiLoc.locations().each { trackLocation(it.id()) }
        multiLoc.boundaries().each { trackBoundary(it.id()) }

        and: "submitting a PENDING project outside all regions (HQ)"
        Project uncovered = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Uncovered HQ Proj ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Physical project outside all administrative regions routes to HQ.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [[name: "Remote Island", addressLine: "5 Ocean", city: "Island", countryCode: "US", longitude: -157.8d, latitude: 21.3d]],
                        boundaries    : defaultBoundaryRequests()
                ]), submitter.id().toString()),
                Project
        ).body())
        uncovered.locations().each { trackLocation(it.id()) }
        uncovered.boundaries().each { trackBoundary(it.id()) }

        then: "each project gets the expected managingRegion, TIER_1 or HQ, deadline, and reviewer emails"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == cityReviewer.email() && it.subject().contains(inCity.title()) }
            assert recordingSender.sent.any { it.recipientEmail() == countyReviewer.email() && it.subject().contains(inUnstaffedCity.title()) }
            assert recordingSender.sent.any { it.recipientEmail() == stateReviewer.email() && it.subject().contains(multiLoc.title()) }
            assert recordingSender.sent.any { it.recipientEmail() == globalAdmin.email() && it.subject().contains(uncovered.title()) }
        }
        def outboxRows = findAndTrackOutboxByRecipients([cityReviewer.email(), countyReviewer.email(), stateReviewer.email(), globalAdmin.email()])
        verifyAll {
            inCity.managingRegion()?.id() == cityStaffed.id()
            inCity.moderationTier() == ModerationTier.TIER_1
            inCity.escalationDeadlineAt() != null
            inUnstaffedCity.managingRegion()?.id() == countyA.id()
            inUnstaffedCity.moderationTier() == ModerationTier.TIER_1
            inUnstaffedCity.escalationDeadlineAt() != null
            multiLoc.managingRegion()?.id() == state.id()
            multiLoc.moderationTier() == ModerationTier.TIER_1
            multiLoc.escalationDeadlineAt() != null
            uncovered.managingRegion() == null
            uncovered.moderationTier() == ModerationTier.HQ
            uncovered.escalationDeadlineAt() == null
            recordingSender.sent.any { it.recipientEmail() == globalAdmin.email() && it.bodyText().contains("HQ Review Queue") }
            outboxRows.any { it.dedupeKey().contains(":HQ:") }
            !outboxRows.any { it.dedupeKey().contains(":null:") }
        }
    }

    @Unroll
    def "AUTO-ASSIGN | virtual project with #scenario routes to #expectedTier and notifies #expectedNoticeTarget"() {
        given: "regions, reviewers, and an organization"
        AdministrativeRegion directorRegion = persistRegion("VirtDir ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(22.0, 22.0, 23.0, 23.0), 2)
        AdministrativeRegion agentOnlyRegion = persistRegion("VirtAgent ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(24.0, 22.0, 25.0, 23.0), 2)
        User director = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User regionAgent = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User agentOnlyReviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()

        dataBuilder.regionUser().asRegionDirector(director, directorRegion).persist()
        dataBuilder.regionUser().asRegionAgent(regionAgent, directorRegion).persist()
        dataBuilder.regionUser().asRegionAgent(agentOnlyReviewer, agentOnlyRegion).persist()

        Organization org = dataBuilder.organization().withName("Virt Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        if (scenario == "director-staffed org region") {
            dataBuilder.linkOrganizationToRegion(org, directorRegion)
        } else if (scenario == "agent-only org region") {
            dataBuilder.linkOrganizationToRegion(org, agentOnlyRegion)
        }

        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "creating a virtual PENDING project without explicit managingRegionId"
        List<ProjectBoundaryRequest> virtualBoundaries = switch (scenario) {
            case "director-staffed org region" -> boundaryRequestsInBox(22.2d, 22.2d, 22.8d, 22.8d)
            case "agent-only org region" -> boundaryRequestsInBox(24.2d, 22.2d, 24.8d, 22.8d)
            default -> defaultBoundaryRequests()
        }
        Project created = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Virtual ${scenario} ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Virtual project testing director vs HQ auto assignment.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [],
                        boundaries    : virtualBoundaries
                ]), submitter.id().toString()),
                Project
        ).body())
        created.boundaries().each { trackBoundary(it.id()) }

        then: "moderation tier, region, and notification recipients match"
        String expectedRecipient = expectedNoticeTarget == "director" ? director.email() : globalAdmin.email()
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == expectedRecipient && it.subject().contains(created.title()) }
        }
        trackOutboxForRecipients([director.email(), regionAgent.email(), agentOnlyReviewer.email(), globalAdmin.email()])
        verifyAll(created) {
            moderationTier() == expectedTier
            (expectedTier == ModerationTier.TIER_1) ? (escalationDeadlineAt() != null) : (escalationDeadlineAt() == null)
            scenario != "unregioned org" ? (managingRegion() != null) : (managingRegion() == null)
            recordingSender.sent.every { !it.subject().contains(created.title()) || it.recipientEmail() != regionAgent.email() }
            recordingSender.sent.every { !it.subject().contains(created.title()) || it.recipientEmail() != agentOnlyReviewer.email() }
        }

        where:
        scenario                      || expectedTier          | expectedNoticeTarget
        "director-staffed org region" || ModerationTier.TIER_1 | "director"
        "agent-only org region"       || ModerationTier.HQ     | "hq"
        "unregioned org"              || ModerationTier.HQ     | "hq"
    }

    @Unroll
    def "AUTO-ASSIGN | #targetStatus projects leave moderation metadata null and send no review email"() {
        given: "an org, region with reviewer, and verified org setup for ACTIVE"
        AdministrativeRegion region = persistRegion("UntouchedReg ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(26.0, 26.0, 27.0, 27.0), 2)
        User reviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionAgent(reviewer, region).persist()
        Organization org = dataBuilder.organization().withName("Untouched Org ${UUID.randomUUID().toString().take(5)}").asPublic().verified().persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        User manager = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgManager(manager, org).persist()

        when: "creating a #targetStatus project inside the region"
        Project created = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Untouched ${targetStatus} ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Project that should not receive moderation SLA metadata.",
                        projectType   : ProjectType.STANDARD,
                        status        : targetStatus,
                        locations     : [[name: "Site", addressLine: "1 Main", city: "City", countryCode: "US", longitude: 26.5d, latitude: 26.5d]],
                        boundaries    : boundaryRequestsInBox(26.2d, 26.2d, 26.8d, 26.8d)
                ]), manager.id().toString()),
                Project
        ).body())
        created.locations().each { trackLocation(it.id()) }
        created.boundaries().each { trackBoundary(it.id()) }

        then: "status matches and moderation metadata stays null"
        verifyAll(created) {
            status() == targetStatus
            moderationTier() == null
            escalationDeadlineAt() == null
            escalatedAt() == null
            recordingSender.sent.every { !it.subject().contains(created.title()) }
        }

        where:
        targetStatus << [ProjectStatus.DRAFT, ProjectStatus.ACTIVE]
    }

    def "PENDING EDIT | preserves region and deadline on unchanged/same-region edit, re-routes on move or explicit reassign"() {
        given: "two staffed regions A and B, an unregioned virtual HQ case, and a submitter"
        AdministrativeRegion regA = persistRegion("Edit Reg A ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(40.0, 40.0, 42.0, 42.0), 2)
        AdministrativeRegion regB = persistRegion("Edit Reg B ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(44.0, 40.0, 46.0, 42.0), 2)
        User agentA = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User agentB = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionAgent(agentA, regA).persist()
        dataBuilder.regionUser().asRegionAgent(agentB, regB).persist()

        Organization org = dataBuilder.organization().withName("Edit Routing Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        and: "a physical PENDING project auto-assigned to regA"
        Project initial = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Pending Edit Proj ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Physical pending project that will be edited and moved.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [[name: "Loc A", addressLine: "1 A", city: "A", countryCode: "US", longitude: 41.0d, latitude: 41.0d]],
                        boundaries    : boundaryRequestsInBox(40.5d, 40.5d, 41.5d, 41.5d)
                ]), submitter.id().toString()),
                Project
        ).body())
        initial.locations().each { trackLocation(it.id()) }
        initial.boundaries().each { trackBoundary(it.id()) }
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == agentA.email() } == 1
        }

        when: "editing title with managingRegionId=null and unchanged location"
        Project sameEdit = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${initial.id()}", [
                        organizationId  : org.id(),
                        managingRegionId: null,
                        title           : "Pending Edit Renamed ${UUID.randomUUID().toString().take(5)}".toString(),
                        description     : "Updated description keeping the same location in region A.",
                        projectType     : ProjectType.STANDARD,
                        locations       : [[name: "Loc A", addressLine: "1 A", city: "A", countryCode: "US", longitude: 41.0d, latitude: 41.0d]],
                        boundaries      : boundaryRequestsInBox(40.5d, 40.5d, 41.5d, 41.5d)
                ]), submitter.id().toString()),
                Project
        ).body()
        sameEdit.boundaries().each { trackBoundary(it.id()) }

        then: "region, tier, and escalation deadline are preserved and no duplicate email is sent"
        verifyAll(sameEdit) {
            managingRegion()?.id() == regA.id()
            moderationTier() == ModerationTier.TIER_1
            escalationDeadlineAt().toInstant() == initial.escalationDeadlineAt().toInstant()
            recordingSender.sent.count { it.recipientEmail() == agentA.email() } == 1
        }

        when: "moving the location into region B with managingRegionId=null"
        Project movedToB = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${initial.id()}", [
                        organizationId  : org.id(),
                        managingRegionId: null,
                        title           : sameEdit.title(),
                        description     : "Moved physical location from region A into region B.",
                        projectType     : ProjectType.STANDARD,
                        locations       : [[name: "Loc B", addressLine: "2 B", city: "B", countryCode: "US", longitude: 45.0d, latitude: 41.0d]],
                        boundaries      : boundaryRequestsInBox(44.5d, 40.5d, 45.5d, 41.5d)
                ]), submitter.id().toString()),
                Project
        ).body()
        movedToB.locations().each { trackLocation(it.id()) }
        movedToB.boundaries().each { trackBoundary(it.id()) }

        then: "project re-routes to regB and sends reassignment email to agentB"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == agentB.email() && it.subject().startsWith("Project review reassigned:") }
        }
        verifyAll(movedToB) {
            managingRegion()?.id() == regB.id()
            moderationTier() == ModerationTier.TIER_1
            escalationDeadlineAt() != null
        }

        when: "a virtual HQ PENDING project adds a physical location inside regA"
        Project virtualHq = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Virtual HQ To Physical ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Virtual project starting in HQ that later adds a physical site.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [],
                        boundaries    : defaultBoundaryRequests()
                ]), submitter.id().toString()),
                Project
        ).body())
        virtualHq.boundaries().each { trackBoundary(it.id()) }
        assert virtualHq.moderationTier() == ModerationTier.HQ

        Project addedPhysical = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${virtualHq.id()}", [
                        organizationId  : org.id(),
                        managingRegionId: null,
                        title           : virtualHq.title(),
                        description     : "Added physical location inside region A to former virtual HQ project.",
                        projectType     : ProjectType.STANDARD,
                        locations       : [[name: "Loc A2", addressLine: "3 A", city: "A", countryCode: "US", longitude: 41.2d, latitude: 41.2d]],
                        boundaries      : boundaryRequestsInBox(40.5d, 40.5d, 41.5d, 41.5d)
                ]), submitter.id().toString()),
                Project
        ).body()
        addedPhysical.locations().each { trackLocation(it.id()) }
        addedPhysical.boundaries().each { trackBoundary(it.id()) }

        then: "it re-routes from HQ to regA and notifies agentA"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == agentA.email() && it.subject().contains(virtualHq.title()) }
        }
        trackOutboxForRecipients([agentA.email(), agentB.email(), globalAdmin.email()])
        verifyAll(addedPhysical) {
            managingRegion()?.id() == regA.id()
            moderationTier() == ModerationTier.TIER_1
            escalationDeadlineAt() != null
        }
    }

    def "PENDING EDIT | physical escalated HQ project keeps HQ and escalatedAt on minor location metadata edit"() {
        given: "a region with a reviewer, an organization, and a physical PENDING project already escalated to HQ"
        AdministrativeRegion regA = persistRegion("EscHq Keep Reg ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(47.0, 40.0, 49.0, 42.0), 2)
        User agentA = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionAgent(agentA, regA).persist()

        Organization org = dataBuilder.organization().withName("EscHq Keep Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()

        Location locA = dataBuilder.location()
                .withName("Original Site Name")
                .withAddress("100 Main St", "Denver", "CO", "80202", "US")
                .atPoint(48.0d, 41.0d)
                .persist()
        Project escalatedProj = dataBuilder.project()
                .forOrg(org)
                .inRegion(regA)
                .atLocation(locA)
                .withTitle("Escalated Physical HQ ${UUID.randomUUID().toString().take(5)}")
                .withDescription("Physical pending project escalated to HQ before minor location metadata edit.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        OffsetDateTime initialEscalatedAt = OffsetDateTime.now(ZoneOffset.UTC).minusHours(2).truncatedTo(ChronoUnit.MICROS)
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "UPDATE projects SET moderation_tier = 'HQ', escalation_deadline_at = NULL, escalated_at = ? WHERE id = ?"
             )) {
            stmt.setObject(1, initialEscalatedAt)
            stmt.setObject(2, escalatedProj.id())
            stmt.executeUpdate()
        }

        when: "editing location metadata (name and accessibilityNotes) at the same coordinates inside regA with managingRegionId=null"
        Project edited = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${escalatedProj.id()}", [
                        organizationId  : org.id(),
                        managingRegionId: null,
                        title           : escalatedProj.title(),
                        description     : escalatedProj.description(),
                        projectType     : ProjectType.STANDARD,
                        locations       : [[
                                name              : "Updated Site Name",
                                addressLine       : "100 Main St",
                                city              : "Denver",
                                stateProvince     : "CO",
                                postalCode        : "80202",
                                countryCode       : "US",
                                longitude         : 48.0d,
                                latitude          : 41.0d,
                                accessibilityNotes: "Wheelchair ramp at north entrance"
                        ]],
                        boundaries      : boundaryRequestsInBox(47.5d, 40.5d, 48.5d, 41.5d)
                ]), submitter.id().toString()),
                Project
        ).body()
        edited.locations().each { trackLocation(it.id()) }
        edited.boundaries().each { trackBoundary(it.id()) }

        then: "project remains in HQ, keeps escalatedAt, and does not reset to TIER_1 or notify regA"
        Project persisted = projectRepository.findById(escalatedProj.id()).get()
        List<NotificationOutbox> outboxRows = findAndTrackOutboxByRecipients([agentA.email(), globalAdmin.email()])
        verifyAll(edited) {
            managingRegion()?.id() == regA.id()
            moderationTier() == ModerationTier.HQ
            escalationDeadlineAt() == null
            escalatedAt()?.toInstant() == initialEscalatedAt.toInstant()
            persisted.moderationTier() == ModerationTier.HQ
            persisted.escalatedAt()?.toInstant() == initialEscalatedAt.toInstant()
            outboxRows.every { it.recipientEmail() != agentA.email() }
        }
    }

    def "POSTGIS | spatial auto-assignment query executes and uses GIST index in Testcontainers PostGIS 15-3.5"() {
        given: "a multipoint WKB and multipolygon WKB inside a persisted region"
        Polygon regPoly = boxPolygon(50.0, 50.0, 52.0, 52.0)
        persistRegion("Explain Reg ${UUID.randomUUID().toString().take(5)}", null, regPoly, 2)
        byte[] pointWkb = spatialMappingService.buildMultiPointWkb([spatialMappingService.toPoint(51.0d, 51.0d)]).orElseThrow()
        byte[] boundaryWkb = spatialMappingService.buildMultiPolygonWkb([boxPolygon(50.5, 50.5, 51.5, 51.5)]).orElseThrow()

        when: "running EXPLAIN on all 3 spatial auto-assignment queries with seqscan disabled"
        List<String> locationsPlanLines = explainQuery(
                ModerationRepository.FIND_AUTO_REGION_FOR_LOCATIONS_SQL,
                pointWkb
        )
        List<String> physicalPlanLines = explainQuery(
                ModerationRepository.FIND_AUTO_REGION_FOR_PHYSICAL_WITH_BOUNDARIES_SQL,
                pointWkb,
                boundaryWkb
        )
        List<String> virtualPlanLines = explainQuery(
                ModerationRepository.FIND_AUTO_DIRECTOR_REGION_FOR_VIRTUAL_BOUNDARIES_SQL,
                boundaryWkb
        )

        then: "PostgreSQL plans all 3 queries with idx_admin_regions_geom"
        verifyAll {
            locationsPlanLines.any { it.contains("idx_admin_regions_geom") }
            physicalPlanLines.any { it.contains("idx_admin_regions_geom") }
            virtualPlanLines.any { it.contains("idx_admin_regions_geom") }
        }
    }

    private List<String> explainQuery(String sql, byte[]... params) {
        try (Connection conn = rawDataSource.connection) {
            conn.autoCommit = false
            try {
                disableSeqScan(conn)
                return executeExplain(conn, sql, params)
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }
    }

    private static void disableSeqScan(Connection conn) {
        try (PreparedStatement disableSeq = conn.prepareStatement("SET LOCAL enable_seqscan = off")) {
            disableSeq.execute()
        }
    }

    private static List<String> executeExplain(Connection conn, String sql, byte[][] params) {
        try (PreparedStatement explain = conn.prepareStatement("EXPLAIN\n" + sql)) {
            params.eachWithIndex { byte[] param, int idx ->
                explain.setBytes(idx + 1, param)
            }
            return collectResultRows(explain)
        }
    }

    private static List<String> collectResultRows(PreparedStatement explain) {
        List<String> planLines = []
        try (ResultSet rs = explain.executeQuery()) {
            while (rs.next()) {
                planLines.add(rs.getString(1))
            }
        }
        return planLines
    }

    @Unroll
    def "REJECT MATRIX | #initialStatus with #signupPresence -> cancels signups and notifies (#expectedNotification)"() {
        given: "a verified org with admin/manager and a #initialStatus project (#signupPresence)"
        String suffix = UUID.randomUUID().toString().take(6)
        Organization org = dataBuilder.organization().withName("RejMatrix ${suffix}").asPublic().verified().persist()
        User orgAdmin = dataBuilder.user().asStandardUser().persist()
        User orgManager = dataBuilder.user().asStandardUser().persist()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.organizationUser().asOrgAdmin(orgAdmin, org).persist()
        dataBuilder.organizationUser().asOrgManager(orgManager, org).persist()

        Location loc = dataBuilder.location()
                .withName("Matrix Site")
                .withAddress("100 Test St", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .atLocation(loc)
                .withTitle("RejMatrix Proj ${suffix}")
                .withDescription("Project testing rejection status and signup matrix.")
                .withStatus(initialStatus)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(loc)
                .withTimes(start, start.plusHours(2))
                .withCapacity(10)
                .persist()
        ShiftSignup signup = signupPresence == "has-upcoming-signup"
                ? shiftSignupRepository.save(ShiftSignup.forUser(shift, null, volunteer, 1, null))
                : null
        if (signup != null) {
            dataBuilder.trackShiftSignup(signup.id())
        }
        recordingSender.sent.clear()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "rejecting the project"
        Project rejected = moderationService.rejectProject(project.id(), "Matrix rejection reason", globalAdmin.id())

        then: "status is REJECTED, any upcoming signup is cancelled, and expected notifications match"
        verifyAll(rejected) {
            status() == ProjectStatus.REJECTED
            rejectionReason() == "Matrix rejection reason"
        }
        if (signup != null) {
            ShiftSignup afterSignup = shiftSignupRepository.findById(signup.id()).orElseThrow()
            verifyAll(afterSignup) {
                status() == SignupStatus.CANCELLED
                cancelledAt() != null
            }
        }
        if (expectedNotification == "none") {
            assertNoRejectionEmailsSent([orgAdmin.email(), orgManager.email(), volunteer.email()])
        } else {
            assertRejectionEmailsSent(conditions, [orgAdmin.email(), orgManager.email()], volunteer.email(), signup != null)
        }

        where:
        [initialStatus, signupPresence] << [
                [ProjectStatus.ACTIVE, ProjectStatus.FLAGGED, ProjectStatus.PENDING_UPDATE, ProjectStatus.PENDING],
                ["has-upcoming-signup", "no-signup"]
        ].combinations()
        expectedNotification = (initialStatus == ProjectStatus.PENDING && signupPresence == "no-signup") ? "none" : "sent"
    }

    private void assertNoRejectionEmailsSent(List<String> recipients) {
        Thread.sleep(150)
        verifyAll {
            recordingSender.sent.isEmpty()
            findAndTrackOutboxByRecipients(recipients).isEmpty()
        }
    }

    private void assertRejectionEmailsSent(
            PollingConditions conditions,
            List<String> expectedOrgs,
            String volunteerEmail,
            boolean hasSignup
    ) {
        List<String> expectedRecipients = hasSignup ? expectedOrgs + [volunteerEmail] : expectedOrgs
        conditions.eventually {
            assert allRecipientsSentOnce(expectedRecipients)
            List<NotificationOutbox> outboxRows = findAndTrackOutboxByRecipients(expectedRecipients)
            assert outboxRows.size() == expectedRecipients.size()
            assert outboxRows.every { it.status() == NotificationStatus.SENT }
        }
        verifyAll {
            expectedOrgs.every { hasRejectionReasonEmail(it) }
            !hasSignup || hasNeutralVolunteerEmail(volunteerEmail)
        }
    }

    private boolean allRecipientsSentOnce(List<String> expectedRecipients) {
        return expectedRecipients.every { String email ->
            recordingSender.sent.count { it.recipientEmail() == email } == 1
        }
    }

    private boolean hasRejectionReasonEmail(String email) {
        EmailMessage msg = recordingSender.sent.find { it.recipientEmail() == email }
        return msg != null && msg.bodyText().contains("Rejection reason:") && msg.bodyText().contains("Matrix rejection reason")
    }

    private boolean hasNeutralVolunteerEmail(String volunteerEmail) {
        EmailMessage msg = recordingSender.sent.find { it.recipientEmail() == volunteerEmail }
        return msg != null && msg.bodyText().contains("Update from Volunteer Monster:") && !msg.bodyText().contains("Matrix rejection reason")
    }

    def "REJECT CONCURRENCY | rejectProject and createSignup serialize with zero surviving REGISTERED signups"() {
        given: "an active project with a future shift, a volunteer, and a global admin"
        String suffix = UUID.randomUUID().toString().take(6)
        Organization org = dataBuilder.organization().withName("RejConc ${suffix}").asPublic().verified().persist()
        User orgAdmin = dataBuilder.user().asStandardUser().persist()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.organizationUser().asOrgAdmin(orgAdmin, org).persist()

        Location loc = dataBuilder.location()
                .withName("Conc Site")
                .withAddress("100 Conc Way", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .atLocation(loc)
                .withTitle("Conc Reject Signup ${suffix}")
                .withDescription("Concurrency test between rejectProject and createSignup.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift().forProject(project).atLocation(loc).withTimes(start, start.plusHours(2)).withCapacity(10).persist()

        when: "rejectProject and createSignup race on a CyclicBarrier"
        CyclicBarrier barrier = new CyclicBarrier(2)
        UUID createdSignupId = null
        HttpStatusException signupError = null
        try (def pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Project> rejectFuture = pool.submit({ ->
                barrier.await()
                moderationService.rejectProject(project.id(), "Concurrent active rejection", globalAdmin.id())
            } as Callable<Project>)
            Future<UUID> signupFuture = pool.submit({ ->
                barrier.await()
                try {
                    def res = signupService.createSignup(shift.id(), new CreateShiftSignupRequest(null, null, null, 1), volunteer.id(), null)
                    return res.signup().id()
                } catch (HttpStatusException ex) {
                    signupError = ex
                    return null
                }
            } as Callable<UUID>)

            rejectFuture.get()
            createdSignupId = signupFuture.get()
        }

        then: "zero REGISTERED signups survive on the REJECTED project"
        if (createdSignupId != null) {
            dataBuilder.trackShiftSignup(createdSignupId)
        }
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)
        List<String> expectedRecipients = [orgAdmin.email()]
        conditions.eventually {
            def rows = findAndTrackOutboxByRecipients([orgAdmin.email(), volunteer.email()])
            assert rows.size() >= expectedRecipients.size()
            assert rows.every { it.status() == NotificationStatus.SENT }
        }
        verifyAll {
            projectRepository.findById(project.id()).orElseThrow().status() == ProjectStatus.REJECTED
            shiftSignupRepository.findByShiftIdAndStatus(shift.id(), SignupStatus.REGISTERED).isEmpty()
            (createdSignupId != null && shiftSignupRepository.findById(createdSignupId).orElseThrow().status() == SignupStatus.CANCELLED) ||
                    (signupError != null && signupError.status == HttpStatus.NOT_FOUND)
        }
    }

    def "REJECT CONCURRENCY | concurrent double rejectProject returns one 200 and one 400 with one audit row and one email batch"() {
        given: "an active project with an upcoming signup and an org admin"
        String suffix = UUID.randomUUID().toString().take(6)
        Organization org = dataBuilder.organization().withName("DoubleRej ${suffix}").asPublic().verified().persist()
        User orgAdmin = dataBuilder.user().asStandardUser().persist()
        User volunteer = dataBuilder.user().asStandardUser().persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.organizationUser().asOrgAdmin(orgAdmin, org).persist()

        Location loc = dataBuilder.location()
                .withName("Double Site")
                .withAddress("200 Double Way", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .atLocation(loc)
                .withTitle("Double Reject ${suffix}")
                .withDescription("Concurrency test for double active project rejection.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift().forProject(project).atLocation(loc).withTimes(start, start.plusHours(2)).withCapacity(10).persist()
        ShiftSignup signup = shiftSignupRepository.save(ShiftSignup.forUser(shift, null, volunteer, 1, null))
        dataBuilder.trackShiftSignup(signup.id())
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "two HTTP POST /projects/{id}/reject calls race on a CyclicBarrier"
        CyclicBarrier barrier = new CyclicBarrier(2)
        List<HttpStatus> statuses = []
        try (def pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpStatus> f1 = pool.submit({ ->
                barrier.await()
                return invokeRejectHttp(project.id(), globalAdmin.id(), "First concurrent reject")
            } as Callable<HttpStatus>)
            Future<HttpStatus> f2 = pool.submit({ ->
                barrier.await()
                return invokeRejectHttp(project.id(), globalAdmin.id(), "Second concurrent reject")
            } as Callable<HttpStatus>)
            statuses = [f1.get(), f2.get()]
        }

        then: "exactly one succeeds (200) and one fails (400), with 1 REJECTED audit row and 1 email batch"
        List<NotificationOutbox> outboxRows = []
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == orgAdmin.email() } == 1
            assert recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
            outboxRows = findAndTrackOutboxByRecipients([orgAdmin.email(), volunteer.email()])
            assert outboxRows.size() == 2
            assert outboxRows.every { it.status() == NotificationStatus.SENT }
        }
        int rejectAuditCount = countProjectAuditRows(project.id(), AuditAction.REJECTED)
        verifyAll {
            statuses.toSorted() == [HttpStatus.OK, HttpStatus.BAD_REQUEST]
            rejectAuditCount == 1
            outboxRows.size() == 2
            recordingSender.sent.count { it.recipientEmail() == orgAdmin.email() } == 1
            recordingSender.sent.count { it.recipientEmail() == volunteer.email() } == 1
            shiftSignupRepository.findById(signup.id()).orElseThrow().status() == SignupStatus.CANCELLED
        }
    }

    def "BOUNDARY ROUTING | physical location in City A with boundary overhanging County A routes to County A, and outside all regions routes to HQ"() {
        given: "nested State -> County A -> staffed City A regions with reviewers"
        AdministrativeRegion state = persistRegion("Bnd State ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(60.0, 60.0, 64.0, 64.0), 1)
        AdministrativeRegion countyA = persistRegion("Bnd County A ${UUID.randomUUID().toString().take(5)}", state.id(), boxPolygon(60.5, 60.5, 62.5, 62.5), 2)
        AdministrativeRegion cityA = persistRegion("Bnd City A ${UUID.randomUUID().toString().take(5)}", countyA.id(), boxPolygon(61.0, 61.0, 61.5, 61.5), 3)

        User countyReviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User cityReviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionAgent(countyReviewer, countyA).persist()
        dataBuilder.regionUser().asRegionAgent(cityReviewer, cityA).persist()

        Organization org = dataBuilder.organization().withName("Bnd Routing Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "submitting a PENDING project with location in City A and boundary overhanging into County A"
        Project countyRouted = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Overhang County ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Location inside City A but boundary extends into County A.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [[name: "City Site", addressLine: "1 Main", city: "City", countryCode: "US", longitude: 61.25d, latitude: 61.25d]],
                        boundaries    : boundaryRequestsInBox(61.1d, 61.1d, 62.0d, 62.0d)
                ]), submitter.id().toString()),
                Project
        ).body())
        countyRouted.locations().each { trackLocation(it.id()) }
        countyRouted.boundaries().each { trackBoundary(it.id()) }

        and: "submitting a PENDING project with location in City A and boundary overhanging outside all regions"
        Project hqRouted = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Overhang Outside ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Location inside City A but boundary extends outside State.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [[name: "City Site 2", addressLine: "2 Main", city: "City", countryCode: "US", longitude: 61.25d, latitude: 61.25d]],
                        boundaries    : boundaryRequestsInBox(61.1d, 61.1d, 65.0d, 65.0d)
                ]), submitter.id().toString()),
                Project
        ).body())
        hqRouted.locations().each { trackLocation(it.id()) }
        hqRouted.boundaries().each { trackBoundary(it.id()) }

        then: "first project routes to County A and second routes to HQ"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == countyReviewer.email() && it.subject().contains(countyRouted.title()) }
            assert recordingSender.sent.any { it.recipientEmail() == globalAdmin.email() && it.subject().contains(hqRouted.title()) }
        }
        trackOutboxForRecipients([cityReviewer.email(), countyReviewer.email(), globalAdmin.email()])
        verifyAll {
            countyRouted.managingRegion()?.id() == countyA.id()
            countyRouted.moderationTier() == ModerationTier.TIER_1
            hqRouted.managingRegion() == null
            hqRouted.moderationTier() == ModerationTier.HQ
        }
    }

    @Unroll
    def "VIRTUAL BOUNDARY ROUTING | org in director Region A with boundary in #boundaryTarget -> routes to #expectedTarget"() {
        given: "director Region A, #boundaryTarget Region B, and org linked to Region A"
        AdministrativeRegion regA = persistRegion("VirtA ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(70.0, 70.0, 71.0, 71.0), 2)
        AdministrativeRegion regB = persistRegion("VirtB ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(72.0, 70.0, 73.0, 71.0), 2)
        User dirA = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        dataBuilder.regionUser().asRegionDirector(dirA, regA).persist()
        User reviewerB = boundaryTarget == "director-staffed"
                ? dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
                : dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        if (boundaryTarget == "director-staffed") {
            dataBuilder.regionUser().asRegionDirector(reviewerB, regB).persist()
        } else {
            dataBuilder.regionUser().asRegionAgent(reviewerB, regB).persist()
        }
        User globalAdmin = dataBuilder.user().asAdmin().persist()

        Organization org = dataBuilder.organization().withName("VirtBndOrg ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        dataBuilder.linkOrganizationToRegion(org, regA)
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "creating a virtual PENDING project with boundary inside Region B"
        Project created = track(client.exchange(
                asStandardUser(HttpRequest.POST("/projects", [
                        organizationId: org.id(),
                        title         : "Virt Cross-Bnd ${UUID.randomUUID().toString().take(5)}".toString(),
                        description   : "Virtual project whose boundary sits in Region B rather than org Region A.",
                        projectType   : ProjectType.STANDARD,
                        status        : ProjectStatus.PENDING,
                        locations     : [],
                        boundaries    : boundaryRequestsInBox(72.2d, 70.2d, 72.8d, 70.8d)
                ]), submitter.id().toString()),
                Project
        ).body())
        created.boundaries().each { trackBoundary(it.id()) }

        then: "routes to Region B director when director-staffed, or HQ when Region B is agent-only"
        String expectedEmail = expectedTarget == "Region B" ? reviewerB.email() : globalAdmin.email()
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == expectedEmail && it.subject().contains(created.title()) }
        }
        trackOutboxForRecipients([dirA.email(), reviewerB.email(), globalAdmin.email()])
        if (expectedTarget == "Region B") {
            verifyAll(created) {
                managingRegion()?.id() == regB.id()
                moderationTier() == ModerationTier.TIER_1
            }
        } else {
            verifyAll(created) {
                managingRegion() == null
                moderationTier() == ModerationTier.HQ
                recordingSender.sent.every { !it.subject().contains(created.title()) || it.recipientEmail() != reviewerB.email() }
            }
        }

        where:
        boundaryTarget     || expectedTarget
        "director-staffed" || "Region B"
        "agent-only"       || "HQ"
    }

    def "PENDING VIRTUAL EDIT | editing boundary inside explicit managingRegion keeps managingRegion without false HQ reroute"() {
        given: "a director-staffed region, unregioned org, and PENDING virtual project with explicit managingRegion"
        AdministrativeRegion reg = persistRegion("VirtEditReg ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(75.0, 75.0, 77.0, 77.0), 2)
        User director = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        dataBuilder.regionUser().asRegionDirector(director, reg).persist()

        Organization org = dataBuilder.organization().withName("VirtEditOrg ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        User admin = dataBuilder.user().asAdmin().persist()

        Project created = track(client.exchange(
                asGlobalAdmin(HttpRequest.POST("/projects", [
                        organizationId  : org.id(),
                        managingRegionId: reg.id(),
                        title           : "Virt Keep Reg ${UUID.randomUUID().toString().take(5)}".toString(),
                        description     : "Virtual project with explicit managingRegion whose boundary stays inside.",
                        projectType     : ProjectType.STANDARD,
                        status          : ProjectStatus.PENDING,
                        locations       : [],
                        boundaries      : boundaryRequestsInBox(75.2d, 75.2d, 75.8d, 75.8d)
                ]), admin.id().toString()),
                Project
        ).body())
        created.boundaries().each { trackBoundary(it.id()) }

        when: "submitter edits the virtual project's boundary to a new polygon still inside the explicit managingRegion"
        Project edited = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${created.id()}", [
                        organizationId  : org.id(),
                        managingRegionId: null,
                        title           : "Virt Still Inside ${UUID.randomUUID().toString().take(5)}".toString(),
                        description     : "Updated boundary still inside the assigned managingRegion.",
                        projectType     : ProjectType.STANDARD,
                        locations       : [],
                        boundaries      : boundaryRequestsInBox(76.0d, 76.0d, 76.8d, 76.8d)
                ]), submitter.id().toString()),
                Project
        ).body()
        edited.boundaries().each { trackBoundary(it.id()) }

        then: "managingRegion and TIER_1 SLA are preserved (no false HQ reroute)"
        trackOutboxForRecipients([director.email()])
        verifyAll(edited) {
            managingRegion()?.id() == reg.id()
            moderationTier() == ModerationTier.TIER_1
            escalationDeadlineAt().toInstant() == created.escalationDeadlineAt().toInstant()
        }
    }

    def "PENDING VIRTUAL EDIT | SLA-escalated HQ virtual project keeps HQ and escalatedAt when editing boundary inside managingRegion"() {
        given: "a director-staffed region, org, and SLA-escalated virtual HQ project with managingRegion = regA"
        AdministrativeRegion regA = persistRegion("EscVirt Keep Reg ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(86.0, 10.0, 88.0, 12.0), 2)
        User directorA = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionDirector(directorA, regA).persist()

        Organization org = dataBuilder.organization().withName("EscVirt Keep Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        dataBuilder.linkOrganizationToRegion(org, regA)
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()

        def initialBoundary = dataBuilder.boundary()
                .withName("Original Virtual Area")
                .withGeometry(boxPolygon(86.2, 10.2, 86.8, 10.8))
                .persist()
        Project escalatedVirtual = dataBuilder.project()
                .forOrg(org)
                .inRegion(regA)
                .withBoundary(initialBoundary)
                .withTitle("Escalated Virtual HQ ${UUID.randomUUID().toString().take(5)}")
                .withDescription("Virtual pending project escalated to HQ before boundary edit inside regA.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        OffsetDateTime initialEscalatedAt = OffsetDateTime.now(ZoneOffset.UTC).minusHours(2).truncatedTo(ChronoUnit.MICROS)
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "UPDATE projects SET moderation_tier = 'HQ', escalation_deadline_at = NULL, escalated_at = ? WHERE id = ?"
             )) {
            stmt.setObject(1, initialEscalatedAt)
            stmt.setObject(2, escalatedVirtual.id())
            stmt.executeUpdate()
        }

        when: "submitter renames and adjusts the boundary while staying inside regA with managingRegionId=null"
        List<ProjectBoundaryRequest> updatedBoundaries = [
                new ProjectBoundaryRequest(
                        "Renamed Virtual Area",
                        [
                                new Coordinates(86.3d, 10.3d),
                                new Coordinates(87.5d, 10.3d),
                                new Coordinates(87.5d, 11.5d),
                                new Coordinates(86.3d, 11.5d),
                                new Coordinates(86.3d, 10.3d)
                        ]
                )
        ]
        Project edited = client.exchange(
                asStandardUser(HttpRequest.PUT("/projects/${escalatedVirtual.id()}", [
                        organizationId  : org.id(),
                        managingRegionId: null,
                        title           : escalatedVirtual.title(),
                        description     : escalatedVirtual.description(),
                        projectType     : ProjectType.STANDARD,
                        locations       : [],
                        boundaries      : updatedBoundaries
                ]), submitter.id().toString()),
                Project
        ).body()
        edited.boundaries().each { trackBoundary(it.id()) }

        then: "project remains in HQ, keeps escalatedAt, and does not reset to TIER_1 or notify directorA"
        Project persisted = projectRepository.findById(escalatedVirtual.id()).get()
        List<NotificationOutbox> outboxRows = findAndTrackOutboxByRecipients([directorA.email(), globalAdmin.email()])
        verifyAll(edited) {
            managingRegion()?.id() == regA.id()
            moderationTier() == ModerationTier.HQ
            escalationDeadlineAt() == null
            escalatedAt()?.toInstant() == initialEscalatedAt.toInstant()
            persisted.moderationTier() == ModerationTier.HQ
            persisted.escalatedAt()?.toInstant() == initialEscalatedAt.toInstant()
            outboxRows.every { it.recipientEmail() != directorA.email() }
        }
    }

    def "ESCALATION | skips parent County if County does not cover boundary and escalates to enclosing State"() {
        given: "State -> County -> City hierarchy where boundary overhangs County into State"
        AdministrativeRegion state = persistRegion("EscBnd State ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(80.0, 80.0, 84.0, 84.0), 1)
        AdministrativeRegion county = persistRegion("EscBnd County ${UUID.randomUUID().toString().take(5)}", state.id(), boxPolygon(80.5, 80.5, 82.0, 82.0), 2)
        AdministrativeRegion city = persistRegion("EscBnd City ${UUID.randomUUID().toString().take(5)}", county.id(), boxPolygon(80.8, 80.8, 81.2, 81.2), 3)

        User stateDirector = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User countyAgent = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionDirector(stateDirector, state).persist()
        dataBuilder.regionUser().asRegionAgent(countyAgent, county).persist()

        Organization org = dataBuilder.organization().withName("EscBnd Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        Location loc = dataBuilder.location().withName("EscBnd Site").withAddress("1 St", "City", "CO", "80202", "US").atPoint(81.0d, 81.0d).persist()
        def bnd = dataBuilder.boundary().withName("Overhang State Bnd").withGeometry(boxPolygon(80.9, 80.9, 83.0, 83.0)).persist()

        Project dueProject = dataBuilder.project()
                .forOrg(org)
                .inRegion(city)
                .atLocation(loc)
                .withBoundary(bnd)
                .withTitle("Escalate Overhang Bnd ${UUID.randomUUID().toString().take(5)}")
                .withDescription("Pending physical project in city with boundary extending into state.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        OffsetDateTime pastDeadline = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(10).truncatedTo(ChronoUnit.MICROS)
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "UPDATE projects SET moderation_tier = 'TIER_1', escalation_deadline_at = ? WHERE id = ?"
             )) {
            stmt.setObject(1, pastDeadline)
            stmt.setObject(2, dueProject.id())
            stmt.executeUpdate()
        }

        when: "running due escalations"
        int escalated = moderationService.processDueEscalations()

        then: "County is skipped because it does not cover the boundary and project escalates to State TIER_2"
        Project updated = projectRepository.findById(dueProject.id()).orElseThrow()
        trackOutboxForRecipients([stateDirector.email(), countyAgent.email()])
        verifyAll(updated) {
            escalated >= 1
            managingRegion()?.id() == state.id()
            moderationTier() == ModerationTier.TIER_2
        }
    }

    private HttpStatus invokeRejectHttp(UUID projectId, UUID actorId, String reason) {
        try {
            return client.exchange(
                    asGlobalAdmin(HttpRequest.POST("/projects/${projectId}/reject", new RejectProjectRequest(reason)), actorId.toString()),
                    Project
            ).status
        } catch (HttpClientResponseException ex) {
            return ex.status
        }
    }

    private int countProjectAuditRows(UUID projectId, AuditAction action) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT COUNT(*) FROM project_audit_logs WHERE project_id = ? AND action = ?"
             )) {
            stmt.setObject(1, projectId)
            stmt.setString(2, action.name())
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0
            }
        }
    }

    static class RecordingSender implements EmailSender {
        final List<EmailMessage> sent

        RecordingSender(List<EmailMessage> sent = new CopyOnWriteArrayList<>()) {
            this.sent = sent
        }

        @Override
        void send(EmailMessage message) {
            sent.add(message)
        }
    }
}
