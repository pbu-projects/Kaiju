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
import io.micronaut.security.authentication.AuthenticationResponse
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdClaims
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdTokenResponse
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@Property(name = "micronaut.security.enabled", value = "true")
@Property(name = "micronaut.security.oauth2.enabled", value = "false")
@Property(name = "micronaut.security.token.jwt.enabled", value = "true")
@Property(name = "micronaut.security.token.jwt.signatures.secret.generator.secret", value = "pleaseChangeThisSecretForANewOne32Bits")
@Property(name = "kaiju.security.allow-idp-elevated-roles", value = "false")
@MicronautTest(transactional = false)
class DisabledIdpElevatedRolesSpec extends Specification {

    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"
    private static final String TEST_AUDIENCE = "kaiju-client"
    private static final String SIGNING_SECRET = "pleaseChangeThisSecretForANewOne32Bits"

    @Inject
    UserRepository userRepository

    @Inject
    AuthentikAuthenticationMapper authentikAuthenticationMapper

    @Inject
    @Client("/")
    HttpClient httpClient

    BlockingHttpClient getClient() {
        httpClient.toBlocking()
    }

    private static String signBearerJwt(String email, String subject, List<String> groups) {
        long nowMillis = System.currentTimeMillis()
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(TEST_ISSUER)
                .audience(TEST_AUDIENCE)
                .subject(subject)
                .claim("email", email)
                .claim("email_verified", true)
                .claim("groups", groups)
                .issueTime(new Date(nowMillis))
                .expirationTime(new Date(nowMillis + 60_000))
                .build()
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims)
        jwt.sign(new MACSigner(SIGNING_SECRET.getBytes(StandardCharsets.UTF_8)))
        return jwt.serialize()
    }

    private static OpenIdClaims openIdClaimsFor(String email, String subject, List<String> groups) {
        return [
                getEmail  : { -> email },
                getIssuer : { -> TEST_ISSUER },
                getSubject: { -> subject },
                get       : { String key ->
                    switch (key) {
                        case "email_verified": return true
                        case "iss": return TEST_ISSUER
                        case "sub": return subject
                        case IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY: return groups
                        default: return null
                    }
                }
        ] as OpenIdClaims
    }

    private static <T> T await(Publisher<T> publisher) {
        CompletableFuture<T> future = new CompletableFuture<>()
        publisher.subscribe(new Subscriber<T>() {
            @Override
            void onSubscribe(Subscription s) {
                s.request(1)
            }

            @Override
            void onNext(T t) {
                future.complete(t)
            }

            @Override
            void onError(Throwable t) {
                future.completeExceptionally(t)
            }

            @Override
            void onComplete() {
                if (!future.isDone()) {
                    future.complete(null)
                }
            }
        })
        return future.get(5, TimeUnit.SECONDS)
    }

    @Unroll
    def "new user signing in via #loginPath with groups=#groups is provisioned as STANDARD_USER and denied admin routes"() {
        given: "an unseeded user with a UUID-scoped email"
        String email = "disabled-jit-${UUID.randomUUID()}@kaiju.local"
        String subject = "sub-${UUID.randomUUID()}"
        assert userRepository.findByEmail(email).isEmpty()

        when: "the user signs in for the first time"
        String bearerToken = signBearerJwt(email, subject, groups)
        def meResponse = null
        AuthenticationResponse authResponse = null
        if (loginPath == "bearer") {
            meResponse = client.exchange(
                    HttpRequest.GET("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${bearerToken}"),
                    User
            )
        } else {
            authResponse = await(
                    authentikAuthenticationMapper.createAuthenticationResponse(
                            "authentik",
                            new OpenIdTokenResponse(),
                            openIdClaimsFor(email, subject, groups),
                            null
                    )
            )
        }

        then: "the user is authenticated and stored as STANDARD_USER in PostgreSQL"
        Optional<User> dbUserOpt = userRepository.findByEmail(email)
        verifyAll {
            loginPath == "bearer" ? meResponse.status == HttpStatus.OK : authResponse.isAuthenticated()
            loginPath == "bearer" || authResponse.getAuthentication().get().getRoles().contains(UserRole.STANDARD_USER.name())
            dbUserOpt.isPresent()
            dbUserOpt.get().role() == UserRole.STANDARD_USER
        }

        when: "the newly provisioned user attempts admin actions"
        client.exchange(
                HttpRequest.GET("/users").header(HttpHeaders.AUTHORIZATION, "Bearer ${bearerToken}")
        )

        then: "GET /users is denied with 403 Forbidden"
        HttpClientResponseException usersEx = thrown()
        usersEx.status == HttpStatus.FORBIDDEN

        when: "the newly provisioned user attempts role promotion"
        client.exchange(
                HttpRequest.PUT("/admin/users/${dbUserOpt.get().id()}/role", [role: "GLOBAL_ADMIN"])
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${bearerToken}")
        )

        then: "PUT /admin/users/{id}/role is denied with 403 Forbidden"
        HttpClientResponseException roleEx = thrown()
        roleEx.status == HttpStatus.FORBIDDEN

        cleanup:
        userRepository.findByEmail(email).ifPresent { userRepository.removeById(it.id()) }

        where:
        [groups, loginPath] << [
                [
                        [IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS],
                        [IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS],
                        [IdentityProviderRoleMapper.GROUP_REGION_AGENTS],
                        [
                                IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS,
                                IdentityProviderRoleMapper.GROUP_REGION_DIRECTORS,
                                IdentityProviderRoleMapper.GROUP_REGION_AGENTS
                        ],
                        []
                ],
                ["bearer", "oidc-callback"]
        ].combinations()
    }

    @Unroll
    def "existing #existingRole user (bound=#bound) preserves database role when signing in via #loginPath with global admin group"() {
        given: "an existing user in PostgreSQL with a known role and bound state"
        String email = "existing-role-${UUID.randomUUID()}@kaiju.local"
        String subject = "sub-${UUID.randomUUID()}"
        User persisted = userRepository.save(new User(
                null,
                email,
                existingRole,
                OffsetDateTime.now(ZoneOffset.UTC),
                bound ? TEST_ISSUER : null,
                bound ? subject : null,
                null
        ))
        List<String> elevatedGroups = [IdentityProviderRoleMapper.GROUP_GLOBAL_ADMINS]

        when: "the existing user signs in with elevated IdP groups"
        def response = null
        AuthenticationResponse authResponse = null
        if (loginPath == "bearer") {
            response = client.exchange(
                    HttpRequest.GET("/users/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer ${signBearerJwt(email, subject, elevatedGroups)}"),
                    User
            )
        } else {
            authResponse = await(
                    authentikAuthenticationMapper.createAuthenticationResponse(
                            "authentik",
                            new OpenIdTokenResponse(),
                            openIdClaimsFor(email, subject, elevatedGroups),
                            null
                    )
            )
        }

        then: "the user's existing database role is preserved unchanged"
        Optional<User> reloaded = userRepository.findById(persisted.id())
        verifyAll {
            loginPath == "bearer" ? response.status == HttpStatus.OK : authResponse.isAuthenticated()
            loginPath == "bearer"
                    ? response.body().role() == existingRole
                    : authResponse.getAuthentication().get().getRoles().contains(existingRole.name())
            reloaded.isPresent()
            reloaded.get().role() == existingRole
        }

        cleanup:
        userRepository.removeById(persisted.id())

        where:
        [existingRole, bound, loginPath] << [
                UserRole.values().toList(),
                [true, false],
                ["bearer", "oidc-callback"]
        ].combinations()
    }
}
