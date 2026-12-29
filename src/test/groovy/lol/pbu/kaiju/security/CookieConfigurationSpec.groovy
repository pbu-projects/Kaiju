package lol.pbu.kaiju.security

import io.micronaut.context.ApplicationContext
import io.micronaut.http.cookie.SameSite
import io.micronaut.runtime.server.EmbeddedServer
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

    private static JavaHttpResponse<String> sendLogout(int port, String jwt) {
        try (JavaHttpClient client = JavaHttpClient.newBuilder()
                .followRedirects(JavaHttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build()) {
            JavaHttpRequest request = JavaHttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:${port}/logout"))
                    .header("Content-Type", "application/json")
                    .header("Cookie", "JWT=${jwt}")
                    .header("Sec-Fetch-Site", "same-origin")
                    .POST(JavaHttpRequest.BodyPublishers.ofString("{}"))
                    .build()
            return client.send(request, JavaHttpResponse.BodyHandlers.ofString())
        }
    }

    def "[C2] default access and refresh token cookies enable HttpOnly, Secure, and SameSite=Lax"() {
        given: "an application context using default application.yml security cookie settings"
        ApplicationContext context = ApplicationContext.run(baseOfflineServerConfig())

        when: "resolving access and refresh token cookie configurations"
        AccessTokenCookieConfiguration accessConfig = context.getBean(AccessTokenCookieConfiguration)
        RefreshTokenCookieConfiguration refreshConfig = context.getBean(RefreshTokenCookieConfiguration)

        then: "both configurations default to HttpOnly, Secure, and SameSite=Lax"
        verifyAll(accessConfig) {
            isCookieHttpOnly().orElse(null) == true
            isCookieSecure().orElse(null) == true
            getCookieSameSite().orElse(null) == SameSite.Lax
        }
        verifyAll(refreshConfig) {
            isCookieHttpOnly().orElse(null) == true
            isCookieSecure().orElse(null) == true
            getCookieSameSite().orElse(null) == SameSite.Lax
        }

        cleanup:
        context?.close()
    }

    def "[C3] default OAuth2 state, PKCE, and nonce cookies enable HttpOnly and Secure without SameSite"() {
        given: "an application context with OAuth2 enabled"
        ApplicationContext context = ApplicationContext.run(baseOfflineServerConfig(
                "micronaut.security.oauth2.enabled"                              : true,
                "micronaut.security.oauth2.clients.authentik.enabled"            : false,
                "micronaut.security.oauth2.clients.authentik.client-secret"      : "test-secret",
                "micronaut.security.oauth2.clients.authentik.openid.issuer"      : "http://localhost:9000/application/o/kaiju/"
        ))

        when: "resolving OAuth2 handshake cookie configurations"
        CookieStatePersistenceConfiguration stateConfig = context.getBean(CookieStatePersistenceConfiguration)
        CookiePkcePersistenceConfiguration pkceConfig = context.getBean(CookiePkcePersistenceConfiguration)
        CookieNoncePersistenceConfiguration nonceConfig = context.getBean(CookieNoncePersistenceConfiguration)

        then: "all three handshake cookies enforce HttpOnly and Secure with no SameSite"
        verifyAll {
            stateConfig.isCookieHttpOnly().orElse(null) == true
            stateConfig.isCookieSecure().orElse(null) == true
            stateConfig.getCookieSameSite().isEmpty()
            pkceConfig.isCookieHttpOnly().orElse(null) == true
            pkceConfig.isCookieSecure().orElse(null) == true
            pkceConfig.getCookieSameSite().isEmpty()
            nonceConfig.isCookieHttpOnly().orElse(null) == true
            nonceConfig.isCookieSecure().orElse(null) == true
            nonceConfig.getCookieSameSite().isEmpty()
        }

        cleanup:
        context?.close()
    }

    def "[C4] POST /logout clears JWT cookie with Max-Age=0, Path=/, HttpOnly, Secure, and SameSite=Lax by default"() {
        given: "a running server with default cookie settings and a signed JWT"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseOfflineServerConfig())
        TokenGenerator tokenGenerator = server.applicationContext.getBean(TokenGenerator)
        String jwt = tokenGenerator.generateToken([sub: UUID.randomUUID().toString(), email: "user@kaiju.local"]).orElseThrow()

        when: "posting to /logout with the JWT cookie and same-origin Fetch Metadata"
        JavaHttpResponse<String> response = sendLogout(server.port, jwt)
        String jwtSetCookie = response.headers().allValues("Set-Cookie").find { it.startsWith("JWT=") }
        Set<String> attrs = jwtSetCookie != null ? parseCookieAttributes(jwtSetCookie) : Set.of()

        then: "the JWT cookie is cleared with hardened attributes"
        verifyAll {
            response.statusCode() == 303
            jwtSetCookie != null
            attrs.contains("max-age=0")
            attrs.contains("path=/")
            attrs.contains("httponly")
            attrs.contains("secure")
            attrs.contains("samesite=lax")
        }

        cleanup:
        server?.close()
    }

    def "[C5] cookie security environment overrides update both binding and POST /logout Set-Cookie headers"() {
        given: "a running server overriding secure=false and same-site=Strict"
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, baseOfflineServerConfig(
                "KAIJU_SECURITY_COOKIE_SECURE"   : "false",
                "KAIJU_SECURITY_COOKIE_SAME_SITE": "Strict"
        ))
        AccessTokenCookieConfiguration accessConfig = server.applicationContext.getBean(AccessTokenCookieConfiguration)
        RefreshTokenCookieConfiguration refreshConfig = server.applicationContext.getBean(RefreshTokenCookieConfiguration)
        TokenGenerator tokenGenerator = server.applicationContext.getBean(TokenGenerator)
        String jwt = tokenGenerator.generateToken([sub: UUID.randomUUID().toString(), email: "user@kaiju.local"]).orElseThrow()

        when: "posting to /logout"
        JavaHttpResponse<String> response = sendLogout(server.port, jwt)
        String jwtSetCookie = response.headers().allValues("Set-Cookie").find { it.startsWith("JWT=") }
        Set<String> attrs = jwtSetCookie != null ? parseCookieAttributes(jwtSetCookie) : Set.of()

        then: "both bound properties and emitted Set-Cookie attributes reflect the overrides"
        verifyAll {
            accessConfig.isCookieSecure().orElse(null) == false
            accessConfig.getCookieSameSite().orElse(null) == SameSite.Strict
            refreshConfig.isCookieSecure().orElse(null) == false
            refreshConfig.getCookieSameSite().orElse(null) == SameSite.Strict
            response.statusCode() == 303
            jwtSetCookie != null
            attrs.contains("max-age=0")
            attrs.contains("path=/")
            attrs.contains("httponly")
            !attrs.contains("secure")
            attrs.contains("samesite=strict")
        }

        cleanup:
        server?.close()
    }

    @Unroll
    def "[C6] invalid SameSite value '#invalidSameSite' fails to bind and drops SameSite"() {
        given: "an application context configured with an invalid SameSite value"
        ApplicationContext context = ApplicationContext.run(baseOfflineServerConfig(
                "KAIJU_SECURITY_COOKIE_SAME_SITE": invalidSameSite
        ))

        when: "resolving AccessTokenCookieConfiguration and RefreshTokenCookieConfiguration"
        AccessTokenCookieConfiguration accessConfig = context.getBean(AccessTokenCookieConfiguration)
        RefreshTokenCookieConfiguration refreshConfig = context.getBean(RefreshTokenCookieConfiguration)

        then: "the invalid value fails to bind and leaves SameSite unset"
        verifyAll {
            accessConfig.getCookieSameSite().isEmpty()
            refreshConfig.getCookieSameSite().isEmpty()
            context.conversionService.convert(invalidSameSite, SameSite).isEmpty()
        }

        cleanup:
        context?.close()

        where:
        invalidSameSite << ["invalid", "bogus", " lax"]
    }
}
