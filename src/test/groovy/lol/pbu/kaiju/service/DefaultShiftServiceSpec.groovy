package lol.pbu.kaiju.service

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Pageable.Cursor
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.validation.ValidationException
import lol.pbu.kaiju.controller.BaseControllerSpec
import lol.pbu.kaiju.domain.Location
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.domain.Shift
import lol.pbu.kaiju.domain.Tag
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.ProjectType
import lol.pbu.kaiju.model.ShiftPageRow
import lol.pbu.kaiju.model.ShiftSignupCount
import lol.pbu.kaiju.model.ShiftTagRow
import lol.pbu.kaiju.model.ShiftView
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.model.VerificationStatus
import lol.pbu.kaiju.repository.BoundaryRepository
import lol.pbu.kaiju.repository.LocationRepository
import lol.pbu.kaiju.repository.PermissionQueryRepository
import lol.pbu.kaiju.repository.ProjectRepository
import lol.pbu.kaiju.repository.ShiftRepository
import lol.pbu.kaiju.repository.TagRepository
import lol.pbu.kaiju.repository.UserRepository
import lol.pbu.kaiju.security.AuthorizationService
import org.locationtech.jts.geom.GeometryFactory
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@MicronautTest(transactional = false)
class DefaultShiftServiceSpec extends BaseControllerSpec {

    @Inject
    ShiftService shiftService

    @Inject
    ShiftRepository shiftRepository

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
        def deletedProject = dataBuilder.project()
                .forOrg(org)
                .withTitle("Deleted Shift Project")
                .withDescription("Description long enough")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .deleted(admin)
                .persist()

        [
                admin         : admin,
                standardUser  : standardUser,
                org           : org,
                allowedLoc    : allowedLoc,
                otherLoc      : otherLoc,
                activeProject : activeProject,
                virtualProject: virtualProject,
                draftProject  : draftProject,
                deletedProject: deletedProject
        ]
    }

    private Map createMockShiftHarness() {
        ShiftRepository mockShiftRepo = Mock(ShiftRepository)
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
                mockProjectRepo,
                mockLocationRepo,
                mockTagRepo,
                unitAuth
        )

        UUID actorId = UUID.randomUUID()
        UUID projectId = UUID.randomUUID()
        UUID allowedLocId = UUID.randomUUID()
        UUID foreignLocId = UUID.randomUUID()
        UUID shiftId = UUID.randomUUID()

        User admin = new User(actorId, "admin@example.com", UserRole.GLOBAL_ADMIN, OffsetDateTime.now(ZoneOffset.UTC))
        Organization org = new Organization(UUID.randomUUID(), "Org", null, null, true, VerificationStatus.VERIFIED, null, [])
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
            case "draft" -> ctx.draftProject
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
        "project is in DRAFT status"                | "draft"     | false          | true        | "none"       | false     || HttpStatus.BAD_REQUEST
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

    def "toShiftViews batches signup count and tag lookups once and skips empty queries"() {
        given: "a DefaultShiftService with mocked repository"
        def h = createMockShiftHarness()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1)
        Shift s1 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(1), 5, [])
        Shift s2 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(2), 2, [])
        Shift s3 = new Shift(UUID.randomUUID(), h.projectWithLocations, true, null, start, start.plusHours(3), null, [])
        UUID tagId = UUID.randomUUID()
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

        when: "enriching a page containing shifts with capacity and tags"
        def views = h.unitService.toShiftViews(pageWithCapacity)

        then: "countActiveSignupsByShiftIds and findTagsByShiftIds are each called once in batch"
        1 * h.mockShiftRepo.countActiveSignupsByShiftIds([s1.id(), s2.id()]) >> [new ShiftSignupCount(s1.id(), 2L)]
        1 * h.mockShiftRepo.findTagsByShiftIds([s1.id(), s2.id(), s3.id()]) >> [new ShiftTagRow(s1.id(), tagId, "Outdoor")]
        verifyAll(views.content) {
            size() == 3
            get(0).remainingSpots() == 3
            get(0).tags()*.id() == [tagId]
            get(0).tags()*.name() == ["Outdoor"]
            get(1).remainingSpots() == 2
            get(1).tags().isEmpty()
            get(2).remainingSpots() == null
            get(2).tags().isEmpty()
        }

        when: "enriching a page with only unlimited-capacity shifts"
        def unlimitedViews = h.unitService.toShiftViews(pageUnlimitedOnly)

        then: "no signup count query is issued while tag batch lookup runs once"
        0 * h.mockShiftRepo.countActiveSignupsByShiftIds(_)
        1 * h.mockShiftRepo.findTagsByShiftIds([s3.id()]) >> []
        unlimitedViews.content[0].remainingSpots() == null

        when: "enriching an empty page"
        def emptyViews = h.unitService.toShiftViews(emptyPage)

        then: "neither batch query is issued"
        0 * h.mockShiftRepo.countActiveSignupsByShiftIds(_)
        0 * h.mockShiftRepo.findTagsByShiftIds(_)
        emptyViews.content.isEmpty()

        when: "enriching a list of shifts directly and an empty list"
        def listViews = h.unitService.toShiftViews([s1, s3])
        def emptyListViews = h.unitService.toShiftViews([])

        then: "batch queries run once for the non-empty list and are skipped for empty list"
        1 * h.mockShiftRepo.countActiveSignupsByShiftIds([s1.id()]) >> [new ShiftSignupCount(s1.id(), 1L)]
        1 * h.mockShiftRepo.findTagsByShiftIds([s1.id(), s3.id()]) >> []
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
}
