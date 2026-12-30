package lol.pbu.kaiju.shift

import io.micronaut.data.jdbc.runtime.JdbcOperations
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Pageable.Cursor
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.validation.ValidationException
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectRepository
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.security.AuthorizationService
import lol.pbu.kaiju.security.PermissionQueryRepository
import lol.pbu.kaiju.tag.Tag
import lol.pbu.kaiju.tag.TagRepository
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.GeometryFactory
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@MicronautTest(transactional = false)
class DefaultShiftServiceSpec extends BaseControllerSpec {

    @Inject
    ShiftService shiftService

    @Inject
    ShiftRepository shiftRepository

    @Inject
    ShiftSlotRepository shiftSlotRepository

    @Inject
    ProjectRepository projectRepository

    @Inject
    LocationRepository locationRepository

    @Inject
    TagRepository tagRepository

    @Inject
    AuthorizationService authorizationService

    private Map createShiftTestContext() {
        def admin = dataBuilder.user().asAdmin().persist()
        def standardUser = dataBuilder.user().asStandardUser().persist()
        def org = dataBuilder.organization().withName("Shift Edge Org").asPublic().verified().persist()
        def allowedLoc = dataBuilder.location()
                .withName("Allowed Loc")
                .withAddress("123 Main", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def otherLoc = dataBuilder.location()
                .withName("Other Loc")
                .withAddress("456 Main", "Denver", "CO", "80202", "US")
                .atPoint(-104.9803, 39.7492)
                .persist()

        def activeProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Active Shift Project")
                .withDescription("Description long enough")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .atLocation(allowedLoc)
                .persist()
        def virtualProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Virtual Shift Project")
                .withDescription("Description long enough")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def draftProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Draft Shift Project")
                .withDescription("Description long enough")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.DRAFT)
                .persist()
        def rejectedProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Rejected Shift Project")
                .withDescription("Description long enough")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.REJECTED)
                .persist()
        def deletedProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Deleted Shift Project")
                .withDescription("Description long enough")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .deleted(admin)
                .persist()

        [
                admin          : admin,
                standardUser   : standardUser,
                org            : org,
                allowedLoc     : allowedLoc,
                otherLoc       : otherLoc,
                activeProject  : activeProject,
                virtualProject : virtualProject,
                draftProject   : draftProject,
                rejectedProject: rejectedProject,
                deletedProject : deletedProject
        ]
    }

    private Map createMockShiftHarness() {
        ShiftRepository mockShiftRepo = Mock(ShiftRepository)
        ShiftSlotRepository mockShiftSlotRepo = Mock(ShiftSlotRepository)
        ProjectRepository mockProjectRepo = Mock(ProjectRepository)
        LocationRepository mockLocationRepo = Mock(LocationRepository)
        TagRepository mockTagRepo = Mock(TagRepository)
        UserRepository mockUserRepo = Mock(UserRepository)
        AuthorizationService unitAuth = new AuthorizationService(
                Mock(PermissionQueryRepository),
                mockUserRepo,
                mockLocationRepo,
                Mock(BoundaryRepository),
                new GeometryFactory()
        )
        DefaultShiftService unitService = new DefaultShiftService(
                mockShiftRepo,
                mockShiftSlotRepo,
                mockProjectRepo,
                mockLocationRepo,
                mockTagRepo,
                unitAuth,
                Mock(JdbcOperations)
        )

        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        UUID allowedLocId = UUID.randomUUID()
        UUID foreignLocId = UUID.randomUUID()
        UUID shiftId = UUID.randomUUID()

        User admin = new User(actorId, "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        Organization org = new Organization(UUID.randomUUID(), "Org", null, null, null, true, VerificationStatus.VERIFIED, null, [])
        Location allowedLoc = new Location(allowedLocId, "Allowed", "123 St", "Denver", "CO", "80202", "US", null, "America/Denver")
        Location foreignLoc = new Location(foreignLocId, "Foreign", "456 St", "Denver", "CO", "80202", "US", null, "America/Denver")
        Project projectWithLocations = new Project(
                projectId, org, null, "Proj", "Desc", ProjectType.STANDARD, ProjectStatus.ACTIVE,
                OffsetDateTime.now(ZoneOffset.UTC), null, null, [allowedLoc], []
        )

        mockUserRepo.findById(actorId) >> Optional.of(admin)
        mockProjectRepo.findById(projectId) >> Optional.of(projectWithLocations)
        mockLocationRepo.findById(allowedLocId) >> Optional.of(allowedLoc)
        mockShiftRepo.save(_ as Shift) >> { Shift s -> s.withId(shiftId) }

        [
                unitService         : unitService,
                mockShiftRepo       : mockShiftRepo,
                mockShiftSlotRepo   : mockShiftSlotRepo,
                mockProjectRepo     : mockProjectRepo,
                actorId             : actorId,
                shiftId             : shiftId,
                allowedLoc          : allowedLoc,
                foreignLoc          : foreignLoc,
                projectWithLocations: projectWithLocations
        ]
    }

    @Unroll
    def "createShift fails with #expectedStatus when #scenario"() {
        given: "test users, projects, and locations"
        def ctx = createShiftTestContext()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime end = start.plusHours(2)

        UUID actorId = asStandardUser ? ctx.standardUser.id() : ctx.admin.id()
        Project project = switch (projectCase) {
            case "null" -> null
            case "unsaved" -> Project.forCreation(ctx.org, null, "Unsaved", "Desc", ProjectType.STANDARD, ProjectStatus.ACTIVE, [], [])
            case "missing" -> Project.forId(UUID.randomUUID())
            case "deleted" -> ctx.deletedProject
            case "rejected" -> ctx.rejectedProject
            case "virtual" -> ctx.virtualProject
            default -> ctx.activeProject
        }
        Location location = switch (locationCase) {
            case "unsaved" -> Location.forCreation("Unsaved", "123 St", "Denver", "CO", "80202", "US", null)
            case "other" -> ctx.otherLoc
            case "allowed" -> ctx.allowedLoc
            case "missing" -> Location.forId(UUID.randomUUID())
            default -> null
        }
        OffsetDateTime shiftStart = swapTimes ? end : start
        OffsetDateTime shiftEnd = swapTimes ? start : end

        when: "creating the invalid shift"
        shiftService.createShift(new Shift(null, project, virtualFlag, location, shiftStart, shiftEnd, []), actorId)

        then: "the expected HTTP error is thrown"
        HttpStatusException ex = thrown()
        ex.status == expectedStatus

        where:
        scenario                                    | projectCase | asStandardUser | virtualFlag | locationCase | swapTimes || expectedStatus
        "project is null"                           | "null"      | false          | true        | "none"       | false     || HttpStatus.BAD_REQUEST
        "project is unsaved with null ID"           | "unsaved"   | false          | true        | "none"       | false     || HttpStatus.BAD_REQUEST
        "project is missing as admin"               | "missing"   | false          | true        | "none"       | false     || HttpStatus.NOT_FOUND
        "project is missing as standard user"       | "missing"   | true           | true        | "none"       | false     || HttpStatus.FORBIDDEN
        "project is soft-deleted"                   | "deleted"   | false          | true        | "none"       | false     || HttpStatus.NOT_FOUND
        "project is in REJECTED status"             | "rejected"  | false          | true        | "none"       | false     || HttpStatus.BAD_REQUEST
        "start time is after end time"              | "active"    | false          | true        | "none"       | true      || HttpStatus.BAD_REQUEST
        "location is unsaved with null ID"          | "active"    | false          | false       | "unsaved"    | false     || HttpStatus.BAD_REQUEST
        "location does not belong to the project"            | "active"    | false          | false       | "other"      | false     || HttpStatus.BAD_REQUEST
        "location ID is missing on virtual project"          | "virtual"   | false          | false       | "missing"    | false     || HttpStatus.BAD_REQUEST
        "persisted location is passed for virtual project"   | "virtual"   | false          | false       | "allowed"    | false     || HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "createShift persists #scenario"() {
        given: "an admin user, active projects, location, and tag"
        def ctx = createShiftTestContext()
        def tag = dataBuilder.tag().withName("edge-tag-${UUID.randomUUID().toString().take(8)}").persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime end = start.plusHours(2)

        Project project = virtualFlag ? ctx.virtualProject : ctx.activeProject
        Location location = virtualFlag ? null : ctx.allowedLoc
        List<Tag> tags = switch (tagCase) {
            case "unsaved" -> [new Tag(null, "Unsaved Tag")]
            case "persisted" -> [tag]
            default -> null
        }

        when: "creating the shift"
        Shift created = track(shiftService.createShift(
                new Shift(null, project, virtualFlag, location, start, end, tags),
                ctx.admin.id()
        ))

        then: "the shift is saved with an ID"
        created.id() != null

        where:
        scenario                               | virtualFlag | tagCase
        "a physical shift with unsaved tags"   | false       | "unsaved"
        "a virtual shift with null tags"       | true        | "null"
        "a physical shift with persisted tags" | false       | "persisted"
    }

    private Shift createSavedShiftForQuery() {
        def ctx = createShiftTestContext()
        def tag = dataBuilder.tag().withName("query-tag-${UUID.randomUUID().toString().take(8)}").persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime end = start.plusHours(2)
        return track(shiftService.createShift(
                new Shift(null, ctx.activeProject, false, ctx.allowedLoc, start, end, [tag]),
                ctx.admin.id()
        ))
    }

    def "lists all shifts including a newly saved shift"() {
        given: "a saved shift"
        createSavedShiftForQuery()

        when: "querying all shifts"
        def allPage = shiftService.getShifts(CursoredPageable.from(20, Sort.UNSORTED))

        then: "the page contains shifts"
        !allPage.content.isEmpty()
    }

    def "lists active shifts including a newly saved shift"() {
        given: "a saved shift"
        createSavedShiftForQuery()

        when: "querying active shifts"
        def activePage = shiftService.getActiveShifts(CursoredPageable.from(20, Sort.UNSORTED))

        then: "the page contains active shifts"
        !activePage.content.isEmpty()
    }

    def "finds a saved shift by its ID"() {
        given: "a saved shift"
        Shift saved = createSavedShiftForQuery()

        when: "querying the shift by ID"
        def foundShift = shiftService.getShiftById(saved.id())

        then: "the saved shift is returned"
        verifyAll {
            foundShift.isPresent()
            foundShift.get().id() == saved.id()
        }
    }

    def "updateShift throws NOT_FOUND when the shift does not exist"() {
        given: "an admin user and a shift payload"
        def ctx = createShiftTestContext()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        Shift payload = new Shift(null, ctx.virtualProject, true, null, start, start.plusHours(2), [])

        when: "updating a non-existent shift"
        shiftService.updateShift(UUID.randomUUID(), payload, ctx.admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "deleteShift throws NOT_FOUND when the shift does not exist"() {
        given: "an admin user"
        def admin = dataBuilder.user().asAdmin().persist()

        when: "deleting a non-existent shift"
        shiftService.deleteShift(UUID.randomUUID(), admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "createShift accepts project.locations() without extra location checks when #scenario"() {
        given: "a DefaultShiftService with mocked repositories and a project containing allowedLoc"
        def h = createMockShiftHarness()
        OffsetDateTime startTime = includeStart ? OffsetDateTime.now(ZoneOffset.UTC).plusDays(1) : null

        when: "creating a shift with a location in project.locations()"
        Shift created = h.unitService.createShift(
                new Shift(null, h.projectWithLocations, false, h.allowedLoc, startTime, null, []),
                h.actorId
        )

        then: "shift is saved without calling hasAnyProjectLocation"
        created.id() == h.shiftId
        0 * h.mockProjectRepo.hasAnyProjectLocation(_)

        where:
        scenario                              | includeStart
        "startTime and endTime are both null" | false
        "startTime is set and endTime is null"| true
    }

    def "createShift rejects a location not in project.locations()"() {
        given: "a DefaultShiftService with mocked repositories and a project containing allowedLoc"
        def h = createMockShiftHarness()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)

        when: "creating a shift with a foreign location"
        h.unitService.createShift(
                new Shift(null, h.projectWithLocations, false, h.foreignLoc, start, start.plusHours(1), []),
                h.actorId
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST
    }

    def "deleteShift throws NOT_FOUND when removeById deletes zero rows"() {
        given: "a DefaultShiftService with mocked repositories where shift exists but removeById returns 0"
        def h = createMockShiftHarness()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        Shift existing = new Shift(h.shiftId, h.projectWithLocations, true, null, start, start.plusHours(1), [])
        h.mockShiftRepo.findById(h.shiftId) >> Optional.of(existing)
        h.mockShiftRepo.removeById(h.shiftId) >> 0L

        when: "deleting the shift"
        h.unitService.deleteShift(h.shiftId, h.actorId)

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "createShift throws NOT_FOUND when any requested tag ID does not exist"() {
        given: "an active virtual project and a non-existent tag ID"
        def ctx = createShiftTestContext()
        def validTag = dataBuilder.tag().withName("valid-tag-${UUID.randomUUID().toString().take(8)}").persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime end = start.plusHours(2)
        List<Tag> requestedTags = [Tag.forId(validTag.id()), Tag.forId(UUID.randomUUID())]

        when: "creating a shift with a missing tag ID"
        shiftService.createShift(
                new Shift(null, ctx.virtualProject, true, null, start, end, requestedTags),
                ctx.admin.id()
        )

        then: "NOT_FOUND is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.NOT_FOUND
    }

    def "createShift and updateShift persist and update capacity including unlimited null"() {
        given: "an active virtual project"
        def ctx = createShiftTestContext()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)
        OffsetDateTime end = start.plusHours(2)

        when: "creating a shift with capacity 12"
        Shift created = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 12, []),
                ctx.admin.id()
        ))

        then: "capacity is persisted"
        verifyAll(created) {
            id() != null
            capacity() == 12
        }

        when: "updating the shift to unlimited (null) capacity"
        Shift updated = shiftService.updateShift(
                created.id(),
                Shift.forSubmission(created.id(), null, true, null, start.plusHours(1), end.plusHours(1), null, []),
                ctx.admin.id()
        )

        then: "capacity is cleared to null"
        verifyAll(updated) {
            capacity() == null
            shiftRepository.findById(created.id()).orElseThrow().capacity() == null
        }
    }

    @Unroll
    def "Shift.forSubmission rejects invalid capacity #invalidCapacity for #operation with ValidationException"() {
        given: "an active virtual project and shift times"
        def ctx = createShiftTestContext()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2)

        when: "building and submitting a shift with invalid capacity"
        Shift payload = Shift.forSubmission(
                operation == "updateShift" ? UUID.randomUUID() : null,
                operation == "updateShift" ? null : ctx.virtualProject,
                true,
                null,
                start,
                start.plusHours(2),
                invalidCapacity,
                []
        )
        if (operation == "updateShift") {
            shiftService.updateShift(payload.id(), payload, ctx.admin.id())
        } else {
            shiftService.createShift(payload, ctx.admin.id())
        }

        then: "ValidationException is thrown by the Shift invariant"
        ValidationException ex = thrown()
        ex.message == "Shift capacity must be at least 1."

        where:
        [operation, invalidCapacity] << [["createShift", "updateShift"], [0, -5]].combinations()
    }

    def "getActiveShiftViews filters by projectId and computes remainingSpots in one batch"() {
        given: "two active projects with shifts and signups in mixed statuses"
        def ctx = createShiftTestContext()
        def volunteer1 = dataBuilder.user().asStandardUser().persist()
        def volunteer2 = dataBuilder.user().asStandardUser().persist()
        def volunteer3 = dataBuilder.user().asStandardUser().persist()
        def volunteer4 = dataBuilder.user().asStandardUser().persist()

        def limitedShift = dataBuilder.shift().forProject(ctx.activeProject).atLocation(ctx.allowedLoc).withCapacity(3).persist()
        def fullShift = dataBuilder.shift().forProject(ctx.activeProject).atLocation(ctx.allowedLoc).withCapacity(1).persist()
        def unlimitedShift = dataBuilder.shift().forProject(ctx.activeProject).atLocation(ctx.allowedLoc).withCapacity(null).persist()
        def otherProjectShift = dataBuilder.shift().forProject(ctx.virtualProject).asVirtual().withCapacity(5).persist()

        dataBuilder.addShiftSignup(limitedShift, volunteer1, "REGISTERED")
        dataBuilder.addShiftSignup(limitedShift, volunteer2, "ATTENDED")
        dataBuilder.addShiftSignup(limitedShift, volunteer3, "CANCELLED")
        dataBuilder.addShiftSignup(limitedShift, volunteer4, "NO_SHOW")

        dataBuilder.addShiftSignup(fullShift, volunteer1, "REGISTERED")
        dataBuilder.addShiftSignup(fullShift, volunteer2, "ATTENDED")

        when: "fetching active shift views filtered by activeProject"
        def page = shiftService.getActiveShiftViews(ctx.activeProject.id(), CursoredPageable.from(20, Sort.UNSORTED))
        Map<UUID, ShiftView> byId = page.content.collectEntries { [(it.id()): it] }

        then: "only shifts for activeProject are returned with accurate remainingSpots"
        verifyAll {
            byId.size() == 3
            !byId.containsKey(otherProjectShift.id())
            byId[limitedShift.id()].capacity() == 3
            byId[limitedShift.id()].remainingSpots() == 1
            byId[fullShift.id()].capacity() == 1
            byId[fullShift.id()].remainingSpots() == 0
            byId[unlimitedShift.id()].capacity() == null
            byId[unlimitedShift.id()].remainingSpots() == null
        }
    }

    def "toShiftViews batches signup count, tag, and slot lookups once and skips empty queries"() {
        given: "a DefaultShiftService with mocked repository"
        def h = createMockShiftHarness()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        Shift s1 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(1), 5, [])
        Shift s2 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(2), 2, [])
        Shift s3 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(3), null, [])
        UUID tagId = UUID.randomUUID()
        ShiftSlot s1Slot = new ShiftSlot(UUID.randomUUID(), s1, "Morning", start, start.plusMinutes(30), 3, ContributionType.IN_PERSON)
        def pageWithCapacity = CursoredPage.of(
                [s1, s2, s3],
                CursoredPageable.from(10, Sort.UNSORTED),
                [s1, s2, s3].collect { Cursor.of(it.id()) },
                3L
        )
        def pageUnlimitedOnly = CursoredPage.of(
                [s3],
                CursoredPageable.from(10, Sort.UNSORTED),
                [Cursor.of(s3.id())],
                1L
        )
        def emptyPage = CursoredPage.of(
                [],
                CursoredPageable.from(10, Sort.UNSORTED),
                [],
                0L
        )

        when: "enriching a page containing shifts with capacity, tags, and slots"
        def views = h.unitService.toShiftViews(pageWithCapacity)

        then: "countActiveSignupsByShiftIds, findTagsByShiftIds, and slot batch queries are each called once"
        1 * h.mockShiftRepo.countActiveSignupsByShiftIds([s1.id(), s2.id()]) >> [new ShiftSignupCount(s1.id(), 2L)]
        1 * h.mockShiftRepo.findTagsByShiftIds([s1.id(), s2.id(), s3.id()]) >> [new ShiftTagRow(s1.id(), tagId, "Outdoor")]
        1 * h.mockShiftSlotRepo.findByShiftIdInOrderByStartTimeAscAndIdAsc([s1.id(), s2.id(), s3.id()]) >> [s1Slot]
        1 * h.mockShiftSlotRepo.countActiveSignupsBySlotIds([s1Slot.id()]) >> [new ShiftSlotSignupCount(s1Slot.id(), 1L)]
        verifyAll(views.content) {
            size() == 3
            get(0).remainingSpots() == 3
            get(0).tags()*.id() == [tagId]
            get(0).tags()*.name() == ["Outdoor"]
            get(0).slots().size() == 1
            get(0).slots()[0].id() == s1Slot.id()
            get(0).slots()[0].remainingSpots() == 2
            get(1).remainingSpots() == 2
            get(1).tags().isEmpty()
            get(1).slots().isEmpty()
            get(2).remainingSpots() == null
            get(2).tags().isEmpty()
            get(2).slots().isEmpty()
        }

        when: "enriching a page with only unlimited-capacity shifts"
        def unlimitedViews = h.unitService.toShiftViews(pageUnlimitedOnly)

        then: "no signup count query is issued while tag and slot batch lookups run once"
        0 * h.mockShiftRepo.countActiveSignupsByShiftIds(_)
        1 * h.mockShiftRepo.findTagsByShiftIds([s3.id()]) >> []
        1 * h.mockShiftSlotRepo.findByShiftIdInOrderByStartTimeAscAndIdAsc([s3.id()]) >> []
        0 * h.mockShiftSlotRepo.countActiveSignupsBySlotIds(_)
        unlimitedViews.content[0].remainingSpots() == null

        when: "enriching an empty page"
        def emptyViews = h.unitService.toShiftViews(emptyPage)

        then: "none of the batch queries are issued"
        0 * h.mockShiftRepo.countActiveSignupsByShiftIds(_)
        0 * h.mockShiftRepo.findTagsByShiftIds(_)
        0 * h.mockShiftSlotRepo.findByShiftIdInOrderByStartTimeAscAndIdAsc(_)
        0 * h.mockShiftSlotRepo.countActiveSignupsBySlotIds(_)
        emptyViews.content.isEmpty()

        when: "enriching a list of shifts directly and an empty list"
        def listViews = h.unitService.toShiftViews([s1, s3])
        def emptyListViews = h.unitService.toShiftViews([])

        then: "batch queries run once for the non-empty list and are skipped for empty list"
        1 * h.mockShiftRepo.countActiveSignupsByShiftIds([s1.id()]) >> [new ShiftSignupCount(s1.id(), 1L)]
        1 * h.mockShiftRepo.findTagsByShiftIds([s1.id(), s3.id()]) >> []
        1 * h.mockShiftSlotRepo.findByShiftIdInOrderByStartTimeAscAndIdAsc([s1.id(), s3.id()]) >> []
        verifyAll {
            listViews.size() == 2
            listViews[0].remainingSpots() == 4
            listViews[1].remainingSpots() == null
            emptyListViews.isEmpty()
        }
    }

    private List<Map> createOrgShifts(List<Map> specs) {
        return specs.collect { Map spec ->
            def orgBuilder = dataBuilder.organization()
                    .withName("${spec.label} Shift Org ${UUID.randomUUID().toString().take(6)}")
            if (spec.restrictedMode) {
                orgBuilder.withRestrictedMode(spec.restrictedMode as String)
            } else {
                orgBuilder.asPublic().verified()
                if (spec.expiresAt) {
                    orgBuilder.withVerificationExpiresAt(spec.expiresAt as OffsetDateTime)
                }
            }
            def org = orgBuilder.persist()
            def proj = dataBuilder.project().forOrg(org).withStatus(ProjectStatus.ACTIVE).persist()
            def shift = dataBuilder.shift()
                    .forProject(proj)
                    .asVirtual()
                    .withStartTime(spec.startTime as OffsetDateTime)
                    .persist()
            [org: org, project: proj, shift: shift]
        }
    }

    def "getActiveShifts and getActiveShiftViews support sorting by startTime and exclude unverified or expired orgs"() {
        given: "active projects under public verified, future-verified, expired-verified, unverified, and private orgs"
        def now = OffsetDateTime.now(ZoneOffset.UTC)
        def (visible, future, expired, unverified, priv) = createOrgShifts([
                [label: "Verified", startTime: now.plusDays(1)],
                [label: "Future Verified", expiresAt: now.plusDays(3), startTime: now.plusDays(2)],
                [label: "Expired", restrictedMode: "expired", startTime: now.plusDays(1)],
                [label: "Unverified", restrictedMode: "UNVERIFIED", startTime: now.plusDays(1)],
                [label: "Private", restrictedMode: "private", startTime: now.plusDays(1)]
        ])

        when: "draining getActiveShifts sorted by startTime and querying getActiveShiftViews by project"
        Set<UUID> activeIds = [] as LinkedHashSet
        def pageable = CursoredPageable.from(50, Sort.of(Sort.Order.asc("startTime"), Sort.Order.asc("id")))
        while (pageable != null) {
            def page = shiftService.getActiveShifts(pageable)
            activeIds.addAll(page.content*.id())
            pageable = page.hasNext() ? page.nextPageable() : null
        }
        def expiredViews = shiftService.getActiveShiftViews(expired.project.id() as UUID, CursoredPageable.from(10, Sort.of(Sort.Order.asc("startTime"))))

        then: "only non-expired public verified org shifts are returned"
        verifyAll {
            activeIds.contains(visible.shift.id())
            activeIds.contains(future.shift.id())
            !activeIds.contains(expired.shift.id())
            !activeIds.contains(unverified.shift.id())
            !activeIds.contains(priv.shift.id())
            expiredViews.isEmpty()
        }
    }

    def "getActiveShifts short-circuits empty pages and aligns cursors when a shift disappears before hydration"() {
        given: "a mocked ShiftRepository returning an empty page and then a 2-row page with 1 missing shift"
        def h = createMockShiftHarness()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        Shift s1 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(1), 4, [])
        UUID missingId = UUID.randomUUID()
        def row1 = new ShiftPageRow(s1.id(), true, start, start.plusHours(1), 4)
        def row2 = new ShiftPageRow(missingId, true, start, start.plusHours(2), 2)
        def pageable = CursoredPageable.from(10, Sort.of(Sort.Order.asc("id")))
        def emptyRowPage = CursoredPage.of([], pageable, [], 0L)
        def twoRowPage = CursoredPage.of([row1, row2], pageable, [Cursor.of(s1.id()), Cursor.of(missingId)], 2L)

        when: "calling getActiveShifts on an empty page"
        def emptyResult = h.unitService.getActiveShifts(pageable)

        then: "findByIdIn is skipped"
        1 * h.mockShiftRepo.findByIdIsNotNull(pageable) >> emptyRowPage
        0 * h.mockShiftRepo.findByIdIn(_)
        emptyResult.isEmpty()

        when: "calling getActiveShifts when one row is deleted before hydration"
        def hydratedResult = h.unitService.getActiveShifts(pageable)

        then: "hydrated content and cursors stay aligned"
        1 * h.mockShiftRepo.findByIdIsNotNull(pageable) >> twoRowPage
        1 * h.mockShiftRepo.findByIdIn([s1.id(), missingId]) >> [s1]
        verifyAll(hydratedResult) {
            content*.id() == [s1.id()]
            cursors.size() == 1
            totalSize == 2L
        }
    }

    def "createShiftSlot, updateShiftSlot, getShiftSlots, and deleteShiftSlot manage slots within parent window"() {
        given: "an active virtual shift with two-hour window and mixed volunteer signups"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, null, []),
                ctx.admin.id()
        ))
        def volunteer1 = dataBuilder.user().asStandardUser().persist()
        def volunteer2 = dataBuilder.user().asStandardUser().persist()
        def volunteer3 = dataBuilder.user().asStandardUser().persist()

        when: "creating an afternoon slot and an earlier inclusive-boundary morning slot"
        def afternoonSlot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Afternoon Intake", start.plusHours(1), end, null, ContributionType.REMOTE),
                ctx.admin.id()
        ))
        def morningSlot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Morning Intake", start, start.plusMinutes(45), 3, ContributionType.IN_PERSON),
                ctx.admin.id()
        ))

        and: "adding active and cancelled signups on the morning slot"
        dataBuilder.addShiftSignup(shift, volunteer1, "REGISTERED", morningSlot.id())
        dataBuilder.addShiftSignup(shift, volunteer2, "ATTENDED", morningSlot.id())
        dataBuilder.addShiftSignup(shift, volunteer3, "CANCELLED", morningSlot.id())

        and: "fetching slots and ShiftView for the unlimited-capacity shift"
        def orderedSlots = shiftService.getShiftSlots(shift.id())
        def shiftView = shiftService.toShiftView(shift)

        then: "slots are returned ordered by startTime with accurate remainingSpots"
        verifyAll {
            afternoonSlot.remainingSpots() == null
            morningSlot.remainingSpots() == 3
            orderedSlots.size() == 2
            orderedSlots[0].id() == morningSlot.id()
            orderedSlots[0].title() == "Morning Intake"
            orderedSlots[0].capacity() == 3
            orderedSlots[0].remainingSpots() == 1
            orderedSlots[0].contributionType() == ContributionType.IN_PERSON
            orderedSlots[1].id() == afternoonSlot.id()
            orderedSlots[1].capacity() == null
            orderedSlots[1].remainingSpots() == null
            orderedSlots[1].contributionType() == ContributionType.REMOTE
            shiftView.slots() == orderedSlots
        }

        when: "updating the afternoon slot and then deleting it"
        def updated = shiftService.updateShiftSlot(
                shift.id(),
                afternoonSlot.id(),
                ShiftSlot.forCreation("Late Intake", start.plusHours(1), end, 4, ContributionType.SKILL_BASED),
                ctx.admin.id()
        )
        shiftService.deleteShiftSlot(shift.id(), afternoonSlot.id(), ctx.admin.id())

        then: "update persists changes and delete removes the slot"
        verifyAll {
            updated.title() == "Late Intake"
            updated.capacity() == 4
            updated.remainingSpots() == 4
            updated.contributionType() == ContributionType.SKILL_BASED
            shiftService.getShiftSlots(shift.id())*.id() == [morningSlot.id()]
        }
    }

    @Unroll
    def "slot window validation rejects #scenario with BAD_REQUEST"() {
        given: "an active shift with a 2-hour window"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []),
                ctx.admin.id()
        ))
        def existingSlot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Valid Slot", start, start.plusHours(1), 2, null),
                ctx.admin.id()
        ))
        def candidate = ShiftSlot.forCreation(
                "Out of Bounds",
                start.plusMinutes(startOffsetMinutes),
                start.plusMinutes(endOffsetMinutes),
                2,
                null
        )

        when: "creating or updating a slot outside the shift window"
        if (operation == "update") {
            shiftService.updateShiftSlot(shift.id(), existingSlot.id(), candidate, ctx.admin.id())
        } else {
            shiftService.createShiftSlot(shift.id(), candidate, ctx.admin.id())
        }

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario                     | operation | startOffsetMinutes | endOffsetMinutes
        "create starts before shift" | "create"  | -15                | 30
        "create ends after shift"    | "create"  | 60                 | 135
        "update starts before shift" | "update"  | -5                 | 60
        "update ends after shift"    | "update"  | 30                 | 125
    }

    def "updateShiftSlot and deleteShiftSlot throw NOT_FOUND when slot belongs to a different shift"() {
        given: "two shifts and a slot on the first shift"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def shift1 = track(shiftService.createShift(Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []), ctx.admin.id()))
        def shift2 = track(shiftService.createShift(Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []), ctx.admin.id()))
        def slotOnShift1 = track(shiftService.createShiftSlot(shift1.id(), ShiftSlot.forCreation("Slot 1", start, start.plusHours(1), 2, null), ctx.admin.id()))

        when: "updating the slot under shift2"
        shiftService.updateShiftSlot(shift2.id(), slotOnShift1.id(), ShiftSlot.forCreation("Edited", start, start.plusHours(1), 2, null), ctx.admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException updateEx = thrown()
        updateEx.status == HttpStatus.NOT_FOUND

        when: "deleting the slot under shift2"
        shiftService.deleteShiftSlot(shift2.id(), slotOnShift1.id(), ctx.admin.id())

        then: "NOT_FOUND is thrown"
        HttpStatusException deleteEx = thrown()
        deleteEx.status == HttpStatus.NOT_FOUND
    }

    def "updateShift rejects narrowed window when existing slots fall outside and succeeds when they fit"() {
        given: "an active shift with an existing slot from hour 1 to hour 2"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(4)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []),
                ctx.admin.id()
        ))
        track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Mid Window", start.plusHours(1), start.plusHours(2), 3, null),
                ctx.admin.id()
        ))

        when: "narrowing shift start past the slot start"
        shiftService.updateShift(
                shift.id(),
                Shift.forSubmission(shift.id(), null, true, null, start.plusMinutes(90), end, 5, []),
                ctx.admin.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException startEx = thrown()
        startEx.status == HttpStatus.BAD_REQUEST

        when: "narrowing shift end before the slot end"
        shiftService.updateShift(
                shift.id(),
                Shift.forSubmission(shift.id(), null, true, null, start, start.plusMinutes(90), 5, []),
                ctx.admin.id()
        )

        then: "BAD_REQUEST is thrown"
        HttpStatusException endEx = thrown()
        endEx.status == HttpStatus.BAD_REQUEST

        when: "narrowing the shift window so the existing slot still fits"
        def narrowed = shiftService.updateShift(
                shift.id(),
                Shift.forSubmission(shift.id(), null, true, null, start.plusHours(1), start.plusHours(2), 5, []),
                ctx.admin.id()
        )

        then: "update succeeds"
        verifyAll(narrowed) {
            startTime().toInstant() == start.plusHours(1).toInstant()
            endTime().toInstant() == start.plusHours(2).toInstant()
        }
    }

    def "countActiveSignupsBySlotIds excludes signups from soft-deleted users"() {
        given: "a shift slot with capacity 4 and active signups from one active user and one soft-deleted user"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []),
                ctx.admin.id()
        ))
        def slot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Intake", start, start.plusHours(1), 4, null),
                ctx.admin.id()
        ))
        def activeVolunteer = dataBuilder.user().asStandardUser().persist()
        def deletedVolunteer = dataBuilder.user()
                .asStandardUser()
                .withDeletedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .persist()
        dataBuilder.addShiftSignup(shift, activeVolunteer, "REGISTERED", slot.id())
        dataBuilder.addShiftSignup(shift, deletedVolunteer, "ATTENDED", slot.id())

        when: "counting active signups and loading slot views"
        def counts = shiftSlotRepository.countActiveSignupsBySlotIds([slot.id()])
        def views = shiftService.getShiftSlots(shift.id())

        then: "only the active user's signup is counted"
        verifyAll {
            counts.size() == 1
            counts[0].slotId() == slot.id()
            counts[0].count() == 1L
            views.size() == 1
            views[0].remainingSpots() == 3
        }
    }

    def "deleteShiftSlot throws CONFLICT when active signups exist and succeeds when only cancelled signups exist"() {
        given: "a shift slot with a cancelled signup and another slot with an active signup"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(3)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []),
                ctx.admin.id()
        ))
        def activeSlot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Active Slot", start, start.plusHours(1), 3, null),
                ctx.admin.id()
        ))
        def cancelledSlot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Cancelled Slot", start.plusHours(1), start.plusHours(2), 3, null),
                ctx.admin.id()
        ))
        def v1 = dataBuilder.user().asStandardUser().persist()
        def v2 = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(shift, v1, "REGISTERED", activeSlot.id())
        dataBuilder.addShiftSignup(shift, v2, "CANCELLED", cancelledSlot.id())

        when: "deleting the slot with an active signup"
        shiftService.deleteShiftSlot(shift.id(), activeSlot.id(), ctx.admin.id())

        then: "CONFLICT is thrown and the slot remains"
        HttpStatusException conflictEx = thrown()
        conflictEx.status == HttpStatus.CONFLICT
        shiftSlotRepository.findById(activeSlot.id()).isPresent()

        when: "deleting the slot with only a cancelled signup"
        shiftService.deleteShiftSlot(shift.id(), cancelledSlot.id(), ctx.admin.id())

        then: "the slot is deleted"
        !shiftSlotRepository.findById(cancelledSlot.id()).isPresent()
    }

    @Unroll
    def "shift and slot CRUD succeeds on #status project"() {
        given: "a project in #status status"
        def ctx = createShiftTestContext()
        def project = dataBuilder.project()
                .forOrg(ctx.org as Organization)
                .withTitle("${status} Shift Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Description long enough for project validation")
                .withType(ProjectType.STANDARD)
                .withStatus(status)
                .persist()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(3)

        when: "creating and updating a shift and its slot on the #status project"
        def createdShift = track(shiftService.createShift(
                Shift.forSubmission(null, project, true, null, start, end, 5, []),
                ctx.admin.id()
        ))
        def updatedShift = shiftService.updateShift(
                createdShift.id(),
                Shift.forSubmission(createdShift.id(), null, true, null, start, end.plusHours(1), 6, []),
                ctx.admin.id()
        )
        def createdSlot = track(shiftService.createShiftSlot(
                createdShift.id(),
                ShiftSlot.forCreation("Intake", start, start.plusHours(1), 3, null),
                ctx.admin.id()
        ))
        def updatedSlot = shiftService.updateShiftSlot(
                createdShift.id(),
                createdSlot.id(),
                ShiftSlot.forCreation("Intake Updated", start, start.plusHours(1), 4, null),
                ctx.admin.id()
        )
        shiftService.deleteShiftSlot(createdShift.id(), createdSlot.id(), ctx.admin.id())

        then: "all shift and slot operations succeed"
        verifyAll {
            createdShift.id() != null
            updatedShift.capacity() == 6
            createdSlot.id() != null
            updatedSlot.title() == "Intake Updated"
            updatedSlot.capacity() == 4
            shiftSlotRepository.findById(createdSlot.id()).isEmpty()
        }

        where:
        status << [ProjectStatus.DRAFT, ProjectStatus.PENDING, ProjectStatus.ACTIVE]
    }

    private void performBlockedServiceOperation(
            String operation,
            Map ctx,
            UUID shiftId,
            UUID slotId,
            OffsetDateTime start,
            OffsetDateTime end
    ) {
        switch (operation) {
            case "createShift":
                shiftService.createShift(
                        Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []),
                        ctx.admin.id()
                )
                return
            case "updateShift":
                shiftService.updateShift(
                        shiftId,
                        Shift.forSubmission(shiftId, null, true, null, start, end, 6, []),
                        ctx.admin.id()
                )
                return
            case "createShiftSlot":
                shiftService.createShiftSlot(
                        shiftId,
                        ShiftSlot.forCreation("New", start, start.plusHours(1), 2, null),
                        ctx.admin.id()
                )
                return
            case "updateShiftSlot":
                shiftService.updateShiftSlot(
                        shiftId,
                        slotId,
                        ShiftSlot.forCreation("Edit", start, start.plusHours(1), 2, null),
                        ctx.admin.id()
                )
                return
            case "deleteShiftSlot":
                shiftService.deleteShiftSlot(shiftId, slotId, ctx.admin.id())
                return
            default:
                throw new IllegalArgumentException("Unknown operation: ${operation}")
        }
    }

    @Unroll
    def "#operation rejects #blockedStatus project with BAD_REQUEST"() {
        given: "a shift and slot whose project transitions from ACTIVE to #blockedStatus"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, []),
                ctx.admin.id()
        ))
        def existingSlot = track(shiftService.createShiftSlot(
                shift.id(),
                ShiftSlot.forCreation("Initial", start, start.plusHours(1), 2, null),
                ctx.admin.id()
        ))
        dataBuilder.updateProjectStatus(ctx.virtualProject.id(), blockedStatus)

        when: "calling #operation on the #blockedStatus project"
        performBlockedServiceOperation(operation, ctx, shift.id(), existingSlot.id(), start, end)

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        [blockedStatus, operation] << [
                [ProjectStatus.PENDING_UPDATE, ProjectStatus.FLAGGED, ProjectStatus.REJECTED],
                ["createShift", "updateShift", "createShiftSlot", "updateShiftSlot", "deleteShiftSlot"]
        ].combinations()
    }

    private Map createBookedCapacityFixture(boolean withSlot) {
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def shift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 10, []),
                ctx.admin.id()
        ))
        def slot = withSlot
                ? track(shiftService.createShiftSlot(shift.id(), ShiftSlot.forCreation("Intake", start, start.plusHours(1), 5, null), ctx.admin.id()))
                : null
        def (v1, v2, v3) = (1..3).collect { dataBuilder.user().asStandardUser().persist() }
        dataBuilder.addShiftSignup(shift.id(), v1.id(), "REGISTERED", slot?.id(), 2)
        dataBuilder.addShiftSignup(shift.id(), v2.id(), "ATTENDED", slot?.id(), 1)
        dataBuilder.addShiftSignup(shift.id(), v3.id(), "CANCELLED", slot?.id(), 2)
        return [ctx: ctx, shift: shift, slot: slot, start: start, end: end]
    }

    @Unroll
    def "#operation rejects capacity below active booked spots with 409 CONFLICT"() {
        given: "an active shift or slot with 3 active booked spots (2 REGISTERED + 1 ATTENDED) plus 1 CANCELLED"
        Map fixture = createBookedCapacityFixture(operation == "updateShiftSlot")
        Map ctx = fixture.ctx as Map
        Shift shift = fixture.shift as Shift
        ShiftSlotView slot = fixture.slot as ShiftSlotView
        OffsetDateTime start = fixture.start as OffsetDateTime
        OffsetDateTime end = fixture.end as OffsetDateTime

        when: "lowering capacity below 3 active booked spots"
        if (operation == "updateShift") {
            shiftService.updateShift(
                    shift.id(),
                    Shift.forSubmission(shift.id(), null, true, null, start, end, 2, []),
                    ctx.admin.id()
            )
        } else {
            shiftService.updateShiftSlot(
                    shift.id(),
                    slot.id(),
                    ShiftSlot.forCreation("Intake", start, start.plusHours(1), 2, null),
                    ctx.admin.id()
            )
        }

        then: "409 CONFLICT is thrown"
        HttpStatusException conflictEx = thrown()
        conflictEx.status == HttpStatus.CONFLICT

        where:
        operation << ["updateShift", "updateShiftSlot"]
    }

    @Unroll
    def "updateShift allows capacity #label (#newCapacity) with 3 active booked spots"() {
        given: "an active shift with 3 active booked spots plus 1 CANCELLED"
        Map fixture = createBookedCapacityFixture(false)
        Map ctx = fixture.ctx as Map
        Shift shift = fixture.shift as Shift
        OffsetDateTime start = fixture.start as OffsetDateTime
        OffsetDateTime end = fixture.end as OffsetDateTime

        when: "updating shift capacity to #newCapacity"
        def updated = shiftService.updateShift(
                shift.id(),
                Shift.forSubmission(shift.id(), null, true, null, start, end, newCapacity, []),
                ctx.admin.id()
        )

        then: "the update succeeds"
        updated.capacity() == newCapacity

        where:
        label             | newCapacity
        "equal to booked" | 3
        "above booked"    | 4
        "unlimited"       | null
    }

    @Unroll
    def "updateShiftSlot allows capacity #label (#newCapacity) and updates remainingSpots"() {
        given: "an active shift slot with 3 active booked spots plus 1 CANCELLED"
        Map fixture = createBookedCapacityFixture(true)
        Map ctx = fixture.ctx as Map
        Shift shift = fixture.shift as Shift
        ShiftSlotView slot = fixture.slot as ShiftSlotView
        OffsetDateTime start = fixture.start as OffsetDateTime

        when: "updating slot capacity to #newCapacity"
        def updated = shiftService.updateShiftSlot(
                shift.id(),
                slot.id(),
                ShiftSlot.forCreation("Intake", start, start.plusHours(1), newCapacity, null),
                ctx.admin.id()
        )

        then: "the update succeeds with accurate remainingSpots"
        verifyAll(updated) {
            capacity() == newCapacity
            remainingSpots() == expectedRemaining
        }

        where:
        label             | newCapacity | expectedRemaining
        "equal to booked" | 3           | 0
        "above booked"    | 4           | 1
        "unlimited"       | null        | null
    }

    @Unroll
    def "#operation rejects invalid virtual shift timezone '#badTimezone' with BAD_REQUEST"() {
        given: "an active virtual project and an existing shift for updates"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def existing = operation == "updateShift"
                ? track(shiftService.createShift(Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, "America/Denver", []), ctx.admin.id()))
                : null
        def payload = Shift.forSubmission(
                existing?.id(),
                existing == null ? ctx.virtualProject : null,
                true,
                null,
                start,
                end,
                5,
                badTimezone,
                []
        )

        when: "submitting the invalid timezone"
        if (operation == "updateShift") {
            shiftService.updateShift(existing.id(), payload, ctx.admin.id())
        } else {
            shiftService.createShift(payload, ctx.admin.id())
        }

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        [operation, badTimezone] << [
                ["createShift", "updateShift"],
                ["Mars/Olympus", "Not/A_Zone", "+05:00", "Z", "EST", "America/Not_Real", "A" * 65]
        ].combinations()
    }

    def "toShiftView and toShiftViews return effective timezone for virtual and physical shifts"() {
        given: "virtual shifts with and without timezone and a physical shift at a Denver location"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def virtualDenver = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, "America/Denver", []),
                ctx.admin.id()
        ))
        def virtualUtc = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.virtualProject, true, null, start, end, 5, null, []),
                ctx.admin.id()
        ))
        def physicalShift = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.activeProject, false, ctx.allowedLoc, start, end, 5, null, []),
                ctx.admin.id()
        ))

        when: "converting single and batch shifts to ShiftView"
        def singleView = shiftService.toShiftView(virtualDenver)
        def batchViews = shiftService.toShiftViews([virtualDenver, virtualUtc, physicalShift])

        then: "ShiftView.timezone reflects effectiveTimezone()"
        verifyAll {
            singleView.timezone() == "America/Denver"
            batchViews*.timezone() == ["America/Denver", "UTC", ctx.allowedLoc.timezone()]
        }
    }

    def "batch-inserts multiple shift tags while ignoring duplicates on create"() {
        given: "an active project and two persisted tags"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def tagA = dataBuilder.tag().withName("BatchTagA-${UUID.randomUUID().toString().take(6)}").persist()
        def tagB = dataBuilder.tag().withName("BatchTagB-${UUID.randomUUID().toString().take(6)}").persist()

        when: "creating a shift with multiple tags and a duplicate tag entry"
        Shift created = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.activeProject, false, ctx.allowedLoc, start, end, 5, null, [tagB, tagA, tagB]),
                ctx.admin.id()
        ))

        then: "all unique tags are persisted in shift_tags"
        def createdReloaded = shiftService.getShiftById(created.id()).orElseThrow()
        verifyAll {
            createdReloaded.tags()*.id() as Set == [tagA.id(), tagB.id()] as Set
        }
    }

    def "replaces shift tags with deduplicated tag set on update"() {
        given: "an existing shift with two tags and a third persisted tag"
        def ctx = createShiftTestContext()
        def start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        def end = start.plusHours(2)
        def tagA = dataBuilder.tag().withName("BatchTagA-${UUID.randomUUID().toString().take(6)}").persist()
        def tagB = dataBuilder.tag().withName("BatchTagB-${UUID.randomUUID().toString().take(6)}").persist()
        def tagC = dataBuilder.tag().withName("BatchTagC-${UUID.randomUUID().toString().take(6)}").persist()
        Shift created = track(shiftService.createShift(
                Shift.forSubmission(null, ctx.activeProject, false, ctx.allowedLoc, start, end, 5, null, [tagA, tagB]),
                ctx.admin.id()
        ))

        when: "updating the shift to replace tags with tagA and tagC (with duplicates)"
        shiftService.updateShift(
                created.id(),
                Shift.forSubmission(created.id(), null, false, ctx.allowedLoc, start, end, 5, null, [tagC, tagA, tagC]),
                ctx.admin.id()
        )

        then: "shift_tags contains only the updated unique tag set"
        def updatedReloaded = shiftService.getShiftById(created.id()).orElseThrow()
        verifyAll {
            updatedReloaded.tags()*.id() as Set == [tagA.id(), tagC.id()] as Set
        }
    }
}
