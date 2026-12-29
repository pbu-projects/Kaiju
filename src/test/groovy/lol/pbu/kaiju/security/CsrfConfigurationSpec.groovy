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
    private static final String TRUSTED_IPV6_ORIGIN = "http://[::1]:3000"
    private static final String TRUSTED_STAGING_ORIGIN = "http://staging.volunteer.monster"
    private static final String EVIL_ORIGIN = "https://evil.example"
    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"
    private static final String TEST_AUDIENCE = "kaiju-client"
    private static final String TEST_CLIENT_SECRET = "test-secret"
    private static final String PROP_DATASOURCES_ENABLED = "datasources.default.enabled"
    private static final String PROP_FLYWAY_ENABLED = "flyway.enabled"
    private static final String PROP_TRUSTED_ORIGINS = "KAIJU_SECURITY_CSRF_TRUSTED_ORIGINS"
    private static final String HTTPS_NON_DEFAULT_PORT_ORIGIN = "https://example.com:80"
    private static final String HTTPS_DEFAULT_ORIGIN = "https://example.com"
    private static final String OUTCOME_ALLOWS = "allows"
    private static final String OUTCOME_BLOCKS = "blocks"
    private static final String SOURCE_EMPTY_ENV = "empty env var"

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
            ex != null
            ex?.status == HttpStatus.FORBIDDEN
            ex?.response?.getBody(String)?.orElse("")?.contains(REJECTED_BODY)
        }
    }

    private static boolean isImmutableSet(Set<String> set) {
        try {
            set.add("https://mutate.example")
            return false
        } catch (UnsupportedOperationException _) {
            return true
        }
    }

    @Unroll
    def "[J4-1] trusted site list #expectedOutcome a cookie request (#scenario)"() {
        given: "a server configured with a trusted site list"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                (PROP_TRUSTED_ORIGINS): "HTTPS://APP.VOLUNTEER.MONSTER:443, , http://[::1]:3000, http://staging.volunteer.monster:80"
        ))
        CsrfProperties props = server.applicationContext.getBean(CsrfProperties)
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null
        def req = HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Trusted ${UUID.randomUUID().toString().take(8)}"))
                .cookie(Cookie.of("JWT", jwt))
        if (fetchSite != null) {
            req.header(HEADER_SEC_FETCH_SITE, fetchSite)
        }
        if (origin != null) {
            req.header(HttpHeaders.ORIGIN, origin)
        }

        when: "sending the cookie request with the given site headers"
        def okResponse = null
        HttpClientResponseException thrownEx = null
        try {
            okResponse = client.exchange(req, Tag)
            createdTagId = okResponse.body().id()
        } catch (HttpClientResponseException ex) {
            thrownEx = ex
        }

        then: "the trusted list is cleaned up and the request matches the expected outcome"
        Set<String> expectedTrusted = [TRUSTED_APP_ORIGIN, TRUSTED_IPV6_ORIGIN, TRUSTED_STAGING_ORIGIN] as Set
        if (expectedOutcome == OUTCOME_ALLOWS) {
            verifyAll {
                props.trustedOrigins() == expectedTrusted
                thrownEx == null
                okResponse?.status == HttpStatus.OK
            }
        } else {
            verifyAll {
                props.trustedOrigins() == expectedTrusted
                assertCsrfRejected(thrownEx)
            }
        }

        cleanup:
        if (createdTagId != null) {
            tagRepository.removeById(createdTagId)
        }
        client?.close()
        server?.close()

        where:
        scenario                          | fetchSite             | origin                 | expectedOutcome
        "cross-site from trusted app"     | FETCH_SITE_CROSS_SITE | TRUSTED_APP_ORIGIN     | OUTCOME_ALLOWS
        "same-site from trusted app"      | FETCH_SITE_SAME_SITE  | TRUSTED_APP_ORIGIN     | OUTCOME_ALLOWS
        "older browser from trusted app"  | null                  | TRUSTED_APP_ORIGIN     | OUTCOME_ALLOWS
        "cross-site from trusted IPv6"    | FETCH_SITE_CROSS_SITE | TRUSTED_IPV6_ORIGIN    | OUTCOME_ALLOWS
        "cross-site from trusted staging" | FETCH_SITE_CROSS_SITE | TRUSTED_STAGING_ORIGIN | OUTCOME_ALLOWS
        "cross-site from another site"    | FETCH_SITE_CROSS_SITE | EVIL_ORIGIN            | OUTCOME_BLOCKS
        "cross-site with no Origin"       | FETCH_SITE_CROSS_SITE | null                   | OUTCOME_BLOCKS
    }

    @Unroll
    def "[J4-2] trusted site port rule #expectedOutcome '#sentOrigin' for '#configuredOrigin'"() {
        given: "a server configured with a single trusted origin"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                (PROP_TRUSTED_ORIGINS): configuredOrigin
        ))
        CsrfProperties props = server.applicationContext.getBean(CsrfProperties)
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null

        when: "sending a cross-site cookie request from '#sentOrigin'"
        def okResponse = null
        HttpClientResponseException thrownEx = null
        try {
            okResponse = client.exchange(
                    HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Port Check ${UUID.randomUUID().toString().take(8)}"))
                            .cookie(Cookie.of("JWT", jwt))
                            .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                            .header(HttpHeaders.ORIGIN, sentOrigin),
                    Tag
            )
            createdTagId = okResponse.body().id()
        } catch (HttpClientResponseException ex) {
            thrownEx = ex
        }

        then: "the port is kept and only the exact matching origin succeeds"
        if (expectedOutcome == OUTCOME_ALLOWS) {
            verifyAll {
                Origins.parseOrigin(configuredOrigin) == configuredOrigin
                props.trustedOrigins() == [configuredOrigin] as Set
                thrownEx == null
                okResponse?.status == HttpStatus.OK
            }
        } else {
            verifyAll {
                Origins.parseOrigin(configuredOrigin) == configuredOrigin
                props.trustedOrigins() == [configuredOrigin] as Set
                assertCsrfRejected(thrownEx)
            }
        }

        cleanup:
        if (createdTagId != null) {
            tagRepository.removeById(createdTagId)
        }
        client?.close()
        server?.close()

        where:
        configuredOrigin              | sentOrigin                    | expectedOutcome
        HTTPS_NON_DEFAULT_PORT_ORIGIN | HTTPS_NON_DEFAULT_PORT_ORIGIN | OUTCOME_ALLOWS
        HTTPS_NON_DEFAULT_PORT_ORIGIN | HTTPS_DEFAULT_ORIGIN          | OUTCOME_BLOCKS
        HTTPS_DEFAULT_ORIGIN          | HTTPS_DEFAULT_ORIGIN          | OUTCOME_ALLOWS
        HTTPS_DEFAULT_ORIGIN          | HTTPS_NON_DEFAULT_PORT_ORIGIN | OUTCOME_BLOCKS
    }

    def "[J4-3] turning off CSRF checks lets a cross-site cookie request through"() {
        given: "a server with CSRF checks turned off"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                "KAIJU_SECURITY_CSRF_ENABLED": "false"
        ))
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null

        when: "sending a cross-site cookie request"
        def response = client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Disabled Csrf ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of("JWT", jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN),
                Tag
        )
        createdTagId = response.body().id()

        then: "the request succeeds"
        response.status == HttpStatus.OK

        cleanup:
        if (createdTagId != null) {
            tagRepository.removeById(createdTagId)
        }
        client?.close()
        server?.close()
    }

    @Unroll
    def "[J4-4] custom cookie name returns #expectedStatus when request sends '#cookieName'"() {
        given: "a server configured to read login cookies named CUSTOM_JWT"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(
                "micronaut.security.token.cookie.cookie-name": "CUSTOM_JWT"
        ))
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String jwt = issueGlobalAdminJwt(server.applicationContext)

        when: "sending a cross-site request carrying '#cookieName'"
        client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Cookie Name ${UUID.randomUUID().toString().take(8)}"))
                        .cookie(Cookie.of(cookieName, jwt))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
        )

        then: "the response status matches the configured cookie check"
        HttpClientResponseException ex = thrown()
        verifyAll {
            ex.status.code == expectedStatus
            !expectRejectedBody || ex.response.getBody(String).orElse("").contains(REJECTED_BODY)
        }

        cleanup:
        client?.close()
        server?.close()

        where:
        cookieName   | expectedStatus | expectRejectedBody
        "CUSTOM_JWT" | 403            | true
        "JWT"        | 401            | false
    }

    @Unroll
    def "[J4-5] stale login cookie does not cause a false 403 when #scenario"() {
        given: "a server with cookie login turned off"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseServerConfig(extraProps))
        BlockingHttpClient client = server.applicationContext.createBean(HttpClient, server.URL).toBlocking()
        String bearerJwt = issueGlobalAdminJwt(server.applicationContext)
        TagRepository tagRepository = server.applicationContext.getBean(TagRepository)
        UUID createdTagId = null

        when: "calling a write endpoint with an API token and a stale login cookie"
        def response = client.exchange(
                HttpRequest.POST(TAGS_PATH, new CreateTagRequest("Bearer Mode ${UUID.randomUUID().toString().take(8)}"))
                        .bearerAuth(bearerJwt)
                        .cookie(Cookie.of("JWT", "stale-cookie-value"))
                        .header(HEADER_SEC_FETCH_SITE, FETCH_SITE_CROSS_SITE)
                        .header(HttpHeaders.ORIGIN, EVIL_ORIGIN),
                Tag
        )
        createdTagId = response.body().id()

        then: "the request succeeds and the CSRF filter is not active"
        verifyAll {
            response.status == HttpStatus.OK
            !server.applicationContext.containsBean(CsrfProtectionFilter)
        }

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

    @Unroll
    def "[J4-6] blank trusted site input (#source) becomes an empty list"() {
        given: "an offline context when reading from env"
        ApplicationContext context = source == SOURCE_EMPTY_ENV
                ? ApplicationContext.run([
                (PROP_DATASOURCES_ENABLED): false,
                (PROP_FLYWAY_ENABLED)     : false,
                (PROP_TRUSTED_ORIGINS)    : ""
        ])
                : null

        when: "reading the trusted site list"
        Set<String> trusted = source == SOURCE_EMPTY_ENV
                ? context.getBean(CsrfProperties).trustedOrigins()
                : new CsrfProperties(true, new HashSet<>(Arrays.asList(null, "  ", ""))).trustedOrigins()

        then: "the result is an empty read-only set"
        verifyAll {
            trusted.isEmpty()
            isImmutableSet(trusted)
        }

        cleanup:
        context?.close()

        where:
        source << [SOURCE_EMPTY_ENV, "null and blank entries"]
    }

    @Unroll
    def "[J4-7] bad trusted site '#badSite' stops the server from starting"() {
        given: "a context with CSRF disabled and a bad trusted site entry"
        ApplicationContext context = ApplicationContext.run([
                (PROP_DATASOURCES_ENABLED)   : false,
                (PROP_FLYWAY_ENABLED)        : false,
                "KAIJU_SECURITY_CSRF_ENABLED": "false",
                (PROP_TRUSTED_ORIGINS)       : badSite
        ])

        when: "loading the CSRF settings"
        context.getBean(CsrfProperties)

        then: "startup fails right away with IllegalArgumentException"
        BeanInstantiationException ex = thrown()
        ex.cause instanceof IllegalArgumentException

        cleanup:
        context?.close()

        where:
        badSite << [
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
