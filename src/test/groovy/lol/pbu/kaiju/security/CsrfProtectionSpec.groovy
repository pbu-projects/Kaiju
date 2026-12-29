package lol.pbu.kaiju.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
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
    private static final List<String> BODYLESS_METHODS = ["GET", "HEAD", "OPTIONS", "TRACE", "DELETE"]

    private static final Map<String, Closure<List<List<String>>>> FORBIDDEN_HEADER_SCENARIOS = [
            "cross-site"                   : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE], [HttpHeaders.ORIGIN, EVIL_ORIGIN]] },
            "same-site"                    : { int port -> [[HEADER_SEC_FETCH_SITE, "same-site"], [HttpHeaders.ORIGIN, "https://sub.volunteer.monster"]] },
            "none"                         : { int port -> [[HEADER_SEC_FETCH_SITE, "none"]] },
            "blank-sec-fetch-site"         : { int port -> [[HEADER_SEC_FETCH_SITE, "   "]] },
            "invalid-sec-fetch-site"       : { int port -> [[HEADER_SEC_FETCH_SITE, "unknown"]] },
            "duplicate-sec-fetch-site"     : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN]] },
            (SCENARIO_MISSING_BOTH)        : { int port -> [] },
            (SCENARIO_ORIGIN_MISMATCH)     : { int port -> [[HttpHeaders.ORIGIN, EVIL_ORIGIN]] },
            "origin-port-mismatch"         : { int port -> [[HttpHeaders.ORIGIN, localhostOrigin(port + 1)]] },
            "origin-scheme-mismatch"       : { int port -> [[HttpHeaders.ORIGIN, "https://localhost:${port}"]] },
            "origin-null"                  : { int port -> [[HttpHeaders.ORIGIN, "null"]] },
            "origin-with-path"             : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}/app"]] },
            "origin-with-trailing-slash"   : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}/"]] },
            "origin-with-query"            : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}?a=1"]] },
            "origin-with-fragment"         : { int port -> [[HttpHeaders.ORIGIN, "${localhostOrigin(port)}#top"]] },
            "origin-userinfo"              : { int port -> [[HttpHeaders.ORIGIN, "http://evil@localhost:${port}"]] },
            "origin-trailing-colon"        : { int port -> [[HttpHeaders.ORIGIN, "http://localhost:"]] },
            "origin-ipv6-trailing-colon"   : { int port -> [[HttpHeaders.ORIGIN, "http://[::1]:"]] },
            "origin-invalid-uri-spaces"    : { int port -> [[HttpHeaders.ORIGIN, "http://local host:${port}"]] },
            "origin-non-http-scheme"       : { int port -> [[HttpHeaders.ORIGIN, "javascript:alert(1)"]] },
            "duplicate-origin"             : { int port -> [[HttpHeaders.ORIGIN, localhostOrigin(port)], [HttpHeaders.ORIGIN, localhostOrigin(port)]] },
            "same-origin-with-null-origin" : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HttpHeaders.ORIGIN, "null"]] },
            "same-origin-with-bad-origin"  : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HttpHeaders.ORIGIN, "${localhostOrigin(port)}/bad"]] },
            "same-origin-with-dup-origin"  : { int port -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN], [HttpHeaders.ORIGIN, localhostOrigin(port)], [HttpHeaders.ORIGIN, localhostOrigin(port)]] }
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
                .withDescription("Active project for guest and cookie shift signup CSRF tests.")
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
        String rawBody = ex.response.getBody(String).orElse("")
        verifyAll {
            ex.status == HttpStatus.FORBIDDEN
            rawBody.contains(REJECTED_BODY)
            ex.response.headers.get(HEADER_X_CONTENT_TYPE_OPTIONS) == VALUE_NOSNIFF
            ex.response.headers.get(HEADER_X_FRAME_OPTIONS) == VALUE_DENY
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

    def "[J1-1] signed-in regional admin approves pending project with cookie and Sec-Fetch-Site same-origin"() {
        given: "a pending project in Denver County and a regional director JWT cookie"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "approving the project with Sec-Fetch-Site: same-origin and no Origin"
        def response = client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN),
                Project
        )

        then: "approval succeeds and updates the project to ACTIVE"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().id() == pending.id()
            response.body().status() == ProjectStatus.ACTIVE
        }
    }

    def "[J1-1] same-origin Sec-Fetch-Site works behind a reverse proxy rewriting Host"() {
        given: "a pending project and regional director cookie for reverse proxy check"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "a reverse proxy rewrote Host while the browser sent Sec-Fetch-Site: same-origin and its public Origin"
        String rawRequest = buildRawStatusRequest(pending, jwt, [
                "Host: internal-kaiju:8080",
                "${HEADER_SEC_FETCH_SITE}: ${FETCH_SITE_SAME_ORIGIN}",
                "Origin: https://volunteer.monster"
        ])
        String rawResponse = sendRawSocketRequest(embeddedServer.port, rawRequest)

        then: "CSRF allows the request and the project is approved"
        verifyAll {
            rawResponse.startsWith("HTTP/1.1 ${HTTP_OK}")
            rawResponse.contains('"status":"ACTIVE"')
        }
    }

    def "[J1-2] older browser without Sec-Fetch-Site succeeds when Origin matches target Host"() {
        given: "a pending project and regional director cookie for legacy browser check"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "sending PUT /projects/{id}/status with exact matching Origin and no Sec-Fetch-Site"
        def response = client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HttpHeaders.HOST, "${HOST_LOCALHOST}:${embeddedServer.port}")
                        .header(HttpHeaders.ORIGIN, localhostOrigin(embeddedServer.port)),
                Project
        )

        then: "approval succeeds"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().status() == ProjectStatus.ACTIVE
        }
    }

    def "[J1-3] same-origin cookie request to US boundary sync reaches controller validation instead of CSRF 403"() {
        given: "a global admin JWT cookie for boundary sync validation"
        String jwt = issuePersonaJwt(TestPersonas.SARAH_ADMIN)

        when: "posting to /administrative-regions/sync/us/states/INVALID/counties with Sec-Fetch-Site: same-origin"
        client.exchange(
                HttpRequest.POST("/administrative-regions/sync/us/states/INVALID/counties", "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN)
        )

        then: "CSRF passes and the controller returns 400 Bad Request"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.BAD_REQUEST
    }

    def "[C4] same-origin POST /logout succeeds and clears the JWT cookie"() {
        given: "a signed-in user cookie for logout"
        String jwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)

        when: "calling POST /logout with Sec-Fetch-Site: same-origin"
        JavaHttpResponse<String> response = sendRawHttp(
                "POST",
                LOGOUT_PATH,
                jwt,
                [[HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN]]
        )
        String clearedCookie = response.headers().allValues(HttpHeaders.SET_COOKIE).find { it.startsWith("JWT=") }

        then: "logout succeeds and clears the cookie"
        verifyAll {
            response.statusCode() == 303
            clearedCookie != null
            clearedCookie.contains("Max-Age=0")
        }
    }

    @Unroll
    def "[J1-4] origin normalization and case-insensitive header handling: #scenario"() {
        given: "a pending project and regional director cookie for header normalization"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        List<String> headers = ["Host: ${hostHeader}"]
        if (secFetchSite != null) {
            headers.add("${HEADER_SEC_FETCH_SITE}: ${secFetchSite}".toString())
        }
        if (originHeader != null) {
            headers.add("Origin: ${originHeader}".toString())
        }

        when: "sending PUT /projects/{id}/status over raw HTTP with custom Host and Origin headers"
        String rawResponse = sendRawSocketRequest(
                embeddedServer.port,
                buildRawStatusRequest(pending, jwt, headers)
        )

        then: "the response matches the expected status and rejection body when 403"
        verifyAll {
            rawResponse.startsWith("HTTP/1.1 ${expectedStatus}")
            if (expectedStatus == HTTP_FORBIDDEN) {
                rawResponse.contains(REJECTED_BODY)
            }
        }

        where:
        scenario                              | hostHeader             | secFetchSite  | originHeader           | expectedStatus
        "default port on Origin vs Host"      | HOST_LOCALHOST         | null          | "http://localhost:80"  | HTTP_OK
        "default port on Host vs Origin"      | "${HOST_LOCALHOST}:80" | null          | "http://localhost"     | HTTP_OK
        "cross-scheme port 443 on http fails" | HOST_LOCALHOST         | null          | "http://localhost:443" | HTTP_FORBIDDEN
        "case-insensitive Sec-Fetch-Site"     | HOST_LOCALHOST         | "Same-Origin" | null                   | HTTP_OK
        "case-insensitive Origin"             | HOST_LOCALHOST         | null          | "HTTP://LOCALHOST:80"  | HTTP_OK
    }

    def "[J1-5] non-Bearer Authorization Basic paired with JWT cookie still enforces CSRF protection"() {
        given: "a pending project and regional director cookie for Basic auth check"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "sending Basic Authorization with a JWT cookie and cross-site Sec-Fetch-Site"
        client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "CSRF rejects the Basic auth cross-site request with 403 Forbidden"
        HttpClientResponseException ex = thrown()
        assertCsrfForbidden(ex)

        when: "sending Basic Authorization with a JWT cookie and same-origin Sec-Fetch-Site"
        def okResponse = client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_SAME_ORIGIN),
                Project
        )

        then: "the request passes CSRF and approves the project"
        verifyAll {
            okResponse.status == HttpStatus.OK
            okResponse.body().status() == ProjectStatus.ACTIVE
        }
    }

    def "[J1-6] cross-site PUT /projects/{id}/status is rejected and leaves project PENDING in database"() {
        given: "a pending project and regional director cookie for cross-site denial"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "an attacker sends a cross-site PUT /projects/{id}/status with the victim cookie"
        client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "the request is rejected with 403 and the project remains PENDING"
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
    def "[J1-7] cross-site call to body-less US boundary sync route '#path' is rejected before controller runs"() {
        given: "a global admin JWT cookie for body-less sync route check"
        String jwt = issuePersonaJwt(TestPersonas.SARAH_ADMIN)

        when: "sending a cross-site POST with the admin cookie"
        client.exchange(
                HttpRequest.POST(path, "")
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "CSRF rejects the sync request with 403 Forbidden"
        HttpClientResponseException ex = thrown()
        assertCsrfForbidden(ex)

        where:
        path << [
                "/administrative-regions/sync/us/states",
                "/administrative-regions/sync/us/states/CO/counties",
                "/administrative-regions/sync/us/states/CO/places"
        ]
    }

    def "[J1-8] cross-site POST /logout is rejected and does not clear the session cookie"() {
        given: "a signed-in user cookie for cross-site logout rejection"
        String jwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)

        when: "an attacker triggers a cross-site POST /logout"
        JavaHttpResponse<String> response = sendRawHttp(
                "POST",
                LOGOUT_PATH,
                jwt,
                [[HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE], [HttpHeaders.ORIGIN, EVIL_ORIGIN]]
        )

        then: "CSRF rejects the request with 403 and emits no JWT clearing cookie"
        assertRawCsrfForbidden(response)
        verifyAll(response) {
            headers().allValues(HttpHeaders.SET_COOKIE).every { !it.startsWith("JWT=") }
        }
    }

    @Unroll
    def "[J1-9] malformed or duplicate Host header (#scenario) is rejected with 403 when Sec-Fetch-Site is absent"() {
        given: "a pending project and regional director cookie for malformed Host check"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)

        when: "sending an HTTP request without Sec-Fetch-Site and with invalid Host headers"
        List<String> headers = [*hostLines, "Origin: ${localhostOrigin(embeddedServer.port)}".toString()]
        String rawResponse = sendRawSocketRequest(
                embeddedServer.port,
                buildRawStatusRequest(pending, jwt, headers)
        )

        then: "CSRF rejects cleanly with 403 Forbidden and JsonError"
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
    def "[J1-10] forbidden CSRF matrix rejects #method when #scenario"() {
        given: "a global admin JWT cookie for forbidden matrix"
        String jwt = issuePersonaJwt(TestPersonas.SARAH_ADMIN)
        List<List<String>> headers = FORBIDDEN_HEADER_SCENARIOS.get(scenario).call(embeddedServer.port)

        when: "sending the unsafe HTTP request with the JWT cookie"
        JavaHttpResponse<String> response = sendRawHttp(method, TAGS_PATH, jwt, headers, '{"name":"CSRF Tag"}')

        then: "CsrfProtectionFilter rejects with 403 Forbidden, JsonError, and security headers"
        assertRawCsrfForbidden(response)

        where:
        [method, scenario] << [
                ["POST", "PUT", "PATCH", "DELETE"],
                FORBIDDEN_HEADER_SCENARIOS.keySet().toList()
        ].combinations()
    }

    @Unroll
    def "[J1-11] safe method #method bypasses CSRF protection even when #scenario"() {
        given: "a signed-in user cookie for safe-method bypass"
        String jwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)
        List<List<String>> headers = switch (scenario) {
            case FETCH_SITE_CROSS_SITE -> [[HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE], [HttpHeaders.ORIGIN, EVIL_ORIGIN]]
            case SCENARIO_MISSING_BOTH -> []
            case SCENARIO_ORIGIN_MISMATCH -> [[HttpHeaders.ORIGIN, EVIL_ORIGIN]]
            default -> throw new IllegalArgumentException(scenario)
        }

        when: "sending the safe HTTP request with the JWT cookie"
        JavaHttpResponse<String> response = sendRawHttp(method, "/projects", jwt, headers)

        then: "CsrfProtectionFilter does not block the request"
        method == "HEAD"
                ? response.statusCode() != 403
                : !(response.statusCode() == 403 && response.body().contains(REJECTED_BODY))

        where:
        [method, scenario] << [
                ["GET", "HEAD", "OPTIONS", "TRACE"],
                [FETCH_SITE_CROSS_SITE, SCENARIO_MISSING_BOTH, SCENARIO_ORIGIN_MISMATCH]
        ].combinations()
    }

    def "[J2-1, J2-2] Bearer API client succeeds on mutating routes without Origin or Sec-Fetch-Site even when paired with JWT cookie"() {
        given: "two pending projects, a regional director Bearer token, and a global admin Bearer token"
        Project firstPending = createPendingDenverProject()
        Project secondPending = createPendingDenverProject()
        String directorCookie = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        String tagName = "Bearer Tag ${UUID.randomUUID().toString().take(8)}"

        when: "calling PUT /projects/{id}/status with Authorization Bearer and no Origin or Sec-Fetch-Site"
        def approveResponse = client.exchange(
                asRegionDirector(HttpRequest.PUT(statusPath(firstPending), ""), TestPersonas.DANIEL_COUNTY_DIRECTOR),
                Project
        )

        and: "calling POST /tags with Authorization Bearer and cross-site headers"
        def tagResponse = client.exchange(
                asGlobalAdmin(HttpRequest.POST(TAGS_PATH, new CreateTagRequest(tagName)))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, "https://nextjs.volunteer.monster"),
                Tag
        )
        trackTag(tagResponse.body().id())

        and: "calling PUT /projects/{id}/status with valid Bearer and a JWT cookie without Origin or Sec-Fetch-Site"
        def mixedResponse = client.exchange(
                asRegionDirector(HttpRequest.PUT(statusPath(secondPending), ""), TestPersonas.DANIEL_COUNTY_DIRECTOR)
                        .cookie(Cookie.of("JWT", directorCookie)),
                Project
        )

        then: "all Bearer-authenticated mutations succeed"
        verifyAll {
            approveResponse.status == HttpStatus.OK
            approveResponse.body().status() == ProjectStatus.ACTIVE
            tagResponse.status == HttpStatus.OK
            tagResponse.body().name() == tagName
            mixedResponse.status == HttpStatus.OK
            mixedResponse.body().status() == ProjectStatus.ACTIVE
        }
    }

    @Unroll
    def "[J2-3] invalid, expired, or blank Bearer header (#scenario) with valid JWT cookie returns 401 instead of falling back"() {
        given: "a pending project and regional director cookie for Bearer precedence check"
        Project pending = createPendingDenverProject()
        String jwt = issuePersonaJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)
        String authHeader = scenario == "expired"
                ? "Bearer ${signExpiredJwt(TestPersonas.DANIEL_COUNTY_DIRECTOR)}"
                : rawAuthHeader

        when: "sending a mutating request with a bad Bearer header, valid JWT cookie, and cross-site headers"
        client.exchange(
                HttpRequest.PUT(statusPath(pending), "")
                        .header(HttpHeaders.AUTHORIZATION, authHeader)
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "authentication rejects with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario    | rawAuthHeader
        "expired"   | ""
        "malformed" | "Bearer not-a-valid-token"
        "blank"     | "Bearer "
        "bare"      | "Bearer"
    }

    def "[J3-1] anonymous guest visitor can book and manage a shift without Origin or Sec-Fetch-Site"() {
        given: "an active public shift"
        Shift shift = createPublicShift()

        when: "a guest books the shift without JWT cookie, Origin, or Sec-Fetch-Site"
        def signupResponse = client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups", new CreateShiftSignupRequest(
                        null,
                        "Guest Visitor",
                        "guest@example.com",
                        1
                )),
                ShiftSignupView
        )
        String managementToken = signupResponse.body().managementToken()

        and: "the guest looks up their booking without Origin or Sec-Fetch-Site"
        def manageResponse = client.exchange(
                HttpRequest.POST("/signups/manage", [token: managementToken]),
                ManagedSignupView
        )

        then: "both guest requests succeed without CSRF interference"
        verifyAll {
            signupResponse.status == HttpStatus.CREATED
            managementToken != null
            manageResponse.status == HttpStatus.OK
            manageResponse.body().id() == signupResponse.body().id()
        }
    }

    def "[J3-2, J3-3] anonymous request to protected mutation returns 401 while cross-site cookie user gets CSRF 403"() {
        given: "a pending project, an active public shift, and a volunteer JWT cookie"
        Project pending = createPendingDenverProject()
        Shift shift = createPublicShift()
        String volunteerJwt = issuePersonaJwt(TestPersonas.VICTOR_VOLUNTEER)

        when: "an anonymous caller calls PUT /projects/{id}/status without Origin or Sec-Fetch-Site"
        client.exchange(HttpRequest.PUT(statusPath(pending), ""))

        then: "security rejects with 401 Unauthorized, not CSRF 403"
        HttpClientResponseException anonEx = thrown()
        anonEx.status == HttpStatus.UNAUTHORIZED

        when: "a cross-site attacker forces a logged-in volunteer to POST /shifts/{id}/signups"
        client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups", new CreateShiftSignupRequest(null, null, null, 1))
                        .cookie(Cookie.of("JWT", volunteerJwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "CSRF rejects the request with 403 Forbidden and JsonError"
        HttpClientResponseException csrfEx = thrown()
        assertCsrfForbidden(csrfEx)
    }
}
