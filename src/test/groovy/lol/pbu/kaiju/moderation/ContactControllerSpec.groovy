package lol.pbu.kaiju.moderation

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import io.micronaut.transaction.TransactionOperations
import jakarta.inject.Inject
import lol.pbu.kaiju.audit.AuditService
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.notification.NotificationService
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.project.ProjectRepository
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

@MicronautTest(transactional = false)
class ContactControllerSpec extends BaseControllerSpec {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326)

    @Inject
    AdministrativeRegionRepository regionRepository

    @Inject
    ContactRateLimitFilter contactRateLimitFilter

    @Inject
    ModerationRepository moderationRepository

    @Inject
    ProjectRepository projectRepository

    @Inject
    OrganizationRepository organizationRepository

    @Inject
    AuthorizationService authorizationService

    @Inject
    SpatialMappingService spatialMappingService

    @Inject
    NotificationService notificationService

    @Inject
    TransactionOperations transactionOperations

    def setup() {
        contactRateLimitFilter.reset()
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

    private AdministrativeRegion persistRegion(String name, Polygon geom, int level) {
        AdministrativeRegion saved = regionRepository.save(
                new AdministrativeRegion(null, name, null, geom, level, "US", "ZZ", "UTC", null)
        )
        trackRegion(saved.id())
        return saved
    }

    @Unroll
    def "GET /contact without coordinates returns HQ for #roleLabel"() {
        when: "calling GET /contact without lat/lon"
        HttpRequest<?> baseReq = HttpRequest.GET("/contact")
        HttpRequest<?> signedReq = switch (roleLabel) {
            case "anonymous" -> baseReq
            case "standard user" -> asVolunteer(baseReq)
            case "region agent" -> asRegionAgent(baseReq)
            case "region director" -> asRegionDirector(baseReq)
            default -> asGlobalAdmin(baseReq)
        }
        HttpResponse<ContactRoute> response = client.exchange(signedReq, ContactRoute)
        ContactRoute route = response.body()

        then: "200 OK with HQ target and null regional fields"
        verifyAll(route) {
            response.status == HttpStatus.OK
            target() == ContactRoutingTarget.HQ
            regionId() == null
            regionName() == null
            regionLevel() == null
            distanceMeters() == null
            insideRegion() == null
        }

        where:
        roleLabel << ["anonymous", "standard user", "region agent", "region director", "global admin"]
    }

    def "GET /contact inside a staffed region returns REGIONAL_SPECIALIST with distance 0 and no personal fields"() {
        given: "an active regional specialist assigned to a region"
        AdministrativeRegion region = persistRegion("Contact Metro ${UUID.randomUUID().toString().take(5)}", boxPolygon(90.0, 20.0, 91.0, 21.0), 3)
        User specialist = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionAgent(specialist, region).persist()

        when: "requesting GET /contact inside the region anonymously"
        HttpResponse<String> rawResponse = client.exchange(HttpRequest.GET("/contact?lat=20.5&lon=90.5"), String)
        ContactRoute route = client.retrieve(HttpRequest.GET("/contact?lat=20.5&lon=90.5"), ContactRoute)
        String rawJson = rawResponse.body()

        then: "REGIONAL_SPECIALIST is returned with insideRegion=true, distance 0, and no specialist PII"
        verifyAll {
            rawResponse.status == HttpStatus.OK
            route.target() == ContactRoutingTarget.REGIONAL_SPECIALIST
            route.regionId() == region.id()
            route.regionName() == region.name()
            route.regionLevel() == 3
            route.distanceMeters() == 0.0d
            route.insideRegion() == true
            !rawJson.contains("userId")
            !rawJson.contains("email")
            !rawJson.contains("regionRole")
            !rawJson.contains(specialist.id().toString())
            !rawJson.contains(specialist.email())
        }
    }

    def "GET /contact outside all regions returns nearest staffed region with insideRegion=false and positive distance"() {
        given: "a staffed region nearest to the queried point"
        AdministrativeRegion nearestRegion = persistRegion("Nearest Coastal ${UUID.randomUUID().toString().take(5)}", boxPolygon(94.0, 20.0, 95.0, 21.0), 2)
        User specialist = dataBuilder.user().withRole(UserRole.REGION_DIRECTOR).persist()
        dataBuilder.regionUser().asRegionDirector(specialist, nearestRegion).persist()

        when: "requesting GET /contact just outside the nearest staffed region"
        ContactRoute route = client.retrieve(HttpRequest.GET("/contact?lat=20.5&lon=95.5"), ContactRoute)

        then: "the nearest staffed region is returned with insideRegion=false and distance > 0"
        verifyAll(route) {
            target() == ContactRoutingTarget.REGIONAL_SPECIALIST
            regionId() == nearestRegion.id()
            regionName() == nearestRegion.name()
            regionLevel() == 2
            distanceMeters() != null && distanceMeters() > 0.0d
            insideRegion() == false
        }
    }

    def "routeContact falls back to HQ when no staffed specialists exist"() {
        given: "a ModerationService whose region service returns no specialists"
        AdministrativeRegionService mockRegionService = Mock(AdministrativeRegionService)
        mockRegionService.findNearestSpecialists(39.7392d, -104.9903d, 1) >> []
        ModerationService unitService = new ModerationService(
                ModerationProperties.defaults(),
                moderationRepository,
                projectRepository,
                organizationRepository,
                regionRepository,
                mockRegionService,
                authorizationService,
                spatialMappingService,
                Mock(AuditService),
                notificationService,
                transactionOperations
        )

        when: "routing coordinates with no active specialists"
        ContactRoute route = unitService.routeContact(39.7392d, -104.9903d)

        then: "HQ is returned"
        verifyAll(route) {
            target() == ContactRoutingTarget.HQ
            regionId() == null
            regionName() == null
            regionLevel() == null
            distanceMeters() == null
            insideRegion() == null
        }
    }

    @Unroll
    def "GET /contact rejects invalid or partial coordinates (#scenario) with 400 BAD_REQUEST"() {
        when: "requesting GET /contact with #scenario"
        client.exchange(HttpRequest.GET("/contact${query}"), ContactRoute)

        then: "400 BAD_REQUEST is returned"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST

        where:
        scenario          | query
        "lat only"        | "?lat=39.7"
        "lon only"        | "?lon=-104.9"
        "lat above 90"    | "?lat=90.1&lon=-104.9"
        "lat below -90"   | "?lat=-90.1&lon=-104.9"
        "lon above 180"   | "?lat=39.7&lon=180.1"
        "lon below -180"  | "?lat=39.7&lon=-180.1"
        "non-numeric lat" | "?lat=abc&lon=-104.9"
    }

    def "routeContact rejects non-finite coordinates directly with 400 BAD_REQUEST"() {
        given: "a ModerationService"
        ModerationService unitService = new ModerationService(
                ModerationProperties.defaults(),
                moderationRepository,
                projectRepository,
                organizationRepository,
                regionRepository,
                Mock(AdministrativeRegionService),
                authorizationService,
                spatialMappingService,
                Mock(AuditService),
                notificationService,
                transactionOperations
        )

        when: "passing NaN latitude"
        unitService.routeContact(Double.NaN, -104.9d)

        then: "BAD_REQUEST is thrown"
        HttpStatusException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST
    }
}
