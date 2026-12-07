package lol.pbu.kaiju.security

import com.nimbusds.jwt.JWT
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import io.micronaut.security.token.RolesFinder
import io.micronaut.security.token.config.TokenConfiguration
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.repository.UserRepository
import lol.pbu.kaiju.service.UserService
import spock.lang.Specification
import spock.lang.Unroll

import java.text.ParseException

@MicronautTest(transactional = true)
class KaijuJwtAuthenticationFactorySpec extends Specification {

    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"

    @Inject
    TokenConfiguration tokenConfiguration

    @Inject
    RolesFinder rolesFinder

    @Inject
    UserService userService

    @Inject
    IdentityProviderRoleMapper identityProviderRoleMapper

    @Inject
    UserRepository userRepository

    KaijuJwtAuthenticationFactory factory

    def setup() {
        factory = new KaijuJwtAuthenticationFactory(tokenConfiguration, rolesFinder, userService, identityProviderRoleMapper)
    }

    private static JWT buildToken(Map args = [:]) {
        def builder = new JWTClaimsSet.Builder()
        if (!args.containsKey("omitIssuer")) {
            Object issuerVal = args.containsKey("issuer") ? args.issuer : TEST_ISSUER
            if (issuerVal instanceof CharSequence) {
                builder.issuer(issuerVal.toString())
            } else if (issuerVal != null) {
                builder.claim("iss", issuerVal)
            }
        }
        if (!args.containsKey("omitSubject")) {
            Object subjectVal = args.containsKey("subject") ? args.subject : "sub-${UUID.randomUUID()}".toString()
            if (subjectVal instanceof CharSequence) {
                builder.subject(subjectVal.toString())
            } else if (subjectVal != null) {
                builder.claim("sub", subjectVal)
            }
        }
        if (args.containsKey("email")) {
            builder.claim("email", args.email)
        }
        if (args.containsKey("emailVerified")) {
            builder.claim("email_verified", args.emailVerified)
        }
        if (args.containsKey("groups")) {
            builder.claim("groups", args.groups)
        }
        if (args.containsKey("roles")) {
            builder.claim("roles", args.roles)
        }
        (args.extraClaims as Map<String, Object>)?.each { k, v -> builder.claim(k, v) }
        return new PlainJWT(builder.build())
    }

    def "createAuthentication | should successfully authenticate and map permissions when valid email claim is present"() {
        given: "a JWT containing an email claim"
        String email = "jwt.test.user@kaiju.local"
        JWT token = buildToken(
                subject: "auth-subject-123",
                email: email,
                emailVerified: true,
                extraClaims: [custom_attribute: "custom_val"]
        )

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication and user are present"
        Optional<User> userOpt = userRepository.findByEmail(email)
        verifyAll {
            authOpt.isPresent()
            userOpt.isPresent()
        }
        def auth = authOpt.get()
        def user = userOpt.get()

        and: "the principal name, permissions, and attributes match"
        verifyAll(auth) {
            name == user.id().toString()
            user.role().permissions.every { permission ->
                roles.contains(permission.claim)
            }
            attributes.get("custom_attribute") == "custom_val"
        }
    }

    def "createAuthentication | should provision user with role derived from upstream groups claim"() {
        given: "a JWT containing groups claim for a new user"
        String email = "jwt.admin.new@kaiju.local"
        JWT token = buildToken(
                subject: "admin-subject-789",
                email: email,
                emailVerified: true,
                groups: ["Kaiju Global Admins"]
        )

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication and user are present"
        Optional<User> userOpt = userRepository.findByEmail(email)
        verifyAll {
            authOpt.isPresent()
            userOpt.isPresent()
        }
        def auth = authOpt.get()
        def user = userOpt.get()

        and: "the newly provisioned user in database has GLOBAL_ADMIN role"
        verifyAll {
            user.role() == UserRole.GLOBAL_ADMIN
            auth.roles.contains("GLOBAL_ADMIN")
            auth.roles.contains(Permission.SYSTEM_ADMIN.getClaim())
        }
    }

    def "createAuthentication | should canonicalize email to lowercase and trim whitespace before user lookup"() {
        given: "a JWT containing an uppercase email with whitespace"
        String rawEmail = "  CANONICAL.USER@Kaiju.Local  "
        String expectedEmail = "canonical.user@kaiju.local"
        JWT token = buildToken(email: rawEmail, emailVerified: true)

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication is created under the normalized lowercase email"
        Optional<User> userOpt = userRepository.findByEmail(expectedEmail)
        verifyAll {
            authOpt.isPresent()
            userOpt.isPresent()
        }
        verifyAll(authOpt.get()) {
            name == userOpt.get().id().toString()
        }
    }

    def "createAuthentication | should return empty when email claim is missing"() {
        given: "a JWT with no email claim"
        JWT token = buildToken(subject: "legacy-subject-456", roles: ["STANDARD_USER"])

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication is rejected with empty optional"
        authOpt.isEmpty()
    }

    def "createAuthentication | should return empty when email claim is blank or non-string"() {
        given: "a JWT with a blank email claim"
        JWT token = buildToken(subject: "blank-email-user", email: "   ")

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication is rejected with empty optional"
        authOpt.isEmpty()
    }

    @Unroll
    def "createAuthentication | returns empty when email_verified claim is '#verifiedClaim'"() {
        given: "a JWT with unverified or missing email_verified claim"
        Map tokenArgs = [subject: "unverified-user", email: "unverified@kaiju.local"]
        if (verifiedClaim != "MISSING") {
            tokenArgs.emailVerified = verifiedClaim
        }
        JWT token = buildToken(tokenArgs)

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication is rejected with empty optional"
        authOpt.isEmpty()

        where:
        verifiedClaim << ["MISSING", null, false, "false", "FALSE", "unverified", "no", 0]
    }

    @Unroll
    def "createAuthentication | returns empty when #scenario"() {
        given: "a JWT with a missing, blank, or invalid issuer or subject"
        Map tokenArgs = [email: "missing-identity@kaiju.local", emailVerified: true]
        if (omitIssuer) {
            tokenArgs.omitIssuer = true
        } else {
            tokenArgs.issuer = issuerValue
        }
        if (omitSubject) {
            tokenArgs.omitSubject = true
        } else {
            tokenArgs.subject = subjectValue
        }
        JWT token = buildToken(tokenArgs)

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication is rejected with empty optional"
        authOpt.isEmpty()

        where:
        scenario           | omitIssuer | issuerValue | omitSubject | subjectValue
        "issuer omitted"   | true       | null        | false       | "sub-123"
        "issuer is null"   | false      | null        | false       | "sub-123"
        "issuer is empty"  | false      | ""          | false       | "sub-123"
        "issuer is blank"  | false      | "   "       | false       | "sub-123"
        "issuer too long"  | false      | "a" * 513   | false       | "sub-123"
        "subject omitted"  | false      | TEST_ISSUER | true        | null
        "subject is null"  | false      | TEST_ISSUER | false       | null
        "subject is empty" | false      | TEST_ISSUER | false       | ""
        "subject is blank" | false      | TEST_ISSUER | false       | "   "
        "subject too long" | false      | TEST_ISSUER | false       | "b" * 256
    }

    @Unroll
    def "createAuthentication | accepts string email_verified value '#claimValue' like true with whitespace"() {
        given: "a JWT where email_verified is a string true value"
        String email = "jwt.string.verified@kaiju.local"
        JWT token = buildToken(subject: "string-verified-user", email: email, emailVerified: claimValue)

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "authentication succeeds"
        verifyAll {
            authOpt.isPresent()
            userRepository.findByEmail(email).isPresent()
        }

        where:
        claimValue << ["true", " TRUE "]
    }

    def "createAuthentication | should return empty when database lookup fails gracefully"() {
        given: "a factory with a user service that throws an exception"
        UserService failingUserService = Mock(UserService)
        failingUserService.provisionOrGetUser(_ as String, _ as String, _ as String, _ as UserRole) >> {
            throw new RuntimeException("DB connection error")
        }
        KaijuJwtAuthenticationFactory failingFactory = new KaijuJwtAuthenticationFactory(tokenConfiguration, rolesFinder, failingUserService, identityProviderRoleMapper)

        and: "a JWT with a valid email claim"
        JWT token = buildToken(email: "transient.failure@kaiju.local", emailVerified: true)

        when: "the factory creates authentication"
        def authOpt = failingFactory.createAuthentication(token)

        then: "empty optional is returned without throwing exception"
        authOpt.isEmpty()
    }

    def "createAuthentication | should return empty when claims set is null"() {
        given: "a mock JWT returning null claims set"
        JWT token = Mock(JWT)
        token.getJWTClaimsSet() >> null

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "an empty optional is returned"
        authOpt.isEmpty()
    }

    def "createAuthentication | should return empty when ParseException is thrown"() {
        given: "a mock JWT throwing ParseException"
        JWT token = Mock(JWT)
        token.getJWTClaimsSet() >> { throw new ParseException("Malformed token claims", 0) }

        when: "the factory creates authentication"
        def authOpt = factory.createAuthentication(token)

        then: "an empty optional is returned without raising an uncaught exception"
        authOpt.isEmpty()
    }
}
