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
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.AuthentikTestDriver
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Tag
import spock.lang.Unroll

import java.nio.charset.StandardCharsets

@Tag("authentik")
@Property(name = "datasources.default.url", value = "jdbc:tc:postgis:15-3.5:///volunteer_monster_api_aud?TC_DAEMON=false")
@Property(name = "micronaut.security.enabled", value = "true")
@Property(name = "micronaut.security.token.jwt.enabled", value = "true")
@Property(name = "micronaut.security.token.jwt.signatures.secret.generator.secret", value = "pleaseChangeThisSecretForANewOne32Bits")
@Property(name = "micronaut.security.oauth2.enabled", value = "true")
@Property(name = "micronaut.security.oauth2.clients.authentik.openid.issuer", value = "http://localhost:9000/application/o/kaiju/")
@Property(name = "micronaut.security.oauth2.clients.authentik.client-id", value = "kaiju-client")
@Property(name = "micronaut.security.oauth2.clients.authentik.client-secret", value = "kaiju-secret")
@Property(name = "kaiju.security.api-audience", value = "kaiju-api")
@MicronautTest(transactional = false)
class ApiAudienceSecuritySpec extends Specification {

    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"
    private static final String SIGNING_SECRET = "pleaseChangeThisSecretForANewOne32Bits"

    @Shared
    AuthentikTestDriver authentikDriver = new AuthentikTestDriver()

    @Inject
    UserRepository userRepository

    @Inject
    @Client('${kaiju.test.base-url:/}')
    HttpClient httpClient

    BlockingHttpClient getClient() {
        httpClient.toBlocking()
    }

    private static String signHmacJwt(Map args = [:]) {
        long nowMillis = System.currentTimeMillis()
        Date issuedAt = (args.issuedAt as Date) ?: new Date(nowMillis)
        Date expiresAt = (args.expiresAt as Date) ?: new Date(nowMillis + 60_000)
        String email = (args.email as String) ?: "api-aud-${UUID.randomUUID()}@kaiju.local"
        String subject = (args.subject as String) ?: "sub-${UUID.randomUUID()}"

        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(TEST_ISSUER)
                .subject(subject)
                .claim("email", email)
                .claim("email_verified", true)
                .claim("groups", ["Kaiju Standard Users"])
                .issueTime(issuedAt)
                .expirationTime(expiresAt)

        Object aud = args.aud
        if (aud instanceof String) {
            builder.audience(aud)
        } else if (aud instanceof List) {
            builder.audience(aud as List<String>)
        }
        if (args.containsKey("azp")) {
            builder.claim("azp", args.azp)
        }

        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), builder.build())
        jwt.sign(new MACSigner(SIGNING_SECRET.getBytes(StandardCharsets.UTF_8)))
        return jwt.serialize()
    }

    @Unroll
    def "Bearer token with prefix '#prefix' and aud=#aud authenticates GET /users/me -> 200 OK"() {
        given: "a short-lived API token targeting the dedicated API audience"
        String email = "api-bearer-${UUID.randomUUID()}@kaiju.local"
        String token = signHmacJwt(email: email, aud: aud)

        when: "calling GET /users/me with the Authorization Bearer header"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "${prefix}${token}"),
                User
        )

        then: "access is granted for the verified user"
        verifyAll(response) {
            status == HttpStatus.OK
            body().email() == email
        }

        cleanup:
        userRepository.findByEmail(email).ifPresent { userRepository.removeById(it.id()) }

        where:
        [prefix, aud] << [
                ["Bearer ", "bearer ", "BEARER "],
                ["kaiju-api", ["kaiju-api"], ["kaiju-api", "other-service"]]
        ].combinations()
    }

    def "live Authentik RS256 access_token with kaiju-api scope authenticates GET /users/me -> 200 OK"() {
        given: "a live Authentik RS256 access_token obtained with kaiju-api scope"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens(
                "victor.volunteer1@kaiju.local",
                "KaijuCommunity2026!",
                "openid email profile kaiju-api"
        )
        SignedJWT parsedAccessToken = SignedJWT.parse(tokens.accessToken)

        when: "calling GET /users/me with the Authorization Bearer header"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens.accessToken}"),
                User
        )

        then: "the RS256 token carries kaiju-api audience and access is granted"
        verifyAll {
            parsedAccessToken.header.algorithm == JWSAlgorithm.RS256
            parsedAccessToken.JWTClaimsSet.audience.contains("kaiju-api")
            response.status == HttpStatus.OK
            response.body().email() == "victor.volunteer1@kaiju.local"
        }
    }

    @Unroll
    def "live Authentik #tokenType without kaiju-api scope is rejected as Bearer with 401 when api-audience is kaiju-api"() {
        given: "a live Authentik token without kaiju-api scope whose audience is kaiju-client"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        SignedJWT parsedToken = SignedJWT.parse(tokens[tokenType])

        when: "sending it as an API Bearer token"
        client.exchange(
                HttpRequest.GET("/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens[tokenType]}")
        )

        then: "the RS256 token carries kaiju-client audience and access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        verifyAll {
            parsedToken.header.algorithm == JWSAlgorithm.RS256
            parsedToken.JWTClaimsSet.audience == ["kaiju-client"]
            ex.status == HttpStatus.UNAUTHORIZED
        }

        where:
        tokenType << ["accessToken", "idToken"]
    }

    def "valid Bearer token with aud=kaiju-api succeeds even when paired with a valid client JWT cookie"() {
        given: "a valid live OIDC id_token cookie and a valid API Bearer token"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        String email = "mixed-valid-${UUID.randomUUID()}@kaiju.local"
        String apiToken = signHmacJwt(email: email, aud: ["kaiju-api"])

        when: "sending both credentials to GET /users/me"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${apiToken}")
                        .cookie(Cookie.of("JWT", tokens.idToken)),
                User
        )

        then: "the Bearer token authenticates the API caller"
        verifyAll(response) {
            status == HttpStatus.OK
            body().email() == email
        }

        cleanup:
        userRepository.findByEmail(email).ifPresent { userRepository.removeById(it.id()) }
    }

    @Unroll
    def "valid JWT cookie cannot mask #scenario Bearer header when api-audience is kaiju-api"() {
        given: "a valid live Authentik id_token cookie and a rejected Bearer header"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        long nowMillis = System.currentTimeMillis()
        String authHeader = switch (scenario) {
            case "wrong-aud" -> "Bearer " + signHmacJwt(aud: ["kaiju-client"])
            case "expired" -> "Bearer " + signHmacJwt(
                    aud: ["kaiju-api"],
                    issuedAt: new Date(nowMillis - 120_000),
                    expiresAt: new Date(nowMillis - 60_000)
            )
            case "empty-bearer" -> "Bearer "
            case "bare-bearer" -> "Bearer"
            default -> "Bearer not-a-valid-jwt"
        }

        when: "calling GET /users/me with both the bad Bearer header and valid JWT cookie"
        client.exchange(
                HttpRequest.GET("/users/me")
                        .header(HttpHeaders.AUTHORIZATION, authHeader)
                        .cookie(Cookie.of("JWT", tokens.idToken))
        )

        then: "the request is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario << ["wrong-aud", "expired", "empty-bearer", "bare-bearer", "malformed"]
    }

    def "non-Bearer Authorization header Basic falls back to valid JWT cookie and returns 200 OK"() {
        given: "a valid live Authentik id_token cookie"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")

        when: "calling GET /users/me with a Basic Authorization header and valid JWT cookie"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz")
                        .cookie(Cookie.of("JWT", tokens.idToken)),
                User
        )

        then: "the session cookie authenticates Victor Volunteer"
        verifyAll(response) {
            status == HttpStatus.OK
            body().email() == "victor.volunteer1@kaiju.local"
        }
    }

    def "browser JWT session cookie with live id_token authenticates GET /users/me when api-audience is kaiju-api"() {
        given: "a live Authentik id_token whose audience is kaiju-client"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")

        when: "sending the id_token in the JWT cookie"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .cookie(Cookie.of("JWT", tokens.idToken)),
                User
        )

        then: "access is granted with 200 OK"
        verifyAll(response) {
            status == HttpStatus.OK
            body().email() == "victor.volunteer1@kaiju.local"
        }
    }

    @Unroll
    def "browser JWT session cookie with azp='#azpValue' and aud=#aud returns 200 OK"() {
        given: "a multi-audience id_token cookie with matching azp"
        String email = "cookie-azp-${UUID.randomUUID()}@kaiju.local"
        String token = signHmacJwt(email: email, aud: aud, azp: azpValue)

        when: "calling GET /users/me with the JWT cookie"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .cookie(Cookie.of("JWT", token)),
                User
        )

        then: "access is granted with 200 OK"
        verifyAll(response) {
            status == HttpStatus.OK
            body().email() == email
        }

        cleanup:
        userRepository.findByEmail(email).ifPresent { userRepository.removeById(it.id()) }

        where:
        aud                                | azpValue
        ["kaiju-client", "other-client"]   | "kaiju-client"
        ["kaiju-client", "other-client"]   | "KAIJU-CLIENT"
    }

    @Unroll
    def "browser JWT session cookie is rejected with 401 when #scenario"() {
        given: "a JWT cookie with invalid audience or azp for browser sessions"
        Map args = [aud: aud]
        if (azpValue != "OMIT") {
            args.azp = azpValue
        }
        String token = signHmacJwt(args)

        when: "calling GET /users/me with the JWT cookie"
        client.exchange(
                HttpRequest.GET("/users/me")
                        .cookie(Cookie.of("JWT", token))
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario                                 | aud                              | azpValue
        "cookie carries API token audience"      | ["kaiju-api"]                    | "OMIT"
        "single-audience cookie mismatches azp"  | ["kaiju-client"]                 | "other-client"
        "single-audience cookie has blank azp"   | ["kaiju-client"]                 | "   "
        "single-audience cookie has numeric azp" | ["kaiju-client"]                 | 123
        "single-audience cookie has array azp"   | ["kaiju-client"]                 | ["kaiju-client"]
        "multi-audience cookie misses azp"       | ["kaiju-client", "other-client"] | "OMIT"
        "multi-audience cookie mismatches azp"   | ["kaiju-client", "other-client"] | "other-client"
        "multi-audience cookie has blank azp"    | ["kaiju-client", "other-client"] | "   "
        "multi-audience cookie has numeric azp"  | ["kaiju-client", "other-client"] | 123
    }
}
