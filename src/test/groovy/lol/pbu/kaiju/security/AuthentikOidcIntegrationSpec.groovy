package lol.pbu.kaiju.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.util.JSONObjectUtils
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.AuthentikTestDriver
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.fixtures.builder.KaijuDataBuilder
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.region.AdministrativeRegionRepository
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import lol.pbu.kaiju.user.UserService
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Tag
import spock.lang.Unroll

import java.net.URI
import java.net.http.HttpClient as JavaHttpClient
import java.net.http.HttpRequest as JavaHttpRequest
import java.net.http.HttpResponse as JavaHttpResponse
import java.nio.charset.StandardCharsets

@Tag("authentik")
@Property(name = "datasources.default.url", value = "jdbc:tc:postgis:15-3.5:///volunteer_monster_oidc?TC_DAEMON=false")
@Property(name = "micronaut.security.enabled", value = "true")
@Property(name = "micronaut.security.token.jwt.enabled", value = "true")
@Property(name = "micronaut.security.token.jwt.signatures.secret.generator.secret", value = "pleaseChangeThisSecretForANewOne32Bits")
@Property(name = "micronaut.security.oauth2.enabled", value = "true")
@Property(name = "micronaut.security.oauth2.clients.authentik.openid.issuer", value = "http://localhost:9000/application/o/kaiju/")
@Property(name = "micronaut.security.oauth2.clients.authentik.client-id", value = "kaiju-client")
@Property(name = "micronaut.security.oauth2.clients.authentik.client-secret", value = "kaiju-secret")
@MicronautTest(transactional = false)
class AuthentikOidcIntegrationSpec extends Specification {

    @Shared
    AuthentikTestDriver authentikDriver = new AuthentikTestDriver()

    @Shared
    JWKSet jwkSet

    def setupSpec() {
        jwkSet = JWKSet.load(new URI(authentikDriver.jwksUrl).toURL())
    }

    @Inject
    UserRepository userRepository

    @Inject
    UserService userService

    @Inject
    AdministrativeRegionRepository administrativeRegionRepository

    @Inject
    KaijuDataBuilder dataBuilder

    @Inject
    EmbeddedServer embeddedServer

    @Inject
    @Client('${kaiju.test.base-url:/}')
    HttpClient httpClient

    BlockingHttpClient getClient() {
        httpClient.toBlocking()
    }

    KaijuDataBuilder getData() {
        dataBuilder
    }

    def cleanup() {
        dataBuilder.cleanupTrackedEntities()
    }

    def "live Authentik endpoint publishes valid OpenID configuration and JWKS with RS256 key"() {
        given: "a query to Authentik's OpenID configuration discovery endpoint"
        JavaHttpClient client = JavaHttpClient.newHttpClient()
        JavaHttpRequest req = JavaHttpRequest.newBuilder()
                .uri(URI.create("${authentikDriver.baseUrl}/application/o/kaiju/.well-known/openid-configuration"))
                .GET()
                .build()

        when: "fetching the OpenID configuration"
        JavaHttpResponse<String> resp = client.send(req, JavaHttpResponse.BodyHandlers.ofString())
        Map<String, Object> config = JSONObjectUtils.parse(resp.body())

        then: "the response is HTTP 200 with matching issuer and signing algorithms"
        verifyAll {
            resp.statusCode() == 200
            config.get("issuer") == authentikDriver.issuer
            config.get("jwks_uri") == authentikDriver.jwksUrl
            (config.get("id_token_signing_alg_values_supported") as List).contains("RS256")
        }

        then: "the key set contains a valid RSA signing key using RS256"
        !jwkSet.getKeys().isEmpty()
        RSAKey rsaKey = (RSAKey) jwkSet.getKeys().get(0)
        verifyAll(rsaKey) {
            getAlgorithm() == JWSAlgorithm.RS256
            getKeyUse().identifier() == "sig"
            toRSAPublicKey() != null
        }
    }

    @Unroll
    def "genuine Authentik ID token for persona '#username' has valid RS256 signature and matching claims"() {
        given: "a live OIDC token pair obtained from Authentik"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens(username)
        String idTokenString = tokens.idToken
        assert idTokenString != null: "Failed to obtain ID token from Authentik"

        when: "parsing the signed JWT and retrieving the cached JWKS public key"
        SignedJWT signedJWT = SignedJWT.parse(idTokenString)
        RSAKey rsaKey = (RSAKey) jwkSet.getKeyByKeyId(signedJWT.getHeader().getKeyID())
        RSASSAVerifier verifier = new RSASSAVerifier(rsaKey.toRSAPublicKey())

        then: "the cryptographic RS256 signature validates successfully against live JWKS"
        signedJWT.verify(verifier)

        and: "token claims contain expected OpenID metadata and valid expiration"
        def claims = signedJWT.getJWTClaimsSet()
        verifyAll(claims) {
            getIssuer() == authentikDriver.issuer
            getAudience().contains(authentikDriver.clientId)
            getStringClaim("email") == expectedEmail
            getStringListClaim("groups").contains(expectedGroup)
            getExpirationTime().after(new Date())
        }

        where:
        username                          | expectedEmail                     | expectedGroup
        "sarah.admin1@kaiju.local"        | "sarah.admin1@kaiju.local"        | "Kaiju Global Admins"
        "rachel.state.director1@kaiju.local" | "rachel.state.director1@kaiju.local" | "Kaiju Region Directors"
        "nathan.national.admin1@kaiju.local" | "nathan.national.admin1@kaiju.local" | "Kaiju Org Admins"
        "victor.volunteer1@kaiju.local"   | "victor.volunteer1@kaiju.local"   | "Kaiju Standard Users"
    }

    def "tampered token signature fails cryptographic verification"() {
        given: "a genuine ID token from Authentik"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("sarah.admin1@kaiju.local")
        String idTokenString = tokens.idToken

        and: "a tamperer who modifies a single character in the signature block"
        String[] parts = idTokenString.split("\\.")
        String tamperedSignature = parts[2].substring(0, parts[2].length() - 2) + "XX"
        String tamperedTokenString = "${parts[0]}.${parts[1]}.${tamperedSignature}"

        when: "verifying the tampered token against the cached JWKS key"
        SignedJWT tamperedJWT = SignedJWT.parse(tamperedTokenString)
        RSAKey rsaKey = (RSAKey) jwkSet.getKeyByKeyId(tamperedJWT.getHeader().getKeyID())
        RSASSAVerifier verifier = new RSASSAVerifier(rsaKey.toRSAPublicKey())
        boolean valid = tamperedJWT.verify(verifier)

        then: "signature verification strictly fails"
        !valid
    }

    def "tampered token payload claims fail cryptographic verification"() {
        given: "a genuine ID token from Authentik"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        String idTokenString = tokens.idToken

        and: "an attacker who modifies payload claims to grant themselves global admin"
        String[] parts = idTokenString.split("\\.")
        String payloadJson = new String(Base64.urlDecoder.decode(parts[1]), StandardCharsets.UTF_8)
        String forgedPayloadJson = payloadJson.replace("Kaiju Standard Users", "Kaiju Global Admins")
        String forgedPayloadB64 = Base64.urlEncoder.withoutPadding().encodeToString(forgedPayloadJson.getBytes(StandardCharsets.UTF_8))
        String forgedToken = "${parts[0]}.${forgedPayloadB64}.${parts[2]}"

        when: "verifying the forged token with the authentic public key"
        SignedJWT forgedJWT = SignedJWT.parse(forgedToken)
        RSAKey rsaKey = (RSAKey) jwkSet.getKeyByKeyId(forgedJWT.getHeader().getKeyID())
        RSASSAVerifier verifier = new RSASSAVerifier(rsaKey.toRSAPublicKey())
        boolean valid = forgedJWT.verify(verifier)

        then: "cryptographic verification fails due to payload tampering"
        !valid
    }

    private static final String SYNTHETIC_ADMIN_EMAIL = "synthetic.hmac.admin@kaiju.local"
    private static final String SYNTHETIC_ADMIN_SUBJECT = "synthetic-hmac-admin-sub"

    private static boolean hasCookieAttributes(String setCookieHeader, List<String> requiredAttributes) {
        Set<String> attributes = setCookieHeader.split(";")
                .drop(1)
                .collect { it.trim().toLowerCase(Locale.ROOT) }
                .toSet()
        return requiredAttributes.every { attributes.contains(it.toLowerCase(Locale.ROOT)) }
    }

    private String signHmacJwt(
            Date issueTime,
            Date expirationTime,
            String issuer = authentikDriver.issuer,
            String audience = authentikDriver.clientId,
            Object emailVerified = true
    ) {
        byte[] secretBytes = "pleaseChangeThisSecretForANewOne32Bits".getBytes(StandardCharsets.UTF_8)
        MACSigner signer = new MACSigner(secretBytes)
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(SYNTHETIC_ADMIN_SUBJECT)
                .claim("email", SYNTHETIC_ADMIN_EMAIL)
                .claim("groups", ["Kaiju Global Admins"])
                .issueTime(issueTime)
                .expirationTime(expirationTime)
        if (emailVerified != "OMIT") {
            builder.claim("email_verified", emailVerified)
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), builder.build())
        jwt.sign(signer)
        return jwt.serialize()
    }

    def "HTTP requests with expired authorization token return 401 Unauthorized"() {
        given: "an expired token signed with the trusted test HMAC secret"
        long nowMillis = System.currentTimeMillis()
        String expiredToken = signHmacJwt(new Date(nowMillis - 120000), new Date(nowMillis - 60000))

        when: "calling a secured endpoint with the expired token"
        client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${expiredToken}")
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        when: "calling the same secured endpoint with a non-expired token signed with the same HMAC secret"
        String validToken = signHmacJwt(new Date(nowMillis), new Date(nowMillis + 60000))
        def response = client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${validToken}")
        )

        then: "access is granted with 200 OK, proving rejection was due to expiration rather than key trust"
        response.status == HttpStatus.OK

        cleanup:
        userRepository.findByEmail(SYNTHETIC_ADMIN_EMAIL).ifPresent { userRepository.removeById(it.id()) }
    }

    def "HTTP requests with untrusted or mismatched issuer token return 401 Unauthorized"() {
        given: "a cryptographically valid HMAC-signed token issued by an untrusted issuer"
        long nowMillis = System.currentTimeMillis()
        String untrustedToken = signHmacJwt(
                new Date(nowMillis),
                new Date(nowMillis + 60000),
                "http://untrusted-idp.example.com/application/o/evil/",
                authentikDriver.clientId
        )

        when: "calling a secured endpoint with the untrusted issuer token"
        client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${untrustedToken}")
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        when: "calling the same secured endpoint with a token signed with the identical HMAC key but a trusted issuer"
        String validToken = signHmacJwt(new Date(nowMillis), new Date(nowMillis + 60000))

        def response = client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${validToken}")
        )

        then: "access is granted with 200 OK, confirming signature verification passed and rejection was due to issuer claim validation"
        response.status == HttpStatus.OK

        cleanup:
        userRepository.findByEmail(SYNTHETIC_ADMIN_EMAIL).ifPresent { userRepository.removeById(it.id()) }
    }

    def "HTTP requests with untrusted or mismatched audience token return 401 Unauthorized"() {
        given: "a cryptographically valid HMAC-signed token intended for a different audience"
        long nowMillis = System.currentTimeMillis()
        String untrustedAudienceToken = signHmacJwt(
                new Date(nowMillis),
                new Date(nowMillis + 60000),
                authentikDriver.issuer,
                "untrusted-audience-client"
        )

        when: "calling a secured endpoint with the mismatched audience token"
        client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${untrustedAudienceToken}")
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    @Unroll
    def "HTTP requests with negative email_verified (#scenario) return 401 Unauthorized"() {
        given: "a cryptographically valid HMAC-signed token with unverified or missing email_verified"
        long nowMillis = System.currentTimeMillis()
        String unverifiedToken = signHmacJwt(
                new Date(nowMillis),
                new Date(nowMillis + 60000),
                authentikDriver.issuer,
                authentikDriver.clientId,
                emailVerifiedValue
        )

        when: "calling GET /users/me with the unverified token"
        client.exchange(
                HttpRequest.GET("/users/me")
                        .header("Authorization", "Bearer ${unverifiedToken}")
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario  | emailVerifiedValue
        "false"   | false
        "missing" | "OMIT"
    }

    def "live Authentik RS256 access_token authenticates Bearer requests to GET /users/me"() {
        given: "a live OIDC token pair for Victor Volunteer"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        assert tokens.accessToken != null

        when: "calling GET /users/me with the live RS256 access_token as Bearer"
        def response = client.exchange(
                HttpRequest.GET("/users/me")
                        .header("Authorization", "Bearer ${tokens.accessToken}"),
                User
        )

        then: "access is granted with 200 OK for Victor Volunteer"
        verifyAll(response) {
            status == HttpStatus.OK
            body().email() == "victor.volunteer1@kaiju.local"
        }
    }

    @Unroll
    def "valid JWT session cookie cannot mask #scenario Bearer token in fallback audience mode"() {
        given: "a valid live Authentik ID token in the JWT cookie and a bad Bearer token"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        long nowMillis = System.currentTimeMillis()
        String badBearer = switch (scenario) {
            case "expired" -> signHmacJwt(new Date(nowMillis - 120000), new Date(nowMillis - 60000))
            case "wrong-aud" -> signHmacJwt(new Date(nowMillis), new Date(nowMillis + 60000), authentikDriver.issuer, "other-aud")
            default -> "not-a-valid-jwt"
        }

        when: "calling GET /users/me with both the bad Bearer header and valid JWT cookie"
        client.exchange(
                HttpRequest.GET("/users/me")
                        .header("Authorization", "Bearer ${badBearer}")
                        .cookie(Cookie.of("JWT", tokens.idToken))
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED

        where:
        scenario << ["malformed", "expired", "wrong-aud"]
    }

    def "HTTP requests with tampered token signature return 401 Unauthorized"() {
        given: "a genuine token from Authentik with altered signature"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("sarah.admin1@kaiju.local")
        String[] parts = tokens.idToken.split("\\.")
        String tamperedSignature = parts[2].substring(0, parts[2].length() - 2) + "XX"
        String tamperedToken = "${parts[0]}.${parts[1]}.${tamperedSignature}"

        when: "calling a secured endpoint with the signature-tampered token"
        client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${tamperedToken}")
        )

        then: "access is strictly rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    def "HTTP requests with tampered token payload claims return 401 Unauthorized"() {
        given: "a genuine token from Authentik with forged role in payload"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")
        String[] parts = tokens.idToken.split("\\.")
        String payloadJson = new String(Base64.urlDecoder.decode(parts[1]), StandardCharsets.UTF_8)
        String forgedPayloadJson = payloadJson.replace("Kaiju Standard Users", "Kaiju Global Admins")
        String forgedPayloadB64 = Base64.urlEncoder.withoutPadding().encodeToString(forgedPayloadJson.getBytes(StandardCharsets.UTF_8))
        String forgedToken = "${parts[0]}.${forgedPayloadB64}.${parts[2]}"

        when: "calling a secured endpoint with the forged claims token"
        client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer ${forgedToken}")
        )

        then: "access is strictly rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    def "live Authentik token for unseeded standard user triggers JIT provisioning into PostgreSQL as STANDARD_USER"() {
        given: "an unseeded temporary standard user who exists only in Authentik"
        String tempUserEmail = "jit-user-${UUID.randomUUID()}@kaiju.local"
        Integer tempAuthUserId = authentikDriver.createTempUser(tempUserEmail, "JIT User Test", "Kaiju Standard Users")
        AuthentikTestDriver.OAuthLoginResult loginResult = null
        assert !userRepository.findByEmail(tempUserEmail).isPresent(): "Temporary user should not exist in database before test"

        when: "the temporary user logs into Authentik and completes browser OAuth login flow to Kaiju"
        loginResult = authentikDriver.executeBrowserOAuthLogin(embeddedServer.port, tempUserEmail)

        then: "Kaiju initiates OAuth redirect with state, PKCE, and nonce cookies"
        verifyAll(loginResult) {
            loginStatus == 302
            authorizeUrl.contains(authentikDriver.baseUrl)
            hasSecurityCookies()
        }

        and: "Authentik approves and redirects back to Kaiju callback with authorization code"
        verifyAll(loginResult) {
            authStatus == 302
            callbackUrl.contains("/oauth/callback/authentik")
            callbackUrl.contains("code=")
            callbackUrl.contains("state=")
        }

        and: "callback completes with redirect and sets JWT session cookie"
        verifyAll(loginResult) {
            isRedirected()
            hasJwtCookie()
        }

        and: "the temporary user now physically exists in PostgreSQL as a STANDARD_USER"
        Optional<User> dbUserOpt = userRepository.findByEmail(tempUserEmail)
        verifyAll {
            dbUserOpt.isPresent()
            dbUserOpt.get().email() == tempUserEmail
            dbUserOpt.get().role() == UserRole.STANDARD_USER
        }

        when: "the browser accesses secured endpoint presenting the JWT session cookie"
        JavaHttpRequest projectsReq = JavaHttpRequest.newBuilder()
                .uri(URI.create("http://localhost:${embeddedServer.port}/projects"))
                .GET()
                .build()
        JavaHttpResponse<String> projectsResp = loginResult.authenticatedClient().send(projectsReq, JavaHttpResponse.BodyHandlers.ofString())

        then: "access is granted with 200 OK"
        verifyAll(projectsResp) {
            statusCode() == 200
        }

        cleanup:
        loginResult?.authenticatedClient()?.close()
        userRepository.findByEmail(tempUserEmail).ifPresent { userRepository.delete(it) }
        authentikDriver.deleteTempUser(tempAuthUserId)
    }

    def "[C1] browser sign-in sends safe cookie flags"() {
        given: "a volunteer account in Authentik"
        AuthentikTestDriver.OAuthLoginResult loginResult = null

        when: "the volunteer signs in through the browser"
        loginResult = authentikDriver.executeBrowserOAuthLogin(embeddedServer.port, TestPersonas.VICTOR_VOLUNTEER.email)

        then: "the sign-in and session cookies include safe browser flags"
        List<String> handshakeAttrs = ["httponly", "secure"]
        String stateCookie = loginResult.findLoginSetCookie("OAUTH2_STATE")
        String pkceCookie = loginResult.findLoginSetCookie("OAUTH2_PKCE")
        String nonceCookie = loginResult.findLoginSetCookie("OPENID_NONCE")
        String jwtSetCookie = loginResult.findCallbackSetCookie("JWT")
        verifyAll {
            stateCookie != null && hasCookieAttributes(stateCookie, handshakeAttrs)
            pkceCookie != null && hasCookieAttributes(pkceCookie, handshakeAttrs)
            nonceCookie != null && hasCookieAttributes(nonceCookie, handshakeAttrs)
            jwtSetCookie != null && hasCookieAttributes(jwtSetCookie, [*handshakeAttrs, "samesite=lax"])
        }

        cleanup:
        loginResult?.authenticatedClient()?.close()
    }

    def "live Authentik token for Alice Smith grants access to protected /projects endpoint with 200 OK"() {
        given: "seeded persona Alice Smith"
        String aliceEmail = "alice.smith@kaiju.local"

        when: "Alice logs in via Authentik and obtains a genuine signed token"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens(aliceEmail)

        and: "she calls GET /projects presenting the token in the Authorization header"
        def response = client.exchange(
                HttpRequest.GET("/projects")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is granted and returns 200 OK"
        response.status == HttpStatus.OK

        cleanup:
        userRepository.findByEmail(aliceEmail).ifPresent { userRepository.removeById(it.id()) }
    }

    def "unauthenticated requests to protected endpoints return 401 Unauthorized"() {
        when: "calling a secured endpoint without credentials"
        client.exchange(HttpRequest.GET("/organizations"))

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    def "HTTP requests with tampered or malformed authorization token return 401 Unauthorized"() {
        when: "calling a secured endpoint with an invalid bearer token"
        client.exchange(
                HttpRequest.GET("/organizations")
                        .header("Authorization", "Bearer eyJhbGciOiJSUzI1NiJ9.invalid.signature")
        )

        then: "access is rejected with 401 Unauthorized"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.UNAUTHORIZED
    }

    def "Sarah Admin (GLOBAL_ADMIN) has full administrative access via live Authentik token"() {
        given: "a live Authentik token for Sarah Admin"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("sarah.admin1@kaiju.local")
        UUID createdRegionId = null

        when: "Sarah calls GET /users to manage system users"
        def usersResponse = client.exchange(
                HttpRequest.GET("/users")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is granted with 200 OK verifying system:user:manage permission"
        usersResponse.status == HttpStatus.OK

        when: "Sarah calls POST /administrative-regions to create an administrative boundary"
        def regionRequest = data.region().withName("Sarah Admin Region " + UUID.randomUUID()).asRequest()
        def regionResponse = client.exchange(
                HttpRequest.POST("/administrative-regions", regionRequest)
                        .header("Authorization", "Bearer ${tokens.idToken}"),
                AdministrativeRegion
        )
        createdRegionId = regionResponse.body().id()
        if (createdRegionId != null) {
            dataBuilder.trackRegion(createdRegionId)
        }

        then: "region creation is granted with 200 OK verifying system:admin permission"
        verifyAll {
            regionResponse.status == HttpStatus.OK
            createdRegionId != null
        }
    }

    def "Rachel State Director (REGION_DIRECTOR) can manage her own region users but is denied system user management"() {
        given: "a live Authentik token for Rachel State Director and an isolated target user"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("rachel.state.director1@kaiju.local")
        User targetUser = dataBuilder.user().asVolunteer().persist()

        when: "Rachel calls POST /region-users to assign a user within Colorado State Region"
        def regionUserResponse = client.exchange(
                HttpRequest.POST("/region-users", [
                        userId  : targetUser.id().toString(),
                        regionId: TestPersonas.COLORADO_STATE_REGION_ID.toString(),
                        role    : "REGION_AGENT"
                ]).header("Authorization", "Bearer ${tokens.idToken}"),
                Map
        )
        dataBuilder.trackRegionUser(targetUser.id(), TestPersonas.COLORADO_STATE_REGION_ID)

        then: "region user management is granted with 200 OK verifying region:manage permission"
        verifyAll {
            regionUserResponse.status == HttpStatus.OK
            regionUserResponse.body().role == "REGION_AGENT"
        }

        when: "Rachel calls GET /users to attempt system user administration"
        client.exchange(
                HttpRequest.GET("/users")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is strictly rejected with 403 Forbidden demonstrating privilege containment"
        HttpClientResponseException ex = thrown()
        ex.status == HttpStatus.FORBIDDEN
    }

    def "Nathan National Admin (ORG_ADMIN / system STANDARD_USER) can access projects but is denied regional and system administration"() {
        given: "a live Authentik token for Nathan National Admin"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("nathan.national.admin1@kaiju.local")

        when: "Nathan calls GET /projects"
        def projectsResponse = client.exchange(
                HttpRequest.GET("/projects")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is granted with 200 OK"
        projectsResponse.status == HttpStatus.OK

        when: "Nathan attempts to create an administrative region via POST /administrative-regions"
        def regionRequest = data.region().withName("Nathan Region Attempt").asRequest()
        client.exchange(
                HttpRequest.POST("/administrative-regions", regionRequest)
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is rejected with 403 Forbidden"
        HttpClientResponseException regionEx = thrown()
        regionEx.status == HttpStatus.FORBIDDEN

        when: "Nathan attempts to list users via GET /users"
        client.exchange(
                HttpRequest.GET("/users")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is rejected with 403 Forbidden"
        HttpClientResponseException usersEx = thrown()
        usersEx.status == HttpStatus.FORBIDDEN
    }

    def "Victor Volunteer (STANDARD_USER) can access projects but is denied administrative region operations"() {
        given: "a live Authentik token for Victor Volunteer"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens("victor.volunteer1@kaiju.local")

        when: "Victor calls GET /projects"
        def projectsResponse = client.exchange(
                HttpRequest.GET("/projects")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is granted with 200 OK"
        projectsResponse.status == HttpStatus.OK

        when: "Victor attempts to create an administrative region via POST /administrative-regions"
        def regionRequest = data.region().withName("Victor Region Attempt").asRequest()
        client.exchange(
                HttpRequest.POST("/administrative-regions", regionRequest)
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is rejected with 403 Forbidden"
        HttpClientResponseException regionEx = thrown()
        regionEx.status == HttpStatus.FORBIDDEN
    }

    def "dynamic RBAC reflects immediate permission elevation and revocation with the same live Authentik token"() {
        given: "an isolated standard user in PostgreSQL and a matching temporary Authentik user"
        User testUser = dataBuilder.user().asVolunteer().persist()
        assert testUser.role() == UserRole.STANDARD_USER
        Integer tempAuthUserId = authentikDriver.createTempUser(testUser.email(), "Dynamic RBAC User", "Kaiju Standard Users")
        Map<String, String> tokens = authentikDriver.obtainLiveTokens(testUser.email())
        UUID createdRegionId = null

        when: "the user calls POST /administrative-regions with their initial STANDARD_USER role"
        def preRegion = data.region().withName("Dynamic RBAC Pre-Promotion Region").asRequest()
        client.exchange(
                HttpRequest.POST("/administrative-regions", preRegion)
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is rejected with 403 Forbidden"
        HttpClientResponseException preEx = thrown()
        preEx.status == HttpStatus.FORBIDDEN

        when: "the user is dynamically promoted to GLOBAL_ADMIN in the authoritative database"
        userService.updateRole(testUser.id(), UserRole.GLOBAL_ADMIN, TestPersonas.SARAH_ADMIN.id)

        and: "the user presents the exact same live Authentik token to POST /administrative-regions"
        def promotedRegion = data.region().withName("Dynamic RBAC Promoted Region").asRequest()
        def elevatedResponse = client.exchange(
                HttpRequest.POST("/administrative-regions", promotedRegion)
                        .header("Authorization", "Bearer ${tokens.idToken}"),
                AdministrativeRegion
        )
        createdRegionId = elevatedResponse.body().id()
        if (createdRegionId != null) {
            dataBuilder.trackRegion(createdRegionId)
        }

        then: "access is immediately granted with 200 OK reflecting the updated database authority"
        verifyAll {
            elevatedResponse.status == HttpStatus.OK
            createdRegionId != null
        }

        when: "the user is dynamically demoted back to STANDARD_USER in the database"
        userService.updateRole(testUser.id(), UserRole.STANDARD_USER, TestPersonas.SARAH_ADMIN.id)

        and: "the user presents the exact same live Authentik token once again"
        def demotedRegion = data.region().withName("Dynamic RBAC Demoted Region").asRequest()
        client.exchange(
                HttpRequest.POST("/administrative-regions", demotedRegion)
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is immediately rejected with 403 Forbidden"
        HttpClientResponseException postEx = thrown()
        postEx.status == HttpStatus.FORBIDDEN

        cleanup:
        authentikDriver.deleteTempUser(tempAuthUserId)
    }

    def "unseeded Authentik user with admin group is JIT provisioned into PostgreSQL with mapped role on first presentation"() {
        given: "an unseeded temporary admin user in Authentik with Kaiju Global Admins group"
        String tempAdminEmail = "jit-admin-${UUID.randomUUID()}@kaiju.local"
        Integer tempAuthUserId = authentikDriver.createTempUser(tempAdminEmail, "JIT Admin Test", "Kaiju Global Admins")
        assert !userRepository.findByEmail(tempAdminEmail).isPresent(): "Temporary admin must not exist in database before first presentation"

        when: "the temporary admin logs in via Authentik and calls GET /users presenting their live token"
        Map<String, String> tokens = authentikDriver.obtainLiveTokens(tempAdminEmail)
        def response = client.exchange(
                HttpRequest.GET("/users")
                        .header("Authorization", "Bearer ${tokens.idToken}")
        )

        then: "access is granted with 200 OK due to JIT provisioning with mapped GLOBAL_ADMIN role"
        Optional<User> provisionedUser = userRepository.findByEmail(tempAdminEmail)
        provisionedUser.isPresent()
        provisionedUser.ifPresent { dataBuilder.trackUser(it.id()) }
        verifyAll {
            response.status == HttpStatus.OK
            provisionedUser.orElse(null)?.role() == UserRole.GLOBAL_ADMIN
        }

        cleanup:
        userRepository.findByEmail(tempAdminEmail).ifPresent { userRepository.removeById(it.id()) }
        authentikDriver.deleteTempUser(tempAuthUserId)
    }
}
