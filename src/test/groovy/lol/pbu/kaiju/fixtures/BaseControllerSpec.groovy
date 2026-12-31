package lol.pbu.kaiju.fixtures

import groovy.util.logging.Slf4j
import io.micronaut.context.annotation.Property
import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.token.generator.TokenGenerator
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.builder.KaijuDataBuilder
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import spock.lang.Shared
import spock.lang.Specification

import java.security.Principal
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.regex.Matcher
import javax.sql.DataSource

@Slf4j
@Property(name = "micronaut.security.enabled", value = "true")
@Property(name = "micronaut.security.oauth2.enabled", value = "false")
@Property(name = "micronaut.security.token.jwt.enabled", value = "true")
@Property(name = "micronaut.security.token.jwt.signatures.secret.generator.secret", value = "pleaseChangeThisSecretForANewOne32Bits")
@MicronautTest(transactional = false)
abstract class BaseControllerSpec extends Specification {

    public static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"
    public static final String TEST_AUDIENCE = "kaiju-client"
    protected static final String IDX_LOCATIONS_GEOM = "idx_locations_geom"
    protected static final List<String> RESTRICTED_ORG_MODES = [
            "private", "UNVERIFIED", "PENDING_REVIEW", "SUSPENDED", "REVOKED", "expired"
    ]

    @Inject
    TokenGenerator tokenGenerator

    @Inject
    KaijuDataBuilder dataBuilder

    @Inject
    @Client('${kaiju.test.base-url:/}')
    HttpClient httpClient

    BlockingHttpClient getClient() {
        httpClient.toBlocking()
    }

    @Inject
    @Shared
    DataSource dataSource

    protected DataSource getRawDataSource() {
        DelegatingDataSource.unwrapDataSource(dataSource)
    }

    protected void ensureGlobalAdmin() {
        String sql = "INSERT INTO users (id, email, role) VALUES ('00000000-0000-0000-0000-000000000000', 'global-admin@example.com', 'GLOBAL_ADMIN') ON CONFLICT DO NOTHING"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.executeUpdate()
        }
    }

    def setup() {
        ensureGlobalAdmin()
    }

    protected void cleanupDatabase() {
        dataBuilder.cleanupTrackedEntities()
        ensureGlobalAdmin()
    }

    def cleanup() {
        dataBuilder.cleanupTrackedEntities()
    }

    protected <T> T track(T entity) {
        dataBuilder.track(entity)
        return entity
    }

    protected void trackProject(UUID id) {
        dataBuilder.trackProject(id)
    }

    protected void trackShift(UUID id) {
        dataBuilder.trackShift(id)
    }

    protected void trackOrganization(UUID id) {
        dataBuilder.trackOrganization(id)
    }

    protected void trackUser(UUID id) {
        dataBuilder.trackUser(id)
    }

    protected void trackLocation(UUID id) {
        dataBuilder.trackLocation(id)
    }

    protected void trackRegion(UUID id) {
        dataBuilder.trackRegion(id)
    }

    protected void trackTag(UUID id) {
        dataBuilder.trackTag(id)
    }

    protected void trackBoundary(UUID id) {
        dataBuilder.trackBoundary(id)
    }

    protected void trackOrganizationUser(UUID userId, UUID orgId) {
        dataBuilder.trackOrganizationUser(userId, orgId)
    }

    protected void trackRegionUser(UUID userId, UUID regionId) {
        dataBuilder.trackRegionUser(userId, regionId)
    }

    protected Organization persistRestrictedOrg(String orgMode, String namePrefix = "Restricted Org") {
        return dataBuilder.organization()
                .withName("${namePrefix} ${orgMode} ${UUID.randomUUID().toString().take(8)}")
                .withRestrictedMode(orgMode)
                .persist()
    }

    protected void assignProjectSponsor(UUID userId, UUID projectId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("INSERT INTO project_users (user_id, project_id, role) VALUES (?, ?, 'PROJECT_SPONSOR')")) {
            ps.setObject(1, userId)
            ps.setObject(2, projectId)
            ps.executeUpdate()
        }
    }

    protected Map<String, Object> persistRestrictedProjectWithViewers(String orgMode, boolean withShift = false) {
        def org = persistRestrictedOrg(orgMode)
        Polygon regionPoly = new GeometryFactory().createPolygon([
                new Coordinate(-105.2, 39.6),
                new Coordinate(-104.8, 39.6),
                new Coordinate(-104.8, 39.9),
                new Coordinate(-105.2, 39.9),
                new Coordinate(-105.2, 39.6)
        ] as Coordinate[])
        regionPoly.setSRID(4326)
        def region = dataBuilder.region()
                .withName("Restricted View Reg ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(regionPoly)
                .persist()
        def location = dataBuilder.location()
                .withName("Restricted View Loc")
                .withAddress("100 View St", "Denver", "CO", "80202", "US")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .atLocation(location)
                .withTitle("Authorized Restricted Proj ${UUID.randomUUID()}")
                .withDescription("Active project under restricted org visible to authorized viewers.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        def shift = withShift
                ? dataBuilder.shift().forProject(project).atLocation(location).persist()
                : null

        def member = dataBuilder.user().asStandardUser().persist()
        dataBuilder.organizationUser().asOrgMember(member, org).persist()
        def sponsor = dataBuilder.user().asStandardUser().persist()
        assignProjectSponsor(sponsor.id(), project.id())
        def regionalAgent = dataBuilder.user().withRole(UserRole.REGION_AGENT).persist()
        dataBuilder.regionUser().asRegionAgent(regionalAgent, region).persist()

        return [
                org          : org,
                region       : region,
                location     : location,
                project      : project,
                shift        : shift,
                member       : member,
                sponsor      : sponsor,
                regionalAgent: regionalAgent
        ]
    }

    protected MutableHttpRequest<?> asViewerRole(String path, String viewerRole, Map<String, Object> ctx) {
        return switch (viewerRole) {
            case "orgMember" -> authenticated(HttpRequest.GET(path), ctx.member.id().toString(), [ctx.member.role().name()])
            case "sponsor" -> authenticated(HttpRequest.GET(path), ctx.sponsor.id().toString(), [ctx.sponsor.role().name()])
            case "regionalAdmin" -> authenticated(HttpRequest.GET(path), ctx.regionalAgent.id().toString(), [ctx.regionalAgent.role().name()])
            case "globalAdmin" -> asGlobalAdmin(HttpRequest.GET(path))
            default -> throw new IllegalArgumentException(viewerRole)
        }
    }

    protected String fetchNotFoundBody(
            HttpRequest<?> request,
            Class<?> responseType = String,
            Map<String, String> replacements = [:]
    ) {
        try {
            def resp = client.exchange(request, responseType)
            throw new AssertionError("Expected 404 NOT_FOUND for ${request.path} but got ${resp.status}")
        } catch (HttpClientResponseException ex) {
            assert ex.status == HttpStatus.NOT_FOUND : "Expected 404 NOT_FOUND for ${request.path} but got ${ex.status}"
            return normalizeErrorBody(ex.response.getBody(String).orElse(""), replacements)
        }
    }

    protected String normalizeErrorBody(String body, Map<String, String> replacements = [:]) {
        String normalized = body ?: ""
        replacements.each { String token, String placeholder ->
            normalized = normalized.replace(token, placeholder)
        }
        return normalized
    }

    protected MutableHttpRequest<?> requestForVisibilityCaller(String path, String callerKey) {
        MutableHttpRequest<?> request = HttpRequest.GET(path)
        return switch (callerKey) {
            case "anonymous" -> request
            case "VICTOR_VOLUNTEER" -> asVolunteer(request, TestPersonas.VICTOR_VOLUNTEER)
            case "URSULA_UTAH_ADMIN" -> asOrgAdmin(request, TestPersonas.URSULA_UTAH_ADMIN)
            case "ETHAN_SIBLING_DIRECTOR" -> asRegionDirector(request, TestPersonas.ETHAN_SIBLING_DIRECTOR)
            default -> throw new IllegalArgumentException("Unknown callerKey: ${callerKey}")
        }
    }

    protected Project persistProjectForVisibilityState(String projectState, String slug = null) {
        def builder = dataBuilder.project()
        if (slug != null) {
            builder.withSlug(slug)
        }
        switch (projectState) {
            case "DRAFT", "DRAFT_PROJECT" -> builder.forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.DRAFT)
            case "PENDING", "PENDING_PROJECT" -> builder.forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.PENDING)
            case "PENDING_UPDATE", "PENDING_UPDATE_PROJECT" -> builder.forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.PENDING_UPDATE)
            case "FLAGGED", "FLAGGED_PROJECT" -> builder.forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.FLAGGED)
            case "REJECTED", "REJECTED_PROJECT" -> builder.forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.REJECTED)
            case "SOFT_DELETED", "SOFT_DELETED_PROJECT" -> builder.forOrg(TestPersonas.DENVER_METRO_BRANCH_ID).withStatus(ProjectStatus.ACTIVE).deleted()
            case "RESTRICTED_ORG_PRIVATE" -> builder.forOrg(persistRestrictedOrg("private")).withStatus(ProjectStatus.ACTIVE)
            case "RESTRICTED_ORG_UNVERIFIED" -> builder.forOrg(persistRestrictedOrg("UNVERIFIED")).withStatus(ProjectStatus.ACTIVE)
            case "RESTRICTED_ORG_EXPIRED" -> builder.forOrg(persistRestrictedOrg("expired")).withStatus(ProjectStatus.ACTIVE)
            case "PERSONAL_WORKSPACE" -> builder.forOrg(dataBuilder.organization().asPersonalWorkspace().persist()).withStatus(ProjectStatus.ACTIVE)
            default -> throw new IllegalArgumentException("Unknown projectState: ${projectState}")
        }
        return builder.persist()
    }

    protected Map<String, Object> persistPrivateDraftProjectWithLocation(String slug = null, boolean withShift = false) {
        def org = dataBuilder.organization().asPrivate().unverified().persist()
        Polygon poly = new GeometryFactory().createPolygon([
                new Coordinate(-105.2, 39.6), new Coordinate(-104.8, 39.6),
                new Coordinate(-104.8, 39.9), new Coordinate(-105.2, 39.9),
                new Coordinate(-105.2, 39.6)
        ] as Coordinate[])
        poly.setSRID(4326)
        def region = dataBuilder.region()
                .withName("Auth Vis Reg ${UUID.randomUUID().toString().take(6)}")
                .withGeometry(poly)
                .persist()
        def location = dataBuilder.location()
                .withName("Auth Vis Loc")
                .atPoint(-104.9903d, 39.7392d)
                .persist()
        def projectBuilder = dataBuilder.project()
                .forOrg(org)
                .inRegion(region)
                .atLocation(location)
                .withStatus(ProjectStatus.DRAFT)
        if (slug != null) {
            projectBuilder.withSlug(slug)
        }
        def project = projectBuilder.persist()
        def shift = withShift
                ? dataBuilder.shift().forProject(project).atLocation(location).persist()
                : null
        return [org: org, region: region, location: location, project: project, shift: shift]
    }

    protected MutableHttpRequest<?> requestForAuthorizedProjectRole(
            String path,
            String authorizedRole,
            Map<String, Object> ctx
    ) {
        MutableHttpRequest<?> baseReq = HttpRequest.GET(path)
        if (authorizedRole == "GLOBAL_ADMIN") {
            return asGlobalAdmin(baseReq)
        }
        Organization org = ctx.org as Organization
        AdministrativeRegion region = ctx.region as AdministrativeRegion
        Project project = ctx.project as Project
        if (authorizedRole in ["COVERING_REGION_DIRECTOR", "COVERING_REGION_AGENT"]) {
            UserRole userRole = authorizedRole == "COVERING_REGION_DIRECTOR"
                    ? UserRole.REGION_DIRECTOR
                    : UserRole.REGION_AGENT
            User regUser = dataBuilder.user().withRole(userRole).persist()
            if (authorizedRole == "COVERING_REGION_DIRECTOR") {
                dataBuilder.regionUser().asRegionDirector(regUser, region).persist()
            } else {
                dataBuilder.regionUser().asRegionAgent(regUser, region).persist()
            }
            return authenticated(baseReq, regUser.id().toString(), [regUser.role().name()])
        }
        User user = dataBuilder.user().asStandardUser().persist()
        switch (authorizedRole) {
            case "ORG_ADMIN" -> dataBuilder.organizationUser().asOrgAdmin(user, org).persist()
            case "ORG_MANAGER" -> dataBuilder.organizationUser().asOrgManager(user, org).persist()
            case "ORG_MEMBER" -> dataBuilder.organizationUser().asOrgMember(user, org).persist()
            case "PROJECT_SPONSOR" -> assignProjectSponsor(user.id(), project.id())
            default -> throw new IllegalArgumentException("Unknown authorizedRole: ${authorizedRole}")
        }
        return asStandardUser(baseReq, user.id().toString())
    }

    protected List<HttpStatus> runConcurrentStatusPair(Closure<HttpStatus> firstAction, Closure<HttpStatus> secondAction) {
        CyclicBarrier barrier = new CyclicBarrier(2)
        try (def pool = Executors.newVirtualThreadPerTaskExecutor()) {
            def futureA = pool.submit { awaitAndRunStatus(barrier, firstAction) }
            def futureB = pool.submit { awaitAndRunStatus(barrier, secondAction) }
            return [futureA.get(), futureB.get()]
        }
    }

    private static HttpStatus awaitAndRunStatus(CyclicBarrier barrier, Closure<HttpStatus> action) {
        barrier.await()
        try {
            return action.call()
        } catch (HttpClientResponseException ex) {
            return ex.status
        } catch (HttpStatusException ex) {
            return ex.status
        }
    }

    protected boolean queryBoolean(String sql) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() && rs.getBoolean(1)
        }
    }

    protected <T> MutableHttpRequest<T> asPersona(MutableHttpRequest<T> request, TestPersonas.Persona persona) {
        Map<String, Object> claims = [
                "sub"               : persona.id.toString(),
                "email"             : persona.email,
                "preferred_username": persona.displayName,
                "email_verified"    : true,
                "iss"               : TEST_ISSUER,
                "aud"               : TEST_AUDIENCE,
                "roles"             : [persona.systemRole.name()]
        ]
        String token = tokenGenerator.generateToken(claims).orElseThrow()
        request.bearerAuth(token)
        return request
    }

    protected <T> MutableHttpRequest<T> authenticated(MutableHttpRequest<T> request, TestPersonas.Persona persona) {
        return asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> authenticated(MutableHttpRequest<T> request, String userId, List<String> roles) {
        UUID parsedUserId = parseUuidOrNull(userId)
        String email = lookupEmailByUserId(parsedUserId)

        if (!email) {
            def persona = TestPersonas.SEEDED_PERSONAS.find { it.id.toString() == userId }
            email = persona ? persona.email : "user-${userId}@kaiju.local"
            if (!persona && parsedUserId != null) {
                upsertSyntheticUser(parsedUserId, email, roles)
            }
        }

        Map<String, Object> claims = [
                "sub"           : userId,
                "email"         : email,
                "email_verified": true,
                "iss"           : TEST_ISSUER,
                "aud"           : TEST_AUDIENCE,
                "roles"         : roles
        ]
        String token = tokenGenerator.generateToken(claims).orElseThrow()
        request.bearerAuth(token)
        return request
    }

    private static UUID parseUuidOrNull(String userId) {
        if (userId == null) {
            return null
        }
        try {
            return UUID.fromString(userId)
        } catch (IllegalArgumentException ignored) {
            return null
        }
    }

    private String lookupEmailByUserId(UUID parsedUserId) {
        if (parsedUserId == null) {
            return null
        }
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("SELECT email FROM users WHERE id = ?::uuid")) {
            stmt.setObject(1, parsedUserId)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("email") : null
            }
        } catch (Exception e) {
            log.error("Failed to look up user {} during test authentication", parsedUserId, e)
            throw e
        }
    }

    private void upsertSyntheticUser(UUID parsedUserId, String email, List<String> roles) {
        String roleToSet = resolveSyntheticRole(roles)
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("INSERT INTO users (id, email, role) VALUES (?::uuid, ?, ?) ON CONFLICT (id) DO UPDATE SET role = EXCLUDED.role")) {
            stmt.setObject(1, parsedUserId)
            stmt.setString(2, email)
            stmt.setString(3, roleToSet)
            stmt.executeUpdate()
        } catch (Exception e) {
            log.error("Failed to upsert user {} during test authentication", parsedUserId, e)
            throw e
        }
        trackUser(parsedUserId)
    }

    private static String resolveSyntheticRole(List<String> roles) {
        if (!roles) {
            return "STANDARD_USER"
        }
        return roles.find { ["GLOBAL_ADMIN", "REGION_DIRECTOR", "REGION_AGENT", "STANDARD_USER"].contains(it) } ?: "STANDARD_USER"
    }

    protected Principal createPrincipal(UUID userId) {
        return ({ userId.toString() } as Principal)
    }

    protected <T> MutableHttpRequest<T> asGlobalAdmin(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.SARAH_ADMIN) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asGlobalAdmin(MutableHttpRequest<T> request, String userId) {
        authenticated(request, userId, ["GLOBAL_ADMIN", "system:admin", "system:user:manage", "project:approve", "project:manage", "region:manage", "org:manage_users", "org:edit"])
    }

    protected <T> MutableHttpRequest<T> asRegionDirector(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.DANIEL_COUNTY_DIRECTOR) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asRegionDirector(MutableHttpRequest<T> request, String userId) {
        authenticated(request, userId, ["REGION_DIRECTOR", "region:manage", "project:approve", "project:reassign", "project:create", "project:read", "project:update", "project:delete", "org:read"])
    }

    protected <T> MutableHttpRequest<T> asRegionAgent(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.CONNIE_COUNTY_AGENT) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asRegionAgent(MutableHttpRequest<T> request, String userId) {
        authenticated(request, userId, ["REGION_AGENT", "project:approve", "project:reassign", "project:create", "project:read", "project:update", "project:delete", "org:read"])
    }

    protected <T> MutableHttpRequest<T> asOrgAdmin(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.LEO_LOCAL_ADMIN) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asOrgManager(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.LAURA_LOCAL_MANAGER) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asOrgMember(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.LUKE_LOCAL_MEMBER) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asVolunteer(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.VICTOR_VOLUNTEER) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asStandardUser(MutableHttpRequest<T> request, TestPersonas.Persona persona = TestPersonas.VICTOR_VOLUNTEER) {
        asPersona(request, persona)
    }

    protected <T> MutableHttpRequest<T> asStandardUser(MutableHttpRequest<T> request, String userId) {
        authenticated(request, userId, ["STANDARD_USER"])
    }

    protected static String explainNamedQuery(
            Connection conn,
            String namedSql,
            Map<String, Object> bindings = [:],
            String prefix = "EXPLAIN ",
            Map<String, Integer> nullTypes = [:]
    ) {
        List<String> paramNames = []
        Matcher matcher = namedSql =~ /(?<!:):([a-zA-Z_][a-zA-Z0-9_]*)/
        StringBuilder positionalSql = new StringBuilder(prefix)
        while (matcher.find()) {
            paramNames.add(matcher.group(1))
            matcher.appendReplacement(positionalSql, "?")
        }
        matcher.appendTail(positionalSql)
        conn.prepareStatement(positionalSql.toString()).withCloseable { PreparedStatement stmt ->
            paramNames.eachWithIndex { String paramName, int idx ->
                bindParameter(stmt, idx + 1, paramName, bindings, nullTypes)
            }
            return readExplainLines(stmt).join("\n")
        }
    }

    private static void bindParameter(
            PreparedStatement stmt,
            int pos,
            String paramName,
            Map<String, Object> bindings,
            Map<String, Integer> nullTypes
    ) {
        if (!bindings.containsKey(paramName)) {
            throw new IllegalArgumentException("Missing SQL binding: " + paramName)
        }
        Object val = bindings[paramName]
        if (val == null) {
            stmt.setNull(pos, nullTypes.getOrDefault(paramName, Types.VARCHAR))
        } else {
            stmt.setObject(pos, val)
        }
    }

    private static List<String> readExplainLines(PreparedStatement stmt) {
        List<String> lines = []
        stmt.executeQuery().withCloseable { ResultSet rs ->
            while (rs.next()) {
                lines.add(rs.getString(1))
            }
        }
        return lines
    }
}
