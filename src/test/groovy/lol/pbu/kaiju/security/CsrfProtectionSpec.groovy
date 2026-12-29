package lol.pbu.kaiju.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.signup.CreateShiftSignupRequest
import lol.pbu.kaiju.signup.ManagedSignupView
import lol.pbu.kaiju.signup.ShiftSignupView
import lol.pbu.kaiju.tag.CreateTagRequest
import lol.pbu.kaiju.tag.Tag
import org.locationtech.jts.geom.Coordinate
import spock.lang.Shared
import spock.lang.Unroll

import java.net.Socket
import java.net.http.HttpClient as JavaHttpClient
import java.net.http.HttpRequest as JavaHttpRequest
import java.net.http.HttpResponse as JavaHttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Property(name = "micronaut.server.cors.localhost-pass-through", value = "true")
@Property(name = "micronaut.security.oauth2.enabled", value = "true")
@Property(name = "micronaut.security.oauth2.clients.authentik.enabled", value = "false")
@Property(name = "micronaut.security.oauth2.clients.authentik.client-secret", value = "test-secret")
@Property(name = "micronaut.security.oauth2.clients.authentik.openid.issuer", value = "http://localhost:9000/application/o/kaiju/")
@Property(name = "micronaut.security.oauth2.clients.test.client-id", value = "kaiju-client")
@Property(name = "micronaut.security.oauth2.clients.test.client-secret", value = "test-secret")
class CsrfProtectionSpec extends BaseControllerSpec {

    private static final String REJECTED_BODY = "Cross-site request rejected"
    private static final String HEADER_SEC_FETCH_SITE = "Sec-Fetch-Site"
    private static final String HEADER_X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options"
    private static final String HEADER_X_FRAME_OPTIONS = "X-Frame-Options"
    private static final String VALUE_NOSNIFF = "nosniff"
    private static final String VALUE_DENY = "DENY"
    private static final String FETCH_SITE_SAME_ORIGIN = "same-origin"
    private static final String FETCH_SITE_CROSS_SITE = "cross-site"
    private static final String EVIL_ORIGIN = "https://evil.example"
    private static final String LOCALHOST_ORIGIN_PREFIX = "http://localhost:"
    private static final String HOST_LOCALHOST = "localhost"
    private static final String PROJECTS_PREFIX = "/projects/"
    private static final String STATUS_SUFFIX = "/status"
    private static final String LOGOUT_PATH = "/logout"
    private static final String TAGS_PATH = "/tags"
    private static final String HTTP_OK = "200 OK"
    private static final String HTTP_FORBIDDEN = "403 Forbidden"
    private static final String SCENARIO_MISSING_BOTH = "missing-both"
    private static final String SCENARIO_ORIGIN_MISMATCH = "origin-mismatch"
    private static final String TEST_HMAC_SECRET = "pleaseChangeThisSecretForANewOne32Bits"
    private static final String BASIC_AUTH_VALUE = "Basic dXNlcjpwYXNz"
    private static final String STATUS_ACTIVE_JSON = '"status":"ACTIVE"'
    private static final String ACTION_BOOK_SHIFT = "sign up for a shift"
    private static final String ACTION_LOOKUP_SIGNUP = "look up their signup"
    private static final String SCENARIO_PROXY = "behind a proxy that changes Host"
    private static final String SCENARIO_CROSS_HEADERS = "cross-site browser headers"
    private static final List<String> BODYLESS_METHODS = ["GET", "HEAD", "OPTIONS", "TRACE", "DELETE"]

    private static final Map<String, Closure<List<List<String>>>> FORBIDDEN_HEADER_SCENARIOS = [
            "cross-site"                 : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE], [HttpHeaders.ORIGIN, EVIL_ORIGIN]] },
            "same-site"                  : { int port -> [[HEADER_SEC_FETCH_SITE, "same-site"], [HttpHeaders.ORIGIN, "https://sub.volunteer.monster"]] },
            "none"                       : { int port -> [[HEADER_SEC_FETCH_SITE, "none"]] },
            "blank Sec-Fetch-Site"       : { int port -> [[HEADER_SEC_FETCH_SITE, "   "]] },
            "unknown Sec-Fetch-Site"     : { int port -> [[HEADER_SEC_FETCH_SITE, "unknown"]] },
            "duplicate Sec-Fetch-Site"   : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN]] },
            (SCENARIO_MISSING_BOTH)      : { int port -> [] },
            (SCENARIO_ORIGIN_MISMATCH)   : { int port -> [[HttpHeaders.ORIGIN, EVIL_ORIGIN]] },
            "wrong port in Origin"       : { int port -> [[HttpHeaders.ORIGIN, localhostOrigin(port + 1)]] },
            "wrong http/https in Origin" : { int port -> [[HttpHeaders.ORIGIN, "https://localhost:${port}"]] },
            "null Origin"                : { int port -> [[HttpHeaders.ORIGIN, "null"]] },
            "Origin has a path"          : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}/app"]] },
            "Origin ends with slash"     : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}/"]] },
            "Origin has a query string"  : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}?a=1"]] },
            "Origin has a hash fragment" : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}#top"]] },
            "Origin has a user name"     : { int port -> [[HttpHeaders.ORIGIN, "http://evil@localhost:${port}"]] },
            "Origin ends with colon"     : { int port -> [[HttpHeaders.ORIGIN, "http://localhost:"]] },
            "IPv6 Origin ends with colon": { int port -> [[HttpHeaders.ORIGIN, "http://[::1]:"]] },
            "Origin has spaces"          : { int port -> [[HttpHeaders.ORIGIN, "http://local host:${port}"]] },
            "Origin uses javascript"     : { int port -> [[HttpHeaders.ORIGIN, "javascript:alert(1)"]] },
            "duplicate Origin"           : { int port -> [[HttpHeaders.ORIGIN, localhostOrigin(port)], [HttpHeaders.ORIGIN, localhostOrigin(port)]] },
            "same-origin with null"      : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HttpHeaders.ORIGIN, "null"]] },
            "same-origin with bad Origin": { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HttpHeaders.ORIGIN, "${localhostOrigin(port)}/bad"]] },
            "same-origin with dup Origin": { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HttpHeaders.ORIGIN, localhostOrigin(port)], [HttpHeaders.ORIGIN, localhostOrigin(port)]] }
    ]

    @Inject
    EmbeddedServer embeddedServer

    @Shared
    JavaHttpClient rawHttpClient = JavaHttpClient.newBuilder()
            .followRedirects(JavaHttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build()

    def cleanupSpec() {
        rawHttpClient?.close()
    }

    private static String statusPath(Project project) {
        return "${PROJECTS_PREFIX}${project.id()}${STATUS_SUFFIX}"
    }

    private static String shiftSignupPath(Shift shift) {
        return "/shifts/${shift.id()}/signups"
    }

    private static String localhostOrigin(int port) {
        return "${LOCALHOST_ORIGIN_PREFIX}${port}"
    }

    private static String buildRawStatusRequest(Project pending, String jwt, List<String> headerLines) {
        StringBuilder raw = new StringBuilder()
        raw.append("PUT ").append(statusPath(pending)).append(" HTTP/1.1\r\n")
        headerLines.each { line ->
            raw.append(line).append("\r\n")
        }
        raw.append("Connection: close\r\n")
        raw.append("Content-Length: 0\r\n")
        raw.append("Cookie: JWT=").append(jwt).append("\r\n\r\n")
        return raw.toString()
    }

    private String issuePersonaJwt(TestPersonas.Persona persona) {
        Map<String, Object> claims = [
                "sub"               : persona.id.toString(),
                "email"             : persona.email,
                "preferred_username": persona.displayName,
                "email_verified"    : true,
                "iss"               : TEST_ISSUER,
                "aud"               : TEST_AUDIENCE,
                "roles"             : [persona.systemRole.name()]
        ]
        return tokenGenerator.generateToken(claims).orElseThrow()
    }

    private static String signExpiredJwt(TestPersonas.Persona persona) {
        long nowMillis = System.currentTimeMillis()
        MACSigner signer = new MACSigner(TEST_HMAC_SECRET.getBytes(StandardCharsets.UTF_8))
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(TEST_ISSUER)
                .audience(TEST_AUDIENCE)
                .subject(persona.id.toString())
                .claim("email", persona.email)
                .claim("email_verified", true)
                .claim("roles", [persona.systemRole.name()])
                .issueTime(new Date(nowMillis - 120_000))
                .expirationTime(new Date(nowMillis - 60_000))
                .build()
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims)
        jwt.sign(signer)
        return jwt.serialize()
    }

    private Project createPendingDenverProject() {
        Coordinate[] regionCoords = [
                new Coordinate(-105.05, 39.70),
                new Coordinate(-104.95, 39.70),
                new Coordinate(-104.95, 39.80),
                new Coordinate(-105.05, 39.80),
                new Coordinate(-105.05, 39.70)
        ] as Coordinate[]
        def region = dataBuilder.region()
                .withName("CSRF Region ${UUID.randomUUID().toString().take(8)}")
                .withGeometry(dataBuilder.geometryFactory.createPolygon(regionCoords))
                .persist()
        def org = dataBuilder.organization()
                .withName("CSRF Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        dataBuilder.linkOrganizationToRegion(org, region)
        dataBuilder.regionUser().asRegionDirector(TestPersonas.DANIEL_COUNTY_DIRECTOR, region).persist()

        return dataBuilder.project()
                .forOrg(org)
                .withTitle("CSRF Pending Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Description with at least twenty characters here.")
                .withType(ProjectType.STANDARD)
                .withStatus(ProjectStatus.PENDING)
                .persist()
    }

    private Shift createPublicShift() {
        def org = dataBuilder.organization()
                .withName("CSRF Shift Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        def project = dataBuilder.project()
                .forOrg(org)
                .withTitle("CSRF Shift Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Active project for guest and cookie shift signup checks.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3)
        return dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(start, start.plusHours(2))
                .withCapacity(10)
                .persist()
    }

    private void assertCsrfForbidden(HttpClientResponseException ex) {
        String rawBody = ex?.response?.getBody(String)?.orElse("") ?: ""
        verifyAll {
            ex != null
            ex?.status == HttpStatus.FORBIDDEN
            rawBody.contains(REJECTED_BODY)
            ex?.response?.headers?.get(HEADER_X_CONTENT_TYPE_OPTIONS) == VALUE_NOSNIFF
            ex?.response?.headers?.get(HEADER_X_FRAME_OPTIONS) == VALUE_DENY
        }
    }

    private void assertRawCsrfForbidden(JavaHttpResponse<String> response) {
        verifyAll {
            response.statusCode() == 403
            response.body().contains(REJECTED_BODY)
            response.headers().firstValue(HEADER_X_CONTENT_TYPE_OPTIONS).orElse(null) == VALUE_NOSNIFF
            response.headers().firstValue(HEADER_X_FRAME_OPTIONS).orElse(null) == VALUE_DENY
        }
    }

    private JavaHttpResponse<String> sendRawHttp(
            String method,
            String path,
            String jwt,
            List<List<String>> headers,
            String body = "{}"
    ) {
        JavaHttpRequest.Builder builder = JavaHttpRequest.newBuilder()
                .uri(URI.create("${localhostOrigin(embeddedServer.port)}${path}"))
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .header(HttpHeaders.COOKIE, "JWT=${jwt}")
        headers.each { pair ->
            builder.header(pair[0], pair[1])
        }
        JavaHttpRequest.BodyPublisher publisher = BODYLESS_METHODS.contains(method)
                ? JavaHttpRequest.BodyPublishers.noBody()
                : JavaHttpRequest.BodyPublishers.ofString(body)
        builder.method(method, publisher)
        return rawHttpClient.send(builder.build(), JavaHttpResponse.BodyHandlers.ofString())
    }

    private static String sendRawSocketRequest(int port, String rawHttpRequest) {
        try (Socket socket = new Socket("127.0.0.1", port);
             BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
            socket.setSoTimeout(5000)
            OutputStream out = socket.getOutputStream()
            out.write(rawHttpRequest.getBytes(StandardCharsets.US_ASCII))
            out.flush()
            StringBuilder response = new StringBuilder()
            String line
            while ((line = reader.readLine()) != null) {
                response.append(line).append("\n")
            }
            return response.toString()
        }
    }

    @Unroll
    def "[J1-1] signed-in director can approve a project from our site (#scenario)"() {
        given: "a pending project and the director's login cookie"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        List<String> headers = scenario == SCENARIO_PROXY
                ? ["Host: internal-kaiju:8080", "${HEADER_SEC_FETCH_SITE}: ${FETCH_SITE_SAME_ORIGIN}", "Origin: https://volunteer.monster"]
                : ["Host: ${HOST_LOCALHOST}:${embeddedServer.port}", "${HEADER_SEC_FETCH_SITE}: ${FETCH_SITE_SAME_ORIGIN}"]

        when: "the director approves the project from our site"
        String rawResponse = sendRawSocketRequest(
                embeddedServer.port,
                buildRawStatusRequest(pending, jwt, headers)
        )

        then: "the project is approved and saved as active"
        verifyAll {
            rawResponse.startsWith("HTTP/1.1 ${HTTP_OK}")
            rawResponse.contains(STATUS_ACTIVE_JSON)
        }

        where:
        scenario << ["normal browser", SCENARIO_PROXY]
    }

    def "[J1-2] older browser can approve a project when Origin matches our site"() {
        given: "a pending project and a login cookie on an older browser"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "the browser sends matching Origin without Sec-Fetch-Site"
        def response = client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HttpHeaders.HOST, "${HOST_LOCALHOST}:${embeddedServer.port}")
                        .header(HttpHeaders.ORIGIN, localhostOrigin(embeddedServer.port)),
                Project
        )

        then: "the project is approved"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().status() == ProjectStatus.ACTIVE
        }
    }

    def "[J1-3] signed-in admin can reach the US map sync route from our site"() {
        given: "a global admin login cookie"
        String jwt = issuePersonaJwt(TestPersonas.SARAH_ADMIN)

        when: "the admin posts to the US map sync route from our site"
        client.exchange(
                HttpRequest.POST("/administrative-regions/sync/us/states/INVALID/counties", "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN)
        )

        then: "the request passes the site check and reaches the route's bad-input check"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST
    }

    @Unroll
    def "[J1-4] site header check handles #scenario"() {
        given: "a pending project and a director cookie for checking site headers"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        List<String> headers = ["Host: ${hostHeader}"]
        if (secFetchSite != null) {
            headers.add("${HEADER_SEC_FETCH_SITE}: ${secFetchSite}".toString())
        }
        if (originHeader != null) {
            headers.add("Origin: ${originHeader}".toString())
        }

        when: "the browser sends the approval request with those headers"
        String rawResponse = sendRawSocketRequest(
                embeddedServer.port,
                buildRawStatusRequest(pending, jwt, headers)
        )

        then: "the server returns the expected result"
        verifyAll {
            rawResponse.startsWith("HTTP/1.1 ${expectedStatus}")
            expectedStatus != HTTP_FORBIDDEN || rawResponse.contains(REJECTED_BODY)
        }

        where:
        scenario                     | hostHeader             | secFetchSite  | originHeader           | expectedStatus
        "default port 80 on Origin"  | HOST_LOCALHOST         | null          | "http://localhost:80"  | HTTP_OK
        "default port 80 on Host"    | "${HOST_LOCALHOST}:80" | null          | "http://localhost"     | HTTP_OK
        "wrong port 443 on http"     | HOST_LOCALHOST         | null          | "http://localhost:443" | HTTP_FORBIDDEN
        "mixed-case Sec-Fetch-Site"  | HOST_LOCALHOST         | "Same-Origin" | null                   | HTTP_OK
        "mixed-case Origin"          | HOST_LOCALHOST         | null          | "HTTP://LOCALHOST:80"  | HTTP_OK
    }

    @Unroll
    def "[J1-5] Basic auth with a login cookie still checks where the request came from (#scenario)"() {
        given: "a pending project and a director cookie paired with Basic auth"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        HttpResponse<Project> okResponse = null
        HttpClientResponseException thrownEx = null

        when: "a caller sends Basic auth, the login cookie, and Sec-Fetch-Site '#fetchSite'"
        try {
            okResponse = client.exchange(
                    HttpRequest.PUT(statusPath(pending), "")
                            .header(HttpHeaders.AUTHORIZATION, BASIC_AUTH_VALUE)
                            .cookie(Cookie.of("JWT", jwt))
                            .header(HEADER_SEC_FETCH_SITE, fetchSite),
                    Project
            )
        } catch (HttpClientResponseException ex) {
            thrownEx = ex
        }

        then: "the request matches the expected site rule"
        if (shouldAllow) {
            verifyAll {
                thrownEx == null
                okResponse?.status == HttpStatus.OK
                okResponse?.body()?.status() == ProjectStatus.ACTIVE
            }
        } else {
            assertCsrfForbidden(thrownEx)
        }

        where:
        scenario       | fetchSite              | shouldAllow
        "another site" | FETCH_SITE_CROSS_SITE  | false
        "our site"     | FETCH_SITE_SAME_ORIGIN | true
    }

    def "[J1-6] another website cannot approve a project with a director's login cookie"() {
        given: "a pending project and the director's login cookie"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "another site tries to approve the project using the director's cookie"
        client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "the request is blocked and the project stays pending in the database"
        HttpClientResponseException ex = thrown()
        def refreshed = client.retrieve(
                asRegionDirector(HttpRequest.GET("${PROJECTS_PREFIX}${pending.id()}"), TestPersonas.DANIEL_COUNTY_DIRECTOR),
                Project
        )
        assertCsrfForbidden(ex)
        verifyAll(refreshed) {
            status() == ProjectStatus.PENDING
        }
    }

    @Unroll
    def "[J1-7] another website cannot run US map sync '#routeName' with an admin's login cookie"() {
        given: "an admin's login cookie"
        String jwt = issuePersonaJwt(TestPersonas.SARAH_ADMIN)

        when: "another site tries to post to the sync route using the admin's cookie"
        client.exchange(
                HttpRequest.POST(path, "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "the request is blocked before the sync runs"
        HttpClientResponseException ex = thrown()
        assertCsrfForbidden(ex)

        where:
        routeName  | path
        "states"   | "/administrative-regions/sync/us/states"
        "counties" | "/administrative-regions/sync/us/states/CO/counties"
        "places"   | "/administrative-regions/sync/us/states/CO/places"
    }

    def "[J1-8] another website cannot sign out a user with their login cookie"() {
        given: "a signed-in user's login cookie"
        String jwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)

        when: "another site sends a sign-out request with that cookie"
        JavaHttpResponse<String> response = sendRawHttp(
                "POST",
                LOGOUT_PATH,
                jwt,
                [[HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE], [HttpHeaders.ORIGIN, EVIL_ORIGIN]]
        )

        then: "the request is blocked and the login cookie is not cleared"
        assertRawCsrfForbidden(response)
        verifyAll(response) {
            headers().allValues(HttpHeaders.SET_COOKIE).every { !it.startsWith("JWT=") }
        }
    }

    @Unroll
    def "[J1-9] bad Host header (#scenario) is blocked when Sec-Fetch-Site is missing"() {
        given: "a pending project and a login cookie"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "the request has a bad Host header and no Sec-Fetch-Site"
        List<String> headers = [*hostLines, "Origin: ${localhostOrigin(embeddedServer.port)}".toString()]
        String rawResponse = sendRawSocketRequest(
                embeddedServer.port,
                buildRawStatusRequest(pending, jwt, headers)
        )

        then: "the request is blocked with 403"
        verifyAll {
            rawResponse.startsWith("HTTP/1.1 ${HTTP_FORBIDDEN}")
            rawResponse.contains(REJECTED_BODY)
        }

        where:
        scenario                   | hostLines
        "duplicate Host headers"   | ["Host: localhost", "Host: evil.example"]
        "trailing colon on Host"   | ["Host: localhost:"]
        "IPv6 trailing colon Host" | ["Host: [::1]:"]
    }

    @Unroll
    def "[J1-10] unsafe #method request with a login cookie is blocked when #scenario"() {
        given: "an admin's login cookie and bad browser headers"
        String jwt = issuePersonaJwt(TestPersonas.SARAH_ADMIN)
        List<List<String>> headers = FORBIDDEN_HEADER_SCENARIOS.get(scenario).call(embeddedServer.port)

        when: "an unsafe request arrives with those headers"
        JavaHttpResponse<String> response = sendRawHttp(method, TAGS_PATH, jwt, headers, '{"name":"CSRF Tag"}')

        then: "the request is blocked with 403 and safe response headers"
        assertRawCsrfForbidden(response)

        where:
        [method, scenario] << [
                ["POST", "PUT", "PATCH", "DELETE"],
                FORBIDDEN_HEADER_SCENARIOS.keySet().toList()
        ].combinations()
    }

    @Unroll
    def "[J1-11] read-only #method request with a login cookie is not blocked when #scenario"() {
        given: "a volunteer's login cookie"
        String jwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)
        List<List<String>> headers = switch (scenario) {
            case FETCH_SITE_CROSS_SITE -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE], [HttpHeaders.ORIGIN, EVIL_ORIGIN]]
            case SCENARIO_MISSING_BOTH -> []
            case SCENARIO_ORIGIN_MISMATCH -> [[HttpHeaders.ORIGIN, EVIL_ORIGIN]]
            default -> throw new IllegalArgumentException(scenario)
        }

        when: "a read-only request arrives with those headers"
        JavaHttpResponse<String> response = sendRawHttp(method, "/projects", jwt, headers)

        then: "the site check lets the request pass"
        method == "HEAD"
                ? response.statusCode() != 403
                : !(response.statusCode() == 403 && response.body().contains(REJECTED_BODY))

        where:
        [method, scenario] << [
                ["GET", "HEAD", "OPTIONS", "TRACE"],
                [FETCH_SITE_CROSS_SITE, SCENARIO_MISSING_BOTH, SCENARIO_ORIGIN_MISMATCH]
        ].combinations()
    }

    @Unroll
    def "[J2-1] API token lets a server save changes without browser site headers (#scenario)"() {
        given: "an API token caller and a target resource"
        Project pending = scenario == SCENARIO_CROSS_HEADERS ? null : createPendingDenverProject()
        String tagName = "Bearer Tag ${UUID.randomUUID().toString().take(8)}"

        when: "the server calls a write endpoint using its API token"
        def response = scenario == SCENARIO_CROSS_HEADERS
                ? client.exchange(
                asGlobalAdmin(HttpRequest.POST(TAGS_PATH, new CreateTagRequest(tagName)))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, "https://nextjs.volunteer.monster"),
                Tag
        )
                : client.exchange(
                asRegionDirector(HttpRequest.PUT(statusPath(pending), ""), TestPersonas.DANIEL_COUNTY_DIRECTOR),
                Project
        )
        if (response.body() instanceof Tag) {
            trackTag((response.body() as Tag).id())
        }

        then: "the change succeeds"
        if (scenario == SCENARIO_CROSS_HEADERS) {
            verifyAll {
                response.status == HttpStatus.OK
                (response.body() as Tag).name() == tagName
            }
        } else {
            verifyAll {
                response.status == HttpStatus.OK
                (response.body() as Project).status() == ProjectStatus.ACTIVE
            }
        }

        where:
        scenario << ["no browser headers", SCENARIO_CROSS_HEADERS]
    }

    def "[J2-2] API token still works when a login cookie is also on the request"() {
        given: "a pending project, an API token, and a login cookie"
        Project pending = createPendingDenverProject()
        String directorCookie = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "the caller sends both the API token and the cookie without browser headers"
        def response = client.exchange(
                asRegionDirector(HttpRequest.PUT(statusPath(pending), ""), TestPersonas.DANIEL_COUNTY_DIRECTOR)
                        .cookie(Cookie.of("JWT", directorCookie)),
                Project
        )

        then: "the API token wins and the project is approved"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().status() == ProjectStatus.ACTIVE
        }
    }

    @Unroll
    def "[J2-3] bad API token (#scenario) returns 401 instead of using the login cookie"() {
        given: "a pending project and a valid director cookie"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        String authHeader = scenario == "expired"
                ? "Bearer ${signExpiredJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)}"
                : rawAuthHeader

        when: "the caller sends a bad API token along with the valid cookie"
        client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .header(HttpHeaders.AUTHORIZATION, authHeader)
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "the request is turned away with 401 instead of falling back to the cookie"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario    | rawAuthHeader
        "expired"   | ""
        "malformed" | "Bearer not-a-valid-token"
        "blank"     | "Bearer "
        "bare"      | "Bearer"
    }

    @Unroll
    def "[J3-1] guest without a login cookie can #action without browser site headers"() {
        given: "an open shift and an existing guest signup when looking one up"
        Shift shift = createPublicShift()
        String managementToken = null
        UUID existingSignupId = null
        if (action == ACTION_LOOKUP_SIGNUP) {
            def created = client.exchange(
                    HttpRequest.POST(shiftSignupPath(shift), new CreateShiftSignupRequest(
                            null,
                            "Guest Visitor",
                            "guest@example.com",
                            1
                    )),
                    ShiftSignupView
            )
            managementToken = created.body().managementToken()
            existingSignupId = created.body().id()
        }

        when: "the guest sends the request without a login cookie or browser headers"
        def response = action == ACTION_LOOKUP_SIGNUP
                ? client.exchange(HttpRequest.POST("/signups/manage", [token: managementToken]), ManagedSignupView)
                : client.exchange(
                HttpRequest.POST(shiftSignupPath(shift), new CreateShiftSignupRequest(
                        null,
                        "Guest Visitor",
                        "guest@example.com",
                        1
                )),
                ShiftSignupView
        )

        then: "the guest request succeeds without being blocked"
        if (action == ACTION_LOOKUP_SIGNUP) {
            verifyAll {
                response.status == HttpStatus.OK
                (response.body() as ManagedSignupView).id() == existingSignupId
            }
        } else {
            verifyAll {
                response.status == HttpStatus.CREATED
                (response.body() as ShiftSignupView).managementToken() != null
            }
        }

        where:
        action << [ACTION_BOOK_SHIFT, ACTION_LOOKUP_SIGNUP]
    }

    def "[J3-2] visitor who is not signed in gets 401 on a protected change"() {
        given: "a pending project and no login cookie"
        Project pending = createPendingDenverProject()

        when: "an anonymous caller tries to approve the project without browser headers"
        client.exchange(HttpRequest.PUT(statusPath(pending), ""))

        then: "security returns 401 instead of a site-check 403"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    def "[J3-3] another website cannot sign up a signed-in volunteer for a shift"() {
        given: "an open shift and a signed-in volunteer's cookie"
        Shift shift = createPublicShift()
        String volunteerJwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)

        when: "another site tries to book the shift using the volunteer's cookie"
        client.exchange(
                HttpRequest.POST(shiftSignupPath(shift), new CreateShiftSignupRequest(null, null, null, 1))
                        .cookie(Cookie.of("JWT", volunteerJwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "the request is blocked with 403"
        HttpClientResponseException ex = thrown()
        assertCsrfForbidden(ex)
    }
}
