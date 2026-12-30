package lol.pbu.kaiju.organization

import io.micronaut.core.type.Argument
import io.micronaut.data.annotation.Query
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.shared.Text
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Point
import spock.lang.Unroll

import java.sql.Connection
import java.util.UUID

@MicronautTest(transactional = false)
class OrganizationSearchControllerSpec extends BaseControllerSpec {

    private static final String IDX_ORG_NAME_LOWER_TRIM = "idx_organizations_name_lower_trim"
    private static final String IDX_ORG_NAME_TRGM = "idx_organizations_name_trgm"
    private static final String IDX_ORG_LOCATIONS = "idx_organization_locations_location_org"
    private static final String IDX_ORG_REGIONS = "idx_organization_regions_region_org"
    private static final String MODE_EXACT = "exact"
    private static final String STATE_PUBLIC_PARTNER = "public_verified_partner"
    private static final String SALVATION_TERM = "Salvation"
    private static final List<Map<String, String>> SPECIAL_QUERY_CASES = [
            [query: "100%",        expectedName: "100% Volunteer Initiative", distractor: "100X Volunteer Initiative"],
            [query: "Special_Ops", expectedName: "Special_Ops Outreach",      distractor: "SpecialXOps Outreach"],
            [query: "Back\\Slash", expectedName: "Back\\Slash Org",           distractor: "BackXSlash Org"],
            [query: "Trek\\",      expectedName: "Trek\\ End",                distractor: "Trek End"],
            [query: "café",        expectedName: "Café Hope",                 distractor: "Cafe Hopeless"],
            [query: "Café",        expectedName: "Café Hope",                 distractor: null],
            [query: "AI",          expectedName: "AI Helpers",                distractor: "Alpha Helpers"],
            [query: "Co",          expectedName: "Co Builders",               distractor: "Delta Builders"],
            [query: "Q",           expectedName: "Q Relief",                  distractor: "Zebra Relief"]
    ]

    @Inject
    OrganizationController organizationController

    @Inject
    JsonMapper jsonMapper

    static class PageResponse<T> {
        List<T> content = []
        int totalSize

        boolean isEmpty() {
            content == null || content.isEmpty()
        }
    }

    private PageResponse<Organization> toPage(Map body) {
        if (!body) {
            return new PageResponse<Organization>(content: [], totalSize: 0)
        }
        List items = (body.content as List) ?: []
        List<Organization> orgs = items.collect { Map item ->
            List<Location> locations = item.locations != null
                    ? jsonMapper.readValue(jsonMapper.writeValueAsString(item.locations), Argument.listOf(Location))
                    : null
            new Organization(
                    item.id ? UUID.fromString(item.id as String) : null,
                    item.name as String,
                    item.websiteUrl as String,
                    item.logoUrl as String,
                    item.parentId ? UUID.fromString(item.parentId as String) : null,
                    item.isPublic != null ? (item.isPublic as Boolean) : true,
                    item.verificationStatus ? VerificationStatus.valueOf(item.verificationStatus as String) : null,
                    null,
                    locations
            )
        }
        int total = body.totalSize != null ? (body.totalSize as int) : orgs.size()
        new PageResponse<Organization>(content: orgs, totalSize: total)
    }

    private PageResponse<Organization> searchByName(String name, boolean exact = false, Pageable pageable = null) {
        def builder = UriBuilder.of("/organizations/search-by-name")
                .queryParam("name", name)
                .queryParam("exact", exact)
        if (pageable != null && !pageable.isUnpaged()) {
            builder.queryParam("page", pageable.number)
            builder.queryParam("size", pageable.size)
            if (pageable.sort != null && !pageable.sort.orderBy.isEmpty()) {
                pageable.sort.orderBy.each { order ->
                    builder.queryParam("sort", "${order.property},${order.direction.name().toLowerCase()}")
                }
            }
        }
        def uri = builder.build().toString()
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET(uri)), Map)
        toPage(response.body())
    }

    private PageResponse<Organization> searchByLocation(double longitude, double latitude, double radiusMeters, Pageable pageable = null) {
        def builder = UriBuilder.of("/organizations/search-by-location")
                .queryParam("longitude", longitude)
                .queryParam("latitude", latitude)
                .queryParam("radiusMeters", radiusMeters)
        if (pageable != null && !pageable.isUnpaged()) {
            builder.queryParam("page", pageable.number)
            builder.queryParam("size", pageable.size)
            if (pageable.sort != null && !pageable.sort.orderBy.isEmpty()) {
                pageable.sort.orderBy.each { order ->
                    builder.queryParam("sort", "${order.property},${order.direction.name().toLowerCase()}")
                }
            }
        }
        def uri = builder.build().toString()
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET(uri)), Map)
        toPage(response.body())
    }

    private PageResponse<Organization> searchByRegion(UUID regionId, Pageable pageable = null) {
        def builder = UriBuilder.of("/organizations/search-by-region")
                .queryParam("regionId", regionId)
        if (pageable != null && !pageable.isUnpaged()) {
            builder.queryParam("page", pageable.number)
            builder.queryParam("size", pageable.size)
            if (pageable.sort != null && !pageable.sort.orderBy.isEmpty()) {
                pageable.sort.orderBy.each { order ->
                    builder.queryParam("sort", "${order.property},${order.direction.name().toLowerCase()}")
                }
            }
        }
        def uri = builder.build().toString()
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET(uri)), Map)
        toPage(response.body())
    }

    /********** SEARCH Tests **********/

    def "SEARCH BY NAME | exact search with double quotes should return strictly the exact organization"() {
        given: "a cluster of organizations with similar names (Salvation Army variations)"
        def names = [
                "The Salvation Army",
                "The Salvation Army - Denver Citadel Corps",
                "The Salvation Army - Aurora Corps Community Center",
                "The Salvation Army - Colorado Springs Corps",
                "The Salvation Army Intermountain Division",
                "Salvation Army Family Store",
                "Salvation Army Emergency Disaster Services",
                "Friends of The Salvation Army"
        ]
        names.each { orgName ->
            dataBuilder.organization().withName(orgName).asPublic().verified().persist()
        }

        when: "searching with double quotes for exact parent name"
        PageResponse<Organization> results = searchByName('"The Salvation Army"', false, Pageable.from(0, 10))

        then: "only the exact match is returned"
        verifyAll {
            results.content.size() == 1
            results.content[0].name == "The Salvation Army"
        }
    }

    def "SEARCH BY NAME | exact search with single quotes should return strictly the exact organization"() {
        given: "a cluster of organizations with similar names"
        def names = [
                "The Salvation Army",
                "The Salvation Army - Denver Citadel Corps",
                "Salvation Army Family Store"
        ]
        names.each { orgName ->
            dataBuilder.organization().withName(orgName).asPublic().verified().persist()
        }

        when: "searching with single quotes for exact name"
        PageResponse<Organization> results = searchByName("'The Salvation Army'", false, Pageable.from(0, 10))

        then: "only the exact match is returned"
        verifyAll {
            results.content.size() == 1
            results.content[0].name == "The Salvation Army"
        }
    }

    def "SEARCH BY NAME | exact search with exact=true parameter should return strictly the exact organization"() {
        given: "organizations with similar names"
        def names = [
                "The Salvation Army",
                "The Salvation Army - Denver Citadel Corps",
                "Salvation Army Family Store"
        ]
        names.each { orgName ->
            dataBuilder.organization().withName(orgName).asPublic().verified().persist()
        }

        when: "searching with exact=true flag"
        PageResponse<Organization> results = searchByName("The Salvation Army", true, Pageable.from(0, 10))

        then: "only the exact match is returned"
        verifyAll {
            results.content.size() == 1
            results.content[0].name == "The Salvation Army"
        }
    }

    def "SEARCH BY NAME | case-insensitive exact search should match regardless of casing"() {
        given: "an organization with mixed case"
        dataBuilder.organization().withName("The Salvation Army").asPublic().verified().persist()
        dataBuilder.organization().withName("The Salvation Army - Denver Citadel Corps").asPublic().verified().persist()

        when: "searching with lowercase quoted string"
        PageResponse<Organization> results = searchByName('"the salvation army"', false, Pageable.from(0, 10))

        then: "it matches the organization case-insensitively"
        verifyAll {
            results.content.size() == 1
            results.content[0].name == "The Salvation Army"
        }
    }

    def "SEARCH BY NAME | ranked search for 'Salvation Army' without quotes should return all matches with exact/prefix/word-boundary ranked at the top"() {
        given: "a rich cluster of Salvation Army organizations"
        def names = [
                "Friends of The Salvation Army",
                "The Salvation Army - Aurora Corps Community Center",
                "Salvation Army Family Store",
                "The Salvation Army Intermountain Division",
                "The Salvation Army",
                "The Salvation Army - Denver Citadel Corps",
                "Salvation Army Emergency Disaster Services",
                "Red Cross Unrelated Org"
        ]
        names.each { orgName ->
            dataBuilder.organization().withName(orgName).asPublic().verified().persist()
        }

        when: "performing a non-exact ranked search"
        PageResponse<Organization> results = searchByName("Salvation Army", false, Pageable.from(0, 20))

        then: "all 7 Salvation Army organizations are returned, ranked at the very top"
        verifyAll(results) {
            content.size() == 7
            content.every { it.name().contains("Salvation Army") }
            content[0].name() == "The Salvation Army"
        }
    }

    def "SEARCH BY NAME | prefix search 'The Salvation Army -' should return only Corps branches"() {
        given: "a cluster of organizations"
        def names = [
                "The Salvation Army",
                "The Salvation Army - Denver Citadel Corps",
                "The Salvation Army - Aurora Corps Community Center",
                "The Salvation Army Intermountain Division",
                "Salvation Army Family Store"
        ]
        names.each { orgName ->
            dataBuilder.organization().withName(orgName).asPublic().verified().persist()
        }

        when: "searching for branch prefix"
        PageResponse<Organization> results = searchByName("The Salvation Army -", false, Pageable.from(0, 10))

        then: "only the two Corps branches are returned"
        verifyAll {
            results.content.size() == 2
            results.content.collect { it.name() }.sort() == [
                    "The Salvation Army - Aurora Corps Community Center",
                    "The Salvation Army - Denver Citadel Corps"
            ]
        }
    }

    def "SEARCH BY NAME | blank or empty search query should return empty page"() {
        when: "searching with blank string"
        PageResponse<Organization> results = searchByName("   ", false, Pageable.from(0, 10))

        then: "an empty page is returned"
        results.content.isEmpty()
    }

    def "SEARCH BY NAME | non-matching query should return empty page"() {
        when: "searching for non-existent name"
        PageResponse<Organization> results = searchByName("NonExistentOrgXYZ999", false, Pageable.from(0, 10))

        then: "an empty page is returned"
        results.content.isEmpty()
    }

    def "SEARCH BY LOCATION | should query organizations by location coordinates, returning closest first"() {
        given: "3 organizations at varying distances from Denver center (-104.9903, 39.7392)"
        def locNear = dataBuilder.location()
                .withName("Loc Near")
                .withAddressLine("123 St")
                .withCity("Denver")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7572)
                .persist()
        def orgNear = dataBuilder.organization()
                .withName("Org Near Denver")
                .asPublic()
                .verified()
                .withLocation(locNear)
                .persist()
        def orgNearId = orgNear.id()

        def locMid = dataBuilder.location()
                .withName("Loc Mid")
                .withAddressLine("456 St")
                .withCity("Denver")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.8292)
                .persist()
        def orgMid = dataBuilder.organization()
                .withName("Org Mid Distance")
                .asPublic()
                .verified()
                .withLocation(locMid)
                .persist()
        def orgMidId = orgMid.id()

        def locFar = dataBuilder.location()
                .withName("Loc Far")
                .withAddressLine("789 St")
                .withCity("Boulder")
                .withCountryCode("US")
                .atPoint(-105.2705, 40.0150)
                .persist()
        dataBuilder.organization()
                .withName("Org Far Boulder")
                .asPublic()
                .verified()
                .withLocation(locFar)
                .persist()

        when: "searching within 15 km of Denver center"
        PageResponse<Organization> results = searchByLocation(-104.9903, 39.7392, 15000, Pageable.from(0, 10))

        then: "Near and Mid orgs are returned, Far is excluded, ordered by distance"
        verifyAll {
            results.content.size() == 2
            results.content[0].id() == orgNearId
            results.content[1].id() == orgMidId
        }
    }

    @Unroll
    def "SEARCH | #searchType returns hydrated locations for matching organizations"() {
        given: "a public verified organization linked to two detailed locations and a region"
        String suffix = UUID.randomUUID().toString().take(8)
        def loc1 = dataBuilder.location()
                .withName("SearchLoc1 ${suffix}")
                .withAddress("101 Main St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Step-free entry")
                .persist()
        def loc2 = dataBuilder.location()
                .withName("SearchLoc2 ${suffix}")
                .withAddress("202 Oak Ave", "Denver", "CO", "80203", "US")
                .atPoint(-104.9850d, 39.7400d)
                .withTimezone("America/Denver")
                .withAccessibilityNotes("Elevator access")
                .persist()
        def org = dataBuilder.organization()
                .withName("Hydrated Search Org ${suffix}")
                .asPublic()
                .verified()
                .withLocation(loc1)
                .withLocation(loc2)
                .persist()
        def region = dataBuilder.region().withName("Hydrated Search Region ${suffix}").persist()
        dataBuilder.linkOrganizationToRegion(org.id(), region.id())

        when: "searching by #searchType"
        PageResponse<Organization> results = switch (searchType) {
            case "name" -> searchByName("Hydrated Search Org ${suffix}", true, Pageable.from(0, 10))
            case "location" -> searchByLocation(-104.9903d, 39.7392d, 5000d, Pageable.from(0, 10))
            case "region" -> searchByRegion(region.id(), Pageable.from(0, 10))
            default -> throw new IllegalArgumentException(searchType)
        }
        Organization matched = results.content.find { it.id() == org.id() }

        then: "both locations are returned with full hydrated fields"
        verifyAll {
            matched != null
            matched.locations() != null
            matched.locations()*.id() as Set == [loc1.id(), loc2.id()] as Set
            [loc1, loc2].every { Location expected ->
                Location actual = matched.locations().find { it.id() == expected.id() }
                actual != null &&
                        actual.name() == expected.name() &&
                        actual.addressLine() == expected.addressLine() &&
                        actual.city() == expected.city() &&
                        actual.accessibilityNotes() == expected.accessibilityNotes() &&
                        actual.timezone() == expected.timezone() &&
                        actual.geom() != null &&
                        Math.abs(actual.geom().x - expected.geom().x) < 1e-6 &&
                        Math.abs(actual.geom().y - expected.geom().y) < 1e-6
            }
        }

        where:
        searchType << ["name", "location", "region"]
    }

    def "SEARCH BY LOCATION | keeps distance ordering and returns all linked locations when one is outside radius"() {
        given: "an org with one location near center and one far outside radius, plus a second mid-distance org"
        String suffix = UUID.randomUUID().toString().take(8)
        def locInside = dataBuilder.location()
                .withName("Inside Radius ${suffix}")
                .withAddress("10 Center St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7450d)
                .persist()
        def locOutside = dataBuilder.location()
                .withName("Outside Radius ${suffix}")
                .withAddress("900 Pearl St", "Boulder", "CO", "80302", "US")
                .atPoint(-105.2705d, 40.0150d)
                .persist()
        def closestOrg = dataBuilder.organization()
                .withName("MultiLoc Closest ${suffix}")
                .asPublic()
                .verified()
                .withLocation(locInside)
                .withLocation(locOutside)
                .persist()

        def locMid = dataBuilder.location()
                .withName("Mid Radius ${suffix}")
                .withAddress("500 North Ave", "Denver", "CO", "80216", "US")
                .atPoint(-104.9903d, 39.8100d)
                .persist()
        def midOrg = dataBuilder.organization()
                .withName("SingleLoc Mid ${suffix}")
                .asPublic()
                .verified()
                .withLocation(locMid)
                .persist()

        when: "searching within 15 km of Denver center"
        PageResponse<Organization> results = searchByLocation(-104.9903d, 39.7392d, 15000d, Pageable.from(0, 10))

        then: "organizations are ordered by closest matching location and all linked locations are hydrated"
        verifyAll {
            results.content*.id() == [closestOrg.id(), midOrg.id()]
            results.content[0].locations()*.id() as Set == [locInside.id(), locOutside.id()] as Set
            results.content[1].locations()*.id() == [locMid.id()]
        }
    }

    def "SEARCH BY NAME | fuzzy trigram search should tolerate typos like 'Slavation Army'"() {
        given: "a cluster of Salvation Army organizations and an unrelated org"
        def parent = dataBuilder.organization().withName("The Salvation Army").asPublic().verified().persist()
        def parentId = parent.id()
        dataBuilder.organization().withName("The Salvation Army - Denver Citadel Corps").asPublic().verified().persist()
        dataBuilder.organization().withName("Salvation Army Family Store").asPublic().verified().persist()
        dataBuilder.organization().withName("Red Cross Society").asPublic().verified().persist()

        when: "searching with a typo: 'Slavation Army'"
        PageResponse<Organization> results = searchByName("Slavation Army", false, Pageable.from(0, 10))

        then: "The Salvation Army is matched via trigram similarity and ranked first"
        verifyAll {
            !results.content.isEmpty()
            results.content[0].id() == parentId
            results.content[0].name() == "The Salvation Army"
            results.content.every { it.name().contains("Salvation Army") }
        }
    }

    def "SEARCH BY REGION | should return organizations operating within the specified administrative region"() {
        given: "two administrative regions"
        def region1 = dataBuilder.region().withName("Colorado Region").persist()
        def region2 = dataBuilder.region().withName("Utah Region").withGeometry(
                dataBuilder.geometryFactory.createPolygon([
                        new Coordinate(-114, 37),
                        new Coordinate(-109, 37),
                        new Coordinate(-109, 42),
                        new Coordinate(-114, 42),
                        new Coordinate(-114, 37)
                ] as Coordinate[])
        ).persist()
        def region1Id = region1.id()
        def region2Id = region2.id()

        and: "organizations assigned to different regions"
        def org1 = dataBuilder.organization().withName("Colorado Food Bank").asPublic().verified().persist()
        def org2 = dataBuilder.organization().withName("Utah Food Bank").asPublic().verified().persist()
        def org1Id = org1.id()
        def org2Id = org2.id()

        dataBuilder.linkOrganizationToRegion(org1Id, region1Id)
        dataBuilder.linkOrganizationToRegion(org2Id, region2Id)

        when: "searching for organizations in Region 1"
        PageResponse<Organization> results = searchByRegion(region1Id, Pageable.from(0, 10))

        then: "only the organization operating in Region 1 is returned"
        verifyAll {
            results.content.size() == 1
            results.content[0].id() == org1Id
            results.content[0].name() == "Colorado Food Bank"
        }
    }

    @Unroll
    def "SEARCH LOGO URL | #queryMode query returns distinct websiteUrl and logoUrl and null when omitted"() {
        given: "two public verified organizations: one with a distinct logoUrl and one with null logoUrl"
        String suffix = UUID.randomUUID().toString().take(8)
        def locA = dataBuilder.location()
                .withName("Logo Loc A ${suffix}")
                .withAddressLine("100 Logo Ave")
                .withCity("Denver")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        def locB = dataBuilder.location()
                .withName("Logo Loc B ${suffix}")
                .withAddressLine("200 Logo Ave")
                .withCity("Denver")
                .withCountryCode("US")
                .atPoint(-104.9903, 39.7402)
                .persist()
        def orgWithLogo = dataBuilder.organization()
                .withName("Bright Beacon ${suffix}")
                .withWebsiteUrl("https://beacon-${suffix}.example.org")
                .withLogoUrl("https://cdn.example.org/beacon-${suffix}.png")
                .asPublic()
                .verified()
                .withLocation(locA)
                .persist()
        def orgWithoutLogo = dataBuilder.organization()
                .withName("Bright Beacon ${suffix} Auxiliary")
                .withWebsiteUrl("https://aux-${suffix}.example.org")
                .withLogoUrl(null)
                .asPublic()
                .verified()
                .withLocation(locB)
                .persist()
        def region = dataBuilder.region().withName("Logo Search Region ${suffix}").persist()
        dataBuilder.linkOrganizationToRegion(orgWithLogo.id(), region.id())
        dataBuilder.linkOrganizationToRegion(orgWithoutLogo.id(), region.id())

        when: "querying organizations via #queryMode"
        PageResponse<Organization> results = switch (queryMode) {
            case "name-exact" -> searchByName("Bright Beacon ${suffix}", true, Pageable.from(0, 10))
            case "name-ranked" -> searchByName("Bright Beacon ${suffix}", false, Pageable.from(0, 10))
            case "name-fuzzy" -> searchByName("Brgiht Beacon ${suffix}", false, Pageable.from(0, 10))
            case "location" -> searchByLocation(-104.9903, 39.7392, 5000, Pageable.from(0, 10))
            case "region" -> searchByRegion(region.id(), Pageable.from(0, 10))
            default -> throw new IllegalArgumentException(queryMode)
        }
        Organization matchedWithLogo = results.content.find { it.id() == orgWithLogo.id() }
        Organization matchedWithoutLogo = results.content.find { it.id() == orgWithoutLogo.id() }

        then: "distinct websiteUrl and logoUrl are returned, and omitted logoUrl stays null"
        verifyAll {
            matchedWithLogo != null
            matchedWithLogo.websiteUrl() == "https://beacon-${suffix}.example.org"
            matchedWithLogo.logoUrl() == "https://cdn.example.org/beacon-${suffix}.png"
            !expectSecondOrg || matchedWithoutLogo != null
            !expectSecondOrg || matchedWithoutLogo.websiteUrl() == "https://aux-${suffix}.example.org"
            !expectSecondOrg || matchedWithoutLogo.logoUrl() == null
        }

        where:
        queryMode     || expectSecondOrg
        "name-exact"  || false
        "name-ranked" || true
        "name-fuzzy"  || true
        "location"    || true
        "region"      || true
    }

    @Unroll
    def "SEARCH SECURITY | hides private organizations from #searchType search"() {
        given: "a private organization and a public organization with similar names"
        def publicOrg = dataBuilder.organization().withName("Confidential Shelter Public").asPublic().verified().persist()
        def privateOrg = dataBuilder.organization().withName("Confidential Shelter Private").asPrivate().verified().persist()
        def publicOrgId = publicOrg.id()
        def privateOrgId = privateOrg.id()

        and: "locations and regions assigned to both"
        def locPublic = dataBuilder.location().withName("Loc Pub").withAddressLine("1 St").withCity("City").withCountryCode("US").atPoint(-104.99, 39.74).persist()
        def locPrivate = dataBuilder.location().withName("Loc Priv").withAddressLine("2 St").withCity("City").withCountryCode("US").atPoint(-104.99, 39.74).persist()
        dataBuilder.linkOrganizationToLocation(publicOrgId, locPublic.id())
        dataBuilder.linkOrganizationToLocation(privateOrgId, locPrivate.id())

        def region = dataBuilder.region().withName("Test Region Private").persist()
        def regionId = region.id()
        dataBuilder.linkOrganizationToRegion(publicOrgId, regionId)
        dataBuilder.linkOrganizationToRegion(privateOrgId, regionId)

        when: "searching by #searchType"
        PageResponse<Organization> results
        switch (searchType) {
            case "name":
                results = searchByName("Confidential Shelter", false, Pageable.from(0, 10))
                break
            case "location":
                results = searchByLocation(-104.99, 39.74, 5000, Pageable.from(0, 10))
                break
            case "region":
                results = searchByRegion(regionId, Pageable.from(0, 10))
                break
        }

        then: "private organization is never returned"
        results.content.collect { it.id() } == [publicOrgId]

        where:
        searchType << ["name", "location", "region"]
    }

    def "SEARCH SECURITY | should NOT return unverified, suspended, or revoked organizations"() {
        given: "organizations in various verification statuses"
        def verified = dataBuilder.organization().withName("Charity Org Verified").asPublic().verified().persist()
        dataBuilder.organization().withName("Charity Org Unverified").asPublic().unverified().persist()
        dataBuilder.organization().withName("Charity Org Suspended").asPublic().withVerificationStatus(VerificationStatus.SUSPENDED).persist()
        dataBuilder.organization().withName("Charity Org Revoked").asPublic().withVerificationStatus(VerificationStatus.REVOKED).persist()

        def verifiedId = verified.id()

        when: "searching by name"
        def results = searchByName("Charity Org", false, Pageable.from(0, 10))

        then: "only the verified organization is returned"
        results.content.collect { it.id() } == [verifiedId]
    }

    @Unroll
    def "SEARCH SECURITY | wildcard or empty query '#query' returns empty results"() {
        given: "some organizations exist in the database"
        dataBuilder.organization().withName("Wildcard Test Org A").asPublic().verified().persist()
        dataBuilder.organization().withName("Wildcard Test Org B").asPublic().verified().persist()

        when: "searching with '#query'"
        def results = searchByName(query, false, Pageable.from(0, 10))

        then: "an empty page is returned"
        results.content.isEmpty()

        where:
        query << ["%", "_", " %_% ", '""']
    }

    /********** EXHAUSTIVE QUERY VARIATIONS & EDGE CASES **********/

    @Unroll
    def "SEARCH BY NAME | quoted query '#query' with exact=#exact returns only the exact org"() {
        given: "an organization and a branch organization in database"
        def org = dataBuilder.organization().withName("The Salvation Army").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.organization().withName("The Salvation Army - Denver Citadel Corps").asPublic().verified().persist()

        when: "searching with '#query' and exact=#exact"
        def results = searchByName(query, exact, Pageable.from(0, 10))

        then: "only the exact parent organization is returned"
        verifyAll {
            results.content.size() == 1
            results.content[0].id() == orgId
        }

        where:
        query                       | exact
        '  "The Salvation Army"  '  | false
        '"  The Salvation Army  "'  | false
        '"The Salvation Army"'      | true
    }

    @Unroll
    def "SEARCH BY NAME | quote-only or empty quote query '#query' returns empty results"() {
        given: "organizations exist in database"
        dataBuilder.organization().withName("The Salvation Army").asPublic().verified().persist()
        dataBuilder.organization().withName("The Salvation Army - Denver Citadel Corps").asPublic().verified().persist()

        when: "searching with '#query'"
        def results = searchByName(query, false, Pageable.from(0, 10))

        then: "an empty page is returned"
        results.content.isEmpty()

        where:
        query << ["'", '"', '"   "', "'   '"]
    }

    @Unroll
    def "SEARCH BY NAME | mismatched quote query '#query' falls back to ranked search"() {
        given: "an organization and a branch organization in database"
        def org = dataBuilder.organization().withName("The Salvation Army").asPublic().verified().persist()
        def orgId = org.id()
        dataBuilder.organization().withName("The Salvation Army - Denver Citadel Corps").asPublic().verified().persist()

        when: "searching with mismatched quotes '#query'"
        def results = searchByName(query, false, Pageable.from(0, 10))

        then: "ranked search surfaces the parent organization first"
        verifyAll {
            !results.content.isEmpty()
            results.content[0].id() == orgId
        }

        where:
        query << ['"The Salvation Army', 'The Salvation Army"', "'The Salvation Army", "The Salvation Army'"]
    }

    @Unroll
    def "SEARCH BY NAME | typo query '#query' still finds The Salvation Army first"() {
        given: "Salvation Army parent organization"
        def parent = dataBuilder.organization().withName("The Salvation Army").asPublic().verified().persist()
        def parentId = parent.id()
        dataBuilder.organization().withName("The Salvation Army - Denver Citadel Corps").asPublic().verified().persist()

        when: "searching with misspelled query '#query'"
        def results = searchByName(query, false, Pageable.from(0, 10))

        then: "The Salvation Army is ranked first"
        verifyAll {
            !results.content.isEmpty()
            results.content[0].id() == parentId
        }

        where:
        query << ["Salavtion Army", "Salvation Amry", "The Slavation Army"]
    }

    @Unroll
    def "SEARCH BY NAME | query '#query' ranks '#canonicalName' above competitor"() {
        given: "a canonical organization with a leading article and a competitor without it"
        def canonical = dataBuilder.organization().withName(canonicalName).asPublic().verified().persist()
        def competitor = dataBuilder.organization().withName(competitorName).asPublic().verified().persist()

        when: "searching without the leading article"
        def results = searchByName(query, false, Pageable.from(0, 10))

        then: "the canonical organization ranks above the competitor"
        verifyAll {
            results.content.size() == 2
            results.content[0].id() == canonical.id()
            results.content[1].id() == competitor.id()
        }

        where:
        query                        | canonicalName                  | competitorName
        "Organization Example"       | "An Organization Example"      | "Organization Example Regional Branch"
        "Better Tomorrow Foundation" | "A Better Tomorrow Foundation" | "Better Tomorrow Foundation Network"
    }

    @Unroll
    def "SEARCH SECURITY | #searchMode search hides #orgState organizations and shows public verified partner"() {
        given: "a single organization in the tested state with a unique base name"
        String token = UUID.randomUUID().toString().take(8)
        String baseName = "BeaconShelter${token}"
        def builder = dataBuilder.organization().withName(baseName)
        switch (orgState) {
            case STATE_PUBLIC_PARTNER -> builder.asPublic().verified().withOrganizationType(OrganizationType.PARTNER)
            case "PERSONAL_WORKSPACE" -> builder.asPublic().verified().withOrganizationType(OrganizationType.PERSONAL_WORKSPACE)
            default -> builder.withRestrictedMode(orgState)
        }
        Organization testedOrg = builder.persist()
        boolean shouldAppear = orgState == STATE_PUBLIC_PARTNER

        String query = switch (searchMode) {
            case MODE_EXACT -> baseName
            case "ranked" -> "BeaconShelter"
            case "fuzzy" -> "BeconShleter${token}"
            default -> throw new IllegalArgumentException(searchMode)
        }

        when: "running #searchMode search for #orgState"
        PageResponse<Organization> results = searchByName(query, searchMode == MODE_EXACT, Pageable.from(0, 20))
        List<UUID> returnedIds = results.content*.id()

        then: "only the public verified non-expired partner organization appears"
        verifyAll {
            returnedIds.contains(testedOrg.id()) == shouldAppear
            results.totalSize == (shouldAppear ? 1 : 0)
        }

        where:
        [searchMode, orgState] << [
                [MODE_EXACT, "ranked", "fuzzy"],
                [STATE_PUBLIC_PARTNER] + RESTRICTED_ORG_MODES + ["PERSONAL_WORKSPACE"]
        ].combinations()
    }

    @Unroll
    def "SEARCH BY NAME | query '#query' matches only '#expectedName' for wildcards, backslashes, Unicode, and short terms"() {
        given: "organizations with literal %, _, backslash, mixed-case Unicode, and short tokens alongside distractors"
        Map<String, Organization> expectedOrgs = SPECIAL_QUERY_CASES.collect { it.expectedName }.unique().collectEntries { String name ->
            [(name): dataBuilder.organization().withName(name).asPublic().verified().persist()]
        }
        List<Organization> distractors = SPECIAL_QUERY_CASES.findResults { it.distractor }.collect { String name ->
            dataBuilder.organization().withName(name).asPublic().verified().persist()
        }
        Set<UUID> fixtureIds = (expectedOrgs.values() + distractors).collect { it.id() } as Set

        when: "searching for '#query'"
        def results = searchByName(query, false, Pageable.from(0, 10))
        List<UUID> matchingFixtureIds = results.content*.id().findAll { it in fixtureIds }

        then: "only the expected organization matches among the test fixtures and ranks first"
        verifyAll {
            !results.content.isEmpty()
            results.content[0].id() == expectedOrgs[expectedName].id()
            matchingFixtureIds == [expectedOrgs[expectedName].id()]
        }

        where:
        [query, expectedName] << SPECIAL_QUERY_CASES.collect { [it.query, it.expectedName] }
    }

    @Unroll
    def "SEARCH BY NAME | query '#query' ranks '#expectedName' first"() {
        given: "a cluster of Salvation Army organizations"
        Map<String, UUID> orgIdsByName = [
                "The Salvation Army",
                "The Salvation Army - Denver Citadel Corps",
                "The Salvation Army - Aurora Corps Community Center",
                "The Salvation Army - Colorado Springs Corps",
                "The Salvation Army Intermountain Division",
                "Salvation Army Family Store",
                "Salvation Army Emergency Disaster Services",
                "Friends of The Salvation Army"
        ].collectEntries { name ->
            [(name): dataBuilder.organization().withName(name).asPublic().verified().persist().id()]
        }

        when: "searching for '#query'"
        def results = searchByName(query, false, Pageable.from(0, 10))

        then: "the target organization ranks at the top of results"
        verifyAll {
            !results.content.isEmpty()
            results.content[0].id() == orgIdsByName[expectedName]
        }

        where:
        query                    | expectedName
        "Salvation Army"         | "The Salvation Army"
        "Denver Citadel"         | "The Salvation Army - Denver Citadel Corps"
        "Aurora"                 | "The Salvation Army - Aurora Corps Community Center"
        "Colorado Springs Corps" | "The Salvation Army - Colorado Springs Corps"
        "Intermountain"          | "The Salvation Army Intermountain Division"
        "Family Store"           | "Salvation Army Family Store"
        "Emergency Disaster"     | "Salvation Army Emergency Disaster Services"
        "Friends of"             | "Friends of The Salvation Army"
    }

    private Map persistPagingFixtures() {
        def loc = dataBuilder.location()
                .withName("Paging Test Loc")
                .withAddressLine("100 Main St")
                .withCity("Denver")
                .withCountryCode("US")
                .atPoint(-104.99, 39.74)
                .persist()

        def org1 = dataBuilder.organization()
                .withName("Paging Test Org 1")
                .asPublic()
                .verified()
                .withLocation(loc)
                .persist()
        dataBuilder.organization()
                .withName("Paging Test Org 2")
                .asPublic()
                .verified()
                .persist()

        def region = dataBuilder.region().withName("Paging Region").persist()
        dataBuilder.linkOrganizationToRegion(org1.id(), region.id())

        return [org1Id: org1.id(), regionId: region.id()]
    }

    @Unroll
    def "PAGINATION & SORTING | getOrganizations handles #caseName pageable"() {
        given: "organizations exist"
        persistPagingFixtures()

        when: "calling getOrganizations with #caseName pageable"
        def result = organizationController.getOrganizations(pageable)

        then: "organizations are returned"
        !result.content.isEmpty()

        where:
        caseName  | pageable
        "null"    | null
        "unpaged" | CursoredPageable.from(Sort.of(Sort.Order.asc("name"))).withoutPaging()
    }

    @Unroll
    def "PAGINATION & SORTING | searchByName normalizes #caseName pageable"() {
        given: "matching organizations exist"
        persistPagingFixtures()

        when: "calling searchByName with #caseName pageable"
        def result = organizationController.searchByName("Paging Test Org", false, pageable)

        then: "matching organizations are returned with normalized page size"
        verifyAll(result) {
            !content.isEmpty()
            result.pageable.size == expectedSize
        }

        where:
        caseName    | pageable              | expectedSize
        "null"      | null                  | 20
        "unpaged"   | Pageable.unpaged()    | 20
        "oversized" | Pageable.from(0, 500) | 100
    }

    def "PAGINATION & SORTING | searchByName strips client DESC sort to keep native relevance order"() {
        given: "matching organizations exist"
        persistPagingFixtures()
        def sortedPageable = Pageable.from(0, 10, Sort.of(Sort.Order.desc("name")))

        when: "calling searchByName with client DESC sort"
        def result = organizationController.searchByName("Paging Test Org", false, sortedPageable)

        then: "native relevance ASC tie-breaking is preserved"
        result.content*.name() == ['Paging Test Org 1', 'Paging Test Org 2']
    }

    def "PAGINATION & SORTING | searchByName exact match strips client sort and isolates target entity"() {
        given: "matching organizations exist"
        def fixtures = persistPagingFixtures()
        def sortedPageable = Pageable.from(0, 10, Sort.of(Sort.Order.desc("name")))

        when: "calling exact searchByName with client sort"
        def result = organizationController.searchByName('"Paging Test Org 1"', false, sortedPageable)

        then: "only the exact matching organization is returned"
        verifyAll(result) {
            content.size() == 1
            content[0].id() == fixtures.org1Id
        }
    }

    @Unroll
    def "PAGINATION & SORTING | searchByLocation handles #caseName pageable"() {
        given: "an organization at the search coordinates"
        def fixtures = persistPagingFixtures()

        when: "calling searchByLocation with #caseName pageable"
        def result = organizationController.searchByLocation(-104.99, 39.74, 50000, pageable)

        then: "the matching organization is returned"
        verifyAll(result) {
            !content.isEmpty()
            content[0].id() == fixtures.org1Id
        }

        where:
        caseName  | pageable
        "null"    | null
        "unpaged" | Pageable.unpaged()
        "sorted"  | Pageable.from(0, 10, Sort.of(Sort.Order.desc("name")))
    }

    @Unroll
    def "PAGINATION & SORTING | searchByRegion handles #caseName pageable"() {
        given: "an organization linked to a region"
        def fixtures = persistPagingFixtures()

        when: "calling searchByRegion with #caseName pageable"
        def result = organizationController.searchByRegion(fixtures.regionId, pageable)

        then: "the matching organization is returned"
        verifyAll(result) {
            !content.isEmpty()
            content[0].id() == fixtures.org1Id
        }

        where:
        caseName  | pageable
        "null"    | null
        "unpaged" | Pageable.unpaged()
        "sorted"  | Pageable.from(0, 10, Sort.of(Sort.Order.desc("name")))
    }

    @Unroll
    def "SEARCH BY LOCATION | rejects invalid coordinates lon=#lon, lat=#lat with 400 BAD_REQUEST"(def lon, def lat) {
        given: "a search-by-location URL with invalid coordinates"
        String uri = UriBuilder.of("/organizations/search-by-location")
                .queryParam("longitude", lon)
                .queryParam("latitude", lat)
                .queryParam("radiusMeters", 1000.0d)
                .build()
                .toString()

        when: "calling GET /organizations/search-by-location"
        client.exchange(asGlobalAdmin(HttpRequest.GET(uri)), Map)

        then: "400 Bad Request is returned instead of 500"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        lon        | lat
        "NaN"      | 39.7
        -104.9     | "NaN"
        "Infinity" | 39.7
        -104.9     | "Infinity"
        -180.5     | 39.7
        180.5      | 39.7
        -104.9     | -90.5
        -104.9     | 90.5
    }

    def "QUERY PLANS | organization name, location, and region searches use expected indexes and typo match threshold"() {
        given: "seeded organization, location, and region rows inside a rolled-back transaction"
        Query exactMeta = OrganizationRepository.getMethod("searchByNameExact", String, Pageable).getAnnotation(Query)
        Query rankedMeta = OrganizationRepository.getMethod("searchByNameRanked", String, String, String, String, Pageable).getAnnotation(Query)
        Query fuzzyMeta = OrganizationRepository.getMethod("searchByNameFuzzy", String, String, Pageable).getAnnotation(Query)
        Query locationMeta = OrganizationRepository.getMethod("searchByLocation", Point, double, Pageable).getAnnotation(Query)
        Query regionMeta = OrganizationRepository.getMethod("searchByRegion", UUID, Pageable).getAnnotation(Query)

        double similarityThreshold = 1.0d
        String exactPlan = ""
        String exactCountPlan = ""
        String rankedPlan = ""
        String rankedCountPlan = ""
        String fuzzyPlan = ""
        String fuzzyCountPlan = ""
        String locationPlan = ""
        String locationCountPlan = ""
        String regionPlan = ""
        String regionCountPlan = ""

        when: "running EXPLAIN with seqscan disabled after ANALYZE"
        rawDataSource.connection.withCloseable { Connection conn ->
            boolean prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                UUID regionId = seedOrganizationPlanFixtures(conn)
                similarityThreshold = prepareOrganizationPlanSession(conn)

                Map exactBindings = [searchTerm: "The Salvation Army Plan Org"]
                exactPlan = explainNamedQuery(conn, exactMeta.value(), exactBindings)
                exactCountPlan = explainNamedQuery(conn, exactMeta.countQuery(), exactBindings)
                Map rankedBindings = [
                        searchTerm      : SALVATION_TERM,
                        escapedTerm     : Text.escapeSqlLike(SALVATION_TERM),
                        canonicalTerm   : SALVATION_TERM,
                        escapedCanonical: Text.escapeSqlLike(SALVATION_TERM)
                ]
                rankedPlan = explainNamedQuery(conn, rankedMeta.value(), rankedBindings)
                rankedCountPlan = explainNamedQuery(conn, rankedMeta.countQuery(), rankedBindings)
                Map fuzzyBindings = [searchTerm: "Slavation", canonicalTerm: "Slavation"]
                fuzzyPlan = explainNamedQuery(conn, fuzzyMeta.value(), fuzzyBindings)
                fuzzyCountPlan = explainNamedQuery(conn, fuzzyMeta.countQuery(), fuzzyBindings)
                Map locationBindings = [
                        point       : "SRID=4326;POINT(-104.9903 39.7392)",
                        radiusMeters: 20000.0d
                ]
                locationPlan = explainNamedQuery(conn, locationMeta.value(), locationBindings)
                locationCountPlan = explainNamedQuery(conn, locationMeta.countQuery(), locationBindings)
                Map regionBindings = [regionId: regionId]
                regionPlan = explainNamedQuery(conn, regionMeta.value(), regionBindings)
                regionCountPlan = explainNamedQuery(conn, regionMeta.countQuery(), regionBindings)
            } finally {
                conn.rollback()
                conn.autoCommit = prevAutoCommit
            }
        }

        then: "pg_trgm threshold is at most 0.3 and every query uses its expected index"
        verifyAll {
            similarityThreshold <= 0.3d
            exactPlan.contains(IDX_ORG_NAME_LOWER_TRIM)
            exactCountPlan.contains(IDX_ORG_NAME_LOWER_TRIM)
            rankedPlan.contains(IDX_ORG_NAME_TRGM)
            rankedCountPlan.contains(IDX_ORG_NAME_TRGM)
            fuzzyPlan.contains(IDX_ORG_NAME_TRGM)
            fuzzyCountPlan.contains(IDX_ORG_NAME_TRGM)
            locationPlan.contains(IDX_LOCATIONS_GEOM)
            locationPlan.contains(IDX_ORG_LOCATIONS)
            locationCountPlan.contains(IDX_LOCATIONS_GEOM)
            locationCountPlan.contains(IDX_ORG_LOCATIONS)
            regionPlan.contains(IDX_ORG_REGIONS)
            regionCountPlan.contains(IDX_ORG_REGIONS)
        }
    }

    private static UUID seedOrganizationPlanFixtures(Connection conn) {
        UUID targetRegionId = UUID.randomUUID()
        UUID otherRegionId = UUID.randomUUID()
        List<Map> pairs = [[
                orgId   : UUID.randomUUID(),
                locId   : UUID.randomUUID(),
                regionId: targetRegionId,
                name    : "The Salvation Army Plan Org",
                loc     : "Plan Loc",
                wkt     : "POINT(-104.9903 39.7392)"
        ]]
        (1..60).each { i ->
            pairs.add([
                    orgId   : UUID.randomUUID(),
                    locId   : UUID.randomUUID(),
                    regionId: otherRegionId,
                    name    : "Remote Plan Org ${i}",
                    loc     : "Remote Plan Loc ${i}",
                    wkt     : "POINT(-80.0 ${25.0 + i * 0.1})"
            ])
        }

        conn.prepareStatement(
                "INSERT INTO administrative_regions (id, name, geom) VALUES (?, ?, ST_GeographyFromText('POLYGON((-105.2 39.6, -104.8 39.6, -104.8 39.9, -105.2 39.9, -105.2 39.6))'))"
        ).withCloseable { stmt ->
            [[id: targetRegionId, name: "Plan Target Region"], [id: otherRegionId, name: "Plan Other Region"]].each { reg ->
                stmt.setObject(1, reg.id)
                stmt.setString(2, reg.name as String)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO locations (id, name, address_line, city, country_code, geom) VALUES (?, ?, '1 Main', 'Denver', 'US', ST_GeographyFromText(?))"
        ).withCloseable { stmt ->
            pairs.each { pair ->
                stmt.setObject(1, pair.locId)
                stmt.setString(2, pair.loc as String)
                stmt.setString(3, pair.wkt as String)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO organizations (id, name, is_public, verification_status, organization_type) VALUES (?, ?, TRUE, 'VERIFIED', 'PARTNER')"
        ).withCloseable { stmt ->
            pairs.each { pair ->
                stmt.setObject(1, pair.orgId)
                stmt.setString(2, pair.name as String)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO organization_locations (organization_id, location_id) VALUES (?, ?)"
        ).withCloseable { stmt ->
            pairs.each { pair ->
                stmt.setObject(1, pair.orgId)
                stmt.setObject(2, pair.locId)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        conn.prepareStatement(
                "INSERT INTO organization_regions (organization_id, region_id) VALUES (?, ?)"
        ).withCloseable { stmt ->
            pairs.each { pair ->
                stmt.setObject(1, pair.orgId)
                stmt.setObject(2, pair.regionId)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
        return targetRegionId
    }

    private static double prepareOrganizationPlanSession(Connection conn) {
        conn.createStatement().withCloseable { stmt ->
            stmt.execute("ANALYZE organizations")
            stmt.execute("ANALYZE locations")
            stmt.execute("ANALYZE administrative_regions")
            stmt.execute("ANALYZE organization_locations")
            stmt.execute("ANALYZE organization_regions")
            stmt.execute("SET LOCAL enable_seqscan = off")
            stmt.executeQuery("SELECT current_setting('pg_trgm.similarity_threshold')::double precision").withCloseable { rs ->
                rs.next()
                return rs.getDouble(1)
            }
        }
    }
}
