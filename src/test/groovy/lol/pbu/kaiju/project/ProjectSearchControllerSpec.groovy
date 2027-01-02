package lol.pbu.kaiju.project

import io.micronaut.data.annotation.Query
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.shared.SpatialMappingService
import lol.pbu.kaiju.user.UserRepository
import net.datafaker.Faker
import org.locationtech.jts.geom.Point
import spock.lang.Shared
import spock.lang.Unroll

import java.sql.Connection
import java.sql.Date as SqlDate
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

import static lol.pbu.kaiju.project.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.project.ProjectStatus.DRAFT
import static lol.pbu.kaiju.project.ProjectStatus.PENDING
import static lol.pbu.kaiju.project.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectSearchControllerSpec extends BaseControllerSpec {

    private static final String IDX_PROJECT_LOCATIONS = "idx_project_locations_location_project"
    private static final String IDX_SHIFTS_END_TIME = "idx_shifts_project_location_end_time"
    private static final String DATE_WINDOW_NONE = "noDates"
    private static final String DATE_WINDOW_START = "startDateOnly"
    private static final String DATE_WINDOW_END = "endDateOnly"
    private static final String DATE_WINDOW_BOTH = "startAndEndDate"
    private static final String PROJECT_LOCATIONS_TABLE = "project_locations"
    private static final String ORG_LOCATIONS_TABLE = "organization_locations"
    private static final String EXPLAIN_PREFIX = "EXPLAIN "
    private static final Map<String, Integer> SEARCH_NULL_TYPES = [
            minAge      : Types.INTEGER,
            maxGroupSize: Types.INTEGER,
            startDate   : Types.DATE,
            endDate     : Types.DATE
    ]

    @Inject
    ProjectService projectService

    @Inject
    UserRepository userRepository

    @Inject
    SpatialMappingService spatialMappingService

    @Shared
    Faker faker = new Faker()

    /********** SEARCH BY LOCATION Tests **********/

    private List<Map> createSearchProjects(Map shared = [:], List<Map> specs) {
        Organization org = (shared.org ?: dataBuilder.organization()
                .withName("Search Org ${faker.number().digits(5)}")
                .withWebsiteUrl("https://search-org.example.org")
                .asPublic()
                .verified()
                .persist()) as Organization
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        specs.collect { Map spec -> createSearchProject(org, now, spec) }
    }

    private Map createSearchProject(Organization defaultOrg, OffsetDateTime now, Map spec) {
        def builder = dataBuilder.project()
                .forOrg((spec.org ?: defaultOrg) as Organization)
                .withTitle((spec.title ?: "Project ${faker.number().digits(5)}") as String)
                .withDescription((spec.description ?: "Description with at least twenty characters here.") as String)
                .withType(STANDARD)
                .withStatus((spec.status ?: ACTIVE) as ProjectStatus)
                .withImageUrl(spec.imageUrl as String)
                .withSlug(spec.slug as String)
                .withMinAge(spec.minAge as Integer)
                .withMaxGroupSize(spec.maxGroupSize as Integer)
                .withPhysicalDemand(spec.physicalDemand as PhysicalDemand)
        if (spec.createdAt instanceof OffsetDateTime) {
            builder.withCreatedAt(spec.createdAt as OffsetDateTime)
        }
        if (spec.deleted) {
            builder.deleted()
        }
        (spec.contributions as List<Map> ?: []).each { Map contrib ->
            builder.withContribution(
                    contrib.type as ContributionType,
                    (contrib.unit ?: AvailabilityUnit.SPOT) as AvailabilityUnit,
                    contrib.title as String,
                    contrib.description as String
            )
        }
        Project project = builder.persist()
        if (spec.containsKey("createdAt") && spec.createdAt == null) {
            setProjectCreatedAtNull(project.id())
        }
        List sites = spec.sites ?: []
        List locations = []
        List physicalShifts = []
        sites.each { Map site ->
            Map siteResult = createSearchSite(project, now, site)
            locations << siteResult.location
            physicalShifts.addAll(siteResult.shifts as List)
        }
        List virtualShifts = (spec.virtualShifts as List<Map> ?: []).collect { Map vs ->
            createSearchShift(project, null, vs, now)
        }
        [project: project, org: (spec.org ?: defaultOrg), locations: locations, sites: sites, shifts: physicalShifts, virtualShifts: virtualShifts]
    }

    private Map createSearchSite(Project project, OffsetDateTime now, Map site) {
        def locBuilder = dataBuilder.location()
                .withName((site.name ?: "Site") as String)
                .atPoint(site.lon as double, site.lat as double)
        if (site.containsKey("city")) {
            locBuilder.withCity(site.city as String)
        }
        if (site.containsKey("timezone")) {
            locBuilder.withTimezone(site.timezone as String)
        }
        Location loc = locBuilder.persist()
        dataBuilder.addProjectLocation(project, loc)
        List<Map> shiftSpecs = site.containsKey("shifts") ? (site.shifts as List<Map>) : [site]
        List shifts = shiftSpecs.collect { Map shiftSpec -> createSearchShift(project, loc, shiftSpec, now) }
        [location: loc, shifts: shifts]
    }

    private void setProjectCreatedAtNull(UUID projectId) {
        try (Connection conn = dataBuilder.rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("UPDATE projects SET created_at = NULL WHERE id = ?")) {
            stmt.setObject(1, projectId)
            stmt.executeUpdate()
        }
    }

    private def createSearchShift(Project project, Location loc, Map shiftSpec, OffsetDateTime now) {
        boolean activeShift = shiftSpec.active != null ? shiftSpec.active : true
        OffsetDateTime start
        OffsetDateTime end
        if (shiftSpec.startTime != null && shiftSpec.endTime != null) {
            start = (shiftSpec.startTime as OffsetDateTime).truncatedTo(ChronoUnit.SECONDS)
            end = (shiftSpec.endTime as OffsetDateTime).truncatedTo(ChronoUnit.SECONDS)
        } else if (shiftSpec.ongoing) {
            start = now.minusHours(1).truncatedTo(ChronoUnit.SECONDS)
            end = now.plusHours(2).truncatedTo(ChronoUnit.SECONDS)
        } else {
            start = (activeShift ? now.plusDays((shiftSpec.plusDays ?: 1) as long) : now.minusDays(1))
                    .truncatedTo(ChronoUnit.SECONDS)
            end = start.plusHours(2)
        }
        def shiftBuilder = dataBuilder.shift()
                .forProject(project)
                .withTimes(start, end)
        if (loc != null) {
            shiftBuilder.atLocation(loc)
        } else {
            shiftBuilder.asVirtual()
        }
        if (shiftSpec.containsKey("capacity")) {
            shiftBuilder.withCapacity(shiftSpec.capacity as Integer)
        }
        def shift = shiftBuilder.persist()
        createSearchSignups(shift.id(), (shiftSpec.signups as List<Map>) ?: [], now, null)
        (shiftSpec.slots as List<Map> ?: []).each { Map slotSpec ->
            OffsetDateTime slotStart = slotSpec.startTime != null
                    ? (slotSpec.startTime as OffsetDateTime).truncatedTo(ChronoUnit.SECONDS)
                    : (slotSpec.active == false
                        ? now.minusHours(3).truncatedTo(ChronoUnit.SECONDS)
                        : start.plusMinutes((slotSpec.offsetMinutes ?: 0) as long))
            OffsetDateTime slotEnd = slotSpec.endTime != null
                    ? (slotSpec.endTime as OffsetDateTime).truncatedTo(ChronoUnit.SECONDS)
                    : (slotSpec.active == false
                        ? now.minusHours(1).truncatedTo(ChronoUnit.SECONDS)
                        : slotStart.plusHours(1))
            UUID slotId = dataBuilder.addShiftSlot(
                    shift.id(),
                    slotStart,
                    slotEnd,
                    slotSpec.title as String,
                    slotSpec.capacity as Integer,
                    slotSpec.contributionType as ContributionType
            )
            createSearchSignups(shift.id(), (slotSpec.signups as List<Map>) ?: [], now, slotId)
        }
        shift
    }

    private void createSearchSignups(UUID shiftId, List<Map> signups, OffsetDateTime now, UUID defaultSlotId = null) {
        signups.each { Map signup ->
            UUID slotId = (signup.slotId ?: defaultSlotId) as UUID
            String status = (signup.status ?: "REGISTERED") as String
            int groupSize = (signup.groupSize ?: 1) as int
            if (signup.guest) {
                dataBuilder.addGuestShiftSignup(
                        shiftId,
                        (signup.guestName ?: "Guest Volunteer") as String,
                        signup.guestEmail as String,
                        status,
                        slotId,
                        groupSize
                )
            } else {
                def user = dataBuilder.user().asStandardUser().persist()
                if (signup.deletedUser) {
                    dataBuilder.trackUser(user.id())
                    userRepository.softDeleteById(user.id(), now.minusHours(1))
                }
                dataBuilder.addShiftSignup(shiftId, user.id(), status, slotId, groupSize)
            }
        }
    }

    private static UriBuilder appendSearchFilters(UriBuilder builder, Map params) {
        if (params.page != null) {
            builder.queryParam("page", params.page)
        }
        if (params.contributionType != null) {
            builder.queryParam("contributionType", params.contributionType)
        }
        if (params.minAge != null) {
            builder.queryParam("minAge", params.minAge)
        }
        if (params.maxGroupSize != null) {
            builder.queryParam("maxGroupSize", params.maxGroupSize)
        }
        if (params.physicalDemand != null) {
            builder.queryParam("physicalDemand", params.physicalDemand)
        }
        if (params.keyword != null) {
            builder.queryParam("keyword", params.keyword)
        }
        if (params.startDate != null) {
            builder.queryParam("startDate", params.startDate)
        }
        if (params.endDate != null) {
            builder.queryParam("endDate", params.endDate)
        }
        if (params.sort != null) {
            builder.queryParam("sort", params.sort)
        }
        return builder
    }

    private def searchProjectsByLocation(Map params = [:]) {
        def builder = UriBuilder.of("/projects/search-by-location")
                .queryParam("longitude", params.lon != null ? params.lon : -104.9903d)
                .queryParam("latitude", params.lat != null ? params.lat : 39.7392d)
                .queryParam("radiusMeters", params.radiusMeters != null ? params.radiusMeters : 20000.0d)
                .queryParam("size", params.size != null ? params.size : 100)
        if (params.includeCoordinates != null) {
            builder.queryParam("includeCoordinates", params.includeCoordinates)
        }
        appendSearchFilters(builder, params)
        def request = HttpRequest.GET(builder.build().toString())
        client.exchange(params.asAdmin ? asGlobalAdmin(request) : request, Map)
    }

    private def searchRemoteProjects(Map params = [:]) {
        def builder = UriBuilder.of("/projects/remote")
                .queryParam("size", params.size != null ? params.size : 100)
        appendSearchFilters(builder, params)
        def request = HttpRequest.GET(builder.build().toString())
        client.exchange(params.asAdmin ? asGlobalAdmin(request) : request, Map)
    }

    @Unroll
    def "SEARCH BY LOCATION | returns closest projects sorted by distance when includeCoordinates is #label"() {
        given: "an org with active projects at known distances and one out-of-range project"
        def (projA, projMid, projB, projE, projC, projD) = createSearchProjects([
                [title: "Project A", sites: [
                        [name: "Location A1", lon: -104.9903d, lat: 39.7392d],
                        [name: "Location A2", lon: -104.9903d, lat: 39.8292d],
                        [name: "Location A3", lon: -104.9903d, lat: 40.1892d]
                ]],
                [title: "Project Mid", sites: [
                        [name: "Location Mid", lon: -104.9803d, lat: 39.7492d]
                ]],
                [title: "Project B", sites: [
                        [name: "Location B1", lon: -104.9903d, lat: 39.7572d]
                ]],
                [title: "Project E", sites: [
                        [name: "Location E1", lon: -104.9903d, lat: 39.8472d]
                ]],
                [title: "Project C", sites: [
                        [name: "Location C1", lon: -104.9903d, lat: 39.8742d]
                ]],
                [title: "Project D", sites: [
                        [name: "Location D1", lon: -104.9903d, lat: 40.1892d]
                ]]
        ])

        List expectedEntries = [projA, projMid, projB, projE, projC]
        Set seededProjectIds = (expectedEntries + [projD]).collect { it.project.id().toString() } as Set

        when: "searching projects within 20km of Project A's closest location"
        def response = searchProjectsByLocation(includeCoordinates: includeCoordinates)
        List testResults = (response.body().content as List).findAll { (it.projectId as String) in seededProjectIds }
        boolean expectCoords = Boolean.TRUE.equals(includeCoordinates)

        then: "in-range projects return once sorted by distance with expected coordinate fields"
        verifyAll {
            response.status == HttpStatus.OK
            testResults.size() == expectedEntries.size()
            testResults.collect { it.projectId as String } == expectedEntries.collect { it.project.id().toString() }
            testResults.every { (it.distanceMeters as double) >= 0.0d }
            Math.abs((testResults[0].distanceMeters as double) - 0.0d) < 0.01d
            (testResults[1].distanceMeters as double) > 1300.0d && (testResults[1].distanceMeters as double) < 1500.0d
            (testResults[2].distanceMeters as double) > 1900.0d && (testResults[2].distanceMeters as double) < 2100.0d
            (0..<testResults.size() - 1).every { i ->
                (testResults[i].distanceMeters as double) < (testResults[i + 1].distanceMeters as double)
            }
            [testResults, expectedEntries].transpose().every { card, expected ->
                card.locationId == expected.locations[0].id().toString()
            }
            testResults.every { card ->
                card.containsKey("latitude") == expectCoords &&
                        card.containsKey("longitude") == expectCoords
            }
            !expectCoords || [testResults, expectedEntries].transpose().every { card, expected ->
                Math.abs((card.latitude as double) - (expected.sites[0].lat as double)) < 1e-6d &&
                        Math.abs((card.longitude as double) - (expected.sites[0].lon as double)) < 1e-6d
            }
        }

        where:
        label     | includeCoordinates
        "omitted" | null
        "false"   | false
        "true"    | true
    }

    @Unroll
    def "SEARCH BY LOCATION | filters by project status #status and active shift state #shiftActive"() {
        given: "an org with Project A in the tested status and Project B active"
        def (projA, projB) = createSearchProjects([
                [title: "Project A", status: ProjectStatus.valueOf(status), sites: [
                        [name: "Location A1", lon: -104.9903d, lat: 39.7572d, active: shiftActive],
                        [name: "Location A2", lon: -104.9903d, lat: 39.8292d, active: true]
                ]],
                [title: "Project B", sites: [
                        [name: "Location B1", lon: -104.9903d, lat: 39.7842d]
                ]]
        ])
        Set seededProjectIds = [projA.project.id().toString(), projB.project.id().toString()] as Set

        when: "searching projects by location via HTTP GET"
        def response = searchProjectsByLocation(asAdmin: true)
        List testResults = (response.body().content as List).findAll { (it.projectId as String) in seededProjectIds }
        List<String> expectedIds = expectedOrderNames.collect { name ->
            (name == 'A' ? projA : projB).project.id().toString()
        }

        then: "the result matches expected order and presence based on project status and shift validity"
        verifyAll {
            response.status == HttpStatus.OK
            testResults.collect { it.projectId as String } == expectedIds
        }

        where:
        status     | shiftActive | expectedOrderNames
        'ACTIVE'   | true        | ['A', 'B']
        'ACTIVE'   | false       | ['B', 'A']
        'DRAFT'    | true        | ['B']
        'PENDING'  | true        | ['B']
        'FLAGGED'  | true        | ['B']
        'REJECTED' | true        | ['B']
    }

    @Unroll
    def "SEARCH | should reject invalid coordinates: lon=#lon, lat=#lat, rad=#rad"(def lon, def lat, double rad) {
        when: "searching projects by location with invalid coordinates or radius via HTTP GET"
        searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: rad, asAdmin: true)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        lon        | lat        | rad
        -190.0     | 0.0        | 1000.0
        195.0      | 0.0        | 1000.0
        -180.5     | 0.0        | 1000.0
        180.5      | 0.0        | 1000.0
        0.0        | -95.0      | 1000.0
        0.0        | 95.0       | 1000.0
        0.0        | -90.5      | 1000.0
        0.0        | 90.5       | 1000.0
        "NaN"      | 39.7       | 1000.0
        -104.9     | "NaN"      | 1000.0
        "Infinity" | 39.7       | 1000.0
        -104.9     | "Infinity" | 1000.0
        0.0        | 0.0        | -1.0
        0.0        | 0.0        | 600000.0
    }

    def "SEARCH BY LOCATION | should return empty page when no projects exist within search radius"() {
        when: "searching in the middle of the Atlantic Ocean where zero projects exist via HTTP GET"
        def response = searchProjectsByLocation(lon: 0.0d, lat: 0.0d, radiusMeters: 1000.0d, asAdmin: true)

        then: "an empty Page is returned"
        def content = response.body().content as List
        verifyAll {
            response.status == HttpStatus.OK
            content.isEmpty()
        }
    }

    @Unroll
    def "SEARCH BY LOCATION | filters by #scenario"(
            String scenario,
            Map filterParams,
            List<String> expectedKeys
    ) {
        given: "four active projects at an isolated coordinate with distinct constraints and contributions"
        double lon = -107.8123d
        double lat = 37.9375d
        def (familyFriendly, youthExact, heavyGroup, unrestricted) = createSearchProjects([
                [
                        title         : "Family Friendly",
                        minAge        : 8,
                        maxGroupSize  : 10,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [
                                [type: ContributionType.IN_PERSON, title: "Greeter"],
                                [type: ContributionType.DONATION, unit: AvailabilityUnit.ITEM, title: "Blankets"]
                        ],
                        sites         : [[name: "Site 1", lon: lon, lat: lat]]
                ],
                [
                        title         : "Youth Exact",
                        minAge        : 16,
                        maxGroupSize  : 4,
                        physicalDemand: PhysicalDemand.MODERATE,
                        contributions : [
                                [type: ContributionType.SKILL_BASED, unit: AvailabilityUnit.HOURS, title: "Tutor"]
                        ],
                        sites         : [[name: "Site 2", lon: lon, lat: lat + 0.001d]]
                ],
                [
                        title         : "Heavy Group",
                        minAge        : 18,
                        maxGroupSize  : 12,
                        physicalDemand: PhysicalDemand.HIGH,
                        contributions : [
                                [type: ContributionType.GROUP_PROJECT, title: "Trail Crew"]
                        ],
                        sites         : [[name: "Site 3", lon: lon, lat: lat + 0.002d, capacity: null]]
                ],
                [
                        title         : "Unrestricted",
                        minAge        : null,
                        maxGroupSize  : null,
                        physicalDemand: null,
                        contributions : [
                                [type: ContributionType.EVENT_SUPPORT, title: "Check-in"]
                        ],
                        sites         : [[name: "Site 4", lon: lon, lat: lat + 0.003d, capacity: null]]
                ]
        ])
        Map byKey = [
                familyFriendly: familyFriendly.project.id().toString(),
                youthExact    : youthExact.project.id().toString(),
                heavyGroup    : heavyGroup.project.id().toString(),
                unrestricted  : unrestricted.project.id().toString()
        ]
        Set seededIds = byKey.values() as Set

        when: "searching with #scenario"
        def response = searchProjectsByLocation([lon: lon, lat: lat, radiusMeters: 2000.0d] + filterParams)
        List matching = (response.body().content as List).findAll { (it.projectId as String) in seededIds }

        then: "only the expected projects match"
        verifyAll {
            response.status == HttpStatus.OK
            matching.collect { it.projectId as String } == expectedKeys.collect { byKey[it] }
        }

        where:
        scenario                                | filterParams                                                                                                                    | expectedKeys
        "contributionType IN_PERSON"            | [contributionType: "IN_PERSON"]                                                                                                 | ["familyFriendly"]
        "contributionType DONATION"             | [contributionType: "DONATION"]                                                                                                  | ["familyFriendly"]
        "contributionType SKILL_BASED"          | [contributionType: "SKILL_BASED"]                                                                                               | ["youthExact"]
        "contributionType GROUP_PROJECT"        | [contributionType: "GROUP_PROJECT"]                                                                                             | ["heavyGroup"]
        "minAge exact boundary 16"              | [minAge: 16]                                                                                                                    | ["familyFriendly", "youthExact", "unrestricted"]
        "minAge below 16 (15)"                  | [minAge: 15]                                                                                                                    | ["familyFriendly", "unrestricted"]
        "minAge below all limits (7)"           | [minAge: 7]                                                                                                                     | ["unrestricted"]
        "maxGroupSize exact boundary 4"         | [maxGroupSize: 4]                                                                                                               | ["familyFriendly", "youthExact", "heavyGroup", "unrestricted"]
        "maxGroupSize above 4 (5)"              | [maxGroupSize: 5]                                                                                                               | ["familyFriendly", "heavyGroup", "unrestricted"]
        "maxGroupSize above 10 (11)"            | [maxGroupSize: 11]                                                                                                              | ["heavyGroup", "unrestricted"]
        "physicalDemand LOW"                    | [physicalDemand: "LOW"]                                                                                                         | ["familyFriendly"]
        "physicalDemand MODERATE"               | [physicalDemand: "MODERATE"]                                                                                                    | ["youthExact"]
        "combined filters matching one project" | [contributionType: "IN_PERSON", minAge: 12, maxGroupSize: 6, physicalDemand: "LOW"]                                             | ["familyFriendly"]
        "combined filters matching none"        | [contributionType: "IN_PERSON", minAge: 12, maxGroupSize: 6, physicalDemand: "HIGH"]                                            | []
    }

    def "SEARCH BY LOCATION | projects with multiple contributions appear once with accurate totalSize and totalPages"() {
        given: "three active projects with multiple contributions at an isolated coordinate"
        double lon = -107.6098d
        double lat = 37.9080d
        def (p1, p2, p3) = createSearchProjects([
                [
                        title        : "Multi Contrib 1",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Shift Lead"],
                                [type: ContributionType.DONATION, unit: AvailabilityUnit.ITEM, title: "Tools"],
                                [type: ContributionType.GROUP_PROJECT, title: "Team Build"]
                        ],
                        sites        : [[name: "MC Site 1", lon: lon, lat: lat]]
                ],
                [
                        title        : "Multi Contrib 2",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Helper"],
                                [type: ContributionType.SKILL_BASED, unit: AvailabilityUnit.HOURS, title: "Design"]
                        ],
                        sites        : [[name: "MC Site 2", lon: lon, lat: lat + 0.001d]]
                ],
                [
                        title        : "Multi Contrib 3",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Packer"]
                        ],
                        sites        : [[name: "MC Site 3", lon: lon, lat: lat + 0.002d]]
                ]
        ])

        when: "paging through matching results with size 2"
        def page0 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, contributionType: "IN_PERSON", size: 2, page: 0)
        def page1 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, contributionType: "IN_PERSON", size: 2, page: 1)
        Page servicePage0 = projectService.searchByLocation(
                spatialMappingService.toPoint(lon, lat),
                2000.0d,
                new ProjectSearchFilters(ContributionType.IN_PERSON, null, null, null, null, null, null, null),
                false,
                Pageable.from(0, 2)
        )

        then: "each project appears once and totalSize and totalPages are exact"
        List page0Cards = page0.body().content as List
        List page1Cards = page1.body().content as List
        List allIds = (page0Cards + page1Cards).collect { it.projectId as String }
        verifyAll {
            page0.status == HttpStatus.OK
            page1.status == HttpStatus.OK
            page0.body().totalSize == 3
            page1.body().totalSize == 3
            servicePage0.totalSize == 3
            servicePage0.totalPages == 2
            page0Cards.size() == 2
            page1Cards.size() == 1
            allIds == [p1.project.id().toString(), p2.project.id().toString(), p3.project.id().toString()]
            (page0Cards[0].contributions as List).size() == 3
            (page0Cards[1].contributions as List).size() == 2
            (page1Cards[0].contributions as List).size() == 1
        }
    }

    @Unroll
    def "SEARCH | rejects invalid filter values on #endpoint for #scenario"(
            String endpoint,
            String scenario,
            Map filterParams
    ) {
        when: "calling #endpoint with invalid #scenario"
        if (endpoint == "/projects/search-by-location") {
            searchProjectsByLocation([lon: -104.9903d, lat: 39.7392d, radiusMeters: 1000.0d] + filterParams)
        } else {
            searchRemoteProjects(filterParams)
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        endpoint                      | scenario                    | filterParams
        "/projects/search-by-location" | "invalid contributionType"  | [contributionType: "NOT_A_TYPE"]
        "/projects/search-by-location" | "invalid physicalDemand"    | [physicalDemand: "EXTREME"]
        "/projects/search-by-location" | "negative minAge"           | [minAge: -1]
        "/projects/search-by-location" | "zero maxGroupSize"         | [maxGroupSize: 0]
        "/projects/search-by-location" | "negative maxGroupSize"     | [maxGroupSize: -2]
        "/projects/remote"             | "invalid contributionType"  | [contributionType: "NOT_A_TYPE"]
        "/projects/remote"             | "invalid physicalDemand"    | [physicalDemand: "EXTREME"]
        "/projects/remote"             | "negative minAge"           | [minAge: -1]
        "/projects/remote"             | "zero maxGroupSize"         | [maxGroupSize: 0]
        "/projects/remote"             | "negative maxGroupSize"     | [maxGroupSize: -2]
    }

    def "SEARCH BY LOCATION | returns enriched card fields including org summary, imageUrl, slug, constraints, contributions, and remainingSpots"() {
        given: "active projects with capacity, signups, unlimited capacity, and contributions"
        double lon = -107.3728d
        double lat = 37.9975d
        String suffix = UUID.randomUUID().toString().take(8)
        def org = dataBuilder.organization()
                .withName("Enriched Org ${suffix}")
                .withWebsiteUrl("https://enriched-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/org-logo-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def orgWithoutLogo = dataBuilder.organization()
                .withName("Unlimited Org ${suffix}")
                .withWebsiteUrl("https://unlimited-${suffix}.example.org")
                .withLogoUrl(null)
                .asPublic()
                .verified()
                .persist()
        def (cappedProj, fullProj, unlimitedProj) = createSearchProjects([org: org], [
                [
                        title         : "Capped Enriched ${suffix}",
                        slug          : "capped-enriched-${suffix}",
                        imageUrl      : "https://cdn.example.org/capped-${suffix}.png",
                        minAge        : 14,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.MODERATE,
                        contributions : [
                                [type: ContributionType.IN_PERSON, unit: AvailabilityUnit.SPOT, title: "Food Sorter", description: "Sort pantry items"]
                        ],
                        sites         : [
                                [
                                        name    : "Capped Hub",
                                        city    : "Aurora",
                                        timezone: "America/Denver",
                                        lon     : lon,
                                        lat     : lat,
                                        shifts  : [
                                                [active: false, capacity: 9],
                                                [
                                                        plusDays: 1,
                                                        capacity: 5,
                                                        signups : [
                                                                [status: "REGISTERED"],
                                                                [status: "ATTENDED"],
                                                                [status: "CANCELLED"],
                                                                [status: "REGISTERED", deletedUser: true]
                                                        ]
                                                ],
                                                [plusDays: 3, capacity: 8]
                                        ]
                                ],
                                [
                                        name    : "Capped Secondary Hub",
                                        city    : "Lakewood",
                                        timezone: "America/Chicago",
                                        lon     : lon + 0.005d,
                                        lat     : lat + 0.005d,
                                        shifts  : [[plusDays: 2, capacity: 12]]
                                ]
                        ]
                ],
                [
                        title        : "Full Enriched ${suffix}",
                        slug         : "full-enriched-${suffix}",
                        contributions: [],
                        sites        : [[
                                name    : "Full Hub",
                                lon     : lon,
                                lat     : lat + 0.001d,
                                capacity: 1,
                                signups : [
                                        [status: "REGISTERED"],
                                        [status: "ATTENDED"]
                                ]
                        ]]
                ],
                [
                        org  : orgWithoutLogo,
                        title: "Unlimited Enriched ${suffix}",
                        slug : "unlimited-enriched-${suffix}",
                        sites: [[
                                name    : "Unlimited Hub",
                                lon     : lon,
                                lat     : lat + 0.002d,
                                capacity: null
                        ]]
                ]
        ])

        when: "searching by location"
        def response = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, includeCoordinates: false)
        List cards = response.body().content as List
        Map cappedCard = cards.find { it.projectId == cappedProj.project.id().toString() }
        Map fullCard = cards.find { it.projectId == fullProj.project.id().toString() }
        Map unlimitedCard = cards.find { it.projectId == unlimitedProj.project.id().toString() }

        then: "all enriched card fields and remainingSpots calculations are accurate"
        verifyAll {
            response.status == HttpStatus.OK
            cappedCard != null
            cappedCard.projectTitle == "Capped Enriched ${suffix}"
            cappedCard.slug == "capped-enriched-${suffix}"
            cappedCard.imageUrl == "https://cdn.example.org/capped-${suffix}.png"
            cappedCard.organization?.id == org.id().toString()
            cappedCard.organization?.name == org.name()
            cappedCard.organization?.websiteUrl == org.websiteUrl()
            cappedCard.organization?.logoUrl == org.logoUrl()
            cappedCard.locationId == cappedProj.locations[0].id().toString()
            cappedCard.locationName == "Capped Hub"
            cappedCard.locationCity == "Aurora"
            cappedCard.locationTimezone == "America/Denver"
            cappedCard.nextShiftId == cappedProj.shifts[1].id().toString()
            cappedCard.nextShiftStart != null
            OffsetDateTime.parse(cappedCard.nextShiftEnd as String).toInstant() == cappedProj.shifts[1].endTime().toInstant()
            cappedCard.nextShiftCapacity == 5
            cappedCard.remainingSpots == 3
            cappedCard.totalLocationCount == 2
            cappedCard.upcomingShiftCount == 2
            cappedCard.minAge == 14
            cappedCard.maxGroupSize == 8
            cappedCard.physicalDemand == "MODERATE"
            (cappedCard.contributions as List).size() == 1
            cappedCard.contributions[0].id != null
            cappedCard.contributions[0].contributionType == "IN_PERSON"
            cappedCard.contributions[0].availabilityUnit == "SPOT"
            cappedCard.contributions[0].title == "Food Sorter"
            cappedCard.contributions[0].description == "Sort pantry items"

            fullCard != null
            fullCard.locationCity == "Denver"
            fullCard.locationTimezone == "America/Denver"
            fullCard.nextShiftId == fullProj.shifts[0].id().toString()
            OffsetDateTime.parse(fullCard.nextShiftEnd as String).toInstant() == fullProj.shifts[0].endTime().toInstant()
            fullCard.nextShiftCapacity == 1
            fullCard.remainingSpots == 0
            fullCard.totalLocationCount == 1
            fullCard.upcomingShiftCount == 1
            fullCard.containsKey("contributions")
            (fullCard.contributions as List).isEmpty()

            unlimitedCard != null
            unlimitedCard.organization?.websiteUrl == orgWithoutLogo.websiteUrl()
            unlimitedCard.organization?.logoUrl == null
            unlimitedCard.locationCity == "Denver"
            unlimitedCard.locationTimezone == "America/Denver"
            unlimitedCard.nextShiftId == unlimitedProj.shifts[0].id().toString()
            OffsetDateTime.parse(unlimitedCard.nextShiftEnd as String).toInstant() == unlimitedProj.shifts[0].endTime().toInstant()
            unlimitedCard.nextShiftCapacity == null
            unlimitedCard.remainingSpots == null
            unlimitedCard.totalLocationCount == 1
            unlimitedCard.upcomingShiftCount == 1
        }
    }

    @Unroll
    def "SEARCH | hides non-active, deleted, and restricted-org projects from #endpoint even when matching filters"(String endpoint) {
        given: "one visible active project and hidden projects covering non-active statuses, soft delete, and restricted org states"
        double lon = -107.1234d
        double lat = 37.8123d
        def visibleOrg = dataBuilder.organization().withName("Visible Search Org").asPublic().verified().persist()
        def restrictedOrgs = ["private", "unverified", "pending_review", "suspended", "revoked", "expired"].collectEntries { mode ->
            [(mode): dataBuilder.organization().withName("Restricted ${mode} Org").withRestrictedMode(mode).persist()]
        }
        Map baseAttrs = [
                minAge        : 10,
                maxGroupSize  : 10,
                physicalDemand: PhysicalDemand.LOW,
                contributions : [[type: ContributionType.REMOTE, title: "Remote Helper"]]
        ]
        List specs = [
                baseAttrs + [title: "Visible Project", org: visibleOrg, status: ACTIVE, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Draft Project", org: visibleOrg, status: DRAFT, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Pending Project", org: visibleOrg, status: PENDING, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Flagged Project", org: visibleOrg, status: ProjectStatus.FLAGGED, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Rejected Project", org: visibleOrg, status: ProjectStatus.REJECTED, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]],
                baseAttrs + [title: "Deleted Project", org: visibleOrg, status: ACTIVE, deleted: true, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]]
        ] + restrictedOrgs.collect { mode, restrictedOrg ->
            baseAttrs + [title: "Hidden ${mode} Org Project", org: restrictedOrg, status: ACTIVE, sites: [[lon: lon, lat: lat]], virtualShifts: [[plusDays: 1]]]
        }
        List created = createSearchProjects(specs)
        String visibleId = created[0].project.id().toString()
        Set hiddenIds = created.drop(1).collect { it.project.id().toString() } as Set

        when: "querying #endpoint with matching filters"
        Map filterParams = [
                contributionType: "REMOTE",
                minAge          : 18,
                maxGroupSize    : 2,
                physicalDemand  : "LOW"
        ]
        def response = endpoint == "/projects/search-by-location"
                ? searchProjectsByLocation([lon: lon, lat: lat, radiusMeters: 2000.0d] + filterParams)
                : searchRemoteProjects(filterParams)
        List cards = response.body().content as List
        List returnedIds = cards.collect { it.projectId as String }

        then: "only the visible active project from the public verified org is returned"
        verifyAll {
            response.status == HttpStatus.OK
            returnedIds.contains(visibleId)
            returnedIds.every { !(it in hiddenIds) }
            endpoint != "/projects/search-by-location" || response.body().totalSize == 1
        }

        where:
        endpoint << ["/projects/search-by-location", "/projects/remote"]
    }

    def "READ | public listing search returns enriched fields while hiding non-active and deleted projects"() {
        given: "an active project and non-active or soft-deleted projects sharing the same title"
        String suffix = UUID.randomUUID().toString().take(8)
        String sharedTitle = "Public Enriched Listing ${suffix}"
        def org = dataBuilder.organization().withName("Public Listing Org ${suffix}").asPublic().verified().persist()
        def activeProject = dataBuilder.project()
                .forOrg(org)
                .withTitle(sharedTitle)
                .withDescription("Active project description with at least twenty chars.")
                .withStatus(ACTIVE)
                .withImageUrl("https://cdn.example.org/listing-${suffix}.png")
                .withSlug("listing-${suffix}")
                .withMinAge(12)
                .withMaxGroupSize(6)
                .withPhysicalDemand(PhysicalDemand.LOW)
                .withContribution(ContributionType.DONATION, AvailabilityUnit.ITEM, "Winter Coats", "Clean coats")
                .persist()
        [DRAFT, PENDING, ProjectStatus.FLAGGED, ProjectStatus.REJECTED].each { hiddenStatus ->
            dataBuilder.project()
                    .forOrg(org)
                    .withTitle(sharedTitle)
                    .withDescription("Hidden status project description with at least twenty chars.")
                    .withStatus(hiddenStatus)
                    .persist()
        }
        dataBuilder.project()
                .forOrg(org)
                .withTitle(sharedTitle)
                .withDescription("Soft deleted project description with at least twenty chars.")
                .withStatus(ACTIVE)
                .deleted()
                .persist()

        when: "an anonymous visitor searches GET /projects by title"
        String uri = UriBuilder.of("/projects").queryParam("title", sharedTitle).build().toString()
        def response = client.exchange(HttpRequest.GET(uri), Map)
        List content = response.body().content as List

        then: "only the active non-deleted project is returned with enriched fields"
        verifyAll {
            response.status == HttpStatus.OK
            content.size() == 1
            content[0].id == activeProject.id().toString()
            content[0].imageUrl == "https://cdn.example.org/listing-${suffix}.png"
            content[0].slug == "listing-${suffix}"
            content[0].minAge == 12
            content[0].maxGroupSize == 6
            content[0].physicalDemand == "LOW"
            (content[0].contributions as List).size() == 1
            content[0].contributions[0].contributionType == "DONATION"
            content[0].contributions[0].availabilityUnit == "ITEM"
            content[0].contributions[0].title == "Winter Coats"
        }
    }

    def "SEARCH REMOTE | returns remote and virtual projects without inflating local radius counts and respects filters"() {
        given: "remote-only, virtual-shift, hybrid, expired-virtual, and local-only projects"
        double lon = -107.8801d
        double lat = 37.2753d
        String suffix = UUID.randomUUID().toString().take(8)
        def remoteOrgWithLogo = dataBuilder.organization()
                .withName("Remote Logo Org ${suffix}")
                .withWebsiteUrl("https://remote-org-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/remote-org-${suffix}.png")
                .asPublic()
                .verified()
                .persist()
        def remoteOrgWithoutLogo = dataBuilder.organization()
                .withName("Remote No Logo Org ${suffix}")
                .withWebsiteUrl("https://remote-nologo-${suffix}.example.org")
                .withLogoUrl(null)
                .asPublic()
                .verified()
                .persist()
        def baselineRemoteTotal = searchRemoteProjects(size: 1).body().totalSize as long
        def (remoteContribOnly, virtualShiftOnly, hybridProj, hybridPhysicalOnly, pastVirtualOnly, localOnly) = createSearchProjects([
                [
                        org           : remoteOrgWithLogo,
                        title         : "Remote Contrib Only",
                        minAge        : 12,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [[type: ContributionType.REMOTE, unit: AvailabilityUnit.HOURS, title: "Phone Outreach"]]
                ],
                [
                        org           : remoteOrgWithoutLogo,
                        title         : "Virtual Shift Only",
                        minAge        : 16,
                        maxGroupSize  : 4,
                        physicalDemand: PhysicalDemand.MODERATE,
                        contributions : [[type: ContributionType.SKILL_BASED, unit: AvailabilityUnit.HOURS, title: "Mentoring"]],
                        virtualShifts : [
                                [active: false, capacity: 4],
                                [plusDays: 2, capacity: 6, signups: [[status: "REGISTERED"]]],
                                [plusDays: 4, capacity: 8]
                        ]
                ],
                [
                        title         : "Hybrid Project",
                        minAge        : 18,
                        maxGroupSize  : 10,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [
                                [type: ContributionType.IN_PERSON, title: "Warehouse"],
                                [type: ContributionType.REMOTE, title: "Dispatch"]
                        ],
                        sites         : [[name: "Durango Site", lon: lon, lat: lat, capacity: 10]],
                        virtualShifts : [[plusDays: 3, capacity: 4]]
                ],
                [
                        title        : "Hybrid Physical Only",
                        contributions: [
                                [type: ContributionType.IN_PERSON, title: "Warehouse"],
                                [type: ContributionType.REMOTE, title: "Dispatch"]
                        ],
                        sites        : [[name: "Durango Physical Only Site", lon: lon, lat: lat + 0.002d, capacity: 12]]
                ],
                [
                        title        : "Past Virtual Only",
                        contributions: [[type: ContributionType.IN_PERSON, title: "Past"]],
                        virtualShifts: [[active: false]]
                ],
                [
                        title         : "Local Physical Only",
                        minAge        : 12,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [[type: ContributionType.IN_PERSON, title: "Trail Crew"]],
                        sites         : [[name: "Local Site", lon: lon, lat: lat + 0.001d, capacity: 8]]
                ]
        ])
        Set seededIds = [
                remoteContribOnly,
                virtualShiftOnly,
                hybridProj,
                hybridPhysicalOnly,
                pastVirtualOnly,
                localOnly
        ].collect { it.project.id().toString() } as Set

        when: "querying /projects/remote and /projects/search-by-location"
        def remoteAll = searchRemoteProjects(size: 100)
        def remoteLowFiltered = searchRemoteProjects(contributionType: "REMOTE", minAge: 18, maxGroupSize: 4, physicalDemand: "LOW")
        def remoteTooBigForVirtual = searchRemoteProjects(contributionType: "REMOTE", minAge: 18, maxGroupSize: 5, physicalDemand: "LOW")
        def remoteVirtualFiltered = searchRemoteProjects(contributionType: "SKILL_BASED", minAge: 16, maxGroupSize: 4, physicalDemand: "MODERATE")
        def localResponse = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d)

        List remoteAllSeeded = (remoteAll.body().content as List).findAll { (it.projectId as String) in seededIds }
        Map remoteOnlyCard = remoteAllSeeded.find { it.projectId == remoteContribOnly.project.id().toString() }
        Map virtualCard = remoteAllSeeded.find { it.projectId == virtualShiftOnly.project.id().toString() }
        Map hybridRemoteCard = remoteAllSeeded.find { it.projectId == hybridProj.project.id().toString() }
        Map hybridPhysicalOnlyCard = remoteAllSeeded.find { it.projectId == hybridPhysicalOnly.project.id().toString() }
        List localIds = (localResponse.body().content as List).collect { it.projectId as String }

        then: "remote projects match /projects/remote with enriched fields and never inflate local radius counts"
        verifyAll {
            remoteAll.status == HttpStatus.OK
            remoteAll.body().totalSize == baselineRemoteTotal + 4
            remoteAllSeeded.collect { it.projectId as String } as Set == [
                    remoteContribOnly.project.id().toString(),
                    virtualShiftOnly.project.id().toString(),
                    hybridProj.project.id().toString(),
                    hybridPhysicalOnly.project.id().toString()
            ] as Set

            remoteOnlyCard != null
            remoteOnlyCard.organization?.id == remoteOrgWithLogo.id().toString()
            remoteOnlyCard.organization?.websiteUrl == remoteOrgWithLogo.websiteUrl()
            remoteOnlyCard.organization?.logoUrl == remoteOrgWithLogo.logoUrl()
            remoteOnlyCard.locationId == null
            remoteOnlyCard.locationName == null
            remoteOnlyCard.locationCity == null
            remoteOnlyCard.locationTimezone == null
            remoteOnlyCard.nextShiftId == null
            remoteOnlyCard.nextShiftStart == null
            remoteOnlyCard.nextShiftEnd == null
            remoteOnlyCard.nextShiftCapacity == null
            remoteOnlyCard.remainingSpots == null
            remoteOnlyCard.totalLocationCount == 0
            remoteOnlyCard.upcomingShiftCount == 0
            !remoteOnlyCard.containsKey("distanceMeters")
            !remoteOnlyCard.containsKey("latitude")
            !remoteOnlyCard.containsKey("longitude")

            virtualCard != null
            virtualCard.organization?.id == remoteOrgWithoutLogo.id().toString()
            virtualCard.organization?.websiteUrl == remoteOrgWithoutLogo.websiteUrl()
            virtualCard.organization?.logoUrl == null
            virtualCard.locationCity == null
            virtualCard.locationTimezone == null
            virtualCard.nextShiftId == virtualShiftOnly.virtualShifts[1].id().toString()
            virtualCard.nextShiftStart != null
            OffsetDateTime.parse(virtualCard.nextShiftEnd as String).toInstant() == virtualShiftOnly.virtualShifts[1].endTime().toInstant()
            virtualCard.nextShiftCapacity == 6
            virtualCard.remainingSpots == 5
            virtualCard.totalLocationCount == 0
            virtualCard.upcomingShiftCount == 2

            hybridRemoteCard != null
            hybridRemoteCard.locationId == null
            hybridRemoteCard.locationCity == null
            hybridRemoteCard.locationTimezone == null
            hybridRemoteCard.nextShiftId == hybridProj.virtualShifts[0].id().toString()
            OffsetDateTime.parse(hybridRemoteCard.nextShiftEnd as String).toInstant() == hybridProj.virtualShifts[0].endTime().toInstant()
            hybridRemoteCard.nextShiftCapacity == 4
            hybridRemoteCard.remainingSpots == 4
            hybridRemoteCard.totalLocationCount == 1
            hybridRemoteCard.upcomingShiftCount == 1

            hybridPhysicalOnlyCard != null
            hybridPhysicalOnlyCard.locationId == null
            hybridPhysicalOnlyCard.locationName == null
            hybridPhysicalOnlyCard.locationCity == null
            hybridPhysicalOnlyCard.locationTimezone == null
            hybridPhysicalOnlyCard.nextShiftId == null
            hybridPhysicalOnlyCard.nextShiftStart == null
            hybridPhysicalOnlyCard.nextShiftEnd == null
            hybridPhysicalOnlyCard.nextShiftCapacity == null
            hybridPhysicalOnlyCard.remainingSpots == null
            hybridPhysicalOnlyCard.totalLocationCount == 1
            hybridPhysicalOnlyCard.upcomingShiftCount == 0

            (remoteLowFiltered.body().content as List).findAll { (it.projectId as String) in seededIds }
                    .collect { it.projectId as String } as Set == [
                    remoteContribOnly.project.id().toString(),
                    hybridProj.project.id().toString()
            ] as Set
            (remoteTooBigForVirtual.body().content as List).findAll { (it.projectId as String) in seededIds }
                    .collect { it.projectId as String } == [remoteContribOnly.project.id().toString()]
            (remoteVirtualFiltered.body().content as List).findAll { (it.projectId as String) in seededIds }
                    .collect { it.projectId as String } == [virtualShiftOnly.project.id().toString()]

            localResponse.status == HttpStatus.OK
            localResponse.body().totalSize == 3
            localIds == [
                    hybridProj.project.id().toString(),
                    localOnly.project.id().toString(),
                    hybridPhysicalOnly.project.id().toString()
            ]
        }
    }

    @Unroll
    def "SEARCH | #endpoint caps oversized size=500, rejects legacy sort=title,asc, and normalizes #caseName pageable"(
            String endpoint,
            String caseName,
            Pageable requestedPageable,
            int expectedSize
    ) {
        given: "an active remote and local project"
        double lon = -104.9903d
        double lat = 39.7392d
        createSearchProjects([
                [
                        title        : "Normalized Search Project",
                        contributions: [[type: ContributionType.REMOTE, title: "Dispatch"]],
                        sites        : [[name: "Denver Site", lon: lon, lat: lat, capacity: 5]],
                        virtualShifts: [[plusDays: 1, capacity: 5]]
                ]
        ])

        when: "querying #endpoint via HTTP with oversized size=500"
        def httpResp = endpoint == "/projects/search-by-location"
                ? searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 5000.0d, size: 500)
                : searchRemoteProjects(size: 500)

        and: "calling the service method directly with #caseName pageable"
        Page servicePage = endpoint == "/projects/search-by-location"
                ? projectService.searchByLocation(
                        spatialMappingService.toPoint(lon, lat),
                        5000.0d,
                        ProjectSearchFilters.empty(),
                        false,
                        requestedPageable
                )
                : projectService.searchRemote(ProjectSearchFilters.empty(), requestedPageable)

        then: "HTTP returns 200 OK with capped size and service normalizes pageable without sort"
        verifyAll {
            httpResp.status == HttpStatus.OK
            httpResp.body().pageable.size == 100
            servicePage.pageable.size == expectedSize
            servicePage.pageable.sort.orderBy.isEmpty()
        }

        when: "querying #endpoint via HTTP with legacy sort=title,asc"
        if (endpoint == "/projects/search-by-location") {
            searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 5000.0d, sort: "title,asc")
        } else {
            searchRemoteProjects(sort: "title,asc")
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        [endpoint, pageCase] << [
                ["/projects/search-by-location", "/projects/remote"],
                [
                        [caseName: "unpaged", requestedPageable: Pageable.unpaged(), expectedSize: 20],
                        [caseName: "oversized title sorted", requestedPageable: Pageable.from(0, 500, Sort.of(Sort.Order.asc("title"))), expectedSize: 100],
                        [caseName: "oversized distance sorted", requestedPageable: Pageable.from(0, 500, Sort.of(Sort.Order.asc("distance"))), expectedSize: 100]
                ]
        ].combinations()
        caseName = pageCase.caseName
        requestedPageable = pageCase.requestedPageable
        expectedSize = pageCase.expectedSize
    }

    @Unroll
    def "SEARCH BY LOCATION | excludes active projects from #orgMode organizations"(String orgMode) {
        given: "an active project under a #orgMode org and one under a public verified org at the same isolated point"
        double lon = 12.3456d
        double lat = 45.6789d
        def restrictedOrg = persistRestrictedOrg(orgMode)
        def visibleOrg = dataBuilder.organization()
                .withName("Visible Search Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def (hiddenEntry) = createSearchProjects(org: restrictedOrg, [
                [title: "Hidden Search ${orgMode}", sites: [[name: "Hidden Site", lon: lon, lat: lat]]]
        ])
        def (visibleEntry) = createSearchProjects(org: visibleOrg, [
                [title: "Visible Search ${orgMode}", sites: [[name: "Visible Site", lon: lon, lat: lat]]]
        ])

        when: "searching projects by location anonymously"
        def response = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 1000.0d, size: 100)
        List<String> returnedIds = (response.body().content as List)*.projectId.collect { it.toString() }

        then: "only the public verified org project is returned"
        verifyAll {
            response.status == HttpStatus.OK
            returnedIds.contains(visibleEntry.project.id().toString())
            !returnedIds.contains(hiddenEntry.project.id().toString())
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "SEARCH | #endpoint keeps ongoing shifts visible while excluding ended shifts"(String endpoint) {
        given: "one active project with an ongoing shift plus an ended shift, and one project with only an ended shift"
        double lon = -106.8175d
        double lat = 39.1911d
        boolean isLocationSearch = endpoint == "/projects/search-by-location"
        def (ongoingProj, endedProj) = createSearchProjects([
                [
                        title        : "Ongoing Search Project",
                        sites        : isLocationSearch
                                ? [[name: "Ongoing Site", lon: lon, lat: lat, shifts: [[active: false], [ongoing: true, capacity: 7]]]]
                                : [],
                        virtualShifts: isLocationSearch
                                ? []
                                : [[active: false], [ongoing: true, capacity: 7]]
                ],
                [
                        title        : "Ended Search Project",
                        sites        : isLocationSearch
                                ? [[name: "Ended Site", lon: lon, lat: lat, shifts: [[active: false]]]]
                                : [],
                        virtualShifts: isLocationSearch
                                ? []
                                : [[active: false]]
                ]
        ])

        when: "querying #endpoint"
        def response = isLocationSearch
                ? searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 1000.0d, size: 100)
                : searchRemoteProjects(size: 100)
        List cards = response.body().content as List
        Map ongoingCard = cards.find { it.projectId == ongoingProj.project.id().toString() }
        Map endedCard = cards.find { it.projectId == endedProj.project.id().toString() }
        def expectedShift = isLocationSearch
                ? ongoingProj.shifts[1]
                : ongoingProj.virtualShifts[1]

        then: "ongoing shift project is returned with ongoing shift details and ended-only project is excluded"
        verifyAll {
            response.status == HttpStatus.OK
            ongoingCard != null
            ongoingCard.nextShiftId == expectedShift.id().toString()
            OffsetDateTime.parse(ongoingCard.nextShiftStart as String).toInstant() == expectedShift.startTime().toInstant()
            OffsetDateTime.parse(ongoingCard.nextShiftEnd as String).toInstant() == expectedShift.endTime().toInstant()
            ongoingCard.nextShiftCapacity == 7
            ongoingCard.remainingSpots == 7
            ongoingCard.totalLocationCount == (isLocationSearch ? 1 : 0)
            ongoingCard.upcomingShiftCount == 1
            endedCard == null
        }

        where:
        endpoint << ["/projects/search-by-location", "/projects/remote"]
    }

    @Unroll
    def "KEYWORD | #endpoint matches title, description, and org name, escapes LIKE wildcards, ignores blank, and excludes hidden"(
            String endpoint
    ) {
        given: "projects matching by title, description, org name, literal LIKE chars, and hidden projects"
        double lon = -108.5501d
        double lat = 39.0639d
        String token = UUID.randomUUID().toString().take(8)
        boolean isLocationSearch = endpoint == "/projects/search-by-location"
        Map siteSpec = isLocationSearch ? [sites: [[name: "KW Site", lon: lon, lat: lat]]] : [virtualShifts: [[plusDays: 1]]]

        def matchingOrg = dataBuilder.organization()
                .withName("RiverWatch ${token} Guild")
                .asPublic()
                .verified()
                .persist()
        def plainOrg = dataBuilder.organization()
                .withName("Plain Org ${token}")
                .asPublic()
                .verified()
                .persist()
        def privateOrg = dataBuilder.organization()
                .withName("Private Org ${token}")
                .withRestrictedMode("private")
                .persist()

        def (titleMatch, descMatch, orgMatch, percentMatch, underscoreMatch, backslashMatch, plainProj, draftHidden, privateHidden) = createSearchProjects([
                siteSpec + [org: plainOrg, title: "Cedar ${token} Cleanup"],
                siteSpec + [org: plainOrg, title: "Generic Title A ${token}", description: "Bring sturdy boots for ${token} Trail Repair work."],
                siteSpec + [org: matchingOrg, title: "Generic Title B ${token}"],
                siteSpec + [org: plainOrg, title: "100% Pure ${token}"],
                siteSpec + [org: plainOrg, title: "Team_Alpha ${token}"],
                siteSpec + [org: plainOrg, title: "Path\\North ${token}"],
                siteSpec + [org: plainOrg, title: "Unrelated ${token}"],
                siteSpec + [org: plainOrg, status: DRAFT, title: "Draft ${token} Trail"],
                siteSpec + [org: privateOrg, title: "Private ${token} Trail"]
        ])
        Set seededIds = [
                titleMatch, descMatch, orgMatch, percentMatch, underscoreMatch, backslashMatch, plainProj, draftHidden, privateHidden
        ].collect { it.project.id().toString() } as Set

        def callEndpoint = { String kw ->
            isLocationSearch
                    ? searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: kw, size: 100)
                    : searchRemoteProjects(keyword: kw, size: 100)
        }

        when: "searching by case-insensitive title, description, org name, literal LIKE chars, and blank"
        def titleResp = callEndpoint("cEdAr ${token}")
        def descResp = callEndpoint("trail repair")
        def orgResp = callEndpoint("riverwatch ${token}")
        def percentResp = callEndpoint("100%")
        def underscoreResp = callEndpoint("Team_Alpha")
        def backslashResp = callEndpoint("Path\\North")
        def blankResp = callEndpoint("   ")
        def maxLenResp = callEndpoint("x" * 200)

        List titleIds = (titleResp.body().content as List).collect { it.projectId as String }
        List descIds = (descResp.body().content as List).collect { it.projectId as String }.findAll { it in seededIds }
        List orgIds = (orgResp.body().content as List).collect { it.projectId as String }
        List percentIds = (percentResp.body().content as List).collect { it.projectId as String }.findAll { it in seededIds }
        List underscoreIds = (underscoreResp.body().content as List).collect { it.projectId as String }.findAll { it in seededIds }
        List backslashIds = (backslashResp.body().content as List).collect { it.projectId as String }.findAll { it in seededIds }
        List blankIds = (blankResp.body().content as List).collect { it.projectId as String }.findAll { it in seededIds }

        then: "keyword filters accurately and excludes hidden/deleted/restricted projects"
        verifyAll {
            titleResp.status == HttpStatus.OK
            titleIds == [titleMatch.project.id().toString()]
            !isLocationSearch || titleResp.body().totalSize == 1

            descIds == [descMatch.project.id().toString()]
            orgIds == [orgMatch.project.id().toString()]
            percentIds == [percentMatch.project.id().toString()]
            underscoreIds == [underscoreMatch.project.id().toString()]
            backslashIds == [backslashMatch.project.id().toString()]

            blankIds.size() == 7
            !blankIds.contains(draftHidden.project.id().toString())
            !blankIds.contains(privateHidden.project.id().toString())
            maxLenResp.status == HttpStatus.OK
        }

        where:
        endpoint << ["/projects/search-by-location", "/projects/remote"]
    }

    @Unroll
    def "KEYWORD | rejects #scenario on #endpoint with 400 Bad Request"(String endpoint, String scenario, String badKeyword) {
        when: "searching #endpoint with #scenario"
        if (endpoint == "/projects/search-by-location") {
            searchProjectsByLocation(lon: -104.9903d, lat: 39.7392d, radiusMeters: 1000.0d, keyword: badKeyword)
        } else {
            searchRemoteProjects(keyword: badKeyword)
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        endpoint                      | scenario     | badKeyword
        "/projects/search-by-location" | "length 201" | "k" * 201
        "/projects/search-by-location" | "null byte"  | "abc\u0000def"
        "/projects/remote"             | "length 201" | "k" * 201
        "/projects/remote"             | "null byte"  | "abc\u0000def"
    }

    def "DATE RANGE & TIMEZONE | handles local venue timezone vs UTC, midnight bounds, DST, open-ended, ongoing, and invalid timezones"() {
        given: "location projects in America/Denver and invalid/blank timezones plus remote projects in UTC"
        double lon = -109.1234d
        double lat = 38.5733d
        String token = UUID.randomUUID().toString().take(8)
        int futureYear = LocalDate.now(ZoneOffset.UTC).getYear() + 1
        LocalDate june15 = LocalDate.of(futureYear, 6, 15)
        LocalDate june16 = LocalDate.of(futureYear, 6, 16)
        LocalDate dstDay = LocalDate.of(futureYear, 11, 1).with(TemporalAdjusters.firstInMonth(DayOfWeek.SUNDAY))
        // Future summer MDT (UTC-6): June 15 21:00 MDT = June 16 03:00 UTC
        OffsetDateTime denverEveningStart = june16.atTime(3, 0).atOffset(ZoneOffset.UTC)
        OffsetDateTime denverEveningEnd = june16.atTime(5, 0).atOffset(ZoneOffset.UTC)
        // Future DST fall-back day in America/Denver (first Sunday of November): 23:30 MST (UTC-7) = next day 06:30 UTC
        OffsetDateTime dstEveningStart = dstDay.plusDays(1).atTime(6, 30).atOffset(ZoneOffset.UTC)
        OffsetDateTime dstEveningEnd = dstDay.plusDays(1).atTime(7, 30).atOffset(ZoneOffset.UTC)
        // Multi-day shift spanning June 10..20 UTC
        OffsetDateTime multiStart = LocalDate.of(futureYear, 6, 10).atTime(12, 0).atOffset(ZoneOffset.UTC)
        OffsetDateTime multiEnd = LocalDate.of(futureYear, 6, 20).atTime(12, 0).atOffset(ZoneOffset.UTC)
        // Exact midnight boundary ending at June 15 00:00 MDT (06:00Z)
        OffsetDateTime endsAtMidnightStart = june15.atTime(4, 0).atOffset(ZoneOffset.UTC)
        OffsetDateTime endsAtMidnightEnd = june15.atTime(6, 0).atOffset(ZoneOffset.UTC)
        LocalDate todayUtc = OffsetDateTime.now(ZoneOffset.UTC).toLocalDate()

        def (denverEvening, dstProj, multiDayProj, endsAtMidnightProj, invalidTzProj, whitespaceTzProj, paddedTzProj, ongoingProj) = createSearchProjects([
                [title: "DenverEvening ${token}", sites: [[name: "Denver", timezone: "America/Denver", lon: lon, lat: lat, startTime: denverEveningStart, endTime: denverEveningEnd]]],
                [title: "DstEvening ${token}", sites: [[name: "DenverDST", timezone: "America/Denver", lon: lon, lat: lat, startTime: dstEveningStart, endTime: dstEveningEnd]]],
                [title: "MultiDay ${token}", sites: [[name: "Multi", timezone: "UTC", lon: lon, lat: lat, startTime: multiStart, endTime: multiEnd]]],
                [title: "MidnightEnd ${token}", sites: [[name: "Midnight", timezone: "America/Denver", lon: lon, lat: lat, startTime: endsAtMidnightStart, endTime: endsAtMidnightEnd]]],
                [title: "InvalidTz ${token}", sites: [[name: "BadTZ", timezone: "Mars/Olympus", lon: lon, lat: lat, startTime: denverEveningStart, endTime: denverEveningEnd]]],
                [title: "BlankTz ${token}", sites: [[name: "BlankTZ", timezone: "   ", lon: lon, lat: lat, startTime: denverEveningStart, endTime: denverEveningEnd]]],
                [title: "PaddedTz ${token}", sites: [[name: "PaddedTZ", timezone: "  America/Denver  ", lon: lon, lat: lat, startTime: denverEveningStart, endTime: denverEveningEnd]]],
                [title: "OngoingLoc ${token}", sites: [[name: "Now", timezone: "UTC", lon: lon, lat: lat, ongoing: true]]]
        ])

        def (remoteJune15Utc, remoteJune16Utc, remoteOngoing, remoteShiftless) = createSearchProjects([
                [title: "Remote15 ${token}", virtualShifts: [[startTime: june15.atTime(22, 0).atOffset(ZoneOffset.UTC), endTime: june15.atTime(23, 30).atOffset(ZoneOffset.UTC)]]],
                [title: "Remote16 ${token}", virtualShifts: [[startTime: denverEveningStart, endTime: denverEveningEnd]]],
                [title: "RemoteNow ${token}", virtualShifts: [[ongoing: true]]],
                [title: "RemoteShiftless ${token}", contributions: [[type: ContributionType.REMOTE, title: "Async"]]]
        ])

        when: "querying single-day future dates on location and remote"
        def locJune15 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token, startDate: june15.toString(), endDate: june15.toString())
        def locJune16 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token, startDate: june16.toString(), endDate: june16.toString())
        def locDstNov7 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token, startDate: dstDay.toString(), endDate: dstDay.toString())
        def locStartOnly = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token, startDate: dstDay.toString())
        def locEndOnly = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token, endDate: todayUtc.plusDays(2).toString())
        def remoteJune15 = searchRemoteProjects(keyword: token, startDate: june15.toString(), endDate: june15.toString())
        def remoteJune16 = searchRemoteProjects(keyword: token, startDate: june16.toString(), endDate: june16.toString())
        def remoteToday = searchRemoteProjects(keyword: token, startDate: todayUtc.toString(), endDate: todayUtc.toString())

        then: "timezone conversion, half-open midnight bounds, fallback to UTC, open-ended, and ongoing shifts work"
        verifyAll {
            locJune15.status == HttpStatus.OK
            (locJune15.body().content as List)*.projectId as Set == [
                    denverEvening.project.id().toString(),
                    paddedTzProj.project.id().toString(),
                    multiDayProj.project.id().toString()
            ] as Set
            (locJune16.body().content as List)*.projectId as Set == [
                    invalidTzProj.project.id().toString(),
                    whitespaceTzProj.project.id().toString(),
                    multiDayProj.project.id().toString()
            ] as Set
            (locDstNov7.body().content as List)*.projectId == [dstProj.project.id().toString()]
            (locStartOnly.body().content as List)*.projectId == [dstProj.project.id().toString()]
            (locEndOnly.body().content as List)*.projectId == [ongoingProj.project.id().toString()]

            remoteJune15.status == HttpStatus.OK
            (remoteJune15.body().content as List)*.projectId == [remoteJune15Utc.project.id().toString()]
            (remoteJune16.body().content as List)*.projectId == [remoteJune16Utc.project.id().toString()]
            (remoteToday.body().content as List)*.projectId == [remoteOngoing.project.id().toString()]
            !((remoteJune15.body().content as List)*.projectId).contains(remoteShiftless.project.id().toString())
            !((locJune15.body().content as List)*.projectId).contains(endsAtMidnightProj.project.id().toString())
        }
    }

    @Unroll
    def "DATE RANGE | rejects #scenario on #endpoint with 400 Bad Request"(
            String endpoint,
            String scenario,
            Map dateParams
    ) {
        when: "calling #endpoint with #scenario"
        if (endpoint == "/projects/search-by-location") {
            searchProjectsByLocation([lon: -104.9903d, lat: 39.7392d, radiusMeters: 1000.0d] + dateParams)
        } else {
            searchRemoteProjects(dateParams)
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        endpoint                       | scenario              | dateParams
        "/projects/search-by-location" | "startDate > endDate" | [startDate: "2027-06-20", endDate: "2027-06-10"]
        "/projects/search-by-location" | "malformed date"      | [startDate: "2027-13-45"]
        "/projects/search-by-location" | "extreme future year" | [startDate: "999999-01-01"]
        "/projects/search-by-location" | "year before 1900"    | [startDate: "1899-12-31"]
        "/projects/search-by-location" | "year after 2100"     | [endDate: "2101-01-01"]
        "/projects/remote"             | "startDate > endDate" | [startDate: "2027-06-20", endDate: "2027-06-10"]
        "/projects/remote"             | "malformed date"      | [endDate: "not-a-date"]
        "/projects/remote"             | "extreme future year" | [endDate: "999999-01-01"]
        "/projects/remote"             | "year before 1900"    | [startDate: "1899-12-31"]
        "/projects/remote"             | "year after 2100"     | [endDate: "2101-01-01"]
    }

    @Unroll
    def "GROUP CAPACITY | #endpoint enforces remaining shift/slot capacity, group_size, guests, deleted users, and project limits"(
            String endpoint
    ) {
        given: "projects with group_size signups, guest signups, inactive statuses, deleted users, slotted shifts, and project maxGroupSize"
        double lon = -110.2512d
        double lat = 37.4567d
        String token = UUID.randomUUID().toString().take(8)
        boolean isLocationSearch = endpoint == "/projects/search-by-location"
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC)
        OffsetDateTime day1Start = now.plusDays(1).withHour(14).withMinute(0).withSecond(0).truncatedTo(ChronoUnit.SECONDS)
        OffsetDateTime day3Start = now.plusDays(3).withHour(14).withMinute(0).withSecond(0).truncatedTo(ChronoUnit.SECONDS)

        def buildSpec = { String title, Map extra ->
            if (isLocationSearch) {
                def site = [name: "${title} Site", lon: lon, lat: lat] + (extra.shiftSpec as Map)
                return [title: "${title} ${token}", maxGroupSize: extra.projectMaxGroup] + [sites: [site]]
            }
            return [title: "${title} ${token}", maxGroupSize: extra.projectMaxGroup] + [virtualShifts: [extra.shiftSpec as Map]]
        }

        // Exact boundary: cap 10 - (groupSize 4 + guest groupSize 3) = 3 remaining. CANCELLED(5), NO_SHOW(5), deletedUser(5) ignored.
        def (exactBoundary, oneShort, slottedSplit, slottedShiftCapTight, allSlotsEnded, multiDayOtherSlots, projLimitTight) = createSearchProjects([
                buildSpec("Exact3", [
                        projectMaxGroup: 10,
                        shiftSpec      : [
                                plusDays: 1,
                                capacity: 10,
                                signups : [
                                        [status: "REGISTERED", groupSize: 4],
                                        [status: "ATTENDED", groupSize: 3, guest: true],
                                        [status: "CANCELLED", groupSize: 5],
                                        [status: "NO_SHOW", groupSize: 5, guest: true],
                                        [status: "REGISTERED", groupSize: 5, deletedUser: true]
                                ]
                        ]
                ]),
                buildSpec("Short2", [
                        projectMaxGroup: 10,
                        shiftSpec      : [
                                plusDays: 1,
                                capacity: 10,
                                signups : [
                                        [status: "REGISTERED", groupSize: 5],
                                        [status: "ATTENDED", groupSize: 3, guest: true]
                                ]
                        ]
                ]),
                buildSpec("SlottedSplit", [
                        projectMaxGroup: 10,
                        shiftSpec      : [
                                plusDays: 1,
                                capacity: 10,
                                slots   : [
                                        [title: "Slot1", offsetMinutes: 0, capacity: 4, signups: [[groupSize: 3]]],
                                        [
                                                title        : "Slot2",
                                                offsetMinutes: 60,
                                                capacity     : 5,
                                                signups      : [
                                                        [groupSize: 2, guest: true],
                                                        [status: "REGISTERED", groupSize: 4, deletedUser: true]
                                                ]
                                        ]
                                ]
                        ]
                ]),
                buildSpec("SlottedTightShift", [
                        projectMaxGroup: 10,
                        shiftSpec      : [
                                plusDays: 1,
                                capacity: 4,
                                slots   : [
                                        [title: "BigSlot", offsetMinutes: 0, capacity: 10, signups: [[groupSize: 2]]]
                                ]
                        ]
                ]),
                buildSpec("AllSlotsEnded", [
                        projectMaxGroup: 10,
                        shiftSpec      : [
                                plusDays: 2,
                                capacity: 10,
                                slots   : [[title: "PastSlot", active: false, capacity: 10]]
                        ]
                ]),
                buildSpec("MultiDaySlotGap", [
                        projectMaxGroup: 10,
                        shiftSpec      : [
                                startTime: day1Start,
                                endTime  : day3Start.plusHours(2),
                                capacity : 2,
                                slots    : [
                                        [title: "Day1Slot", startTime: day1Start, endTime: day1Start.plusHours(1), capacity: 2],
                                        [title: "Day3Slot", startTime: day3Start, endTime: day3Start.plusHours(1), capacity: 2]
                                ]
                        ]
                ]),
                buildSpec("ProjCap2", [
                        projectMaxGroup: 2,
                        shiftSpec      : [plusDays: 1, capacity: null]
                ])
        ])
        Map remoteFullVirtual = isLocationSearch
                ? null
                : createSearchProjects([[
                        title        : "RemoteFullVirtual ${token}",
                        maxGroupSize : 10,
                        contributions: [[type: ContributionType.REMOTE, title: "Remote"]],
                        virtualShifts: [[plusDays: 1, capacity: 5, signups: [[groupSize: 3]]]]
                ]])[0]

        def callEndpoint = { Map extraParams ->
            isLocationSearch
                    ? searchProjectsByLocation([lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token] + extraParams)
                    : searchRemoteProjects([keyword: token] + extraParams)
        }

        when: "querying with maxGroupSize=3, maxGroupSize=4, no maxGroupSize, and day2 date without maxGroupSize"
        def group3Resp = callEndpoint([maxGroupSize: 3])
        def group4Resp = callEndpoint([maxGroupSize: 4])
        def unfilteredResp = callEndpoint([:])
        String day2 = now.plusDays(2).toLocalDate().toString()
        def day2NoGroupResp = callEndpoint([startDate: day2, endDate: day2])

        then: "exact boundary, slotted capacity, ended-slot exclusion, slot-date gaps, and project cap are enforced"
        verifyAll {
            (group3Resp.body().content as List)*.projectId as Set == [
                    exactBoundary.project.id().toString(),
                    slottedSplit.project.id().toString()
            ] as Set
            !((group3Resp.body().content as List)*.projectId).contains(oneShort.project.id().toString())
            !((group3Resp.body().content as List)*.projectId).contains(slottedShiftCapTight.project.id().toString())
            (group4Resp.body().content as List)*.projectId.isEmpty()
            !((unfilteredResp.body().content as List)*.projectId).contains(allSlotsEnded.project.id().toString())
            !((day2NoGroupResp.body().content as List)*.projectId).contains(multiDayOtherSlots.project.id().toString())
            ((unfilteredResp.body().content as List)*.projectId).contains(projLimitTight.project.id().toString())
            isLocationSearch || ((unfilteredResp.body().content as List)*.projectId).contains(remoteFullVirtual.project.id().toString())
            isLocationSearch || !((group3Resp.body().content as List)*.projectId).contains(remoteFullVirtual.project.id().toString())
        }

        where:
        endpoint << ["/projects/search-by-location", "/projects/remote"]
    }

    def "SAME VENUE & SAME SHIFT | never mixes distance, dates, or capacity across separate venues or shifts"() {
        given: "projects with mismatched venue/date/capacity combinations"
        double lon = -111.8910d
        double lat = 40.7608d
        String token = UUID.randomUUID().toString().take(8)
        LocalDate targetDay = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).toLocalDate()
        LocalDate otherDay = targetDay.plusDays(3)
        OffsetDateTime targetStart = targetDay.atTime(18, 0).atOffset(ZoneOffset.UTC)
        OffsetDateTime targetEnd = targetStart.plusHours(2)
        OffsetDateTime otherStart = otherDay.atTime(18, 0).atOffset(ZoneOffset.UTC)
        OffsetDateTime otherEnd = otherStart.plusHours(2)

        def (venueMismatch, shiftMismatch, validSame) = createSearchProjects([
                [
                        title: "VenueMismatch ${token}",
                        sites: [
                                [name: "NearFull", lon: lon, lat: lat, startTime: targetStart, endTime: targetEnd, capacity: 2, signups: [[groupSize: 2]]],
                                [name: "FarOpen", lon: lon + 0.5d, lat: lat + 0.5d, startTime: targetStart, endTime: targetEnd, capacity: 10]
                        ]
                ],
                [
                        title        : "ShiftMismatch ${token}",
                        sites        : [[
                                name  : "SameVenue",
                                lon   : lon,
                                lat   : lat,
                                shifts: [
                                        [startTime: targetStart, endTime: targetEnd, capacity: 2, signups: [[groupSize: 2]]],
                                        [startTime: otherStart, endTime: otherEnd, capacity: 10]
                                ]
                        ]],
                        virtualShifts: [
                                [startTime: targetStart, endTime: targetEnd, capacity: 2, signups: [[groupSize: 2]]],
                                [startTime: otherStart, endTime: otherEnd, capacity: 10]
                        ]
                ],
                [
                        title        : "ValidMatch ${token}",
                        sites        : [[name: "ValidSite", lon: lon, lat: lat, startTime: targetStart, endTime: targetEnd, capacity: 5, signups: [[groupSize: 2]]]],
                        virtualShifts: [[startTime: targetStart, endTime: targetEnd, capacity: 5, signups: [[groupSize: 2]]]]
                ]
        ])

        when: "searching on targetDay with maxGroupSize=3 on both endpoints"
        def locResp = searchProjectsByLocation(
                lon: lon,
                lat: lat,
                radiusMeters: 2000.0d,
                keyword: token,
                startDate: targetDay.toString(),
                endDate: targetDay.toString(),
                maxGroupSize: 3
        )
        def remoteResp = searchRemoteProjects(
                keyword: token,
                startDate: targetDay.toString(),
                endDate: targetDay.toString(),
                maxGroupSize: 3
        )
        def locOtherDay = searchProjectsByLocation(
                lon: lon,
                lat: lat,
                radiusMeters: 2000.0d,
                keyword: token,
                startDate: otherDay.toString(),
                endDate: otherDay.toString(),
                maxGroupSize: 3
        )

        then: "only the project where the same venue and same shift satisfy all criteria matches"
        verifyAll {
            (locResp.body().content as List)*.projectId == [validSame.project.id().toString()]
            !((locResp.body().content as List)*.projectId).contains(venueMismatch.project.id().toString())
            (remoteResp.body().content as List)*.projectId == [validSame.project.id().toString()]
            (locOtherDay.body().content as List)*.projectId == [shiftMismatch.project.id().toString()]
        }
    }

    def "SORTING & PAGINATION | supports NEAREST, SOONEST, NEWEST (NULLS LAST), stable pagination, and rejects invalid sort/page/size"() {
        given: "projects with distinct distances, shift times, createdAt timestamps (including null), and multi-venue soonest"
        double lon = -112.4510d
        double lat = 41.2230d
        String token = UUID.randomUUID().toString().take(8)
        OffsetDateTime baseTime = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)

        def (nearLateOld, farSoonNew, midSoonNullCreated) = createSearchProjects([
                [
                        title        : "NearLateOld ${token}",
                        createdAt    : baseTime.minusDays(10),
                        sites        : [
                                [name: "CloseLater", lon: lon, lat: lat, startTime: baseTime.plusDays(4), endTime: baseTime.plusDays(4).plusHours(2)],
                                [name: "MediumEarlier", lon: lon, lat: lat + 0.01d, startTime: baseTime.plusDays(1), endTime: baseTime.plusDays(1).plusHours(2)]
                        ],
                        virtualShifts: [[startTime: baseTime.plusDays(3), endTime: baseTime.plusDays(3).plusHours(2)]]
                ],
                [
                        title        : "FarSoonNew ${token}",
                        createdAt    : baseTime.minusDays(1),
                        sites        : [[name: "FarSoon", lon: lon, lat: lat + 0.02d, startTime: baseTime, endTime: baseTime.plusHours(2)]],
                        virtualShifts: [[startTime: baseTime, endTime: baseTime.plusHours(2)]]
                ],
                [
                        title        : "MidNullCreated ${token}",
                        createdAt    : null,
                        sites        : [[name: "MidSite", lon: lon, lat: lat + 0.005d, startTime: baseTime.plusDays(2), endTime: baseTime.plusDays(2).plusHours(2)]],
                        virtualShifts: [[startTime: baseTime.plusDays(2), endTime: baseTime.plusDays(2).plusHours(2)]]
                ]
        ])

        when: "querying location search with default/NEAREST, blank sort, SOONEST, NEWEST, and paging"
        def locDefault = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 10000.0d, keyword: token)
        def locBlankSort = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 10000.0d, keyword: token, sort: "")
        def locSoonest = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 10000.0d, keyword: token, sort: "SOONEST")
        def locNewestPage0 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 10000.0d, keyword: token, sort: "NEWEST", page: 0, size: 2)
        def locNewestPage1 = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 10000.0d, keyword: token, sort: "NEWEST", page: 1, size: 2)

        and: "querying remote search with default/SOONEST, blank sort, and NEWEST"
        def remoteDefault = searchRemoteProjects(keyword: token)
        def remoteBlankSort = searchRemoteProjects(keyword: token, sort: "")
        def remoteNewestPage0 = searchRemoteProjects(keyword: token, sort: "NEWEST", page: 0, size: 2)
        def remoteNewestPage1 = searchRemoteProjects(keyword: token, sort: "NEWEST", page: 1, size: 2)

        then: "sort orders, soonest venue selection, NULLS LAST, and pagination totals are exact"
        List locSoonestCards = locSoonest.body().content as List
        List locNewestAll = ((locNewestPage0.body().content as List) + (locNewestPage1.body().content as List))*.projectId
        List remoteNewestAll = ((remoteNewestPage0.body().content as List) + (remoteNewestPage1.body().content as List))*.projectId
        verifyAll {
            (locDefault.body().content as List)*.projectId == [
                    nearLateOld.project.id().toString(),
                    midSoonNullCreated.project.id().toString(),
                    farSoonNew.project.id().toString()
            ]
            (locDefault.body().content as List)[0].locationName == "CloseLater"

            locBlankSort.status == HttpStatus.OK
            (locBlankSort.body().content as List)*.projectId == [
                    nearLateOld.project.id().toString(),
                    midSoonNullCreated.project.id().toString(),
                    farSoonNew.project.id().toString()
            ]

            locSoonestCards*.projectId == [
                    farSoonNew.project.id().toString(),
                    nearLateOld.project.id().toString(),
                    midSoonNullCreated.project.id().toString()
            ]
            locSoonestCards[1].locationName == "MediumEarlier"

            locNewestPage0.body().totalSize == 3
            locNewestPage1.body().totalSize == 3
            locNewestAll == [
                    farSoonNew.project.id().toString(),
                    nearLateOld.project.id().toString(),
                    midSoonNullCreated.project.id().toString()
            ]

            (remoteDefault.body().content as List)*.projectId == [
                    farSoonNew.project.id().toString(),
                    midSoonNullCreated.project.id().toString(),
                    nearLateOld.project.id().toString()
            ]
            remoteBlankSort.status == HttpStatus.OK
            (remoteBlankSort.body().content as List)*.projectId == [
                    farSoonNew.project.id().toString(),
                    midSoonNullCreated.project.id().toString(),
                    nearLateOld.project.id().toString()
            ]
            remoteNewestPage0.body().totalSize == 3
            remoteNewestPage1.body().totalSize == 3
            remoteNewestAll == [
                    farSoonNew.project.id().toString(),
                    nearLateOld.project.id().toString(),
                    midSoonNullCreated.project.id().toString()
            ]
        }
    }

    @Unroll
    def "SORTING & PAGINATION | rejects #scenario on #endpoint with 400 Bad Request"(
            String endpoint,
            String scenario,
            Map params
    ) {
        when: "calling #endpoint with #scenario"
        if (endpoint == "/projects/search-by-location") {
            searchProjectsByLocation([lon: -104.9903d, lat: 39.7392d, radiusMeters: 1000.0d] + params)
        } else {
            searchRemoteProjects(params)
        }

        then: "400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        [endpoint, testCase] << (
                [
                        ["/projects/search-by-location", "/projects/remote"],
                        [
                                [scenario: "invalid sort enum", params: [sort: "FASTEST"]],
                                [scenario: "title sort", params: [sort: "title"]],
                                [scenario: "distance sort", params: [sort: "distance"]],
                                [scenario: "negative page", params: [page: -1]],
                                [scenario: "zero size", params: [size: 0]]
                        ]
                ].combinations() + [["/projects/remote", [scenario: "NEAREST sort", params: [sort: "NEAREST"]]]]
        )
        scenario = testCase.scenario
        params = testCase.params
    }

    @Unroll
    def "COMBINED FILTERS | #endpoint applies keyword, dates, remaining capacity, contributionType, minAge, physicalDemand, and sort together"(
            String endpoint
    ) {
        given: "matching project and near-miss projects failing one filter at a time"
        double lon = -113.1000d
        double lat = 39.8000d
        String token = UUID.randomUUID().toString().take(8)
        boolean isLocationSearch = endpoint == "/projects/search-by-location"
        OffsetDateTime targetStart = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4).withHour(16).withMinute(0).withSecond(0).truncatedTo(ChronoUnit.SECONDS)
        LocalDate targetDate = targetStart.toLocalDate()

        def makeSpec = { String name, Map overrides ->
            Map base = [
                    title         : "Harbor ${name} ${token}",
                    minAge        : 16,
                    maxGroupSize  : 6,
                    physicalDemand: PhysicalDemand.LOW,
                    contributions : [[type: isLocationSearch ? ContributionType.IN_PERSON : ContributionType.SKILL_BASED, title: "Helper"]]
            ] + overrides
            Map shiftSpec = [startTime: targetStart, endTime: targetStart.plusHours(2), capacity: 6, signups: [[groupSize: 2]]] + (overrides.shiftOverrides as Map ?: [:])
            base.remove("shiftOverrides")
            if (isLocationSearch) {
                base.sites = [[name: "${name} Site", lon: lon, lat: lat, timezone: "UTC"] + shiftSpec]
            } else {
                base.virtualShifts = [shiftSpec]
            }
            return base
        }

        def (matchProj, wrongKeyword, wrongDate, wrongCap, wrongContrib, wrongAge, wrongDemand) = createSearchProjects([
                makeSpec("Match", [:]),
                makeSpec("Other", [title: "Mountain ${token}"]),
                makeSpec("WrongDate", [shiftOverrides: [startTime: targetStart.plusDays(3), endTime: targetStart.plusDays(3).plusHours(2)]]),
                makeSpec("WrongCap", [shiftOverrides: [signups: [[groupSize: 4]]]]),
                makeSpec("WrongContrib", [contributions: [[type: ContributionType.DONATION, title: "Goods"]]]),
                makeSpec("WrongAge", [minAge: 21]),
                makeSpec("WrongDemand", [physicalDemand: PhysicalDemand.HIGH])
        ])

        when: "querying #endpoint with all filters combined"
        Map query = [
                keyword         : "Harbor",
                startDate       : targetDate.toString(),
                endDate         : targetDate.toString(),
                maxGroupSize    : 4,
                contributionType: isLocationSearch ? "IN_PERSON" : "SKILL_BASED",
                minAge          : 18,
                physicalDemand  : "LOW",
                sort            : "SOONEST"
        ]
        def response = isLocationSearch
                ? searchProjectsByLocation([lon: lon, lat: lat, radiusMeters: 2000.0d] + query)
                : searchRemoteProjects(query)

        then: "only the project satisfying every filter is returned"
        List ids = (response.body().content as List)*.projectId
        verifyAll {
            response.status == HttpStatus.OK
            ids.contains(matchProj.project.id().toString())
            !ids.contains(wrongKeyword.project.id().toString())
            !ids.contains(wrongDate.project.id().toString())
            !ids.contains(wrongCap.project.id().toString())
            !ids.contains(wrongContrib.project.id().toString())
            !ids.contains(wrongAge.project.id().toString())
            !ids.contains(wrongDemand.project.id().toString())
            !isLocationSearch || response.body().totalSize == 1
        }

        where:
        endpoint << ["/projects/search-by-location", "/projects/remote"]
    }

    @Unroll
    def "SEARCH BY LOCATION | sort #sortMode with #dateWindow returns expected cards, order, and totalSize"() {
        given: "five active projects spanning distinct distances, shift times, creation times, and date boundaries"
        double lon = -114.1000d
        double lat = 40.1000d
        String token = UUID.randomUUID().toString().take(8)
        OffsetDateTime baseDay = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4).withHour(15).withMinute(0).withSecond(0).truncatedTo(ChronoUnit.SECONDS)

        def (tooEarly, nearLate, midSoon, farMid, veryFuture) = createSearchProjects([
                [
                        title    : "TooEarly ${token}",
                        createdAt: baseDay.minusDays(12),
                        sites    : [[name: "EarlySite", lon: lon, lat: lat + 0.005d, timezone: "UTC", startTime: baseDay.minusDays(3), endTime: baseDay.minusDays(3).plusHours(2)]]
                ],
                [
                        title    : "NearLate ${token}",
                        createdAt: baseDay.minusDays(10),
                        sites    : [[name: "NearSite", lon: lon, lat: lat, timezone: "UTC", startTime: baseDay.plusDays(4), endTime: baseDay.plusDays(4).plusHours(2)]]
                ],
                [
                        title    : "MidSoon ${token}",
                        createdAt: baseDay.minusDays(5),
                        sites    : [[name: "MidSite", lon: lon, lat: lat + 0.01d, timezone: "UTC", startTime: baseDay.plusDays(1), endTime: baseDay.plusDays(1).plusHours(2)]]
                ],
                [
                        title    : "FarMid ${token}",
                        createdAt: baseDay.minusDays(2),
                        sites    : [[name: "FarSite", lon: lon, lat: lat + 0.02d, timezone: "UTC", startTime: baseDay.plusDays(2), endTime: baseDay.plusDays(2).plusHours(2)]]
                ],
                [
                        title    : "VeryFuture ${token}",
                        createdAt: baseDay.minusDays(1),
                        sites    : [[name: "FutureSite", lon: lon, lat: lat + 0.03d, timezone: "UTC", startTime: baseDay.plusDays(10), endTime: baseDay.plusDays(10).plusHours(2)]]
                ]
        ])

        LocalDate windowStart = baseDay.plusDays(1).toLocalDate()
        LocalDate windowEnd = baseDay.plusDays(4).toLocalDate()
        Map queryParams = [lon: lon, lat: lat, radiusMeters: 10000.0d, keyword: token, sort: sortMode.name()]
        if (dateWindow in [DATE_WINDOW_START, DATE_WINDOW_BOTH]) {
            queryParams.startDate = windowStart.toString()
        }
        if (dateWindow in [DATE_WINDOW_END, DATE_WINDOW_BOTH]) {
            queryParams.endDate = windowEnd.toString()
        }

        boolean includesTooEarly = dateWindow in [DATE_WINDOW_NONE, DATE_WINDOW_END]
        boolean includesVeryFuture = dateWindow in [DATE_WINDOW_NONE, DATE_WINDOW_START]
        List expectedEntries = (switch (sortMode) {
            case ProjectSearchSort.NEAREST -> [nearLate, tooEarly, midSoon, farMid, veryFuture]
            case ProjectSearchSort.SOONEST -> [tooEarly, midSoon, farMid, nearLate, veryFuture]
            case ProjectSearchSort.NEWEST -> [veryFuture, farMid, midSoon, nearLate, tooEarly]
        }).findAll { entry ->
            (entry != tooEarly || includesTooEarly) && (entry != veryFuture || includesVeryFuture)
        }
        List<String> expectedIds = expectedEntries.collect { it.project.id().toString() }

        when: "searching by location for #sortMode and #dateWindow"
        def response = searchProjectsByLocation(queryParams)
        List cards = response.body().content as List

        then: "cards, order, and total count match"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().totalSize == expectedIds.size()
            cards*.projectId == expectedIds
        }

        where:
        [sortMode, dateWindow] << [
                ProjectSearchSort.values() as List,
                [DATE_WINDOW_NONE, DATE_WINDOW_START, DATE_WINDOW_END, DATE_WINDOW_BOTH]
        ].combinations()
    }

    def "SEARCH BY LOCATION | project with past and upcoming shifts at one venue returns earliest upcoming shift once"() {
        given: "one project at one venue with multiple past shifts and multiple upcoming shifts"
        double lon = -114.5000d
        double lat = 40.5000d
        String token = UUID.randomUUID().toString().take(8)
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        def (entry) = createSearchProjects([
                [
                        title: "MultiShift ${token}",
                        sites: [[
                                name  : "SingleVenue",
                                lon   : lon,
                                lat   : lat,
                                shifts: [
                                        [startTime: now.minusDays(5), endTime: now.minusDays(5).plusHours(2)],
                                        [startTime: now.minusDays(2), endTime: now.minusDays(2).plusHours(2)],
                                        [startTime: now.plusDays(4), endTime: now.plusDays(4).plusHours(2)],
                                        [startTime: now.plusDays(1), endTime: now.plusDays(1).plusHours(2)],
                                        [startTime: now.plusDays(7), endTime: now.plusDays(7).plusHours(2)]
                                ]
                        ]]
                ]
        ])
        def earliestUpcoming = entry.shifts[3]

        when: "searching by location"
        def response = searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 2000.0d, keyword: token)
        List cards = response.body().content as List

        then: "one card is returned with totalSize 1 and the earliest upcoming shift"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().totalSize == 1
            cards.size() == 1
            cards[0].projectId == entry.project.id().toString()
            cards[0].nextShiftId == earliestUpcoming.id().toString()
        }
    }

    def "removing a location with no shifts clears its links"() {
        given: "a location with no shifts linked to an organization and a project"
        def org = dataBuilder.organization().withName("Cascade Org").asPublic().verified().persist()
        def project = dataBuilder.project().forOrg(org).withTitle("Cascade Project").withStatus(ACTIVE).persist()
        def shiftlessLoc = dataBuilder.location().withName("Shiftless Loc").atPoint(-104.99, 39.74).persist()
        dataBuilder.linkOrganizationToLocation(org.id(), shiftlessLoc.id())
        dataBuilder.addProjectLocation(project, shiftlessLoc)

        when: "deleting the shiftless location directly"
        long projLinksBefore = countJoinRows(PROJECT_LOCATIONS_TABLE, shiftlessLoc.id())
        long orgLinksBefore = countJoinRows(ORG_LOCATIONS_TABLE, shiftlessLoc.id())
        deleteLocationRow(shiftlessLoc.id())
        long projLinksAfter = countJoinRows(PROJECT_LOCATIONS_TABLE, shiftlessLoc.id())
        long orgLinksAfter = countJoinRows(ORG_LOCATIONS_TABLE, shiftlessLoc.id())

        then: "links in project_locations and organization_locations cascade out"
        verifyAll {
            projLinksBefore == 1L
            orgLinksBefore == 1L
            projLinksAfter == 0L
            orgLinksAfter == 0L
        }
    }

    def "removing a location that still has a shift is blocked"() {
        given: "a location linked to a project and referenced by a shift"
        def org = dataBuilder.organization().withName("Blocked Org").asPublic().verified().persist()
        def project = dataBuilder.project().forOrg(org).withTitle("Blocked Project").withStatus(ACTIVE).persist()
        def shiftedLoc = dataBuilder.location().withName("Shifted Loc").atPoint(-104.98, 39.75).persist()
        dataBuilder.linkOrganizationToLocation(org.id(), shiftedLoc.id())
        dataBuilder.addProjectLocation(project, shiftedLoc)
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        dataBuilder.shift().forProject(project).atLocation(shiftedLoc).withTimes(start, start.plusHours(2)).persist()

        when: "attempting to delete the location referenced by a shift"
        deleteLocationRow(shiftedLoc.id())

        then: "the foreign key constraint blocks deletion"
        def ex = thrown(SQLException)
        ex.SQLState == "23503"
    }

    def "QUERY PLANS | location search uses expected indexes and computes distance once"() {
        given: "a project with 60 past shifts and 1 upcoming shift at a venue inside a rolled-back transaction"
        Query searchMeta = ProjectRepository.getMethod(
                "searchByLocation",
                Point,
                double,
                ContributionType,
                Integer,
                Integer,
                PhysicalDemand,
                String,
                LocalDate,
                LocalDate,
                ProjectSearchSort,
                Pageable
        ).getAnnotation(Query)

        String noDatePlan = ""
        String countPlan = ""
        String startDatePlan = ""
        String verbosePlan = ""
        String pastShiftsAnalyze = ""

        when: "running EXPLAIN with seqscan disabled after ANALYZE"
        rawDataSource.connection.withCloseable { Connection conn ->
            boolean prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                seedProjectPlanFixtures(conn)
                prepareProjectPlanSession(conn)

                Map baseBindings = [
                        point           : "SRID=4326;POINT(-104.9903 39.7392)",
                        radiusMeters    : 20000.0d,
                        contributionType: null,
                        minAge          : null,
                        maxGroupSize    : null,
                        physicalDemand  : null,
                        keywordPattern  : null,
                        startDate       : null,
                        endDate         : null,
                        sort            : "NEAREST"
                ]

                noDatePlan = explainNamedQuery(conn, searchMeta.value(), baseBindings, EXPLAIN_PREFIX, SEARCH_NULL_TYPES)
                countPlan = explainNamedQuery(conn, searchMeta.countQuery(), baseBindings, EXPLAIN_PREFIX, SEARCH_NULL_TYPES)
                pastShiftsAnalyze = explainNamedQuery(conn, searchMeta.value(), baseBindings, "EXPLAIN (ANALYZE, BUFFERS) ", SEARCH_NULL_TYPES)
                startDatePlan = explainNamedQuery(conn, searchMeta.value(), baseBindings + [
                        startDate: SqlDate.valueOf(LocalDate.now(ZoneOffset.UTC))
                ], EXPLAIN_PREFIX, SEARCH_NULL_TYPES)
                verbosePlan = explainNamedQuery(conn, searchMeta.value(), baseBindings, "EXPLAIN (VERBOSE) ", SEARCH_NULL_TYPES)
            } finally {
                conn.rollback()
                conn.autoCommit = prevAutoCommit
            }
        }

        String outerPlanSection = verbosePlan.readLines().takeWhile { !it.contains("Subquery Scan on project_") }.join("\n")
        String lateralLimitNode = extractPlanNode(pastShiftsAnalyze, "->  Limit")
        String shiftScanNode = extractPlanNode(pastShiftsAnalyze, IDX_SHIFTS_END_TIME)

        then: "spatial, join, and end_time shift indexes are used, LATERAL limits shifts, and ST_Distance stays inside the subquery"
        verifyAll {
            searchMeta.value().count("ST_Distance(") == 1
            noDatePlan.contains(IDX_LOCATIONS_GEOM)
            noDatePlan.contains(IDX_PROJECT_LOCATIONS)
            noDatePlan.contains(IDX_SHIFTS_END_TIME)
            countPlan.contains(IDX_LOCATIONS_GEOM)
            countPlan.contains(IDX_PROJECT_LOCATIONS)
            countPlan.contains(IDX_SHIFTS_END_TIME)
            startDatePlan.contains(IDX_SHIFTS_END_TIME)
            pastShiftsAnalyze.contains(IDX_SHIFTS_END_TIME)
            lateralLimitNode.contains(IDX_SHIFTS_END_TIME)
            shiftScanNode.contains("Index Cond:")
            shiftScanNode.contains("end_time >= now()")
            !shiftScanNode.contains("Rows Removed by Filter:")
            !outerPlanSection.contains("st_distance")
            verbosePlan.contains("st_distance")
        }
    }

    private static void seedProjectPlanFixtures(Connection conn) {
        UUID orgId = UUID.randomUUID()
        UUID projId = UUID.randomUUID()
        UUID locId = UUID.randomUUID()
        conn.prepareStatement(
                "INSERT INTO organizations (id, name, is_public, verification_status, organization_type) VALUES (?, 'Plan Search Org', TRUE, 'VERIFIED', 'PARTNER')"
        ).withCloseable { stmt ->
            stmt.setObject(1, orgId)
            stmt.executeUpdate()
        }
        conn.prepareStatement(
                "INSERT INTO locations (id, name, address_line, city, country_code, timezone, geom) VALUES (?, 'Plan Venue', '100 Main', 'Denver', 'US', 'America/Denver', ST_GeographyFromText('POINT(-104.9903 39.7392)'))"
        ).withCloseable { stmt ->
            stmt.setObject(1, locId)
            stmt.executeUpdate()
        }
        conn.prepareStatement(
                "INSERT INTO projects (id, organization_id, title, description, project_type, status) VALUES (?, ?, 'Plan Project', 'Description with at least twenty characters.', 'STANDARD', 'ACTIVE')"
        ).withCloseable { stmt ->
            stmt.setObject(1, projId)
            stmt.setObject(2, orgId)
            stmt.executeUpdate()
        }
        conn.prepareStatement(
                "INSERT INTO project_locations (project_id, location_id) VALUES (?, ?)"
        ).withCloseable { stmt ->
            stmt.setObject(1, projId)
            stmt.setObject(2, locId)
            stmt.executeUpdate()
        }
        conn.prepareStatement(
                "INSERT INTO shifts (id, project_id, is_virtual, location_id, start_time, end_time, capacity) VALUES (?, ?, FALSE, ?, ?, ?, 10)"
        ).withCloseable { stmt ->
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)
            (1..60).each { i ->
                OffsetDateTime pastStart = now.minusDays(i + 1)
                stmt.setObject(1, UUID.randomUUID())
                stmt.setObject(2, projId)
                stmt.setObject(3, locId)
                stmt.setObject(4, pastStart)
                stmt.setObject(5, pastStart.plusHours(2))
                stmt.addBatch()
            }
            stmt.setObject(1, UUID.randomUUID())
            stmt.setObject(2, projId)
            stmt.setObject(3, locId)
            stmt.setObject(4, now.plusDays(2))
            stmt.setObject(5, now.plusDays(2).plusHours(2))
            stmt.addBatch()
            stmt.executeBatch()
        }
    }

    private static void prepareProjectPlanSession(Connection conn) {
        conn.createStatement().withCloseable { stmt ->
            stmt.execute("ANALYZE organizations")
            stmt.execute("ANALYZE locations")
            stmt.execute("ANALYZE projects")
            stmt.execute("ANALYZE project_locations")
            stmt.execute("ANALYZE shifts")
            stmt.execute("SET LOCAL enable_seqscan = off")
        }
    }

    private static String extractPlanNode(String plan, String marker) {
        List<String> lines = plan.readLines()
        int startIdx = lines.findIndexOf { it.contains(marker) }
        if (startIdx < 0) {
            return ""
        }
        int arrowIdx = lines[startIdx].indexOf("->")
        int baseIndent = arrowIdx >= 0 ? arrowIdx : lines[startIdx].takeWhile { it == ' ' }.length()
        List<String> nodeLines = [lines[startIdx]]
        for (int i = startIdx + 1; i < lines.size(); i++) {
            String line = lines[i]
            int lineIndent = line.takeWhile { it == ' ' }.length()
            if (line.contains("->") && lineIndent <= baseIndent) {
                break
            }
            if (!line.startsWith(" ") && !line.isBlank()) {
                break
            }
            nodeLines.add(line)
        }
        return nodeLines.join("\n")
    }

    private long countJoinRows(String tableName, UUID locationId) {
        String sql = switch (tableName) {
            case PROJECT_LOCATIONS_TABLE -> "SELECT COUNT(*) FROM project_locations WHERE location_id = ?"
            case ORG_LOCATIONS_TABLE -> "SELECT COUNT(*) FROM organization_locations WHERE location_id = ?"
            default -> throw new IllegalArgumentException("Unsupported join table: " + tableName)
        }
        try (Connection conn = dataBuilder.rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, locationId)
            try (ResultSet rs = stmt.executeQuery()) {
                rs.next()
                return rs.getLong(1)
            }
        }
    }

    private void deleteLocationRow(UUID locationId) {
        try (Connection conn = dataBuilder.rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("DELETE FROM locations WHERE id = ?")) {
            stmt.setObject(1, locationId)
            stmt.executeUpdate()
        }
    }
}
