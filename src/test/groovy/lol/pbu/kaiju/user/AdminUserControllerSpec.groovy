package lol.pbu.kaiju.user

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import spock.lang.Unroll

import java.util.UUID

@MicronautTest(transactional = false)
class AdminUserControllerSpec extends BaseControllerSpec {

    @Inject
    UserRepository userRepository

    @Unroll
    def "updateUserRole allows global admin to set user role to #targetRole"() {
        given: "an existing user starting in a different role"
        UserRole initialRole = targetRole == UserRole.STANDARD_USER ? UserRole.REGION_AGENT : UserRole.STANDARD_USER
        User user = dataBuilder.user().withRole(initialRole).persist()

        when: "Sarah Admin updates the user's role via HTTP PUT"
        def response = client.exchange(
                asGlobalAdmin(
                        HttpRequest.PUT("/admin/users/${user.id()}/role", new UpdateUserRoleRequest(targetRole)),
                        TestPersonas.SARAH_ADMIN
                ),
                User
        )
        User result = response.body()

        then: "200 OK is returned and the persisted role matches"
        def persisted = userRepository.findById(user.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            result.role() == targetRole
            persisted != null
            persisted.role() == targetRole
        }

        where:
        targetRole << UserRole.values().toList()
    }

    def "updateUserRole throws 404 when user does not exist"() {
        given: "a UUID that does not correspond to any user"
        UUID nonExistentId = UUID.randomUUID()

        when: "an admin attempts to update a role for an unknown user via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/admin/users/${nonExistentId}/role", new UpdateUserRoleRequest(UserRole.GLOBAL_ADMIN))), User)

        then: "a 404 Not Found is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    @Unroll
    def "updateUserRole returns 403 FORBIDDEN when #callerRole attempts to assign #targetRole"() {
        given: "a non-admin caller and an existing target user"
        User caller = dataBuilder.user().withRole(callerRole).persist()
        User target = dataBuilder.user().asStandardUser().persist()

        when: "the non-admin caller calls PUT /admin/users/{id}/role"
        client.exchange(
                authenticated(
                        HttpRequest.PUT("/admin/users/${target.id()}/role", new UpdateUserRoleRequest(targetRole)),
                        caller.id().toString(),
                        [callerRole.name()]
                ),
                User
        )

        then: "403 Forbidden is thrown and the target role stays unchanged"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            userRepository.findById(target.id()).orElseThrow().role() == UserRole.STANDARD_USER
        }

        where:
        [callerRole, targetRole] << [
                [UserRole.STANDARD_USER, UserRole.REGION_AGENT, UserRole.REGION_DIRECTOR],
                UserRole.values().toList()
        ].combinations()
    }

    def "updateUserRole throws 401 UNAUTHORIZED for unauthenticated caller"() {
        when: "an unauthenticated caller attempts to update a role"
        client.exchange(HttpRequest.PUT("/admin/users/${UUID.randomUUID()}/role", new UpdateUserRoleRequest(UserRole.REGION_AGENT)), User)

        then: "a 401 UNAUTHORIZED is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }
}
