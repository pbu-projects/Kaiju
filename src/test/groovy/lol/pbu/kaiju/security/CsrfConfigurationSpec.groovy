package lol.pbu.kaiju.security

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.token.generator.TokenGenerator
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.tag.CreateTagRequest
import lol.pbu.kaiju.tag.Tag
import lol.pbu.kaiju.tag.TagRepository
import spock.lang.Specification
import spock.lang.Unroll

class CsrfConfigurationSpec extends Specification {

    private static final String REJECTED_BODY = "Cross-site request rejected"
    private static final String HEADER_SEC_FETCH_SITE = "Sec-Fetch-Site"
    private static final String FETCH_SITE_CROSS_SITE = "cross-site"
    private static final String FETCH_SITE_SAME_SITE = "same-site"
    private static final String TAGS_PATH = "/tags"
    private static final String TRUSTED_APP_ORIGIN = "https://app.volunteer.monster"
    private static final String EVIL_ORIGIN = "https://evil.example"
    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"
    private static final String TEST_AUDIENCE = "kaiju-client"
    private static final String TEST_CLIENT_SECRET = "test-secret"
    private static final String PROP_DATASOURCES_ENABLED = "datasources.default.enabled"
    private static final String PROP_FLYWAY_ENABLED = "flyway.enabled"
    private static final String PROP_TRUSTED_ORIGINS = "KAIJU_SECURITY_CSRF_TRUSTED_ORIGINS"
    private static final String HTTPS_NON_DEFAULT_PORT_ORIGIN = "https://example.com:80"
    private static final String HTTPS_DEFAULT_ORIGIN = "https://example.com"

    private static Map<String, Object> baseServerConfig(Map<String, Object> extra = [:]) {
        Map<String, Object> config = [
                "micronaut.server.cors.localhost-pass-through"                   : true,
                "micronaut.security.enabled"                                     : true,
                "micronaut.security.oauth2.enabled"                              : true,
                "micronaut.security.oauth2.clients.authentik.enabled"            : false,
                "micronaut.security.oauth2.clients.authentik.client-secret"      : TEST_CLIENT_SECRET,
                "micronaut.security.oauth2.clients.authentik.openid.issuer"      : TEST_ISSUER,
                "micronaut.security.oauth2.clients.test.client-id"               : TEST_AUDIENCE,
                "micronaut.security.oauth2.clients.test.client-secret"           : TEST_CLIENT_SECRET,
                "micronaut.security.token.jwt.enabled"                           : true,
                "micronaut.security.token.jwt.signatures.secret.generator.secret": "pleaseChangeThisSecretForANewOne32Bits"
        ]
        config.putAll(extra)
        return config
    }

    private static String issueGlobalAdminJwt(ApplicationContext context) {
        TokenGenerator generator = context.getBean(TokenGenerator)
        return generator.generateToken([
                "sub"               : TestPersonas.SARAH_ADMIN.id.toString(),
                "email"             : TestPersonas.SARAH_ADMIN.email,
                "preferred_username": TestPersonas.SARAH_ADMIN.displayName,
                "email_verified"    : true,
                "iss"               : TEST_ISSUER,
                "aud"               : TEST_AUDIENCE,
                "roles"             : [TestPersonas.SARAH_ADMIN.systemRole.name()]
        ]).orElseThrow()
    }

    private void assertCsrfRejected(HttpClientResponseException ex) {
        verifyAll {
            ex.status == HttpStatus.FORBIDDEN
            ex.response.getBody(String).orElse("").contains(REJECTED_BODY)
        }
    }

    def "[J4-1] trusted-origins normalizes entries and allows configured cross-site, same-site, and legacy requests"() {
        given: "a server configured with normalized trusted origins"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                (PROP_TRUSTED_ORIGINS): "HTTPS://APP.VOLUNTEER.MONSTER:443, , http://[::1]:3000, http://staging.volunteer.monster:80"
        ))
        CsrfProperties props = server.applicationContext.getBean(CsrfProperties)
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        List<UUID> createdTagIds = []

        when: "checking normalized trustedOrigins"
        Set<String> normalized = props.trustedOrigins()

        then: "default ports and whitespace are normalized cleanly"
        normalized == [
                TRUSTED_APP_ORIGIN,
                "http://[::1]:3000",
                "http://staging.volunteer.monster"
        ] as Set

        when: "sending cookie-authenticated mutations from trusted origin across Fetch Metadata modes"
        def responses = [
                [FETCH_SITE_CROSS_SITE, TRUSTED_APP_ORIGIN],
                [FETCH_SITE_SAME_SITE, TRUSTED_APP_ORIGIN],
                [null, TRUSTED_APP_ORIGIN]
        ].collect { mode ->
            def req = HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Trusted ${UUID.randomUUID().toString().take(8)}"))
                    .cookie(Cookie.of("JWT", jwt))
                    .header(HttpHeaders.ORIGIN, mode[1])
            if (mode[0] != null) {
                req.header(HEADER_SEC_FETCH_SITE, mode[0])
            }
            def resp = client.exchange(req, Tag)
            createdTagIds.add(resp.body().id())
            return resp
        }

        then: "all trusted-origin requests succeed"
        responses.every { it.status == HttpStatus.OK }

        when: "sending cross-site request from an untrusted origin"
        client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Untrusted ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN)
        )

        then: "CSRF rejects the untrusted origin with 403 Forbidden and JsonError"
        HttpClientResponseException untrustedEx = thrown()
        assertCsrfRejected(untrustedEx)

        when: "sending cross-site request without an Origin header"
        client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("No Origin ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "CSRF rejects the request missing Origin with 403 Forbidden and JsonError"
        HttpClientResponseException missingOriginEx = thrown()
        assertCsrfRejected(missingOriginEx)

        cleanup:
        createdTagIds.each { tagRepository.removeById(it) }
        client?.close()
        server?.close()
    }

    @Unroll
    def "[J1-4] cross-scheme non-default port '#configuredOrigin' preserves port and only matches '#matchingOrigin' (rejecting '#mismatchedOrigin')"() {
        given: "a server configured with a single trusted origin"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                (PROP_TRUSTED_ORIGINS): configuredOrigin
        ))
        CsrfProperties props = server.applicationContext.getBean(CsrfProperties)
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null

        when: "checking normalized origin and sending matching cross-site request"
        def okResponse = client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Port Match ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, matchingOrigin),
                Tag
        )
        createdTagId = okResponse.body().id()

        then: "port is preserved and matching origin succeeds"
        verifyAll {
            Origins.parseOrigin(configuredOrigin) == configuredOrigin
            props.trustedOrigins() == [configuredOrigin] as Set
            okResponse.status == HttpStatus.OK
        }

        when: "sending cross-site request with mismatched port origin"
        client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Port Mismatch ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, mismatchedOrigin)
        )

        then: "CSRF rejects the mismatched port origin with 403 Forbidden and JsonError"
        HttpClientResponseException ex = thrown()
        assertCsrfRejected(ex)

        cleanup:
        if (createdTagId != null) {
            tagRepository.removeById(createdTagId)
        }
        client?.close()
        server?.close()

        where:
        configuredOrigin              | matchingOrigin                | mismatchedOrigin
        HTTPS_NON_DEFAULT_PORT_ORIGIN | HTTPS_NON_DEFAULT_PORT_ORIGIN | HTTPS_DEFAULT_ORIGIN
        HTTPS_DEFAULT_ORIGIN          | HTTPS_DEFAULT_ORIGIN          | HTTPS_NON_DEFAULT_PORT_ORIGIN
    }

    def "[J4-2] kaiju.security.csrf.enabled=false disables CSRF checks"() {
        given: "a server with CSRF explicitly disabled"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                "KAIJU_SECURITY_CSRF_ENABLED": "false"
        ))
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null

        when: "sending a cross-site cookie mutation"
        def response = client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Disabled Csrf ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN),
                Tag
        )
        createdTagId = response.body().id()

        then: "the mutation succeeds when CSRF is turned off"
        response.status == HttpStatus.OK

        cleanup:
        if (createdTagId != null) {
            tagRepository.removeById(createdTagId)
        }
        client?.close()
        server?.close()
    }

    def "[J4-3] custom access token cookie name protects CUSTOM_JWT and ignores unrelated JWT cookies"() {
        given: "a server configured with cookie-name CUSTOM_JWT"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                "micronaut.security.token.cookie.cookie-name": "CUSTOM_JWT"
        ))
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)

        when: "sending a cross-site mutation carrying CUSTOM_JWT"
        client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Custom Cookie ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("CUSTOM_JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "CSRF rejects the CUSTOM_JWT cross-site request with 403 Forbidden and JsonError"
        HttpClientResponseException csrfEx = thrown()
        assertCsrfRejected(csrfEx)

        when: "sending a cross-site mutation carrying an unrelated JWT cookie (and no CUSTOM_JWT)"
        client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Unrelated Cookie ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "CSRF does not intercept and Micronaut Security rejects unauthenticated request with 401"
        HttpClientResponseException unauthEx = thrown()
        unauthEx.status == HttpStatus.UNAUTHORIZED

        cleanup:
        client?.close()
        server?.close()
    }

    @Unroll
    def "[J4-4] CsrfProtectionFilter bean is inactive when #scenario so stale JWT cookies never cause false 403s"() {
        given: "a server with cookie token reading disabled (#scenario)"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(extraProps))
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String bearerJwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null

        expect: "CsrfProtectionFilter is not registered"
        !server.applicationContext.containsBean(CsrfProtectionFilter)

        when: "calling a mutating endpoint with a Bearer token and a stale JWT cookie under cross-site headers"
        def response = client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Bearer Mode ${UUID.randomUUID().toString().take(8)}"))
                        .bearerAuth(bearerJwt)
                        .cookie(Cookie.of("JWT", "stale-cookie-value"))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN),
                Tag
        )
        createdTagId = response.body().id()

        then: "the request succeeds without any false CSRF 403"
        response.status == HttpStatus.OK

        cleanup:
        if (createdTagId != null) {
            tagRepository.removeById(createdTagId)
        }
        client?.close()
        server?.close()

        where:
        scenario                     | extraProps
        "authentication=bearer"      | ["micronaut.security.authentication": "bearer"]
        "token.cookie.enabled=false" | ["micronaut.security.token.cookie.enabled": false]
    }

    private static boolean isImmutableSet(Set<String> set) {
        try {
            set.add("https://mutate.example")
            return false
        } catch (UnsupportedOperationException _) {
            return true
        }
    }

    def "[J4-5] empty string and null trusted-origins entries bind cleanly to an empty set"() {
        when: "binding empty environment string or constructor null entry"
        ApplicationContext context = ApplicationContext.run([
                (PROP_DATASOURCES_ENABLED): false,
                (PROP_FLYWAY_ENABLED)     : false,
                (PROP_TRUSTED_ORIGINS)    : ""
        ])
        CsrfProperties fromEnv = context.getBean(CsrfProperties)
        CsrfProperties fromNullEntries = new CsrfProperties(true, new HashSet<>(Arrays.asList(null, "  ", "")))

        then: "both produce empty immutable sets"
        verifyAll {
            fromEnv.trustedOrigins().isEmpty()
            isImmutableSet(fromEnv.trustedOrigins())
            fromNullEntries.trustedOrigins().isEmpty()
            isImmutableSet(fromNullEntries.trustedOrigins())
        }

        cleanup:
        context?.close()
    }

    @Unroll
    def "[J4-6] invalid trusted-origins value '#badOrigin' fails fast on startup even when csrf.enabled=false"() {
        given: "an application context with csrf disabled and an invalid trusted-origins entry"
        ApplicationContext context = ApplicationContext.run([
                (PROP_DATASOURCES_ENABLED)   : false,
                (PROP_FLYWAY_ENABLED)        : false,
                "KAIJU_SECURITY_CSRF_ENABLED": "false",
                (PROP_TRUSTED_ORIGINS)       : badOrigin
        ])

        when: "resolving CsrfProperties"
        context.getBean(CsrfProperties)

        then: "startup validation throws IllegalArgumentException"
        BeanInstantiationException ex = thrown()
        ex.cause instanceof IllegalArgumentException

        cleanup:
        context?.close()

        where:
        badOrigin << [
                "*",
                "null",
                "https://app.example/path",
                "https://app.example/",
                "https://app.example?a=1",
                "https://app.example#top",
                "ftp://app.example",
                "https://user@app.example",
                "https://app.example:",
                "http://[::1]:"
        ]
    }
}
