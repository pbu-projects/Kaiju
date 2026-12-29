package lol.pbu.kaiju.security

import io.micronaut.context.ApplicationContext
import io.micronaut.http.cookie.CookieConfiguration
import io.micronaut.http.cookie.SameSite
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.config.TokenCookieConfiguration
import io.micronaut.security.oauth2.endpoint.authorization.pkce.persistence.cookie.CookiePkcePersistenceConfiguration
import io.micronaut.security.oauth2.endpoint.authorization.state.persistence.cookie.CookieStatePersistenceConfiguration
import io.micronaut.security.oauth2.endpoint.nonce.persistence.cookie.CookieNoncePersistenceConfiguration
import io.micronaut.security.token.cookie.AccessTokenCookieConfiguration
import io.micronaut.security.token.cookie.RefreshTokenCookieConfiguration
import io.micronaut.security.token.generator.TokenGenerator
import spock.lang.Specification
import spock.lang.Unroll

import java.net.http.HttpClient as JavaHttpClient
import java.net.http.HttpRequest as JavaHttpRequest
import java.net.http.HttpResponse as JavaHttpResponse
import java.time.Duration

class CookieConfigurationSpec extends Specification {

    private static final String HEADER_SET_COOKIE = "Set-Cookie"
    private static final String COOKIE_PREFIX_JWT = "JWT="
    private static final String ATTR_HTTPONLY = "httponly"
    private static final String ATTR_SECURE = "secure"
    private static final String ATTR_MAX_AGE_ZERO = "max-age=0"
    private static final String ATTR_PATH_ROOT = "path=/"
    private static final String COOKIE_TYPE_ACCESS = "access"
    private static final String COOKIE_TYPE_REFRESH = "refresh"
    private static final String PROP_SAME_SITE = "KAIJU_SECURITY_COOKIE_SAME_SITE"

    private static Map<String, Object> baseOfflineServerConfig(Map<String, Object> extra = [:]) {
        Map<String, Object> config = [
                "datasources.default.enabled"                                   : false,
                "flyway.enabled"                                                : false,
                "micronaut.security.enabled"                                    : true,
                "micronaut.security.oauth2.enabled"                             : false,
                "micronaut.security.token.jwt.enabled"                          : true,
                "micronaut.security.token.jwt.signatures.secret.generator.secret": "pleaseChangeThisSecretForANewOne32Bits"
        ]
        config.putAll(extra)
        return config
    }

    private static Set<String> parseCookieAttributes(String setCookieHeader) {
        return setCookieHeader.split(";")
                .drop(1)
                .collect { it.trim().toLowerCase(Locale.ROOT) }
                .toSet()
    }

    private static String issueUserJwt(ApplicationContext context) {
        return context.getBean(TokenGenerator)
                .generateToken([sub: UUID.randomUUID().toString(), email: "user@kaiju.local"])
                .orElseThrow()
    }

    private static JavaHttpResponse<String> sendLogout(int port, String jwt) {
        try (JavaHttpClient client = JavaHttpClient.newBuilder()
                .followRedirects(JavaHttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build()) {
            JavaHttpRequest request = JavaHttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:${port}/logout"))
                    .header("Content-Type", "application/json")
                    .header("Cookie", "${COOKIE_PREFIX_JWT}${jwt}")
                    .header("Sec-Fetch-Site", "same-origin")
                    .POST(JavaHttpRequest.BodyPublishers.ofString("{}"))
                    .build()
            return client.send(request, JavaHttpResponse.BodyHandlers.ofString())
        }
    }

    @Unroll
    def "[C2] default #cookieType cookie turns on HttpOnly, Secure, and SameSite Lax"() {
        given: "a context using default cookie settings"
        ApplicationContext context = ApplicationContext.run(baseOfflineServerConfig())

        when: "reading the token cookie settings"
        TokenCookieConfiguration cookieConfig = cookieType == COOKIE_TYPE_ACCESS
                ? context.getBean(AccessTokenCookieConfiguration)
                : context.getBean(RefreshTokenCookieConfiguration)

        then: "HttpOnly, Secure, and SameSite Lax are all turned on"
        verifyAll(cookieConfig) {
            isCookieHttpOnly().orElse(null) == true
            isCookieSecure().orElse(null) == true
            getCookieSameSite().orElse(null) == SameSite.Lax
        }

        cleanup:
        context?.close()

        where:
        cookieType << [COOKIE_TYPE_ACCESS, COOKIE_TYPE_REFRESH]
    }

    @Unroll
    def "[C3] default sign-in step cookie '#cookieType' turns on HttpOnly and Secure"() {
        given: "a context with OAuth2 login turned on"
        ApplicationContext context = ApplicationContext.run(baseOfflineServerConfig(
                "micronaut.security.oauth2.enabled"                        : true,
                "micronaut.security.oauth2.clients.authentik.enabled"      : false,
                "micronaut.security.oauth2.clients.authentik.client-secret": "test-secret",
                "micronaut.security.oauth2.clients.authentik.openid.issuer": "http://localhost:9000/application/o/kaiju/"
        ))

        when: "reading the sign-in step cookie settings"
        CookieConfiguration cookieConfig = switch (cookieType) {
            case "state" -> context.getBean(CookieStatePersistenceConfiguration)
            case "pkce" -> context.getBean(CookiePkcePersistenceConfiguration)
            default -> context.getBean(CookieNoncePersistenceConfiguration)
        }

        then: "HttpOnly and Secure are turned on without SameSite"
        verifyAll(cookieConfig) {
            isCookieHttpOnly().orElse(null) == true
            isCookieSecure().orElse(null) == true
            getCookieSameSite().isEmpty()
        }

        cleanup:
        context?.close()

        where:
        cookieType << ["state", "pkce", "nonce"]
    }

    def "[C4] signing out clears the login cookie with safe settings"() {
        given: "a server with default cookie settings and a signed-in user"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseOfflineServerConfig())
        String jwt = issueUserJwt(server.applicationContext)

        when: "the user signs out from our site"
        JavaHttpResponse<String> response = sendLogout(server.port, jwt)
        String jwtSetCookie = response.headers().allValues(HEADER_SET_COOKIE).find { it.startsWith(COOKIE_PREFIX_JWT) }
        Set<String> attrs = jwtSetCookie != null ? parseCookieAttributes(jwtSetCookie) : Set.of()

        then: "the response clears the cookie with safe browser flags"
        verifyAll {
            response.statusCode() == 303
            jwtSetCookie != null
            attrs.contains(ATTR_MAX_AGE_ZERO)
            attrs.contains(ATTR_PATH_ROOT)
            attrs.contains(ATTR_HTTPONLY)
            attrs.contains(ATTR_SECURE)
            attrs.contains("samesite=lax")
        }

        cleanup:
        server?.close()
    }

    def "[C5] custom cookie settings change the cookie sent on sign-out"() {
        given: "a server with Secure turned off and SameSite set to Strict"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseOfflineServerConfig(
                "KAIJU_SECURITY_COOKIE_SECURE": "false",
                (PROP_SAME_SITE)              : "Strict"
        ))
        AccessTokenCookieConfiguration accessConfig = server.applicationContext.getBean(AccessTokenCookieConfiguration)
        RefreshTokenCookieConfiguration refreshConfig = server.applicationContext.getBean(RefreshTokenCookieConfiguration)
        String jwt = issueUserJwt(server.applicationContext)

        when: "the user signs out with the custom settings"
        JavaHttpResponse<String> response = sendLogout(server.port, jwt)
        String jwtSetCookie = response.headers().allValues(HEADER_SET_COOKIE).find { it.startsWith(COOKIE_PREFIX_JWT) }
        Set<String> attrs = jwtSetCookie != null ? parseCookieAttributes(jwtSetCookie) : Set.of()

        then: "both bound settings and the sign-out cookie match the overrides"
        verifyAll {
            accessConfig.isCookieSecure().orElse(null) == false
            accessConfig.getCookieSameSite().orElse(null) == SameSite.Strict
            refreshConfig.isCookieSecure().orElse(null) == false
            refreshConfig.getCookieSameSite().orElse(null) == SameSite.Strict
            response.statusCode() == 303
            jwtSetCookie != null
            attrs.contains(ATTR_MAX_AGE_ZERO)
            attrs.contains(ATTR_PATH_ROOT)
            attrs.contains(ATTR_HTTPONLY)
            !attrs.contains(ATTR_SECURE)
            attrs.contains("samesite=strict")
        }

        cleanup:
        server?.close()
    }

    @Unroll
    def "[C6] bad SameSite setting '#badValue' leaves SameSite empty"() {
        given: "a context configured with a bad SameSite value"
        ApplicationContext context = ApplicationContext.run(baseOfflineServerConfig(
                (PROP_SAME_SITE): badValue
        ))

        when: "reading the token cookie settings for the bad value"
        TokenCookieConfiguration cookieConfig = cookieType == COOKIE_TYPE_ACCESS
                ? context.getBean(AccessTokenCookieConfiguration)
                : context.getBean(RefreshTokenCookieConfiguration)

        then: "SameSite stays empty instead of binding the bad value"
        verifyAll {
            cookieConfig.getCookieSameSite().isEmpty()
            context.conversionService.convert(badValue, SameSite).isEmpty()
        }

        cleanup:
        context?.close()

        where:
        [cookieType, badValue] << [[COOKIE_TYPE_ACCESS, COOKIE_TYPE_REFRESH], ["invalid", "bogus", " lax"]].combinations()
    }
}
