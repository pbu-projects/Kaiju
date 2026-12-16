package lol.pbu.kaiju.notification

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.controller.BaseControllerSpec
import lol.pbu.kaiju.domain.AdministrativeRegion
import lol.pbu.kaiju.domain.Location
import lol.pbu.kaiju.domain.NotificationOutbox
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.domain.Shift
import lol.pbu.kaiju.domain.ShiftSignup
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.model.NotificationEventType
import lol.pbu.kaiju.model.NotificationStatus
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ProjectType
import lol.pbu.kaiju.model.ShiftSignupView
import lol.pbu.kaiju.model.SignupStatus
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.model.VerificationStatus
import lol.pbu.kaiju.repository.NotificationOutboxRepository
import lol.pbu.kaiju.repository.ShiftSignupRepository
import lol.pbu.kaiju.service.OrganizationService
import lol.pbu.kaiju.service.ProjectService
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.sql.PreparedStatement
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.CopyOnWriteArrayList

@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class LifecycleNotificationSpec extends BaseControllerSpec {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326)

    @Inject
    NotificationOutboxRepository outboxRepository

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ProjectService projectService

    @Inject
    OrganizationService organizationService

    RecordingSender recordingSender = new RecordingSender()

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return recordingSender
    }

    def setup() {
        recordingSender.sent.clear()
    }

    private Polygon squarePolygon(double minLon, double minLat, double maxLon, double maxLat) {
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

    private List<NotificationOutbox> findAndTrackOutboxByRecipients(Collection<String> recipients) {
        if (recipients.isEmpty()) {
            return []
        }
        String placeholders = recipients.collect { "?" }.join(", ")
        String sql = "SELECT id FROM notification_outbox WHERE recipient_email IN (${placeholders})"
        List<UUID> ids = []
        try (var conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            recipients.eachWithIndex { String email, int idx ->
                stmt.setString(idx + 1, email)
            }
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getObject("id", UUID))
                }
            }
        }
        ids.each { dataBuilder.trackNotificationOutbox(it) }
        return ids.collect { outboxRepository.findById(it).orElseThrow() }
    }

    def "queues and delivers organizer and sponsor signup alerts while excluding members and deleted admins"() {
        given: "an active project with org admin, org manager, org member, deleted org admin, and project sponsor"
        Organization org = dataBuilder.organization()
                .withName("Alert Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        User orgAdmin = dataBuilder.user().asStandardUser().persist()
        User orgManager = dataBuilder.user().asStandardUser().persist()
        User orgMember = dataBuilder.user().asStandardUser().persist()
        User deletedAdmin = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        User sponsor = dataBuilder.user().asStandardUser().persist()
        User deletedSponsor = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()

        dataBuilder.organizationUser().asOrgAdmin(orgAdmin, org).persist()
        dataBuilder.organizationUser().asOrgManager(orgManager, org).persist()
        dataBuilder.organizationUser().asOrgMember(orgMember, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(deletedAdmin, org).persist()

        Location location = dataBuilder.location()
                .withName("Pantry Hub")
                .withAddress("450 Oak Ave", "Denver", "CO", "80203", "US")
                .withTimezone("America/Denver")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Food Box Packing ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Help pack weekend food boxes for local families.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        assignProjectSponsor(sponsor.id(), project.id())
        assignProjectSponsor(deletedSponsor.id(), project.id())

        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(start, start.plusHours(3))
                .withCapacity(10)
                .persist()

        String guestEmail = "guest-${UUID.randomUUID().toString().take(8)}@example.com"
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "a guest books the shift"
        HttpResponse<ShiftSignupView> response = client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups", [
                        guestName : "Taylor Morgan",
                        guestEmail: guestEmail,
                        groupSize : 2
                ]),
                ShiftSignupView
        )
        dataBuilder.trackShiftSignup(response.body().id())

        then: "active organizers, sponsors, and the guest receive emails; member and deleted users do not"
        verifyAll {
            response.status == HttpStatus.CREATED
        }
        List<String> expectedAlertRecipients = [orgAdmin.email(), orgManager.email(), sponsor.email()]
        List<String> excludedRecipients = [orgMember.email(), deletedAdmin.email(), deletedSponsor.email()]

        List<NotificationOutbox> outboxRows = []
        conditions.eventually {
            assert expectedAlertRecipients.every { email -> recordingSender.sent.count { it.recipientEmail() == email } == 1 }
            assert recordingSender.sent.count { it.recipientEmail() == guestEmail } == 1
            outboxRows = findAndTrackOutboxByRecipients(expectedAlertRecipients + excludedRecipients + [guestEmail])
            def alertRows = outboxRows.findAll { it.eventType() == NotificationEventType.ORGANIZER_SIGNUP_ALERT }
            assert alertRows.size() == 3
            assert alertRows.every { it.status() == NotificationStatus.SENT }
        }

        def alertOutbox = outboxRows.findAll { it.eventType() == NotificationEventType.ORGANIZER_SIGNUP_ALERT }
        def sentAlerts = recordingSender.sent.findAll { expectedAlertRecipients.contains(it.recipientEmail()) }

        verifyAll {
            sentAlerts.size() == 3
            sentAlerts.every { it.subject().startsWith("New volunteer signup: ") }
            sentAlerts.every { it.bodyText().contains("Taylor Morgan") }
            sentAlerts.every { it.bodyText().contains(guestEmail) }
            sentAlerts.every { it.bodyText().contains("2 volunteers") }
            excludedRecipients.every { email -> recordingSender.sent.every { it.recipientEmail() != email } }
            alertOutbox*.recipientEmail() as Set == expectedAlertRecipients as Set
            alertOutbox.every { it.signupId() == response.body().id() }
            alertOutbox.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
    }

    def "queues and delivers deduplicated project cancellation notices with custom message"() {
        given: "a project with registered volunteers, a guest volunteer, a cancelled volunteer, and org staff"
        Organization org = dataBuilder.organization()
                .withName("Cancel Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        User orgAdminVolunteer = dataBuilder.user().asStandardUser().persist()
        User orgManager = dataBuilder.user().asStandardUser().persist()
        User orgMember = dataBuilder.user().asStandardUser().persist()
        User sponsor = dataBuilder.user().asStandardUser().persist()
        User registeredVolunteer = dataBuilder.user().asStandardUser().persist()
        User cancelledVolunteer = dataBuilder.user().asStandardUser().persist()
        User pastShiftVolunteer = dataBuilder.user().asStandardUser().persist()

        dataBuilder.organizationUser().asOrgAdmin(orgAdminVolunteer, org).persist()
        dataBuilder.organizationUser().asOrgManager(orgManager, org).persist()
        dataBuilder.organizationUser().asOrgMember(orgMember, org).persist()

        Location location = dataBuilder.location()
                .withName("River Trailhead")
                .withAddress("200 River Rd", "Denver", "CO", "80202", "US")
                .withTimezone("America/Denver")
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Riverbank Cleanup ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Clean trash along the riverbank trail.")
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(location)
                .persist()
        assignProjectSponsor(sponsor.id(), project.id())

        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4).truncatedTo(ChronoUnit.SECONDS)
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(start, start.plusHours(3))
                .withCapacity(20)
                .persist()

        OffsetDateTime pastStart = OffsetDateTime.now(ZoneOffset.UTC).minusDays(4).truncatedTo(ChronoUnit.SECONDS)
        Shift pastShift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withTimes(pastStart, pastStart.plusHours(3))
                .withCapacity(10)
                .persist()

        String guestEmail = "cancel-guest-${UUID.randomUUID().toString().take(8)}@example.com"
        def s1 = shiftSignupRepository.save(ShiftSignup.forUser(shift, null, orgAdminVolunteer, 1, null))
        def s2 = shiftSignupRepository.save(ShiftSignup.forUser(shift, null, registeredVolunteer, 1, null))
        def s3 = shiftSignupRepository.save(ShiftSignup.forGuest(shift, null, "Casey Guest", guestEmail, 1, null, "hash-${UUID.randomUUID()}"))
        def s4 = shiftSignupRepository.save(ShiftSignup.forUser(shift, null, cancelledVolunteer, 1, null))
        def s5 = shiftSignupRepository.save(ShiftSignup.forUser(pastShift, null, pastShiftVolunteer, 1, null))
        shiftSignupRepository.markCancelled(s4.id(), OffsetDateTime.now(ZoneOffset.UTC))
        [s1, s2, s3, s4, s5].each { dataBuilder.trackShiftSignup(it.id()) }

        User globalAdmin = dataBuilder.user().asAdmin().persist()
        String customMessage = "Canceled due to flash flood warning."
        String encodedMessage = URLEncoder.encode(customMessage, "UTF-8")
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "deleting the project with a custom cancellation message"
        MutableHttpRequest<Object> deleteReq = HttpRequest.DELETE("/projects/${project.id()}?message=${encodedMessage}")
        asGlobalAdmin(deleteReq, globalAdmin.id().toString())
        HttpResponse<Object> response = client.exchange(deleteReq)

        then: "all active volunteers, organizers, and sponsors get exactly one cancellation notice with the message"
        verifyAll {
            response.status == HttpStatus.OK
        }
        List<String> expectedRecipients = [
                orgAdminVolunteer.email(),
                orgManager.email(),
                sponsor.email(),
                registeredVolunteer.email(),
                guestEmail
        ]
        List<String> excludedRecipients = [orgMember.email(), cancelledVolunteer.email(), pastShiftVolunteer.email()]

        List<NotificationOutbox> outboxRows = []
        conditions.eventually {
            assert expectedRecipients.every { email -> recordingSender.sent.count { it.recipientEmail() == email } == 1 }
            outboxRows = findAndTrackOutboxByRecipients(expectedRecipients + excludedRecipients)
            assert outboxRows.size() == 5
            assert outboxRows.every { it.status() == NotificationStatus.SENT }
        }

        verifyAll {
            expectedRecipients.every { email -> recordingSender.sent.count { it.recipientEmail() == email } == 1 }
            excludedRecipients.every { email -> recordingSender.sent.every { it.recipientEmail() != email } }
            recordingSender.sent.findAll { expectedRecipients.contains(it.recipientEmail()) }.every {
                it.subject() == "Project cancelled: ${project.title()}" &&
                        it.bodyText().contains(customMessage) &&
                        it.bodyHtml().contains(customMessage)
            }
            outboxRows.size() == 5
            outboxRows*.recipientEmail() as Set == expectedRecipients as Set
            outboxRows.every { it.eventType() == NotificationEventType.PROJECT_CANCELLED && it.signupId() == null }
            outboxRows.every { it.status() == NotificationStatus.SENT && it.bodyText() == null && it.bodyHtml() == null }
        }
    }

    def "queues and delivers review assignment and reassignment notices to region reviewers"() {
        given: "two regions with active reviewers and a non-trusted org"
        Organization org = dataBuilder.organization()
                .withName("Review Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .unverified()
                .persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()

        AdministrativeRegion regionA = dataBuilder.region()
                .withName("Front Range ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(squarePolygon(-105.5, 39.5, -104.5, 40.2))
                .persist()
        AdministrativeRegion regionB = dataBuilder.region()
                .withName("Boulder Valley ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(squarePolygon(-105.6, 39.4, -104.4, 40.3))
                .persist()

        User agentA = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User directorA = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        User deletedReviewerA = dataBuilder.user().withRole(UserRole.REGION_AGENT)
                .withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .persist()
        User demotedReviewerA = dataBuilder.user().asStandardUser().persist()
        User agentB = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()

        dataBuilder.regionUser().asRegionAgent(agentA, regionA).persist()
        dataBuilder.regionUser().asRegionDirector(directorA, regionA).persist()
        dataBuilder.regionUser().asRegionAgent(deletedReviewerA, regionA).persist()
        dataBuilder.regionUser().asRegionAgent(demotedReviewerA, regionA).persist()
        dataBuilder.regionUser().asRegionAgent(agentB, regionB).persist()
        dataBuilder.linkOrganizationToRegion(org, regionA)

        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "creating a PENDING project assigned to regionA"
        String projectTitle = "Trailhead Shelter ${UUID.randomUUID().toString().take(8)}"
        List<Map<String, Double>> boundaryCoords = [
                [longitude: -105.1d, latitude: 39.6d],
                [longitude: -104.9d, latitude: 39.6d],
                [longitude: -104.9d, latitude: 39.8d],
                [longitude: -105.1d, latitude: 39.8d],
                [longitude: -105.1d, latitude: 39.6d]
        ]
        MutableHttpRequest<Object> createReq = HttpRequest.POST("/projects", [
                organizationId  : org.id(),
                managingRegionId: regionA.id(),
                title           : projectTitle,
                description     : "Build a shaded volunteer shelter at the north trailhead.",
                projectType     : ProjectType.STANDARD,
                status          : ProjectStatus.PENDING,
                locations       : [[
                                           name         : "North Trailhead",
                                           addressLine  : "100 Trail Way",
                                           city         : "Denver",
                                           stateProvince: "CO",
                                           postalCode   : "80202",
                                           countryCode  : "US",
                                           longitude    : -104.9903d,
                                           latitude     : 39.7392d,
                                           timezone     : "America/Denver"
                                   ]],
                boundaries      : [[
                                           name       : "Trailhead Area",
                                           coordinates: boundaryCoords
                                   ]]
        ])
        asStandardUser(createReq, submitter.id().toString())
        HttpResponse<Project> createResp = client.exchange(createReq, Project)
        Project created = createResp.body()
        dataBuilder.trackProject(created.id())
        created.locations().each { dataBuilder.trackLocation(it.id()) }
        created.boundaries().each { dataBuilder.trackBoundary(it.id()) }

        then: "regionA active reviewers receive assignment notices"
        verifyAll {
            createResp.status == HttpStatus.OK
            created.status() == ProjectStatus.PENDING
        }
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == agentA.email() } == 1
            assert recordingSender.sent.count { it.recipientEmail() == directorA.email() } == 1
            def initialOutbox = findAndTrackOutboxByRecipients([
                    agentA.email(),
                    directorA.email(),
                    deletedReviewerA.email(),
                    demotedReviewerA.email(),
                    agentB.email()
            ])
            assert initialOutbox.size() == 2
            assert initialOutbox.every { it.status() == NotificationStatus.SENT }
        }
        verifyAll {
            recordingSender.sent.every { it.recipientEmail() != deletedReviewerA.email() }
            recordingSender.sent.every { it.recipientEmail() != demotedReviewerA.email() }
            recordingSender.sent.every { it.recipientEmail() != agentB.email() }
            recordingSender.sent.findAll { it.recipientEmail() in [agentA.email(), directorA.email()] }.every {
                it.subject() == "Project review assigned: ${created.title()}" &&
                        it.bodyText().contains("assigned to ${regionA.name()} for regional review")
            }
        }

        when: "reassigning the project to regionB"
        MutableHttpRequest<Object> updateReq = HttpRequest.PUT("/projects/${created.id()}", [
                organizationId  : org.id(),
                managingRegionId: regionB.id(),
                title           : created.title(),
                description     : created.description(),
                projectType     : ProjectType.STANDARD,
                boundaries      : [[
                                           name       : "Trailhead Area",
                                           coordinates: boundaryCoords
                                   ]]
        ])
        asGlobalAdmin(updateReq, globalAdmin.id().toString())
        HttpResponse<Project> updateResp = client.exchange(updateReq, Project)
        updateResp.body().boundaries().each { dataBuilder.trackBoundary(it.id()) }

        then: "regionB reviewer receives a reassignment notice"
        verifyAll {
            updateResp.status == HttpStatus.OK
        }
        List<NotificationOutbox> allOutbox = []
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == agentB.email() } == 1
            allOutbox = findAndTrackOutboxByRecipients([
                    agentA.email(),
                    directorA.email(),
                    deletedReviewerA.email(),
                    demotedReviewerA.email(),
                    agentB.email()
            ])
            assert allOutbox.size() == 3
            assert allOutbox.every { it.status() == NotificationStatus.SENT }
        }
        def agentBMessages = recordingSender.sent.findAll { it.recipientEmail() == agentB.email() }
        verifyAll {
            agentBMessages.size() == 1
            agentBMessages[0].subject() == "Project review reassigned: ${created.title()}"
            agentBMessages[0].bodyText().contains("reassigned to ${regionB.name()} for regional review")
            allOutbox.size() == 3
            allOutbox.every { it.eventType() == NotificationEventType.REVIEW_ASSIGNED && it.status() == NotificationStatus.SENT }
        }
    }

    @Unroll
    def "queues initial review assignment notice when a draft project #scenario transitions to PENDING"() {
        given: "a DRAFT project and a region with a reviewer"
        Organization org = dataBuilder.organization()
                .withName("Draft Review Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .unverified()
                .persist()
        User submitter = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgAdmin(submitter, org).persist()
        AdministrativeRegion region = dataBuilder.region()
                .withName("Mountain Region ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(squarePolygon(-105.5, 39.5, -104.5, 40.2))
                .persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        User reviewer = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionAgent(reviewer, region).persist()

        Location location = dataBuilder.location()
                .withName("Draft Loc")
                .withAddress("10 Main St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def draftBuilder = dataBuilder.project()
                .forOrg(org)
                .atLocation(location)
                .withTitle("Draft Cleanup ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Clean up neighborhood park benches and tables.")
                .withStatus(ProjectStatus.DRAFT)
        if (hasInitialRegion) {
            draftBuilder.inRegion(region)
        }
        Project draft = draftBuilder.persist()

        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "submitting the draft project for review in the target region"
        Project submitted = projectService.updateProject(
                draft.id(),
                Project.forCreation(
                        org,
                        region,
                        draft.title(),
                        draft.description(),
                        ProjectType.STANDARD,
                        ProjectStatus.PENDING,
                        [location],
                        [],
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        []
                ),
                submitter.id()
        )

        then: "reviewer receives an initial review assignment notice rather than reassignment"
        verifyAll {
            submitted.status() == ProjectStatus.PENDING
        }
        List<NotificationOutbox> outbox = []
        conditions.eventually {
            assert recordingSender.sent.count { it.recipientEmail() == reviewer.email() } == 1
            outbox = findAndTrackOutboxByRecipients([reviewer.email()])
            assert outbox.size() == 1
            assert outbox[0].status() == NotificationStatus.SENT
        }
        def sentToReviewer = recordingSender.sent.findAll { it.recipientEmail() == reviewer.email() }
        verifyAll {
            sentToReviewer.size() == 1
            sentToReviewer[0].subject() == "Project review assigned: ${draft.title()}"
            sentToReviewer[0].bodyText().contains("assigned to ${region.name()} for regional review")
            !sentToReviewer[0].bodyText().contains("reassigned")
            outbox.size() == 1
            outbox[0].eventType() == NotificationEventType.REVIEW_ASSIGNED
            outbox[0].status() == NotificationStatus.SENT
        }

        where:
        scenario               | hasInitialRegion
        "in same region"       | true
        "with null region"     | false
    }

    @Unroll
    def "does not emit review assignment notice when changing managingRegion on a #status project"() {
        given: "a #status project in regionA and a second regionB with a reviewer"
        Organization org = dataBuilder.organization()
                .withName("NonPending Region Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .unverified()
                .persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        AdministrativeRegion regionA = dataBuilder.region()
                .withName("Alpha Region ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(squarePolygon(-105.5, 39.5, -104.5, 40.2))
                .persist()
        AdministrativeRegion regionB = dataBuilder.region()
                .withName("Beta Region ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(squarePolygon(-105.6, 39.4, -104.4, 40.3))
                .persist()
        dataBuilder.linkOrganizationToRegion(org, regionA)
        dataBuilder.linkOrganizationToRegion(org, regionB)
        User reviewerB = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionAgent(reviewerB, regionB).persist()

        Location location = dataBuilder.location()
                .withName("Park Bench")
                .withAddress("10 Main St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(regionA)
                .atLocation(location)
                .withTitle("Region Switch ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Repair benches around the park pond.")
                .withStatus(status)
                .persist()

        when: "updating the project's managingRegion without entering PENDING"
        Project updated = projectService.updateProject(
                project.id(),
                Project.forUpdate(
                        project.id(),
                        org,
                        regionB,
                        project.title(),
                        project.description(),
                        ProjectType.STANDARD,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null
                ),
                globalAdmin.id()
        )

        then: "managingRegion is updated without queuing or sending REVIEW_ASSIGNED"
        def outbox = findAndTrackOutboxByRecipients([reviewerB.email()])
        verifyAll {
            updated.status() == status
            updated.managingRegion().id() == regionB.id()
            outbox.isEmpty()
            recordingSender.sent.every { it.recipientEmail() != reviewerB.email() }
        }

        where:
        status << [ProjectStatus.DRAFT, ProjectStatus.ACTIVE]
    }

    def "rejects project deletion cancellation messages longer than 2000 characters"() {
        given: "an active project and a global admin"
        Organization org = dataBuilder.organization()
                .withName("MaxMsg Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Long Msg Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project used to validate cancellation message length.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()
        String tooLongMessage = "a" * 2001

        when: "deleting via HTTP with a message exceeding 2000 characters"
        MutableHttpRequest<Object> deleteReq = HttpRequest.DELETE("/projects/${project.id()}?message=${tooLongMessage}")
        asGlobalAdmin(deleteReq, globalAdmin.id().toString())
        client.exchange(deleteReq)

        then: "HTTP 400 Bad Request is returned"
        def httpEx = thrown(HttpClientResponseException)
        verifyAll {
            httpEx.status == HttpStatus.BAD_REQUEST
            projectService.getProjectById(project.id()).isPresent()
            recordingSender.sent.isEmpty()
        }

        when: "deleting directly via service with a message exceeding 2000 characters"
        projectService.deleteProject(project.id(), globalAdmin.id(), tooLongMessage)

        then: "HttpStatusException 400 Bad Request is thrown"
        def serviceEx = thrown(HttpStatusException)
        verifyAll {
            serviceEx.status == HttpStatus.BAD_REQUEST
            projectService.getProjectById(project.id()).isPresent()
            recordingSender.sent.isEmpty()
        }
    }

    def "queues and delivers organization endorsement update notices to org admins and managers"() {
        given: "an unverified organization with admin, manager, member, and deleted admin"
        Organization org = dataBuilder.organization()
                .withName("Endorse Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .unverified()
                .persist()
        User orgAdmin = dataBuilder.user().asStandardUser().persist()
        User orgManager = dataBuilder.user().asStandardUser().persist()
        User orgMember = dataBuilder.user().asStandardUser().persist()
        User deletedAdmin = dataBuilder.user().asStandardUser().withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC)).persist()
        User globalAdmin = dataBuilder.user().asAdmin().persist()

        dataBuilder.organizationUser().asOrgAdmin(orgAdmin, org).persist()
        dataBuilder.organizationUser().asOrgManager(orgManager, org).persist()
        dataBuilder.organizationUser().asOrgMember(orgMember, org).persist()
        dataBuilder.organizationUser().asOrgAdmin(deletedAdmin, org).persist()

        String reason = "Verified IRS determination letter."
        def conditions = new PollingConditions(timeout: 5, initialDelay: 0.05, delay: 0.05)

        when: "updating the organization's verification status"
        organizationService.updateVerificationStatus(org.id(), VerificationStatus.VERIFIED, reason, globalAdmin.id())

        then: "active org admins and managers receive endorsement update notices with the reason"
        List<String> expectedRecipients = [orgAdmin.email(), orgManager.email()]
        List<String> excludedRecipients = [orgMember.email(), deletedAdmin.email()]
        List<NotificationOutbox> outboxRows = []
        conditions.eventually {
            assert expectedRecipients.every { email -> recordingSender.sent.count { it.recipientEmail() == email } == 1 }
            outboxRows = findAndTrackOutboxByRecipients(expectedRecipients + excludedRecipients)
            assert outboxRows.size() == 2
            assert outboxRows.every { it.status() == NotificationStatus.SENT }
        }

        verifyAll {
            recordingSender.sent.findAll { expectedRecipients.contains(it.recipientEmail()) }.every {
                it.subject() == "Organization endorsement updated: ${org.name()}" &&
                        it.bodyText().contains("Previous status: Unverified") &&
                        it.bodyText().contains("New status: Verified") &&
                        it.bodyText().contains(reason) &&
                        it.bodyHtml().contains(reason)
            }
            excludedRecipients.every { email -> recordingSender.sent.every { it.recipientEmail() != email } }
            outboxRows.size() == 2
            outboxRows.every {
                it.eventType() == NotificationEventType.ORG_ENDORSEMENT_UPDATED &&
                        it.status() == NotificationStatus.SENT &&
                        it.bodyText() == null &&
                        it.bodyHtml() == null
            }
        }
    }

    static class RecordingSender implements EmailSender {
        final List<EmailMessage> sent = new CopyOnWriteArrayList<>()

        @Override
        void send(EmailMessage message) {
            sent.add(message)
        }
    }
}
