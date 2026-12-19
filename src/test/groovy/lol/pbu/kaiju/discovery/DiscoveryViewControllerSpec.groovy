package lol.pbu.kaiju.discovery

import io.micronaut.core.io.Writable
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.views.ViewsRenderer
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.AvailabilityUnit
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.PhysicalDemand
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectController
import lol.pbu.kaiju.project.ProjectService
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.tag.Tag
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

@MicronautTest(transactional = false)
class DiscoveryViewControllerSpec extends BaseControllerSpec {

    @Inject
    ProjectService projectService

    @Inject
    ViewsRenderer<Map<String, Object>, HttpRequest<?>> viewsRenderer

    def "anonymous visitor loads landing page at root path"() {
        when: "an anonymous visitor requests GET / with Accept text/html"
        HttpResponse<String> response = client.exchange(
                HttpRequest.GET("/").accept(MediaType.TEXT_HTML),
                String
        )
        String html = response.body()

        then: "it returns 200 OK with landing page content, a real featured listing, and no live feed"
        verifyAll {
            response.status == HttpStatus.OK
            response.contentType.isPresent()
            response.contentType.get().toString().contains(MediaType.TEXT_HTML)
            html != null
            html.contains("/css/volunteer-monster.css")
            html.contains("Meaningful service, matched to what you bring.")
            html.contains('action="/projects"')
            html.contains('name="q"')
            html.contains('name="location"')
            html.contains("/projects?type=IN_PERSON")
            html.contains("/projects?type=DONATE")
            html.contains("/projects?type=REMOTE")
            html.contains("Filter openly")
            html.contains("Claim with email")
            html.contains("Show up ready")
            html.contains('aria-label="Featured volunteer opportunity"')
            !html.contains("No featured listing is active right now")
            !html.contains("Example Listing")
            !html.contains('id="scheduled-shifts-queue"')
        }
    }

    def "anonymous visitor loads full discovery page at /projects with query filters"() {
        when: "an anonymous visitor requests GET /projects with query filters and Accept text/html"
        String uri = UriBuilder.of("/projects")
                .queryParam("q", "pantry")
                .queryParam("location", "Boulder")
                .queryParam("type", "IN_PERSON")
                .build()
                .toString()
        HttpResponse<String> response = client.exchange(
                HttpRequest.GET(uri).accept(MediaType.TEXT_HTML),
                String
        )
        String html = response.body()

        then: "it returns 200 OK with full discovery page markup, search controls, and server filter attributes"
        verifyAll {
            response.status == HttpStatus.OK
            response.contentType.isPresent()
            response.contentType.get().toString().contains(MediaType.TEXT_HTML)
            html != null
            html.contains("<!DOCTYPE html>")
            html.contains('data-server-query="pantry"')
            html.contains('data-server-location="Boulder"')
            html.contains('data-server-type="IN_PERSON"')
            html.contains('id="where-input"')
            html.contains('id="radius-select"')
            html.contains('id="when-select"')
            html.contains('id="interest-input"')
            html.contains('id="interest-tag-strip"')
            html.contains("Food &amp; Hunger")
            html.contains("Civic Clean-Up")
            html.contains("Traveler &amp; Shelter Outreach")
            html.contains("Environment &amp; Trails")
            html.contains("Nearest (Location)")
            html.contains("Soonest (Shift Date)")
            html.contains('id="scheduled-shifts-queue"')
            html.contains('id="related-opportunities-queue"')
            html.contains("Related: Open Door &amp; Regional Nearby")
            html.contains("nominatim.openstreetmap.org/search")
            html.contains("/projects/search-by-location")
            html.contains('<script src="/js/projects.js" defer></script>')
            !html.contains("onclick=")
            !html.contains("onsubmit=")
            !html.contains("onkeydown=")
        }
    }

    def "anonymous visitor loads external projects script with safe popup DOM builders"() {
        when: "an anonymous visitor requests GET /js/projects.js"
        HttpResponse<String> response = client.exchange(
                HttpRequest.GET("/js/projects.js"),
                String
        )
        String script = response.body()

        then: "it returns 200 OK with safe DOM popup builders and no window.activeResets"
        verifyAll {
            response.status == HttpStatus.OK
            script != null
            script.contains("updateMapMarkers")
            script.contains("createElement")
            script.contains("textContent")
            !script.contains("window.activeResets")
        }
    }

    def "htmx request to /projects returns partial discovery fragment"() {
        when: "an HTMX request is sent to GET /projects with HX-Request true"
        HttpResponse<String> response = client.exchange(
                HttpRequest.GET("/projects")
                        .accept(MediaType.TEXT_HTML)
                        .header("HX-Request", "true"),
                String
        )
        String html = response.body()

        then: "it returns 200 OK with the partial results fragment and no doctype"
        verifyAll {
            response.status == HttpStatus.OK
            response.contentType.isPresent()
            response.contentType.get().toString().contains(MediaType.TEXT_HTML)
            html != null
            !html.contains("<!DOCTYPE html>")
            html.contains('id="discovery-results-shell"')
            html.contains('id="scheduled-shifts-queue"')
            html.contains('id="shifts-grid"')
            html.contains('id="related-preview-section"')
            html.contains("Also in your area: Walk-in &amp; Regional ways to help")
            html.contains('id="related-preview-grid"')
            html.contains('id="related-opportunities-queue"')
            html.contains('id="related-grid"')
        }
    }

    def "json api call to /projects preserves ProjectController response with persisted project data"() {
        given: "a persisted active project with an organization"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        Organization org = dataBuilder.organization()
                .withName("JSON Discovery Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        String projectTitle = "JSON Discovery Project ${suffix}"
        dataBuilder.project()
                .forOrg(org)
                .withTitle(projectTitle)
                .withDescription("Support community food deliveries across town ${suffix}.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "a JSON API client requests GET /projects without Accept text/html"
        String uri = UriBuilder.of("/projects").queryParam("title", projectTitle).build().toString()
        HttpResponse<Map> response = client.exchange(
                HttpRequest.GET(uri),
                Map
        )
        Map body = response.body()
        List<Map> content = (body?.content as List<Map>) ?: []

        then: "it returns 200 OK with the persisted project and organization details"
        verifyAll {
            response.status == HttpStatus.OK
            body != null
            content.size() == 1
            content[0].title == projectTitle
            content[0].organization?.name == org.name()
        }
    }

    def "landing page renders real featured project with organization, location, and verified badge from database"() {
        given: "a verified organization, region, location, active project, tag, and shift persisted in the database"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        AdministrativeRegion region = dataBuilder.region()
                .withName("Front Range ${suffix}")
                .persist()
        Location location = dataBuilder.location()
                .withName("Boulder Hub ${suffix}")
                .withAddress("1300 Pearl St", "Boulder", "CO", "80302", "US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        Organization org = dataBuilder.organization()
                .withName("Boulder Pantry Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .atLocation(location)
                .withTitle("Featured Pantry ${suffix}")
                .withDescription("Pack and distribute weekly groceries for neighbors ${suffix}.")
                .withType(ProjectType.OPEN_DOOR)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        Tag tag = dataBuilder.tag()
                .withName("Food & Hunger ${suffix}")
                .persist()
        dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withStartTime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(2))
                .withTag(tag)
                .persist()

        when: "loading the active project from ProjectService and rendering the landing page"
        Project loaded = findPublicProject(project.id())
        String html = renderLandingHtmlForProject(loaded)

        then: "the hydrated DB row and rendered HTML include all real project, organization, region, and location details"
        verifyAll {
            loaded != null
            loaded.organization()?.name() == org.name()
            loaded.managingRegion()?.name() == region.name()
            loaded.locations()?.size() == 1
            html != null
            !html.contains("No featured listing is active right now")
            html.contains(project.title())
            html.contains(project.description())
            html.contains(org.name())
            html.contains("Open Door")
            html.contains("Verified")
            html.contains("Boulder, CO")
        }
    }

    def "landing page falls back to managing region name when real project has no locations"() {
        given: "a verified organization, managing region, and active project without locations"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        AdministrativeRegion region = dataBuilder.region()
                .withName("Colorado Foothills ${suffix}")
                .persist()
        Organization org = dataBuilder.organization()
                .withName("Verified Helper Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .withTitle("Regional Roster ${suffix}")
                .withDescription("Coordinate regional relief responses across counties ${suffix}.")
                .withType(ProjectType.REGIONAL)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "loading the active project from ProjectService and rendering the landing page"
        Project loaded = findPublicProject(project.id())
        String html = renderLandingHtmlForProject(loaded)

        then: "the hydrated DB row and rendered HTML show the managing region fallback and verified badge"
        verifyAll {
            loaded != null
            loaded.managingRegion()?.name() == region.name()
            loaded.locations().isEmpty()
            html != null
            html.contains(project.title())
            html.contains(project.description())
            html.contains(org.name())
            html.contains("Regional")
            html.contains("Colorado Foothills ${suffix}")
            html.contains('class="vm-verified-badge"')
        }
    }

    def "landing page falls back to location name when real project location has blank city"() {
        given: "an active project with a location whose city is blank"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        Location location = dataBuilder.location()
                .withName("Central Supply Depot ${suffix}")
                .withAddress("450 Oak Ave", "   ", "CO", "80202", "US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        Organization org = dataBuilder.organization()
                .withName("Supply Aid ${suffix}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .atLocation(location)
                .withTitle("Depot Drive ${suffix}")
                .withDescription("Sort incoming supply donations at the central depot ${suffix}.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "loading the active project from ProjectService and rendering the landing page"
        Project loaded = findPublicProject(project.id())
        String html = renderLandingHtmlForProject(loaded)

        then: "the hydrated DB row and rendered HTML show the location name fallback"
        verifyAll {
            loaded != null
            loaded.locations()?.size() == 1
            html != null
            html.contains(project.title())
            html.contains(org.name())
            html.contains("Standard")
            html.contains("Central Supply Depot ${suffix}")
        }
    }

    def "landing page and cursor pagination handle a real project with multiple locations"() {
        given: "an active project with two persisted locations and another active project"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        Location firstLocation = dataBuilder.location()
                .withName("North Hub ${suffix}")
                .withAddress("100 North St", "Boulder", "CO", "80302", "US")
                .atPoint(-104.9903, 39.7392)
                .persist()
        Location secondLocation = dataBuilder.location()
                .withName("South Hub ${suffix}")
                .withAddress("200 South St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9850, 39.7435)
                .persist()
        Organization org = dataBuilder.organization()
                .withName("Multi Site Org ${suffix}")
                .asPublic()
                .verified()
                .persist()
        Project featured = dataBuilder.project()
                .forOrg(org)
                .atLocations([firstLocation, secondLocation])
                .withTitle("Multi Site ${suffix}")
                .withDescription("Operate two local drop-off hubs for neighbors ${suffix}.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        Project secondProject = dataBuilder.project()
                .forOrg(org)
                .atLocation(secondLocation)
                .withTitle("Next Project ${suffix}")
                .withDescription("Secondary active project for pagination check ${suffix}.")
                .withType(ProjectType.OPEN_DOOR)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "draining size=1 cursor pages from ProjectService and rendering the multi-location project"
        CursoredPageable pageable = CursoredPageable.from(1, Sort.of(Sort.Order.asc(ProjectController.DEFAULT_SORT_FIELD)))
        Project loadedFeatured = null
        Project loadedSecond = null
        int pagesVisited = 0
        boolean sawHasNext = false
        for (int i = 0; i < 500; i++) {
            CursoredPage<Project> page = projectService.getPublicProjects(pageable)
            pagesVisited++
            assert page.content.size() <= 1
            page.content.each { Project item ->
                if (item.id() == featured.id()) {
                    loadedFeatured = item
                } else if (item.id() == secondProject.id()) {
                    loadedSecond = item
                }
            }
            if (loadedFeatured != null && loadedSecond != null) {
                break
            }
            if (!page.hasNext()) {
                break
            }
            sawHasNext = true
            pageable = page.nextPageable()
        }
        String html = loadedFeatured != null ? renderLandingHtmlForProject(loadedFeatured) : null

        then: "cursor pagination visits both projects with hydrated locations and the landing page renders the location"
        verifyAll {
            pagesVisited >= 2
            sawHasNext
            loadedFeatured != null
            loadedFeatured.id() == featured.id()
            loadedFeatured.organization()?.name() == org.name()
            loadedFeatured.locations()*.id() as Set == [firstLocation.id(), secondLocation.id()] as Set

            loadedSecond != null
            loadedSecond.id() == secondProject.id()
            loadedSecond.organization()?.name() == org.name()
            loadedSecond.locations()*.id() == [secondLocation.id()]

            html != null
            html.contains(featured.title())
            html.contains(org.name())
            html.contains("Boulder, CO") || html.contains("Denver, CO")
        }
    }

    def "discovery search and project detail endpoints return real persisted relations from database"() {
        given: "a public verified org, managing region, location, active project, tag, and upcoming shift"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        double lon = -108.5506
        double lat = 39.0639

        AdministrativeRegion region = dataBuilder.region()
                .withName("Western Slope Discovery Region ${suffix}")
                .persist()
        Location location = dataBuilder.location()
                .withName("Grand Junction Community Hub ${suffix}")
                .withAddress("250 N 5th St", "Grand Junction", "CO", "81501", "US")
                .atPoint(lon, lat)
                .persist()
        Organization org = dataBuilder.organization()
                .withName("Western Slope Discovery Org ${suffix}")
                .withWebsiteUrl("https://western-slope-${suffix}.example.org")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .atLocation(location)
                .withTitle("Discovery Search Project ${suffix}")
                .withDescription("Help assemble weekend food boxes for families ${suffix}.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .withImageUrl("https://cdn.example.org/discovery-${suffix}.png")
                .withSlug("discovery-search-${suffix}")
                .withMinAge(10)
                .withMaxGroupSize(6)
                .withPhysicalDemand(PhysicalDemand.MODERATE)
                .withContribution(ContributionType.IN_PERSON, AvailabilityUnit.SPOT, "Box Packer", "Pack weekly grocery boxes")
                .persist()
        Tag tag = dataBuilder.tag()
                .withName("Weekend Aid ${suffix}")
                .persist()
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withStartTime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(3))
                .withCapacity(12)
                .withTag(tag)
                .persist()
        def signedUpVolunteer = dataBuilder.user().asStandardUser().persist()
        dataBuilder.addShiftSignup(shift, signedUpVolunteer)

        when: "querying spatial search and project detail endpoints used by the discovery page"
        String searchUri = UriBuilder.of("/projects/search-by-location")
                .queryParam("longitude", lon)
                .queryParam("latitude", lat)
                .queryParam("radiusMeters", 5000)
                .queryParam("size", 20)
                .build()
                .toString()
        HttpResponse<Map> searchResponse = client.exchange(HttpRequest.GET(searchUri), Map)
        List<Map> cards = (searchResponse.body()?.content as List<Map>) ?: []
        Map matchingCard = cards.find { it.projectId == project.id().toString() }

        HttpResponse<Map> detailResponse = client.exchange(HttpRequest.GET("/projects/${project.id()}"), Map)
        Map detail = detailResponse.body()

        then: "both endpoints return non-empty real data including joined organization, region, location, and shift"
        verifyAll {
            searchResponse.status == HttpStatus.OK
            !cards.isEmpty()
            matchingCard != null
            matchingCard.projectTitle == project.title()
            matchingCard.slug == "discovery-search-${suffix}"
            matchingCard.imageUrl == "https://cdn.example.org/discovery-${suffix}.png"
            matchingCard.organization?.id == org.id().toString()
            matchingCard.organization?.name == org.name()
            matchingCard.organization?.websiteUrl == org.websiteUrl()
            matchingCard.locationId == location.id().toString()
            matchingCard.locationName == location.name()
            matchingCard.nextShiftStart != null
            matchingCard.nextShiftCapacity == 12
            matchingCard.remainingSpots == 11
            matchingCard.minAge == 10
            matchingCard.maxGroupSize == 6
            matchingCard.physicalDemand == "MODERATE"
            (matchingCard.contributions as List<Map>)?.size() == 1
            matchingCard.contributions[0].contributionType == "IN_PERSON"
            matchingCard.contributions[0].availabilityUnit == "SPOT"
            matchingCard.contributions[0].title == "Box Packer"

            detailResponse.status == HttpStatus.OK
            detail != null
            detail.id == project.id().toString()
            detail.title == project.title()
            detail.organization?.name == org.name()
            detail.managingRegion?.name == region.name()
            (detail.locations as List<Map>)?.size() == 1
            (detail.locations as List<Map>)[0].name == location.name()
            (detail.locations as List<Map>)[0].city == "Grand Junction"
            (detail.locations as List<Map>)[0].stateProvince == "CO"
            shift.id() != null
        }
    }

    def "anonymous visitor can load volunteer-monster stylesheet"() {
        when: "an anonymous visitor requests GET /css/volunteer-monster.css"
        HttpResponse<String> response = client.exchange(
                HttpRequest.GET("/css/volunteer-monster.css"),
                String
        )
        String css = response.body()

        then: "it returns 200 OK and contains the primary action color variable"
        verifyAll {
            response.status == HttpStatus.OK
            css != null
            css.contains("--action-primary: #4A2545")
        }
    }

    @Unroll
    def "discovery pages and search endpoints return real DB-hydrated data for #personaLabel"(
            String personaLabel,
            TestPersonas.Persona persona,
            double coordOffset
    ) {
        given: "an isolated region, Grand Junction location, verified org, active project, tag, and upcoming shift"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        double lon = -108.5506 + coordOffset
        double lat = 39.0639 + coordOffset

        AdministrativeRegion region = dataBuilder.region()
                .withName("Mesa Region ${suffix}")
                .persist()
        Location location = dataBuilder.location()
                .withName("Grand Junction Hub ${suffix}")
                .withAddress("250 N 5th St", "Grand Junction", "CO", "81501", "US")
                .atPoint(lon, lat)
                .persist()
        Organization org = dataBuilder.organization()
                .withName("Grand Junction Relief ${suffix}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .atLocation(location)
                .withTitle("Grand Junction Pantry ${suffix}")
                .withDescription("Pack and distribute weekend food boxes ${suffix}.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        Tag tag = dataBuilder.tag()
                .withName("Mesa Food Aid ${suffix}")
                .persist()
        Shift shift = dataBuilder.shift()
                .forProject(project)
                .atLocation(location)
                .withStartTime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(3))
                .withTag(tag)
                .persist()

        when: "requesting GET /, GET /projects (HTML and JSON), GET /projects/search-by-location, and GET /projects/{id}"
        HttpResponse<String> landingResponse = client.exchange(
                withPersona(HttpRequest.GET("/").accept(MediaType.TEXT_HTML), persona),
                String
        )
        HttpResponse<String> discoveryPageResponse = client.exchange(
                withPersona(HttpRequest.GET("/projects").accept(MediaType.TEXT_HTML), persona),
                String
        )
        String projectsJsonUri = UriBuilder.of("/projects")
                .queryParam("title", project.title())
                .build()
                .toString()
        HttpResponse<Map> projectsJsonResponse = client.exchange(
                withPersona(HttpRequest.GET(projectsJsonUri), persona),
                Map
        )
        List<Map> projectsJsonContent = (projectsJsonResponse.body()?.content as List<Map>) ?: []

        String searchUri = UriBuilder.of("/projects/search-by-location")
                .queryParam("longitude", lon)
                .queryParam("latitude", lat)
                .queryParam("radiusMeters", 5000)
                .queryParam("size", 20)
                .build()
                .toString()
        HttpResponse<Map> searchResponse = client.exchange(
                withPersona(HttpRequest.GET(searchUri), persona),
                Map
        )
        List<Map> searchCards = (searchResponse.body()?.content as List<Map>) ?: []
        Map matchingCard = searchCards.find { it.projectId == project.id().toString() }

        HttpResponse<Map> detailResponse = client.exchange(
                withPersona(HttpRequest.GET("/projects/${project.id()}"), persona),
                Map
        )
        Map detail = detailResponse.body()

        then: "every endpoint returns 200 OK with real DB-hydrated project, organization, and location details"
        String landingHtml = landingResponse.body()
        String discoveryHtml = discoveryPageResponse.body()
        verifyAll {
            landingResponse.status == HttpStatus.OK
            landingHtml != null
            landingHtml.contains("Meaningful service, matched to what you bring.")
            landingHtml.contains('aria-label="Featured volunteer opportunity"')
            !landingHtml.contains("No featured listing is active right now")
            !landingHtml.contains("Example Listing")

            discoveryPageResponse.status == HttpStatus.OK
            discoveryHtml != null
            discoveryHtml.contains("<!DOCTYPE html>")
            discoveryHtml.contains('id="scheduled-shifts-queue"')
            discoveryHtml.contains('id="related-opportunities-queue"')

            projectsJsonResponse.status == HttpStatus.OK
            projectsJsonContent.size() == 1
            projectsJsonContent[0].id == project.id().toString()
            projectsJsonContent[0].title == project.title()
            projectsJsonContent[0].organization?.name == org.name()

            searchResponse.status == HttpStatus.OK
            !searchCards.isEmpty()
            matchingCard != null
            matchingCard.projectTitle == project.title()
            matchingCard.organization?.id == org.id().toString()
            matchingCard.organization?.name == org.name()
            matchingCard.locationId == location.id().toString()
            matchingCard.locationName == location.name()
            matchingCard.nextShiftStart != null
            matchingCard.nextShiftCapacity == shift.capacity()
            matchingCard.remainingSpots == shift.capacity()
            matchingCard.contributions != null

            detailResponse.status == HttpStatus.OK
            detail != null
            detail.id == project.id().toString()
            detail.title == project.title()
            detail.organization?.name == org.name()
            detail.managingRegion?.name == region.name()
            (detail.locations as List<Map>)?.size() == 1
            (detail.locations as List<Map>)[0].name == location.name()
            (detail.locations as List<Map>)[0].city == "Grand Junction"
            (detail.locations as List<Map>)[0].stateProvince == "CO"
        }

        where:
        personaLabel         | persona                            | coordOffset
        "anonymous visitor"  | null                               | 0.0001
        "standard volunteer" | TestPersonas.VICTOR_VOLUNTEER      | 0.0002
        "organization admin" | TestPersonas.LEO_LOCAL_ADMIN       | 0.0003
        "region director"    | TestPersonas.RACHEL_STATE_DIRECTOR | 0.0004
        "global admin"       | TestPersonas.GARY_ADMIN            | 0.0005
    }

    private <T> MutableHttpRequest<T> withPersona(MutableHttpRequest<T> request, TestPersonas.Persona persona) {
        return persona == null ? request : asPersona(request, persona)
    }

    private Project findPublicProject(UUID projectId) {
        CursoredPageable pageable = CursoredPageable.from(50, Sort.of(Sort.Order.asc(ProjectController.DEFAULT_SORT_FIELD)))
        for (int i = 0; i < 100; i++) {
            CursoredPage<Project> page = projectService.getPublicProjects(pageable)
            Project match = page.content.find { it.id() == projectId }
            if (match != null) {
                return match
            }
            if (!page.hasNext()) {
                break
            }
            pageable = page.nextPageable()
        }
        return null
    }

    private String renderLandingHtmlForProject(Project loadedProject) {
        CursoredPage<Project> page = Mock(CursoredPage) {
            isEmpty() >> false
            getContent() >> [loadedProject]
        }
        ProjectService scopedService = Mock(ProjectService) {
            getPublicProjects(_ as CursoredPageable) >> page
        }
        DiscoveryViewController controller = new DiscoveryViewController(viewsRenderer, scopedService)
        HttpResponse<Writable> response = controller.index(HttpRequest.GET("/"))
        assert response.status == HttpStatus.OK
        StringWriter writer = new StringWriter()
        response.body().writeTo(writer)
        return writer.toString()
    }

    private FeaturedProjectView renderFeaturedProject(Project project) {
        Map<String, Object> capturedModel = [:]
        ViewsRenderer<Map<String, Object>, HttpRequest<?>> renderer = Mock(ViewsRenderer) {
            render("index", _ as Map, _ as HttpRequest) >> { String view, Map<String, Object> model, HttpRequest<?> req ->
                capturedModel.putAll(model)
                return ({ Writer out -> } as Writable)
            }
        }
        CursoredPage<Project> page = project == null
                ? Mock(CursoredPage) { isEmpty() >> true; getContent() >> [] }
                : Mock(CursoredPage) { isEmpty() >> false; getContent() >> [project] }
        ProjectService service = Mock(ProjectService) {
            getPublicProjects(_ as CursoredPageable) >> page
        }
        DiscoveryViewController controller = new DiscoveryViewController(renderer, service)
        HttpResponse<Writable> response = controller.index(HttpRequest.GET("/"))
        assert response.status == HttpStatus.OK
        return capturedModel.get("featuredProject") as FeaturedProjectView
    }

    private static Organization orgWith(String name, VerificationStatus status) {
        return new Organization(UUID.randomUUID(), name, null, null, null, true, status, null, [])
    }

    private static Location locationWith(String name, String city, String stateProvince) {
        return new Location(UUID.randomUUID(), name, "123 Main St", city, stateProvince, "80202", "US", null, null)
    }

    private static AdministrativeRegion regionWith(String name) {
        return new AdministrativeRegion(UUID.randomUUID(), name, null, null)
    }

    private static Project projectWith(
            Organization org,
            AdministrativeRegion region,
            ProjectType type,
            List<Location> locations
    ) {
        return new Project(
                UUID.randomUUID(),
                org,
                region,
                "Community Pantry",
                "Help pack and distribute weekly groceries.",
                type,
                ProjectStatus.ACTIVE,
                null,
                null,
                null,
                locations,
                []
        )
    }

    def "landing page handles empty active project results gracefully"() {
        when: "no active projects exist"
        FeaturedProjectView view = renderFeaturedProject(null)

        then: "featuredProject is null"
        view == null
    }

    @Unroll
    def "landing page formats project type #projectType as '#expectedLabel'"(ProjectType projectType, String expectedLabel) {
        given: "a project with the target project type"
        Project project = projectWith(orgWith("Hope Kitchen", VerificationStatus.VERIFIED), null, projectType, [])

        when: "rendering the landing page model"
        FeaturedProjectView view = renderFeaturedProject(project)

        then: "the project type label and verified status match"
        verifyAll(view) {
            id() == project.id()
            title() == project.title()
            description() == project.description()
            projectTypeLabel() == expectedLabel
            organizationName() == "Hope Kitchen"
            verified()
        }

        where:
        projectType           | expectedLabel
        null                  | ""
        ProjectType.STANDARD  | "Standard"
        ProjectType.OPEN_DOOR | "Open Door"
        ProjectType.REGIONAL  | "Regional"
    }

    @Unroll
    def "landing page defaults organizationName and verified when #caseName"(
            String caseName,
            Organization organization
    ) {
        given: "a project with #caseName"
        Project project = projectWith(organization, null, ProjectType.STANDARD, [])

        when: "rendering the landing page model"
        FeaturedProjectView view = renderFeaturedProject(project)

        then: "organizationName defaults to empty string and verified is false"
        verifyAll(view) {
            organizationName() == ""
            !verified()
        }

        where:
        caseName                       | organization
        "organization is null"         | null
        "organization name is missing" | orgWith(null, VerificationStatus.UNVERIFIED)
    }

    @Unroll
    def "landing page formats location label for #caseName"(
            String caseName,
            List<Location> locations,
            AdministrativeRegion region,
            String expectedLabel
    ) {
        given: "a project with the given locations and managing region"
        Project project = projectWith(orgWith("Metro Aid", VerificationStatus.VERIFIED), region, ProjectType.STANDARD, locations)

        when: "rendering the landing page model"
        FeaturedProjectView view = renderFeaturedProject(project)

        then: "locationLabel matches the expected fallback"
        view.locationLabel() == expectedLabel

        where:
        caseName                         | locations                                  | region                  | expectedLabel
        "city and state"                 | [locationWith("Hub", "Denver", "CO")]      | regionWith("Colorado")  | "Denver, CO"
        "city with null state"           | [locationWith("Hub", "Denver", null)]      | regionWith("Colorado")  | "Denver"
        "city with blank state"          | [locationWith("Hub", "Denver", "   ")]     | regionWith("Colorado")  | "Denver"
        "null city with location name"   | [locationWith("Main Hub", null, "CO")]     | regionWith("Colorado")  | "Main Hub"
        "blank city with location name"  | [locationWith("Main Hub", "  ", "CO")]     | regionWith("Colorado")  | "Main Hub"
        "null city and blank name"       | [locationWith("  ", null, "CO")]           | regionWith("Colorado")  | "Colorado"
        "null city and null name"        | [locationWith(null, null, "CO")]           | regionWith("Colorado")  | "Colorado"
        "null locations with region"     | null                                       | regionWith("Front Range") | "Front Range"
        "empty locations with region"    | []                                         | regionWith("Front Range") | "Front Range"
        "empty locations null region name" | []                                       | regionWith(null)        | ""
        "empty locations and null region"  | []                                       | null                    | ""
    }

    @Unroll
    def "featured project lookup skips #orgMode organizations and GET / omits them"(String orgMode) {
        given: "an active project under a #orgMode organization with an alphabetically first title"
        String suffix = UUID.randomUUID().toString().substring(0, 8)
        Organization org = persistRestrictedOrg(orgMode, "Hidden Featured")
        String hiddenTitle = "000Hidden Featured ${orgMode} ${suffix}"
        Project hiddenProject = dataBuilder.project()
                .forOrg(org)
                .withTitle(hiddenTitle)
                .withDescription("Should not appear on landing page or public listings ${suffix}.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()

        when: "querying public projects by title and requesting GET /"
        CursoredPage<Project> filtered = projectService.getPublicProjects(
                hiddenTitle,
                CursoredPageable.from(10, Sort.of(Sort.Order.asc(ProjectController.DEFAULT_SORT_FIELD)))
        )
        HttpResponse<String> homeResponse = client.exchange(
                HttpRequest.GET("/").accept(MediaType.TEXT_HTML),
                String
        )
        String html = homeResponse.body()

        then: "the restricted org project is excluded from public listings and GET /"
        verifyAll {
            findPublicProject(hiddenProject.id()) == null
            filtered.isEmpty()
            homeResponse.status == HttpStatus.OK
            !html.contains(hiddenTitle)
        }

        where:
        orgMode << RESTRICTED_ORG_MODES
    }

    @Unroll
    def "landing page verified badge is #expectedVerified when org is #scenario"() {
        given: "a project whose organization has #scenario"
        OffsetDateTime expiresAt = expiresOffsetDays != null
                ? OffsetDateTime.now(ZoneOffset.UTC).plusDays(expiresOffsetDays)
                : null
        Organization org = new Organization(UUID.randomUUID(), "Badge Org", null, null, null, isPublic, status, expiresAt, [])
        Project project = projectWith(org, null, ProjectType.STANDARD, [])

        when: "rendering the featured project view"
        FeaturedProjectView view = renderFeaturedProject(project)

        then: "verified matches isPubliclyVisible"
        view.verified() == expectedVerified

        where:
        scenario                   | isPublic | status                            | expiresOffsetDays || expectedVerified
        "private verified"         | false    | VerificationStatus.VERIFIED       | null              || false
        "public unverified"        | true     | VerificationStatus.UNVERIFIED     | null              || false
        "public expired verified"  | true     | VerificationStatus.VERIFIED       | -1L               || false
        "public future verified"   | true     | VerificationStatus.VERIFIED       | 5L                || true
    }
}
