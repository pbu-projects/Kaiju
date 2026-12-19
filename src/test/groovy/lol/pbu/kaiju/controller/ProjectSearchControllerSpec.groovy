package lol.pbu.kaiju.controller

import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.Location
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.model.AvailabilityUnit
import lol.pbu.kaiju.model.ContributionType
import lol.pbu.kaiju.model.PhysicalDemand
import lol.pbu.kaiju.model.ProjectSearchFilters
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.repository.UserRepository
import lol.pbu.kaiju.service.ProjectService
import lol.pbu.kaiju.service.SpatialMappingService
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

import static lol.pbu.kaiju.model.ProjectStatus.ACTIVE
import static lol.pbu.kaiju.model.ProjectStatus.DRAFT
import static lol.pbu.kaiju.model.ProjectStatus.PENDING
import static lol.pbu.kaiju.model.ProjectType.STANDARD

@MicronautTest(transactional = false)
class ProjectSearchControllerSpec extends BaseControllerSpec {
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
                .withDescription("Description with at least twenty characters here.")
                .withType(STANDARD)
                .withStatus((spec.status ?: ACTIVE) as ProjectStatus)
                .withImageUrl(spec.imageUrl as String)
                .withSlug(spec.slug as String)
                .withMinAge(spec.minAge as Integer)
                .withMaxGroupSize(spec.maxGroupSize as Integer)
                .withPhysicalDemand(spec.physicalDemand as PhysicalDemand)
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

    private def createSearchShift(Project project, Location loc, Map shiftSpec, OffsetDateTime now) {
        boolean activeShift = shiftSpec.active != null ? shiftSpec.active : true
        OffsetDateTime start
        OffsetDateTime end
        if (shiftSpec.ongoing) {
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
        createSearchSignups(shift.id(), (shiftSpec.signups as List<Map>) ?: [], now)
        shift
    }

    private void createSearchSignups(UUID shiftId, List<Map> signups, OffsetDateTime now) {
        signups.each { Map signup ->
            def user = dataBuilder.user().asStandardUser().persist()
            if (signup.deletedUser) {
                dataBuilder.trackUser(user.id())
                userRepository.softDeleteById(user.id(), now.minusHours(1))
            }
            dataBuilder.addShiftSignup(shiftId, user.id(), (signup.status ?: "REGISTERED") as String)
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
    def "SEARCH | should reject invalid coordinates: lon=#lon, lat=#lat, rad=#rad"(double lon, double lat, double rad) {
        when: "searching projects by location with invalid coordinates or radius via HTTP GET"
        searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: rad, asAdmin: true)

        then: "a 400 Bad Request exception is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        lon    | lat   | rad
        -190.0 | 0.0   | 1000.0
        195.0  | 0.0   | 1000.0
        0.0    | -95.0 | 1000.0
        0.0    | 95.0  | 1000.0
        0.0    | 0.0   | -1.0
        0.0    | 0.0   | 600000.0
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
                        sites         : [[name: "Site 3", lon: lon, lat: lat + 0.002d]]
                ],
                [
                        title         : "Unrestricted",
                        minAge        : null,
                        maxGroupSize  : null,
                        physicalDemand: null,
                        contributions : [
                                [type: ContributionType.EVENT_SUPPORT, title: "Check-in"]
                        ],
                        sites         : [[name: "Site 4", lon: lon, lat: lat + 0.003d]]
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
                new ProjectSearchFilters(ContributionType.IN_PERSON, null, null, null),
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
        def baselineRemoteTotal = searchRemoteProjects(size: 1).body().totalSize as long
        def (remoteContribOnly, virtualShiftOnly, hybridProj, hybridPhysicalOnly, pastVirtualOnly, localOnly) = createSearchProjects([
                [
                        title         : "Remote Contrib Only",
                        minAge        : 12,
                        maxGroupSize  : 8,
                        physicalDemand: PhysicalDemand.LOW,
                        contributions : [[type: ContributionType.REMOTE, unit: AvailabilityUnit.HOURS, title: "Phone Outreach"]]
                ],
                [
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
        def remoteLowFiltered = searchRemoteProjects(contributionType: "REMOTE", minAge: 18, maxGroupSize: 5, physicalDemand: "LOW")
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
    def "SEARCH | #endpoint accepts client sort without crashing and normalizes #caseName pageable"(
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

        when: "querying #endpoint via HTTP with sort=title,asc and oversized size=500"
        def httpResp = endpoint == "/projects/search-by-location"
                ? searchProjectsByLocation(lon: lon, lat: lat, radiusMeters: 5000.0d, sort: "title,asc", size: 500)
                : searchRemoteProjects(sort: "title,asc", size: 500)

        and: "calling the service method directly with #caseName pageable"
        Page servicePage = endpoint == "/projects/search-by-location"
                ? projectService.searchByLocation(
                        spatialMappingService.toPoint(lon, lat),
                        5000.0d,
                        new ProjectSearchFilters(null, null, null, null),
                        false,
                        requestedPageable
                )
                : projectService.searchRemote(new ProjectSearchFilters(null, null, null, null), requestedPageable)

        then: "HTTP returns 200 OK with capped size and service normalizes pageable without sort"
        verifyAll {
            httpResp.status == HttpStatus.OK
            httpResp.body().pageable.size == 100
            servicePage.pageable.size == expectedSize
            servicePage.pageable.sort.orderBy.isEmpty()
        }

        where:
        endpoint                      | caseName            | requestedPageable                                             | expectedSize
        "/projects/search-by-location" | "unpaged"           | Pageable.unpaged()                                            | 20
        "/projects/search-by-location" | "oversized sorted"  | Pageable.from(0, 500, Sort.of(Sort.Order.asc("title")))       | 100
        "/projects/remote"             | "unpaged"           | Pageable.unpaged()                                            | 20
        "/projects/remote"             | "oversized sorted"  | Pageable.from(0, 500, Sort.of(Sort.Order.asc("title")))       | 100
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
}
