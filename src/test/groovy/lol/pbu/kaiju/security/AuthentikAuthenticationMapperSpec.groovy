package lol.pbu.kaiju.security

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.AuthenticationResponse
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdAuthenticationMapper
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdClaims
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdTokenResponse
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import lol.pbu.kaiju.user.UserRole
import lol.pbu.kaiju.user.UserService
import org.postgresql.util.PSQLException
import org.postgresql.util.ServerErrorMessage
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import org.slf4j.LoggerFactory
import spock.lang.Specification
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@MicronautTest(transactional = true)
class AuthentikAuthenticationMapperSpec extends Specification {

    @Inject
    UserRepository userRepository

    @Inject
    UserService userService

    @Inject
    IdentityProviderRoleMapper identityProviderRoleMapper

    @Inject
    AuthentikAuthenticationMapper mapper

    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"

    private static OpenIdClaims claimsFor(Map args = [:]) {
        String email = args.containsKey("email") ? args.email : "user-${UUID.randomUUID()}@example.com".toString()
        Object emailVerified = args.containsKey("emailVerified") ? args.emailVerified : true
        Object issuer = args.containsKey("issuer") ? args.issuer : TEST_ISSUER
        Object subject = args.containsKey("subject") ? args.subject : "sub-${UUID.randomUUID()}".toString()
        Object groups = args.get("groups")
        return [
                getEmail  : { -> email },
                getIssuer : { -> issuer instanceof String ? issuer : null },
                getSubject: { -> subject instanceof String ? subject : null },
                get       : { String k ->
                    switch (k) {
                        case "email_verified": return emailVerified
                        case "iss": return issuer
                        case "sub": return subject
                        case IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY: return groups
                        default: return null
                    }
                }
        ] as OpenIdClaims
    }

    static <T> T await(Publisher<T> publisher) {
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

    def "should return failure if email is missing from claims"() {
        given: "a fake incoming token with no email"
        OpenIdClaims claims = claimsFor(email: null)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "it refuses to authenticate without an email"
        verifyAll(response) {
            !isAuthenticated()
            getMessage().get() == "No email present in OpenID claims"
        }
    }

    def "should return failure if email is blank in claims"() {
        given: "a fake incoming token with blank email"
        OpenIdClaims claims = claimsFor(email: "   ")
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "it refuses to authenticate with a blank email"
        verifyAll(response) {
            !isAuthenticated()
            getMessage().get() == "No email present in OpenID claims"
        }
    }

    @Unroll
    def "should return failure if email_verified claim is '#verifiedValue'"() {
        given: "an incoming token with unverified or missing email_verified claim"
        OpenIdClaims claims = claimsFor(email: "unverified@example.com", emailVerified: verifiedValue)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "authentication fails with unverified email message"
        verifyAll(response) {
            !isAuthenticated()
            getMessage().get() == "Email is not verified in OpenID claims"
        }

        where:
        verifiedValue << [null, false, "false", "no", 123]
    }

    @Unroll
    def "should return failure when #scenario"() {
        given: "an incoming token missing a valid issuer or subject claim"
        OpenIdClaims claims = claimsFor(email: "invalid-id@example.com", issuer: issuerValue, subject: subjectValue)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        AuthenticationResponse response = await(mapper.createAuthenticationResponse("authentik", token, claims, null))

        then: "authentication fails with expected message"
        verifyAll(response) {
            !isAuthenticated()
            getMessage().isPresent()
            getMessage().get() == expectedMessage
        }

        where:
        scenario           | issuerValue   | subjectValue  || expectedMessage
        "issuer is null"   | null          | "sub-123"     || "Missing or invalid issuer in OpenID claims"
        "issuer is empty"  | ""            | "sub-123"     || "Missing or invalid issuer in OpenID claims"
        "issuer is blank"  | "   "         | "sub-123"     || "Missing or invalid issuer in OpenID claims"
        "issuer too long"  | "a" * 513     | "sub-123"     || "Missing or invalid issuer in OpenID claims"
        "subject is null"  | TEST_ISSUER   | null          || "Missing or invalid subject in OpenID claims"
        "subject is empty" | TEST_ISSUER   | ""            || "Missing or invalid subject in OpenID claims"
        "subject is blank" | TEST_ISSUER   | "   "         || "Missing or invalid subject in OpenID claims"
        "subject too long" | TEST_ISSUER   | "b" * 256     || "Missing or invalid subject in OpenID claims"
    }

    @Unroll
    def "should return failure without leaking PII when provisionOrGetUser throws #scenario"() {
        given: "a mock UserService that throws an exception and a log appender"
        String secretEmail = "secret.user@example.com"
        UserService mockUserService = Mock()
        mockUserService.provisionOrGetUser(_ as String, _ as String, _ as String, _ as UserRole) >> { throw thrownException }
        AuthentikAuthenticationMapper testMapper = new AuthentikAuthenticationMapper(mockUserService, identityProviderRoleMapper)
        OpenIdClaims claims = claimsFor(email: secretEmail)
        Logger logger = (Logger) LoggerFactory.getLogger(AuthentikAuthenticationMapper)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when: "the mapper processes the login"
        AuthenticationResponse response = await(testMapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null))

        then: "authentication fails cleanly without leaking email PII in response or logs"
        verifyAll(response) {
            !isAuthenticated()
            getMessage().isPresent()
            getMessage().get() == expectedMessage
        }
        verifyAll {
            !appender.list.isEmpty()
            appender.list.every { event ->
                !event.formattedMessage.contains(secretEmail) &&
                        (event.throwableProxy == null || !ThrowableProxyUtil.asString(event.throwableProxy).contains(secretEmail))
            }
        }

        cleanup:
        logger.detachAppender(appender)
        appender.stop()

        where:
        scenario                     | thrownException                                                                                                                                                                          || expectedMessage
        "exception with message"     | new HttpStatusException(HttpStatus.UNAUTHORIZED, "User account is deleted")                                                                                                              || "User account is deleted"
        "exception with blank msg"   | new RuntimeException("   ")                                                                                                                                                              || "Authentication failed"
        "exception with null msg"    | new RuntimeException()                                                                                                                                                                   || "Authentication failed"
        "non-http exception w/ PII"  | new RuntimeException("Detail: Key (email)=(secret.user@example.com) already exists.")                                                                                                    || "Authentication failed"
        "PostgreSQL PSQLException"   | new RuntimeException("Wrapped", new PSQLException(new ServerErrorMessage("SERROR\u0000C23505\u0000Mduplicate key value violates unique constraint\u0000DKey (email)=(secret.user@example.com) already exists.\u0000"))) || "Authentication failed"
    }

    def "should lookup existing user and return authentication response with db role and permissions"() {
        given: "a real user saved in the actual PostGIS database"
        String email = "existing-${UUID.randomUUID()}@example.com"
        User existingUser = userRepository.save(new User(null, email, UserRole.GLOBAL_ADMIN, OffsetDateTime.now()))

        and: "an incoming token for that email with verified email"
        OpenIdClaims claims = claimsFor(email: email)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "it logs them in with their actual database role and permissions"
        verifyAll(response) {
            isAuthenticated()
            getAuthentication().get().getName() == existingUser.id().toString()
            getAuthentication().get().getRoles().contains("GLOBAL_ADMIN")
            getAuthentication().get().getRoles().contains("system:admin")
            getAuthentication().get().getAttributes().get("email") == email
        }
    }

    def "should provision new user if they do not exist in the database"() {
        given: "an email that does NOT exist in the database"
        String email = "new-${UUID.randomUUID()}@example.com"
        assert !userRepository.findByEmail(email).isPresent()

        and: "an incoming token for that email with verified email"
        OpenIdClaims claims = claimsFor(email: email)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "the authentication is successful, matches default role, and persists to database"
        def dbUser = userRepository.findByEmail(email).get()
        verifyAll {
            response.isAuthenticated()
            response.getAuthentication().get().getRoles().contains("STANDARD_USER")
            response.getAuthentication().get().getRoles().contains("project:create")
            response.getAuthentication().get().getAttributes().get("email") == email
            dbUser.email() == email
            dbUser.role() == UserRole.STANDARD_USER
            response.getAuthentication().get().getName() == dbUser.id().toString()
        }
    }

    def "should delegate to UserService to provision or get user"() {
        given: "a mock UserService"
        UserService mockUserService = Mock()
        String email = "delegated-${UUID.randomUUID()}@example.com"
        String subject = "sub-${UUID.randomUUID()}"
        User mockUser = new User(UUID.randomUUID(), email, UserRole.STANDARD_USER, OffsetDateTime.now())

        and: "a mapper using the mock UserService"
        AuthentikAuthenticationMapper testMapper = new AuthentikAuthenticationMapper(mockUserService, identityProviderRoleMapper)
        OpenIdClaims claims = claimsFor(email: email, issuer: TEST_ISSUER, subject: subject)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = testMapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "authentication succeeds with user from UserService"
        1 * mockUserService.provisionOrGetUser(TEST_ISSUER, subject, email, UserRole.STANDARD_USER) >> mockUser
        verifyAll(response) {
            isAuthenticated()
            getAuthentication().get().getName() == mockUser.id().toString()
            getAuthentication().get().getRoles().contains("STANDARD_USER")
            getAuthentication().get().getAttributes().get("email") == email
        }
    }

    def "should canonicalize email to lowercase trimmed string"() {
        given: "a mock UserService"
        UserService mockUserService = Mock()
        String rawEmail = "  User.MixEdCase@Example.COM  "
        String canonicalEmail = "user.mixedcase@example.com"
        String subject = "sub-${UUID.randomUUID()}"
        User mockUser = new User(UUID.randomUUID(), canonicalEmail, UserRole.STANDARD_USER, OffsetDateTime.now())

        and: "a mapper using the mock UserService"
        AuthentikAuthenticationMapper testMapper = new AuthentikAuthenticationMapper(mockUserService, identityProviderRoleMapper)
        OpenIdClaims claims = claimsFor(email: rawEmail, issuer: TEST_ISSUER, subject: subject)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = testMapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "provisionOrGetUser is invoked with the canonical lowercase trimmed email"
        1 * mockUserService.provisionOrGetUser(TEST_ISSUER, subject, canonicalEmail, UserRole.STANDARD_USER) >> mockUser
        response.isAuthenticated()
    }

    @Unroll
    def "should provision new user with role '#expectedRole' derived from upstream identity provider group '#groupClaim'"() {
        given: "an unseeded email"
        String email = "provider-role-${UUID.randomUUID()}@example.com"
        assert !userRepository.findByEmail(email).isPresent()

        and: "an incoming token for that email with groups claim"
        OpenIdClaims claims = claimsFor(email: email, groups: groupClaim)
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "authentication succeeds with expected role and permissions"
        def dbUser = userRepository.findByEmail(email).get()
        verifyAll {
            response.isAuthenticated()
            response.getAuthentication().get().getRoles().contains(expectedRole.name())
            dbUser.role() == expectedRole
        }

        where:
        groupClaim                                                              | expectedRole
        ["Kaiju Global Admins"]                                                 | UserRole.GLOBAL_ADMIN
        ["Kaiju Region Directors"]                                              | UserRole.REGION_DIRECTOR
        ["Kaiju Region Agents"]                                                 | UserRole.REGION_AGENT
        ["Kaiju Org Admins"]                                                    | UserRole.STANDARD_USER
        ["Kaiju Standard Users"]                                                | UserRole.STANDARD_USER
        []                                                                      | UserRole.STANDARD_USER
        null                                                                    | UserRole.STANDARD_USER
        ["Kaiju Region Agents", "Kaiju Global Admins"]                          | UserRole.GLOBAL_ADMIN
        ["Kaiju Region Agents", "Kaiju Region Directors"]                       | UserRole.REGION_DIRECTOR
        "Kaiju Global Admins"                                                   | UserRole.GLOBAL_ADMIN
        (["Kaiju Region Directors"] as String[])                                | UserRole.REGION_DIRECTOR
    }

    def "should maintain database role as authoritative when existing user logs in with different identity provider group"() {
        given: "an existing user with REGION_DIRECTOR role in database"
        String email = "existing-director-${UUID.randomUUID()}@example.com"
        userRepository.save(new User(null, email, UserRole.REGION_DIRECTOR, OffsetDateTime.now()))

        and: "an incoming token with different identity provider group"
        OpenIdClaims claims = claimsFor(email: email, groups: ["Kaiju Global Admins"])
        OpenIdTokenResponse token = new OpenIdTokenResponse()

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "authentication succeeds using the authoritative database role"
        verifyAll(response) {
            isAuthenticated()
            getAuthentication().get().getRoles().contains("REGION_DIRECTOR")
            !getAuthentication().get().getRoles().contains("GLOBAL_ADMIN")
        }
    }

    @Unroll
    def "should correctly process openIdToken '#rawIdToken' with email_verified '#verifiedClaim' (extra fields: #hasExtraFields)"() {
        given: "an incoming token response and claims"
        String email = "comb-${UUID.randomUUID()}@example.com"
        OpenIdClaims claims = claimsFor(email: email, emailVerified: verifiedClaim)

        OpenIdTokenResponse token = new OpenIdTokenResponse()
        token.setIdToken(rawIdToken)
        if (hasExtraFields) {
            token.setAccessToken("test-access-token")
            token.setTokenType("Bearer")
            token.setExpiresIn(3600)
            token.setRefreshToken("test-refresh-token")
        }

        when: "the mapper processes the login"
        def publisher = mapper.createAuthenticationResponse("authentik", token, claims, null)
        AuthenticationResponse response = await(publisher)

        then: "authentication succeeds and attributes reflect expected presence"
        verifyAll(response) {
            isAuthenticated()
            getAuthentication().isPresent()
            getAuthentication().get().getAttributes().get("email") == email
            getAuthentication().get().getAttributes().get("email_verified") == true
            if (rawIdToken != null && !rawIdToken.isBlank()) {
                getAuthentication().get().getAttributes().get(OpenIdAuthenticationMapper.OPENID_TOKEN_KEY) == rawIdToken
            } else {
                !getAuthentication().get().getAttributes().containsKey(OpenIdAuthenticationMapper.OPENID_TOKEN_KEY)
            }
        }

        where:
        [rawIdToken, verifiedClaim, hasExtraFields] << [
                ["header.payload.signature", null, "", "   "],
                [true, "true", "TRUE", " true "],
                [true, false]
        ].combinations()
    }
}
