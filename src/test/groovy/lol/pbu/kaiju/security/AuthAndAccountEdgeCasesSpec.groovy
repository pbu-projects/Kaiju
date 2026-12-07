package lol.pbu.kaiju.security

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.AuthenticationResponse
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdClaims
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdTokenResponse
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.domain.User
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.model.UserRole
import lol.pbu.kaiju.repository.UserRepository
import lol.pbu.kaiju.service.UserService
import spock.lang.Specification
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset

@MicronautTest(transactional = true)
class AuthAndAccountEdgeCasesSpec extends Specification {

    private static final String TEST_ISSUER = "http://localhost:9000/application/o/kaiju/"

    @Inject
    AuthentikAuthenticationMapper mapper

    @Inject
    UserService userService

    @Inject
    UserRepository userRepository

    private static OpenIdClaims claimsFor(
            String email,
            Object emailVerified,
            Object groups = null,
            String issuer = TEST_ISSUER,
            String subject = "sub-${UUID.randomUUID()}"
    ) {
        return [
                getEmail  : { -> email },
                getIssuer : { -> issuer },
                getSubject: { -> subject },
                get       : { String key ->
                    switch (key) {
                        case "email_verified": return emailVerified
                        case "iss": return issuer
                        case "sub": return subject
                        case IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY: return groups
                        default: return null
                    }
                }
        ] as OpenIdClaims
    }

    @Unroll
    def "login is blocked when email_verified is '#verifiedValue'"() {
        given: "an account login attempt with an unverified or missing email flag"
        String email = "blocked-${UUID.randomUUID()}@kaiju.local"
        OpenIdClaims claims = claimsFor(email, verifiedValue)

        when: "the login mapper checks the token"
        AuthenticationResponse response = AuthentikAuthenticationMapperSpec.await(
                mapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null)
        )

        then: "login fails and no new account is created"
        verifyAll {
            !response.isAuthenticated()
            response.getMessage().isPresent()
            response.getMessage().get() == "Email is not verified in OpenID claims"
            userRepository.findByEmail(email).isEmpty()
        }

        where:
        verifiedValue << [false, "false", null]
    }

    @Unroll
    def "login is blocked when email is missing or blank (#emailValue)"() {
        given: "a login attempt with no usable email address"
        OpenIdClaims claims = claimsFor(emailValue, true)

        when: "the login mapper checks the token"
        AuthenticationResponse response = AuthentikAuthenticationMapperSpec.await(
                mapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null)
        )

        then: "login fails with a missing email error"
        verifyAll(response) {
            !isAuthenticated()
            getMessage().isPresent()
            getMessage().get() == "No email present in OpenID claims"
        }

        where:
        emailValue << [null, "", "   "]
    }

    @Unroll
    def "unknown or empty login groups '#groupClaim' always start as a standard user"() {
        given: "a new user logging in with unknown or empty groups"
        String email = "safe-default-${UUID.randomUUID()}@kaiju.local"
        OpenIdClaims claims = claimsFor(email, true, groupClaim)

        when: "the login mapper creates their session and account"
        AuthenticationResponse response = AuthentikAuthenticationMapperSpec.await(
                mapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null)
        )

        then: "they get standard user access and are never raised to admin or staff roles"
        Optional<User> savedUser = userRepository.findByEmail(email)
        verifyAll {
            response.isAuthenticated()
            response.getAuthentication().isPresent()
            response.getAuthentication().get().getRoles().contains(UserRole.STANDARD_USER.name())
            !response.getAuthentication().get().getRoles().contains(UserRole.GLOBAL_ADMIN.name())
            !response.getAuthentication().get().getRoles().contains(UserRole.REGION_DIRECTOR.name())
            !response.getAuthentication().get().getRoles().contains(UserRole.REGION_AGENT.name())
            !response.getAuthentication().get().getRoles().contains(Permission.SYSTEM_ADMIN.getClaim())
            savedUser.isPresent()
            savedUser.get().role() == UserRole.STANDARD_USER
        }

        where:
        groupClaim << [null, [], ["Unknown Group"], ["Super Admins"], ["Kaiju Org Admins"]]
    }

    def "getUserByEmail finds an account even with uppercase letters and extra spaces"() {
        when: "looking up Victor with uppercase letters and leading and trailing spaces"
        Optional<User> found = userService.getUserByEmail("  Victor.Volunteer1@KAIJU.LOCAL  ")

        then: "his account is returned with its saved lowercase email"
        verifyAll {
            found.isPresent()
            found.get().id() == TestPersonas.VICTOR_VOLUNTEER.id
            found.get().email() == "victor.volunteer1@kaiju.local"
            found.get().role() == TestPersonas.VICTOR_VOLUNTEER.systemRole
        }
    }

    @Unroll
    def "getUserByEmail returns empty without crashing for '#queryEmail'"() {
        when: "looking up a null, blank, or unknown email"
        Optional<User> found = userService.getUserByEmail(queryEmail)

        then: "no account is found and no error is thrown"
        found.isEmpty()

        where:
        queryEmail << [null, "", "   ", "nobody-${UUID.randomUUID()}@kaiju.local"]
    }

    def "provisionOrGetUser cleans email text and keeps an existing user role unchanged"() {
        given: "a brand new user provisioned with mixed-case email and region director role"
        String rawEmail = "  Mixed.Case-${UUID.randomUUID()}@KAIJU.LOCAL  "
        String cleanEmail = rawEmail.toLowerCase(Locale.ROOT).trim()
        String subject = "sub-${UUID.randomUUID()}"
        User created = userService.provisionOrGetUser(TEST_ISSUER, subject, rawEmail, UserRole.REGION_DIRECTOR)

        when: "the same user is looked up again with different role hints"
        User afterGlobalAdminHint = userService.provisionOrGetUser(TEST_ISSUER, subject, "  ${cleanEmail.toUpperCase(Locale.ROOT)} ", UserRole.GLOBAL_ADMIN)
        User afterStandardHint = userService.provisionOrGetUser(TEST_ISSUER, subject, cleanEmail, UserRole.STANDARD_USER)

        then: "the saved email stays clean and the original database role is not overwritten"
        Optional<User> dbUser = userService.getUserByEmail(cleanEmail)
        verifyAll {
            created.email() == cleanEmail
            created.role() == UserRole.REGION_DIRECTOR
            created.issuer() == TEST_ISSUER
            created.subject() == subject
            afterGlobalAdminHint.id() == created.id()
            afterGlobalAdminHint.email() == cleanEmail
            afterGlobalAdminHint.role() == UserRole.REGION_DIRECTOR
            afterStandardHint.id() == created.id()
            afterStandardHint.role() == UserRole.REGION_DIRECTOR
            dbUser.isPresent()
            dbUser.get().id() == created.id()
            dbUser.get().role() == UserRole.REGION_DIRECTOR
        }
    }

    @Unroll
    def "login with #scenario for an already-bound email is rejected without switching identity"() {
        given: "an existing user bound to an issuer and subject"
        String email = "bound-${UUID.randomUUID()}@kaiju.local"
        String originalSubject = "sub-original-${UUID.randomUUID()}"
        User boundUser = userService.provisionOrGetUser(TEST_ISSUER, originalSubject, email, UserRole.STANDARD_USER)

        and: "an attacker claims the same email with a different issuer or subject"
        String attackerIssuer = useOtherIssuer ? "http://other-idp.example.com/" : TEST_ISSUER
        String attackerSubject = useOtherSubject ? "sub-attacker-${UUID.randomUUID()}" : originalSubject
        OpenIdClaims claims = claimsFor(email, true, null, attackerIssuer, attackerSubject)

        when: "provisioning directly via UserService"
        userService.provisionOrGetUser(attackerIssuer, attackerSubject, email, UserRole.STANDARD_USER)

        then: "it is rejected with 401 UNAUTHORIZED"
        HttpStatusException serviceEx = thrown()
        serviceEx.status == HttpStatus.UNAUTHORIZED

        when: "logging in via the OIDC mapper"
        AuthenticationResponse response = AuthentikAuthenticationMapperSpec.await(
                mapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null)
        )

        then: "login fails and the bound user keeps its original identity"
        User reloaded = userRepository.findById(boundUser.id()).get()
        verifyAll {
            !response.isAuthenticated()
            reloaded.issuer() == TEST_ISSUER
            reloaded.subject() == originalSubject
        }

        where:
        scenario                     | useOtherIssuer | useOtherSubject
        "a different subject"        | false          | true
        "a different issuer"         | true           | false
        "different issuer and sub"   | true           | true
    }

    def "same issuer and subject logging in with a new verified email updates email and keeps same user id"() {
        given: "an existing bound user"
        String originalEmail = "before-sync-${UUID.randomUUID()}@kaiju.local"
        String subject = "sub-sync-${UUID.randomUUID()}"
        User original = userService.provisionOrGetUser(TEST_ISSUER, subject, originalEmail, UserRole.REGION_AGENT)

        when: "the same issuer and subject logs in via OIDC with a new verified email"
        String newEmail = "after-sync-${UUID.randomUUID()}@kaiju.local"
        OpenIdClaims claims = claimsFor("  ${newEmail.toUpperCase(Locale.ROOT)}  ", true, null, TEST_ISSUER, subject)
        AuthenticationResponse response = AuthentikAuthenticationMapperSpec.await(
                mapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null)
        )

        then: "login succeeds with the exact same user ID and updated email in DB"
        Optional<User> byOldEmail = userRepository.findByEmail(originalEmail)
        Optional<User> byNewEmail = userRepository.findByEmail(newEmail)
        verifyAll {
            response.isAuthenticated()
            response.getAuthentication().get().getName() == original.id().toString()
            response.getAuthentication().get().getAttributes().get("email") == newEmail
            byOldEmail.isEmpty()
            byNewEmail.isPresent()
            byNewEmail.get().id() == original.id()
            byNewEmail.get().email() == newEmail
            byNewEmail.get().role() == UserRole.REGION_AGENT
            byNewEmail.get().issuer() == TEST_ISSUER
            byNewEmail.get().subject() == subject
        }
    }

    @Unroll
    def "soft-deleted user login is rejected instead of creating a new user when matching by #matchMode"() {
        given: "a bound user who was soft-deleted"
        String email = "deleted-oidc-${UUID.randomUUID()}@kaiju.local"
        String subject = "sub-deleted-${UUID.randomUUID()}"
        User deletedUser = userRepository.save(
                new User(null, email, UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC), TEST_ISSUER, subject, OffsetDateTime.now(ZoneOffset.UTC))
        )
        long activeCountBefore = userRepository.countByDeletedAtIsNull()

        and: "an OIDC login attempt matching the deleted user's identity or email"
        String loginSubject = sameIdentity ? subject : "sub-new-${UUID.randomUUID()}"
        String loginEmail = sameEmail ? email : "renamed-${UUID.randomUUID()}@kaiju.local"
        OpenIdClaims claims = claimsFor(loginEmail, true, null, TEST_ISSUER, loginSubject)

        when: "calling provisionOrGetUser"
        userService.provisionOrGetUser(TEST_ISSUER, loginSubject, loginEmail, UserRole.STANDARD_USER)

        then: "service rejects with 401 UNAUTHORIZED"
        HttpStatusException serviceEx = thrown()
        serviceEx.status == HttpStatus.UNAUTHORIZED

        when: "logging in through the OIDC mapper"
        AuthenticationResponse response = AuthentikAuthenticationMapperSpec.await(
                mapper.createAuthenticationResponse("authentik", new OpenIdTokenResponse(), claims, null)
        )

        then: "login fails and no replacement user row is created"
        verifyAll {
            !response.isAuthenticated()
            userRepository.countByDeletedAtIsNull() == activeCountBefore
            userRepository.findById(deletedUser.id()).get().isDeleted()
        }

        where:
        matchMode                       | sameIdentity | sameEmail
        "same issuer and subject"       | true         | false
        "same email with new subject"   | false        | true
        "same identity and same email"  | true         | true
    }
}
