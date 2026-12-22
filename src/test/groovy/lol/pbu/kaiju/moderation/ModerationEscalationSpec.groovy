package lol.pbu.kaiju.moderation

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AuditAction
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.audit.ProjectAuditLog
import lol.pbu.kaiju.audit.ProjectAuditLogRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.notification.EmailMessage
import lol.pbu.kaiju.notification.EmailSender
import lol.pbu.kaiju.notification.NotificationOutbox
import lol.pbu.kaiju.notification.NotificationOutboxRepository
import lol.pbu.kaiju.notification.NotificationService
import lol.pbu.kaiju.notification.NotificationStatus
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectRepository
import lol.pbu.kaiju.project.ProjectService
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.region.AdministrativeRegionRepository
import lol.pbu.kaiju.region.AdministrativeRegionService
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.shared.SpatialMappingService
import lol.pbu.kaiju.user.User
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
class ModerationEscalationSpec extends BaseControllerSpec {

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
    NotificationOutboxRepository outboxRepository

    @Inject
    ModerationRepository moderationRepository

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    AdministrativeRegionService administrativeRegionService

    @Inject
    AuthorizationService authorizationService

    @Inject
    SpatialMappingService spatialMappingService

    @Inject
    AuditService auditService

    @Inject
    ProjectAuditLogRepository projectAuditLogRepository

    @Inject
    NotificationService notificationService

    @Inject
    TransactionOperations<Connection> transactionOperations

    @Inject
    ApplicationContext applicationContext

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

    private void setModerationColumns(
            UUID projectId,
            ModerationTier tier,
            OffsetDateTime deadline,
            OffsetDateTime escalatedAt
    ) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "UPDATE projects SET moderation_tier = ?, escalation_deadline_at = ?, escalated_at = ? WHERE id = ?"
             )) {
            stmt.setString(1, tier?.name())
            stmt.setObject(2, deadline)
            stmt.setObject(3, escalatedAt)
            stmt.setObject(4, projectId)
            stmt.executeUpdate()
        }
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

    private List<ProjectAuditLog> findEscalatedAuditLogs(UUID projectId) {
        List<UUID> ids = []
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT id FROM project_audit_logs WHERE project_id = ? AND action = 'ESCALATED' ORDER BY created_at ASC, id ASC"
             )) {
            stmt.setObject(1, projectId)
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getObject("id", UUID))
                }
            }
        }
        return ids.collect { projectAuditLogRepository.findById(it).orElseThrow() }
    }

    @Unroll
    def "ESCALATION MATRIX | #status with #deadlineState and #tierSetup -> #expectedAction"() {
        given: "child and staffed parent regions covering a physical site"
        AdministrativeRegion parent = persistRegion("Matrix Parent ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(60.0, 60.0, 64.0, 64.0), 2)
        AdministrativeRegion child = persistRegion("Matrix Child ${UUID.randomUUID().toString().take(5)}", parent.id(), boxPolygon(61.0, 61.0, 62.0, 62.0), 3)
        AdministrativeRegion orphan = persistRegion("Matrix Orphan ${UUID.randomUUID().toString().take(5)}", null, boxPolygon(61.0, 61.0, 62.0, 62.0), 3)

        User parentReviewer = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionDirector(parentReviewer, parent).persist()

        Organization org = dataBuilder.organization().withName("Esc Matrix Org ${UUID.randomUUID().toString().take(5)}").asPublic().unverified().persist()
        Location loc = dataBuilder.location()
                .withName("Esc Matrix Loc")
                .withAddress("100 Test Rd", "TestCity", "ZZ", "00001", "US")
                .atPoint(61.5d, 61.5d)
                .persist()

        AdministrativeRegion initialRegion = tierSetup == "TIER_1_NO_PARENT" ? orphan : (tierSetup == "TIER_2_WITH_PARENT" ? parent : child)
        ModerationTier initialTier = switch (tierSetup) {
            case "TIER_2_WITH_PARENT" -> ModerationTier.TIER_2
            case "HQ" -> ModerationTier.HQ
            default -> ModerationTier.TIER_1
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        OffsetDateTime deadline = switch (deadlineState) {
            case "overdue" -> now.minusMinutes(5)
            case "future" -> now.plusMinutes(30)
            default -> null
        }

        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(initialRegion)
                .atLocation(loc)
                .withTitle("Esc Matrix ${UUID.randomUUID().toString().take(5)}")
                .withDescription("Project testing escalation eligibility matrix.")
                .withStatus(status)
                .persist()
        setModerationColumns(project.id(), initialTier, deadline, null)

        boolean shouldEscalate = (status == ProjectStatus.PENDING || status == ProjectStatus.PENDING_UPDATE)
                && deadlineState == "overdue"
                && initialTier != ModerationTier.HQ

        when: "running processDueEscalations"
        int count = moderationService.processDueEscalations(now, 100, 20)

        then: "only eligible overdue non-HQ pending projects escalate"
        Project after = projectRepository.findById(project.id()).get()
        trackOutboxForRecipients([parentReviewer.email(), globalAdmin.email()])
        if (shouldEscalate) {
            if (tierSetup == "TIER_1_WITH_PARENT") {
                verifyAll(after) {
                    count == 1
                    moderationTier() == ModerationTier.TIER_2
                    managingRegion()?.id() == parent.id()
                    escalationDeadlineAt() != null
                    escalatedAt() != null
                }
            } else {
                verifyAll(after) {
                    count == 1
                    moderationTier() == ModerationTier.HQ
                    escalationDeadlineAt() == null
                    escalatedAt() != null
                }
            }
        } else {
            verifyAll(after) {
                count == 0
                moderationTier() == initialTier
                managingRegion()?.id() == initialRegion.id()
                escalatedAt() == null
            }
        }

        where:
        [status, deadlineState, tierSetup] << [
                [ProjectStatus.PENDING, ProjectStatus.PENDING_UPDATE, ProjectStatus.ACTIVE, ProjectStatus.DRAFT, ProjectStatus.REJECTED],
                ["overdue", "future", "null"],
                ["TIER_1_WITH_PARENT", "TIER_1_NO_PARENT", "TIER_2_WITH_PARENT", "HQ"]
        ].combinations()
        expectedAction = ((status == ProjectStatus.PENDING || status == ProjectStatus.PENDING_UPDATE) && deadlineState == "overdue" && tierSetup != "HQ") ? "escalates" : "unchanged"
    }

    def "ESCALATION | uses real org and region names, sends director-only emails for virtual, and HQ dedupe keys"() {
        given: "child and parent regions with both a director and an agent on the parent"
        AdministrativeRegion parent = persistRegion("Front Range Council ${UUID.randomUUID().toString().take(4)}", null, boxPolygon(66.0, 66.0, 70.0, 70.0), 2)
        AdministrativeRegion child = persistRegion("Local Hub ${UUID.randomUUID().toString().take(4)}", parent.id(), boxPolygon(67.0, 67.0, 68.0, 68.0), 3)

        User parentDirector = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User parentAgent = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionDirector(parentDirector, parent).persist()
        dataBuilder.regionUser().asRegionAgent(parentAgent, parent).persist()

        Organization org = dataBuilder.organization().withName("Real Food Bank ${UUID.randomUUID().toString().take(4)}").asPublic().unverified().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Project virtualProj = dataBuilder.project()
                .forOrg(org)
                .inRegion(child)
                .withTitle("Virtual Helpline ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Virtual project escalating from child to parent director only.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        setModerationColumns(virtualProj.id(), ModerationTier.TIER_1, now.minusMinutes(2), null)

        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "escalating from TIER_1 to TIER_2"
        int tier2Count = moderationService.processDueEscalations(now, 100, 20)

        then: "only the parent REGION_DIRECTOR receives the email with real org and region names"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == parentDirector.email() && it.subject().contains(virtualProj.title()) }
        }
        verifyAll {
            tier2Count == 1
            recordingSender.sent.every { it.recipientEmail() != parentAgent.email() }
            recordingSender.sent.find { it.recipientEmail() == parentDirector.email() }.with { EmailMessage msg ->
                msg.bodyText().contains(org.name()) && msg.bodyText().contains(parent.name())
            }
        }

        when: "the TIER_2 deadline passes and processDueEscalations runs again"
        OffsetDateTime later = now.plusHours(49)
        int hqCount = moderationService.processDueEscalations(later, 100, 20)

        then: "it escalates to HQ and notifies GLOBAL_ADMIN with HQ dedupe key"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == globalAdmin.email() && it.bodyText().contains("HQ Review Queue") }
        }
        def outboxRows = findAndTrackOutboxByRecipients([parentDirector.email(), parentAgent.email(), globalAdmin.email()])
        verifyAll {
            hqCount == 1
            outboxRows.any { it.dedupeKey() == "REVIEW_ASSIGNED:${virtualProj.id()}:${parent.id()}:${parentDirector.email().toLowerCase(Locale.ROOT)}:ESC:TIER_2:${parent.id()}:${now.toEpochSecond()}" }
            outboxRows.any { it.dedupeKey() == "REVIEW_ASSIGNED:${virtualProj.id()}:HQ:${globalAdmin.email().toLowerCase(Locale.ROOT)}:ESC:HQ:${later.toEpochSecond()}" }
        }
    }

    def "ESCALATION | skips unstaffed parent, skips drifted parent polygon, and guards parent cycles"() {
        given: "an unstaffed parent -> staffed grandparent, a drifted parent polygon, and a cyclic parent pair"
        AdministrativeRegion grandParent = persistRegion("GrandParent ${UUID.randomUUID().toString().take(4)}", null, boxPolygon(72.0, 72.0, 76.0, 76.0), 1)
        AdministrativeRegion unstaffedParent = persistRegion("Unstaffed Parent ${UUID.randomUUID().toString().take(4)}", grandParent.id(), boxPolygon(72.5, 72.5, 75.5, 75.5), 2)
        AdministrativeRegion childSkip = persistRegion("Child Skip ${UUID.randomUUID().toString().take(4)}", unstaffedParent.id(), boxPolygon(73.0, 73.0, 74.0, 74.0), 3)

        // Drifted parent: polygon at 80..81 does NOT cover child location at 73.5, 73.5
        AdministrativeRegion driftedParent = persistRegion("Drifted Parent ${UUID.randomUUID().toString().take(4)}", null, boxPolygon(80.0, 80.0, 81.0, 81.0), 2)
        AdministrativeRegion childDrifted = persistRegion("Child Drifted ${UUID.randomUUID().toString().take(4)}", driftedParent.id(), boxPolygon(73.0, 73.0, 74.0, 74.0), 3)

        // Cycle: cycleA <-> cycleB
        AdministrativeRegion cycleA = persistRegion("Cycle A ${UUID.randomUUID().toString().take(4)}", null, boxPolygon(73.0, 73.0, 74.0, 74.0), 3)
        AdministrativeRegion cycleB = persistRegion("Cycle B ${UUID.randomUUID().toString().take(4)}", cycleA.id(), boxPolygon(73.0, 73.0, 74.0, 74.0), 2)
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE administrative_regions SET parent_region_id = ? WHERE id = ?")) {
            stmt.setObject(1, cycleB.id())
            stmt.setObject(2, cycleA.id())
            stmt.executeUpdate()
        }

        User gpReviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User driftedReviewer = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionAgent(gpReviewer, grandParent).persist()
        dataBuilder.regionUser().asRegionDirector(driftedReviewer, driftedParent).persist()

        Organization org = dataBuilder.organization().withName("Edge Esc Org ${UUID.randomUUID().toString().take(4)}").asPublic().unverified().persist()
        Location loc = dataBuilder.location()
                .withName("Shared Edge Site")
                .withAddress("10 Edge Rd", "Edge", "ZZ", "00001", "US")
                .atPoint(73.5d, 73.5d)
                .persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Project skipProj = dataBuilder.project().forOrg(org).inRegion(childSkip).atLocation(loc)
                .withTitle("Skip Unstaffed ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Skips unstaffed parent to staffed grandparent.")
                .withStatus(ProjectStatus.PENDING).persist()
        Project driftProj = dataBuilder.project().forOrg(org).inRegion(childDrifted).atLocation(loc)
                .withTitle("Drift Fallback ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Drifted parent polygon does not cover site, falls back to HQ.")
                .withStatus(ProjectStatus.PENDING).persist()
        Project cycleProj = dataBuilder.project().forOrg(org).inRegion(cycleA).atLocation(loc)
                .withTitle("Cycle Guard ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Cyclic region hierarchy terminates cleanly and falls back to HQ.")
                .withStatus(ProjectStatus.PENDING).persist()

        setModerationColumns(skipProj.id(), ModerationTier.TIER_1, now.minusMinutes(1), null)
        setModerationColumns(driftProj.id(), ModerationTier.TIER_1, now.minusMinutes(1), null)
        setModerationColumns(cycleProj.id(), ModerationTier.TIER_1, now.minusMinutes(1), null)

        when: "running processDueEscalations"
        int escalated = moderationService.processDueEscalations(now, 100, 20)

        then: "grandparent receives skipProj, driftProj and cycleProj fall back cleanly to HQ"
        trackOutboxForRecipients([gpReviewer.email(), driftedReviewer.email(), globalAdmin.email()])
        verifyAll {
            escalated == 3
            projectRepository.findById(skipProj.id()).get().with {
                it.moderationTier() == ModerationTier.TIER_2 && it.managingRegion()?.id() == grandParent.id()
            }
            projectRepository.findById(driftProj.id()).get().moderationTier() == ModerationTier.HQ
            projectRepository.findById(cycleProj.id()).get().moderationTier() == ModerationTier.HQ
        }
    }

    def "ESCALATION | paginates across multiple keyset batches and isolates per-row failures"() {
        given: "5 overdue projects with identical/ordered deadlines"
        Organization org = dataBuilder.organization().withName("Batch Esc Org ${UUID.randomUUID().toString().take(4)}").asPublic().unverified().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
        List<Project> projects = (1..5).collect { int i ->
            Project p = dataBuilder.project()
                    .forOrg(org)
                    .withTitle("Batch Proj ${i} ${UUID.randomUUID().toString().take(4)}")
                    .withDescription("Project ${i} testing multi-batch keyset escalation.")
                    .withStatus(ProjectStatus.PENDING)
                    .persist()
            setModerationColumns(p.id(), ModerationTier.TIER_2, now.minusMinutes(10 - i), null)
            return p
        }

        when: "running processDueEscalations with batchSize=2 and maxBatches=2 (caps at 4)"
        int firstRun = moderationService.processDueEscalations(now, 2, 2)

        then: "4 projects escalate across 2 batches and 1 remains TIER_2"
        verifyAll {
            firstRun == 4
            projects.count { projectRepository.findById(it.id()).get().moderationTier() == ModerationTier.HQ } == 4
            projects.count { projectRepository.findById(it.id()).get().moderationTier() == ModerationTier.TIER_2 } == 1
        }

        when: "running processDueEscalations again to drain the remaining item"
        int secondRun = moderationService.processDueEscalations(now, 2, 2)

        then: "the 5th project escalates"
        verifyAll {
            secondRun == 1
            projects.every { projectRepository.findById(it.id()).get().moderationTier() == ModerationTier.HQ }
        }
    }

    def "ESCALATION | per-row REQUIRES_NEW isolates a failing project without aborting the batch"() {
        given: "two overdue projects in PostgreSQL and a ModerationService whose project load fails for the first one"
        Organization org = dataBuilder.organization().withName("Isolation Org ${UUID.randomUUID().toString().take(4)}").asPublic().unverified().persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Project badProj = dataBuilder.project()
                .forOrg(org)
                .withTitle("Bad Esc Proj ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Overdue project whose load fails during escalation.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        Project goodProj = dataBuilder.project()
                .forOrg(org)
                .withTitle("Good Esc Proj ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Overdue project that should still escalate in its own TX.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        setModerationColumns(badProj.id(), ModerationTier.TIER_2, now.minusMinutes(2), null)
        setModerationColumns(goodProj.id(), ModerationTier.TIER_2, now.minusMinutes(1), null)

        ProjectRepository mockProjRepo = Mock(ProjectRepository)
        mockProjRepo.findByIdAndDeletedAtIsNull(badProj.id()) >> { throw new IllegalStateException("Simulated failure") }
        mockProjRepo.findByIdAndDeletedAtIsNull(goodProj.id()) >> Optional.of(goodProj)

        ModerationService unitModeration = new ModerationService(
                ModerationProperties.defaults(),
                moderationRepository,
                mockProjRepo,
                organizationRepository,
                regionRepository,
                administrativeRegionService,
                authorizationService,
                spatialMappingService,
                auditService,
                notificationService,
                transactionOperations
        )
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "running processDueEscalations"
        int escalated = unitModeration.processDueEscalations(now, 10, 5)

        then: "badProj rolls back to TIER_2 while goodProj commits as HQ and sends notice"
        conditions.eventually {
            assert recordingSender.sent.any { it.recipientEmail() == globalAdmin.email() && it.subject().contains(goodProj.title()) }
        }
        trackOutboxForRecipients([globalAdmin.email()])
        List<ProjectAuditLog> goodAudits = findEscalatedAuditLogs(goodProj.id())
        verifyAll {
            escalated == 1
            projectRepository.findById(badProj.id()).get().moderationTier() == ModerationTier.TIER_2
            projectRepository.findById(goodProj.id()).get().moderationTier() == ModerationTier.HQ
            findEscalatedAuditLogs(badProj.id()).isEmpty()
            goodAudits.size() == 1
            goodAudits[0].actor() == null
            goodAudits[0].reason() == "Escalated from TIER_2 to HQ"
        }
    }

    def "ESCALATION | concurrent processDueEscalations and updateProject serialize cleanly without double escalation"() {
        given: "a region, a director, an admin, and an overdue PENDING project"
        AdministrativeRegion parent = persistRegion("Conc Parent ${UUID.randomUUID().toString().take(4)}", null, boxPolygon(82.0, 82.0, 84.0, 84.0), 2)
        AdministrativeRegion child = persistRegion("Conc Child ${UUID.randomUUID().toString().take(4)}", parent.id(), boxPolygon(82.5, 82.5, 83.5, 83.5), 3)
        User parentDirector = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        dataBuilder.regionUser().asRegionDirector(parentDirector, parent).persist()

        Organization org = dataBuilder.organization().withName("Conc Esc Org ${UUID.randomUUID().toString().take(4)}").asPublic().unverified().persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        Project proj = dataBuilder.project()
                .forOrg(org)
                .inRegion(child)
                .withTitle("Concurrent Escalate ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Project raced between escalation worker and updateProject.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        setModerationColumns(proj.id(), ModerationTier.TIER_1, now.minusMinutes(1), null)

        when: "two escalation threads and one updateProject thread race on a CyclicBarrier"
        CyclicBarrier barrier = new CyclicBarrier(3)
        int totalEscalated = 0
        try (def pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> esc1 = pool.submit({ ->
                barrier.await()
                moderationService.processDueEscalations(now, 100, 20)
            } as Callable<Integer>)
            Future<Integer> esc2 = pool.submit({ ->
                barrier.await()
                moderationService.processDueEscalations(now, 100, 20)
            } as Callable<Integer>)
            Future<Project> upd = pool.submit({ ->
                barrier.await()
                projectService.updateProject(
                        proj.id(),
                        Project.forUpdate(proj.id(), org, null, "Concurrent Updated Title", "Updated description long enough for concurrency test.", ProjectType.STANDARD, [], []),
                        submitter.id()
                )
            } as Callable<Project>)

            totalEscalated = esc1.get() + esc2.get()
            upd.get()
        }

        then: "at most one escalation succeeds during the race, any skipped escalation drains cleanly, and final DB state is consistent"
        int followUpEscalated = totalEscalated == 0 ? moderationService.processDueEscalations(now, 100, 20) : 0
        Project persisted = projectRepository.findById(proj.id()).get()
        List<ProjectAuditLog> escalatedAudits = findEscalatedAuditLogs(proj.id())
        trackOutboxForRecipients([parentDirector.email()])
        verifyAll {
            totalEscalated <= 1
            totalEscalated + followUpEscalated == 1
            persisted.title() == "Concurrent Updated Title"
            persisted.moderationTier() == ModerationTier.TIER_2
            persisted.managingRegion()?.id() == parent.id()
            escalatedAudits.size() == 1
            escalatedAudits[0].actor() == null
        }
    }

    @Unroll
    def "ESCALATION AUDIT | #scenario records ESCALATED audit log with null actor and matching timestamp"() {
        given: "child/parent regions and an overdue PENDING project in '#scenario'"
        String suffix = UUID.randomUUID().toString().take(4)
        AdministrativeRegion parent = persistRegion("Audit Parent ${suffix}", null, boxPolygon(86.0, 86.0, 90.0, 90.0), 2)
        if (blankTargetName) {
            try (Connection conn = rawDataSource.connection;
                 PreparedStatement stmt = conn.prepareStatement("UPDATE administrative_regions SET name = '   ' WHERE id = ?")) {
                stmt.setObject(1, parent.id())
                stmt.executeUpdate()
            }
        }
        AdministrativeRegion child = persistRegion("Audit Child ${suffix}", parent.id(), boxPolygon(87.0, 87.0, 88.0, 88.0), 3)
        AdministrativeRegion orphan = persistRegion("Audit Orphan ${suffix}", null, boxPolygon(87.0, 87.0, 88.0, 88.0), 3)

        User parentDirector = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        dataBuilder.regionUser().asRegionDirector(parentDirector, parent).persist()

        Organization org = dataBuilder.organization().withName("Audit Esc Org ${suffix}").asPublic().unverified().persist()
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)
        AdministrativeRegion startRegion = hasParent ? child : orphan

        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(startRegion)
                .withTitle("Audit Esc Proj ${suffix}")
                .withDescription("Project testing ESCALATED audit log persistence.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        setModerationColumns(project.id(), initialTier, now.minusMinutes(2), null)

        when: "running processDueEscalations"
        int escalated = moderationService.processDueEscalations(now, 100, 20)

        then: "exactly one ESCALATED audit log is saved with null actor, expected reason, and matching createdAt"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)
        conditions.eventually {
            def rows = findAndTrackOutboxByRecipients([parentDirector.email(), globalAdmin.email()])
            assert rows.size() == 1
            assert rows.every { it.status() == NotificationStatus.SENT }
        }
        Project after = projectRepository.findById(project.id()).get()
        List<ProjectAuditLog> audits = findEscalatedAuditLogs(project.id())
        String expectedReason = expectedTarget == "TIER_2"
                ? "Escalated from ${initialTier.name()} to TIER_2 (${blankTargetName ? 'Assigned Region' : parent.name()})"
                : "Escalated from ${initialTier?.name() ?: 'UNASSIGNED'} to HQ"
        verifyAll {
            escalated == 1
            audits.size() == 1
            audits[0].action() == AuditAction.ESCALATED
            audits[0].actor() == null
            audits[0].reason() == expectedReason
            audits[0].createdAt().toInstant() == after.escalatedAt().toInstant()
        }

        where:
        scenario                     | initialTier           | hasParent | blankTargetName || expectedTarget
        "TIER_1 -> TIER_2 named"     | ModerationTier.TIER_1 | true      | false           || "TIER_2"
        "TIER_1 -> TIER_2 blank name"| ModerationTier.TIER_1 | true      | true            || "TIER_2"
        "TIER_1 -> HQ"               | ModerationTier.TIER_1 | false     | false           || "HQ"
        "TIER_2 -> HQ"               | ModerationTier.TIER_2 | true      | false           || "HQ"
        "NULL tier -> HQ"            | null                  | false     | false           || "HQ"
    }

    def "SCHEDULER | ModerationEscalationScheduler bean is active when scheduler-enabled is true and absent when false"() {
        given: "a PENDING project"
        Organization org = dataBuilder.organization().withName("Sched Esc Org ${UUID.randomUUID().toString().take(4)}").asPublic().unverified().persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        Project overdueProj = dataBuilder.project()
                .forOrg(org)
                .withTitle("Scheduler Escalate ${UUID.randomUUID().toString().take(4)}")
                .withDescription("Overdue project processed through ModerationEscalationScheduler.")
                .withStatus(ProjectStatus.PENDING)
                .persist()
        OffsetDateTime overdueDeadline = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(5).truncatedTo(ChronoUnit.SECONDS)

        expect: "disabled in default test context"
        !applicationContext.containsBean(ModerationEscalationScheduler)

        when: "starting a context with kaiju.moderation.scheduler-enabled=true and invoking scheduler with 0 and 1 overdue projects"
        boolean hasBeanWhenEnabled = false
        Project afterEmptyRun = null
        try (ApplicationContext enabledCtx = ApplicationContext.run([
                "flyway.enabled"                     : "false",
                "micronaut.security.enabled"         : "false",
                "kaiju.moderation.scheduler-enabled" : "true"
        ], "test")) {
            hasBeanWhenEnabled = enabledCtx.containsBean(ModerationEscalationScheduler)
            ModerationEscalationScheduler scheduler = enabledCtx.getBean(ModerationEscalationScheduler)
            scheduler.processDueEscalations()
            afterEmptyRun = projectRepository.findById(overdueProj.id()).get()
            setModerationColumns(overdueProj.id(), ModerationTier.TIER_2, overdueDeadline, null)
            scheduler.processDueEscalations()
        }

        then: "scheduler bean is wired, leaves non-overdue project untouched, and escalates the overdue project to HQ"
        Project updated = projectRepository.findById(overdueProj.id()).get()
        trackOutboxForRecipients([globalAdmin.email()])
        verifyAll {
            hasBeanWhenEnabled
            afterEmptyRun.moderationTier() == null
            afterEmptyRun.escalatedAt() == null
            updated.moderationTier() == ModerationTier.HQ
            updated.escalatedAt() != null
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
