package lol.pbu.kaiju.user

import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Sort
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import net.datafaker.Faker
import spock.lang.Shared
import spock.lang.Unroll

import java.security.Principal
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.UUID

@MicronautTest(transactional = false)
class UserControllerSpec extends BaseControllerSpec {

    @Inject
    UserRepository userRepository

    @Inject
    UserController userController

    @Shared
    Faker faker = new Faker()

    private User createDbUser(String email, UserRole role) {
        return dataBuilder.user().withEmail(email).withRole(role).persist()
    }

    private User createBoundUser(String email, UserRole role = UserRole.STANDARD_USER, String subject = "sub-${UUID.randomUUID()}") {
        return dataBuilder.user()
                .withEmail(email)
                .withRole(role)
                .withIdentity(TEST_ISSUER, subject)
                .persist()
    }

    private HttpRequest<?> jwtGet(String path, String issuer, String subject, String email) {
        String token = tokenGenerator.generateToken([
                iss           : issuer,
                sub           : subject,
                aud           : TEST_AUDIENCE,
                email         : email,
                email_verified: true
        ]).orElseThrow()
        return HttpRequest.GET(path).bearerAuth(token)
    }

    private static final Map<String, String> USER_ROW_COUNT_QUERIES = [
            organization_users: "SELECT COUNT(*) FROM organization_users WHERE user_id = ?",
            region_users      : "SELECT COUNT(*) FROM region_users WHERE user_id = ?",
            project_users     : "SELECT COUNT(*) FROM project_users WHERE user_id = ?",
            saved_projects    : "SELECT COUNT(*) FROM saved_projects WHERE user_id = ?"
    ]

    private int countRowsForUser(String tableName, UUID userId) {
        String sql = USER_ROW_COUNT_QUERIES[tableName]
        if (sql == null) {
            throw new IllegalArgumentException("Unsupported table: ${tableName}")
        }
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, userId)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0
            }
        }
    }

    private String findShiftSignupStatus(UUID shiftId, UUID userId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement("SELECT status FROM shift_signups WHERE shift_id = ? AND user_id = ?")) {
            stmt.setObject(1, shiftId)
            stmt.setObject(2, userId)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("status") : null
            }
        }
    }

    /********** CREATE Tests **********/

    def "CREATE | should successfully save a valid user with default role via HTTP POST"() {
        given: "a create user request without role specified"
        String email = "test-user-${faker.number().digits(6)}@example.com"
        def request = new CreateUserRequest(email, null)

        when: "the user is added via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/users", request)), User)
        User saved = track(response.body())

        then: "the user is persisted with 200 OK and default STANDARD_USER role"
        verifyAll {
            response.status == HttpStatus.OK
            saved.id() != null
            saved.email() == email
            saved.role() == UserRole.STANDARD_USER
        }

        and: "it can be retrieved from the database"
        def result = userRepository.findById(saved.id()).orElse(null)
        verifyAll(result) {
            it != null
            it.id() == saved.id()
            it.email() == saved.email()
            it.role() == saved.role()
        }
    }

    @Unroll
    def "CREATE | should fail to save user with invalid data: #testCase"(String testCase, Map payload) {
        when: "an attempt is made to add a user with invalid data via HTTP POST"
        client.exchange(asGlobalAdmin(HttpRequest.POST("/users", payload)), User)

        then: "a 400 Bad Request is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST

        where:
        testCase                | payload
        "Null Email"            | [email: null]
        "Blank Email"           | [email: "   "]
        "Invalid Email Format"  | [email: "invalid-email"]
        "Email Too Long"        | [email: "A" * 256 + "@example.com"]
    }

    def "CREATE | should reject unauthenticated POST /users with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to create a user"
        client.exchange(HttpRequest.POST("/users", new CreateUserRequest("unauth@example.com", null)), User)

        then: "a 401 UNAUTHORIZED status is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    /********** AUTHORIZATION / ROLE ESCALATION Tests **********/

    @Unroll
    def "CREATE | global admin can create user with requested role #requestedRole"() {
        given: "a create user request for #requestedRole"
        String roleTag = (requestedRole?.name() ?: "default").toLowerCase(Locale.ROOT)
        String email = "j1-admin-${roleTag}-${faker.number().digits(6)}@example.com"
        def request = new CreateUserRequest(email, requestedRole)
        UserRole expectedRole = requestedRole ?: UserRole.STANDARD_USER

        when: "Sarah Admin creates the user via HTTP POST"
        def response = client.exchange(asGlobalAdmin(HttpRequest.POST("/users", request), TestPersonas.SARAH_ADMIN), User)
        User saved = track(response.body())

        then: "200 OK is returned and the persisted role matches"
        def persisted = userRepository.findById(saved.id()).orElse(null)
        verifyAll {
            response.status == HttpStatus.OK
            saved.email() == email
            saved.role() == expectedRole
            persisted != null
            persisted.role() == expectedRole
        }

        where:
        requestedRole << [
                null,
                UserRole.STANDARD_USER,
                UserRole.REGION_AGENT,
                UserRole.REGION_DIRECTOR,
                UserRole.GLOBAL_ADMIN
        ]
    }

    @Unroll
    def "AUTHORIZATION | #callerRole gets 403 FORBIDDEN when creating user with #targetRole"() {
        given: "a non-admin caller and a create user request"
        def caller = createDbUser("j1-caller-${callerRole.name().toLowerCase(Locale.ROOT)}-${faker.number().digits(6)}@example.com", callerRole)
        String targetEmail = "j1-blocked-${faker.number().digits(6)}@example.com"
        def request = new CreateUserRequest(targetEmail, targetRole)

        when: "the non-admin caller calls POST /users"
        client.exchange(
                authenticated(HttpRequest.POST("/users", request), caller.id().toString(), [callerRole.name()]),
                User
        )

        then: "403 Forbidden is returned and no user is saved"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            userRepository.findByEmail(targetEmail).isEmpty()
        }

        where:
        [callerRole, targetRole] << [
                [UserRole.STANDARD_USER, UserRole.REGION_AGENT, UserRole.REGION_DIRECTOR],
                UserRole.values().toList()
        ].combinations()
    }

    /********** READ Tests **********/

    def "READ | should retrieve an existing user by ID when requested by self"() {
        given: "an existing user"
        def user = createDbUser("read-self-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)

        when: "the user is requested by its ID via HTTP GET"
        def response = client.exchange(authenticated(HttpRequest.GET("/users/${user.id()}"), user.id().toString(), ["STANDARD_USER"]), User)

        then: "200 OK is returned with the correct user"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == user.id()
            body().email() == user.email()
        }
    }

    def "READ | should allow admin to view any user profile"() {
        given: "a standard user and an admin"
        def user = createDbUser("view-target-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        def admin = createDbUser("view-admin-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)

        when: "the admin views the user profile via HTTP GET"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/users/${user.id()}"), admin.id().toString()), User)

        then: "200 OK is returned with the target user"
        verifyAll(response) {
            status == HttpStatus.OK
            body().id() == user.id()
        }
    }

    def "READ | IDOR | should throw 403 when user attempts to view another user's profile"() {
        given: "two standard users"
        def userA = createDbUser("user-a-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        def userB = createDbUser("user-b-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)

        when: "user A attempts to view user B's profile via HTTP GET"
        client.exchange(authenticated(HttpRequest.GET("/users/${userB.id()}"), userA.id().toString(), ["STANDARD_USER"]), User)

        then: "a 403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "READ | should return 404 for a non-existent user ID"() {
        given: "an admin caller and a non-existent UUID"
        def admin = createDbUser("admin-404-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)
        def nonExistentId = UUID.randomUUID()

        when: "a non-existent user is requested via HTTP GET"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/users/${nonExistentId}"), admin.id().toString()), User)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** UPDATE Tests **********/

    def "UPDATE | user manager updates an unbound user email while retaining role"() {
        given: "an admin user manager and an unbound standard user"
        def admin = createDbUser("admin-mgr-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)
        def user = createDbUser("update-unbound-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        String newEmail = "updated-${faker.number().digits(5)}@example.com"
        def request = new UpdateUserRequest(newEmail)

        when: "the user manager updates the unbound user via HTTP PUT"
        def response = client.exchange(asGlobalAdmin(HttpRequest.PUT("/users/${user.id()}", request), admin.id().toString()), User)
        User updated = response.body()

        then: "the returned user contains updated email and retains original role"
        verifyAll {
            response.status == HttpStatus.OK
            updated.id() == user.id()
            updated.email() == newEmail
            updated.role() == UserRole.STANDARD_USER
        }

        and: "the database reflects the update"
        def result = userRepository.findById(user.id()).orElse(null)
        verifyAll(result) {
            it != null
            email() == newEmail
            role() == UserRole.STANDARD_USER
        }
    }

    def "UPDATE | returns 409 Conflict when user manager tries to change email of an IdP-bound user"() {
        given: "an admin user manager and an IdP-bound standard user"
        def admin = createDbUser("admin-idp-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)
        def boundUser = createBoundUser("idp-bound-${faker.number().digits(5)}@example.com")
        def request = new UpdateUserRequest("claimed-${faker.number().digits(5)}@example.com")

        when: "the user manager attempts to change the bound user's email via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/users/${boundUser.id()}", request), admin.id().toString()), User)

        then: "a 409 Conflict is returned and email stays unchanged"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.CONFLICT
            userRepository.findById(boundUser.id()).get().email() == boundUser.email()
        }
    }

    @Unroll
    def "UPDATE | returns 403 Forbidden when standard user attempts to update #scenario"() {
        given: "a caller and target standard user"
        def caller = createDbUser("caller-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        def target = selfUpdate ? caller : createDbUser("victim-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        def request = new UpdateUserRequest("hacked-${faker.number().digits(5)}@example.com")

        when: "the standard user attempts HTTP PUT /users/{id}"
        client.exchange(authenticated(HttpRequest.PUT("/users/${target.id()}", request), caller.id().toString(), ["STANDARD_USER"]), User)

        then: "a 403 Forbidden is returned and target email stays unchanged"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.FORBIDDEN
            userRepository.findById(target.id()).get().email() == target.email()
        }

        where:
        scenario            | selfUpdate
        "their own profile" | true
        "another user"      | false
    }

    def "UPDATE | should fail to update a non-existent user when called by admin"() {
        given: "an admin and a random non-existent ID"
        def admin = createDbUser("admin-upd-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)
        def nonExistentId = UUID.randomUUID()
        def request = new UpdateUserRequest("notfound-${faker.number().digits(5)}@example.com")

        when: "an update is attempted via HTTP PUT"
        client.exchange(asGlobalAdmin(HttpRequest.PUT("/users/${nonExistentId}", request), admin.id().toString()), User)

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** DELETE Tests **********/

    def "DELETE | should soft-delete an existing user when requested by self and return 404 on GET"() {
        given: "an admin checker and a user deleting their own account"
        def admin = createDbUser("del-admin-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)
        def user = createDbUser("del-self-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)

        when: "the user deletes themselves via HTTP DELETE"
        def response = client.exchange(authenticated(HttpRequest.DELETE("/users/${user.id()}"), user.id().toString(), ["STANDARD_USER"]))

        then: "the response is 200 OK and user is marked deleted in the database"
        verifyAll {
            response.status == HttpStatus.OK
            userRepository.findById(user.id()).isPresent()
            userRepository.findById(user.id()).get().isDeleted()
        }

        when: "requesting the deleted user via GET /users/{id}"
        client.exchange(asGlobalAdmin(HttpRequest.GET("/users/${user.id()}"), admin.id().toString()), User)

        then: "404 NOT FOUND is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    def "DELETE | soft-deletes user, cleans up memberships and shift signups, and rejects live JWT login"() {
        given: "an IdP-bound user with org, region, and project memberships plus an active shift signup"
        String email = "del-cleanup-${faker.number().digits(5)}@example.com"
        String subject = "sub-cleanup-${UUID.randomUUID()}"
        def user = createBoundUser(email, UserRole.STANDARD_USER, subject)

        def region = dataBuilder.region().withName("Cleanup Reg ${UUID.randomUUID()}").persist()
        def org = dataBuilder.organization().withName("Cleanup Org ${UUID.randomUUID()}").asPublic().verified().persist()
        def project = dataBuilder.project().forOrg(org).withTitle("Cleanup Proj").withDescription("Desc").withType(ProjectType.STANDARD).withStatus(ProjectStatus.ACTIVE).persist()
        def shift = dataBuilder.shift().forProject(project).persist()

        dataBuilder.organizationUser().asOrgMember(user, org).persist()
        dataBuilder.regionUser().asRegionAgent(user, region).persist()
        dataBuilder.addShiftSignup(shift, user, "REGISTERED")
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("INSERT INTO project_users (user_id, project_id, role) VALUES (?, ?, 'PROJECT_SPONSOR')")) {
            ps.setObject(1, user.id())
            ps.setObject(2, project.id())
            ps.executeUpdate()
        }
        try (Connection conn = rawDataSource.connection;
             PreparedStatement ps = conn.prepareStatement("INSERT INTO saved_projects (user_id, project_id) VALUES (?, ?)")) {
            ps.setObject(1, user.id())
            ps.setObject(2, project.id())
            ps.executeUpdate()
        }
        assert countRowsForUser("saved_projects", user.id()) == 1

        when: "the user is deleted via HTTP DELETE"
        def deleteResp = client.exchange(
                asGlobalAdmin(HttpRequest.DELETE("/users/${user.id()}"), createDbUser("del-actor-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN).id().toString())
        )

        then: "all memberships and saved projects are deleted, active shift signup is cancelled, and user is soft-deleted"
        verifyAll {
            deleteResp.status == HttpStatus.OK
            userRepository.findById(user.id()).get().isDeleted()
            countRowsForUser("organization_users", user.id()) == 0
            countRowsForUser("region_users", user.id()) == 0
            countRowsForUser("project_users", user.id()) == 0
            countRowsForUser("saved_projects", user.id()) == 0
            findShiftSignupStatus(shift.id(), user.id()) == "CANCELLED"
        }

        when: "the deleted user attempts to call GET /users/me with a valid signed JWT"
        long totalCountAfterDelete = userRepository.count()
        long activeCountAfterDelete = userRepository.countByDeletedAtIsNull()
        client.exchange(jwtGet("/users/me", TEST_ISSUER, subject, email), User)

        then: "access is rejected with 401 Unauthorized and no new user row is resurrected"
        def e = thrown(HttpClientResponseException)
        verifyAll {
            e.status == HttpStatus.UNAUTHORIZED
            userRepository.count() == totalCountAfterDelete
            userRepository.countByDeletedAtIsNull() == activeCountAfterDelete
            userRepository.findByEmail(email).get().id() == user.id()
        }
    }

    def "DELETE | IDOR | should throw 403 Forbidden when standard user attempts to delete another user"() {
        given: "a victim and an attacker"
        def victim = createDbUser("victim-del-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        def attacker = createDbUser("attacker-del-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)

        when: "the attacker attempts to delete the victim via HTTP DELETE"
        client.exchange(authenticated(HttpRequest.DELETE("/users/${victim.id()}"), attacker.id().toString(), ["STANDARD_USER"]))

        then: "a 403 Forbidden is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    def "DELETE | should fail to delete a non-existent user when called by admin"() {
        given: "an admin and a random non-existent ID"
        def admin = createDbUser("admin-del-ne-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)
        def nonExistentId = UUID.randomUUID()

        when: "a delete is attempted via HTTP DELETE"
        client.exchange(asGlobalAdmin(HttpRequest.DELETE("/users/${nonExistentId}"), admin.id().toString()))

        then: "a 404 NOT FOUND status is thrown"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    /********** Identity Binding & Email Sync JWT Tests **********/

    @Unroll
    def "AUTH | rejects JWT with #scenario for an already-bound email with 401 Unauthorized"() {
        given: "an existing user bound to a trusted issuer and subject"
        String email = "jwt-bound-${faker.number().digits(5)}@example.com"
        String originalSubject = "sub-orig-${UUID.randomUUID()}"
        createBoundUser(email, UserRole.STANDARD_USER, originalSubject)

        and: "a signed JWT claiming that email with a mismatched issuer or subject"
        String claimIssuer = altIssuer ? "http://other-idp.example.com/" : TEST_ISSUER
        String claimSubject = altSubject ? "sub-evil-${UUID.randomUUID()}" : originalSubject

        when: "calling GET /users/me"
        client.exchange(jwtGet("/users/me", claimIssuer, claimSubject, email), User)

        then: "401 Unauthorized is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED

        where:
        scenario              | altIssuer | altSubject
        "a different subject" | false     | true
        "a different issuer"  | true      | false
    }

    def "AUTH | syncs verified email on JWT login for matching issuer and subject while keeping same user ID"() {
        given: "an existing user bound to issuer and subject"
        String oldEmail = "jwt-old-${faker.number().digits(5)}@example.com"
        String newEmail = "jwt-new-${faker.number().digits(5)}@example.com"
        String subject = "sub-sync-${UUID.randomUUID()}"
        User boundUser = createBoundUser(oldEmail, UserRole.STANDARD_USER, subject)

        when: "the user calls GET /users/me with the same issuer and subject and a new verified email"
        def response = client.exchange(jwtGet("/users/me", TEST_ISSUER, subject, newEmail), User)

        then: "200 OK is returned with the same user ID and updated email"
        verifyAll {
            response.status == HttpStatus.OK
            response.body().id() == boundUser.id()
            response.body().email() == newEmail
            userRepository.findById(boundUser.id()).get().email() == newEmail
        }
    }

    /********** LIST Tests **********/

    def "LIST | should retrieve users with pagination when called by admin"() {
        given: "an admin user in the system"
        def admin = createDbUser("admin-list-${faker.number().digits(5)}@example.com", UserRole.GLOBAL_ADMIN)

        when: "requesting users via HTTP GET with admin credentials"
        def response = client.exchange(asGlobalAdmin(HttpRequest.GET("/users?size=5"), admin.id().toString()), Map)

        then: "the response is 200 OK with paginated content"
        Map body = response.body()
        verifyAll {
            response.status == HttpStatus.OK
            body.content instanceof List
            body.content.size() >= 1
        }
    }

    def "LIST | should reject unauthenticated GET /users with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller attempts to list users"
        client.exchange(HttpRequest.GET("/users"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "LIST | should fully drain all users sequentially using cursors"() {
        setup:
        (1..2).each {
            createDbUser("drain-${it}-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)
        }
        Set<User> allUsers = new LinkedHashSet<>()
        int pageSize = 5
        def pageable = CursoredPageable.from(pageSize, Sort.of(Sort.Order.asc("email")))

        when: "iterating through pages until no more data remains"
        while (pageable != null) {
            CursoredPage<User> page = userController.getUsers(pageable)
            allUsers.addAll(page.content)
            pageable = page.hasNext() ? page.nextPageable() : null
        }

        then: "the collected set contains all active users from the database"
        def totalCount = userRepository.countByDeletedAtIsNull()
        verifyAll {
            allUsers.size() == totalCount
            allUsers.size() >= 2
        }
    }

    def "LIST | should reject standard user GET /users with 403 FORBIDDEN"() {
        given: "a standard authenticated user"
        def user = createDbUser("std-list-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)

        when: "attempting to list users with standard role"
        client.exchange(authenticated(HttpRequest.GET("/users"), user.id().toString(), ["STANDARD_USER"]))

        then: "a 403 FORBIDDEN response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.FORBIDDEN
    }

    /********** ME Endpoint Tests **********/

    def "ME | should return the authenticated caller's profile via GET /users/me"() {
        given: "an existing user in the database"
        def user = createDbUser("me-${faker.number().digits(5)}@example.com", UserRole.STANDARD_USER)

        when: "the user requests their own profile via GET /users/me"
        def response = client.exchange(authenticated(HttpRequest.GET("/users/me"), user.id().toString(), ["STANDARD_USER"]), User)

        then: "the response status is 200 OK and matches the caller"
        verifyAll(response) {
            status == HttpStatus.OK
            body() != null
            body().id() == user.id()
            body().email() == user.email()
            body().role() == UserRole.STANDARD_USER
        }
    }

    def "ME | should reject unauthenticated GET /users/me with 401 UNAUTHORIZED"() {
        when: "an unauthenticated caller requests /users/me"
        client.exchange(HttpRequest.GET("/users/me"))

        then: "a 401 UNAUTHORIZED response is returned"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.UNAUTHORIZED
    }

    def "ME | should throw 404 NOT_FOUND when principal ID is not in repository"() {
        given: "a random user ID not present in the database"
        UUID missingUserId = UUID.randomUUID()
        Principal principal = () -> missingUserId.toString()

        when: "calling getCurrentUser directly"
        userController.getCurrentUser(principal)

        then: "an HttpStatusException with 404 NOT_FOUND is thrown"
        def e = thrown(HttpStatusException)
        e.status == HttpStatus.NOT_FOUND
    }
}
