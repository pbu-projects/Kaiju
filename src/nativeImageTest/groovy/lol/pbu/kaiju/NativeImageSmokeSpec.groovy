package lol.pbu.kaiju

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetupTest
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import jakarta.mail.Address
import jakarta.mail.BodyPart
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Matcher

class NativeImageSmokeSpec extends Specification {

    private static final String JWT_ISSUER = "http://localhost:9000/application/o/kaiju/"
    private static final String JWT_AUDIENCE = "kaiju-client"
    private static final String JWT_SECRET = "pleaseChangeThisSecretForANewOne32Bits"
    private static final String WRONG_JWT_SECRET = "wrongSecretKeyThatIsLongEnoughForHmac256!"
    private static final String CONTENT_TYPE_HEADER = "Content-Type"
    private static final String APPLICATION_JSON = "application/json"
    private static final String AUTHORIZATION_HEADER = "Authorization"
    private static final String BEARER_PREFIX = "Bearer "
    private static final String MANAGE_TOKEN_HEADER = "X-Signup-Management-Token"
    private static final String MANAGE_PATH_MARKER = "/signups/manage?token="
    private static final String EMAIL_DOMAIN = "@native-smoke.test"
    private static final String TEST_REGION_WKT = "POLYGON((-105.2 39.6, -104.8 39.6, -104.8 39.9, -105.2 39.9, -105.2 39.6))"
    private static final String TEST_POINT_WKT = "POINT(-104.9903 39.7392)"
    private static final String STATUS_VERIFIED = "VERIFIED"
    private static final String ROLE_GLOBAL_ADMIN = "GLOBAL_ADMIN"
    private static final String ROLE_STANDARD_USER = "STANDARD_USER"
    private static final String PROJECT_ACTIVE = "ACTIVE"
    private static final String SUBJECT_BOOKING_CONFIRMED = "Booking confirmed: "
    private static final String SUBJECT_ORGANIZER_ALERT = "New volunteer signup: "
    private static final String PROJECTS_PATH = "/projects"
    private static final String ESCAPED_AMP = "&amp;"
    private static final String HTTP_POST = "POST"
    private static final String HTTP_PUT = "PUT"
    private static final String RATE_LIMIT_MAX = "100"
    private static final String SMTP_USERNAME = "kaiju-smoke"
    private static final String SMTP_PASSWORD = "smoke-smtp-password"
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5)
    private static final JsonMapper JSON_MAPPER = JsonMapper.createDefault()

    @Shared
    PostgreSQLContainer<?> postgres

    @Shared
    GreenMail greenMail

    @Shared
    Process nativeProcess

    @Shared
    Path logFile

    @Shared
    int serverPort

    @Shared
    HttpClient httpClient

    def setupSpec() {
        try {
            String binaryPath = System.getProperty("kaiju.native.binary")
            assert binaryPath: "System property 'kaiju.native.binary' must be set"
            File binaryFile = Path.of(binaryPath).toFile()
            assert binaryFile.exists() && binaryFile.canExecute(): "Native binary not found or not executable: ${binaryPath}"

            postgres = new PostgreSQLContainer<>(
                    DockerImageName.parse("postgis/postgis:15-3.5").asCompatibleSubstituteFor("postgres")
            )
            postgres.start()

            greenMail = new GreenMail(ServerSetupTest.SMTP.dynamicPort())
            greenMail.setUser("kaiju-smoke@volunteer.monster", SMTP_USERNAME, SMTP_PASSWORD)
            greenMail.start()

            serverPort = findFreePort()
            logFile = Files.createTempFile("kaiju-native-", ".log")

            ProcessBuilder processBuilder = new ProcessBuilder(binaryPath)
            processBuilder.redirectErrorStream(true)
            processBuilder.redirectOutput(logFile.toFile())
            processBuilder.environment().putAll([
                    MICRONAUT_SERVER_PORT                                    : serverPort.toString(),
                    DATASOURCES_DEFAULT_URL                                  : postgres.jdbcUrl,
                    DATASOURCES_DEFAULT_USERNAME                             : postgres.username,
                    DATASOURCES_DEFAULT_PASSWORD                             : postgres.password,
                    MICRONAUT_SECURITY_OAUTH2_ENABLED                        : "false",
                    OAUTH_ISSUER                                             : JWT_ISSUER,
                    MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_SECRET_GENERATOR_SECRET: JWT_SECRET,
                    KAIJU_NOTIFICATIONS_ENABLED                              : "true",
                    KAIJU_NOTIFICATIONS_FROM_ADDRESS                         : "noreply@volunteer.monster",
                    KAIJU_NOTIFICATIONS_FROM_NAME                            : "Volunteer Monster",
                    KAIJU_NOTIFICATIONS_PUBLIC_BASE_URL                      : baseUrl(),
                    KAIJU_NOTIFICATIONS_SMTP_HOST                            : "127.0.0.1",
                    KAIJU_NOTIFICATIONS_SMTP_PORT                            : greenMail.smtp.port.toString(),
                    KAIJU_NOTIFICATIONS_SMTP_AUTH                            : "true",
                    KAIJU_NOTIFICATIONS_SMTP_USERNAME                        : SMTP_USERNAME,
                    KAIJU_NOTIFICATIONS_SMTP_PASSWORD                        : SMTP_PASSWORD,
                    KAIJU_NOTIFICATIONS_SMTP_STARTTLS                        : "false",
                    KAIJU_NOTIFICATIONS_REMINDER_POLL_INTERVAL               : "1s",
                    KAIJU_NOTIFICATIONS_RETRY_POLL_INTERVAL                  : "2s",
                    KAIJU_SIGNUP_RATE_LIMIT_BOOKING_MAX_REQUESTS             : RATE_LIMIT_MAX,
                    KAIJU_SIGNUP_RATE_LIMIT_MANAGE_MAX_REQUESTS              : RATE_LIMIT_MAX,
                    KAIJU_SIGNUP_RATE_LIMIT_RESEND_MAX_REQUESTS              : RATE_LIMIT_MAX
            ])

            nativeProcess = processBuilder.start()
            httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .build()

            waitForReady()
        } catch (Throwable t) {
            stopResources()
            throw t
        }
    }

    def cleanupSpec() {
        stopResources()
    }

    private void stopResources() {
        if (nativeProcess != null) {
            try {
                nativeProcess.destroy()
                if (!nativeProcess.waitFor(5, TimeUnit.SECONDS)) {
                    nativeProcess.destroyForcibly()
                }
            } catch (Exception ignored) {
                // Best effort process cleanup
            }
        }
        if (greenMail != null) {
            try {
                greenMail.stop()
            } catch (Exception ignored) {
                // Best effort SMTP server cleanup
            }
        }
        if (postgres != null) {
            try {
                postgres.stop()
            } catch (Exception ignored) {
                // Best effort database container cleanup
            }
        }
        if (logFile != null) {
            try {
                Files.deleteIfExists(logFile)
            } catch (Exception ignored) {
                // Best effort log cleanup
            }
        }
    }

    def "GET /projects returns 200 and non-empty JSON"() {
        when: "requesting the public projects listing"
        HttpResponse<String> response = get(PROJECTS_PATH)

        then: "the native server responds with JSON"
        verifyAll(response) {
            statusCode() == 200
            headers().firstValue(CONTENT_TYPE_HEADER).orElse("").contains(APPLICATION_JSON)
            !body().isBlank()
            body().trim().startsWith("[") || body().trim().startsWith("{")
        }
    }

    def "GET /projects/search-by-location returns 200 and JSON content"() {
        when: "searching projects near Denver"
        HttpResponse<String> response = get("/projects/search-by-location?latitude=39.7392&longitude=-104.9903&radiusMeters=25000")

        then: "the native server responds with JSON"
        verifyAll(response) {
            statusCode() == 200
            headers().firstValue(CONTENT_TYPE_HEADER).orElse("").contains(APPLICATION_JSON)
            !body().isBlank()
            body().trim().startsWith("[") || body().trim().startsWith("{")
        }
    }

    def "guest signup delivers escaped HTML and unescaped text emails to guest and organizer"() {
        given: "an active project with a future shift and an organization admin"
        Map<String, Object> scenario = seedActiveShiftScenario()
        String guestEmail = uniqueEmail("guest-book")
        String guestName = "Alex <script>alert(1)</script> & Co"

        when: "a guest signs up for the shift"
        HttpResponse<String> response = postJson(
                shiftSignupsPath(scenario),
                [guestName: guestName, guestEmail: guestEmail, groupSize: 2]
        )

        then: "booking confirmation and organizer alert emails are delivered with proper HTML escaping"
        verifyAll {
            response.statusCode() == 201
        }
        Map<String, String> guestMail = extractBodies(awaitEmail(guestEmail, SUBJECT_BOOKING_CONFIRMED))
        Map<String, String> adminMail = extractBodies(awaitEmail(scenario.orgAdminEmail as String, SUBJECT_ORGANIZER_ALERT))
        verifyAll {
            guestMail.text.contains(guestName)
            !guestMail.text.contains(ESCAPED_AMP)
            guestMail.text.contains(MANAGE_PATH_MARKER)
            guestMail.html.contains("Alex &lt;script&gt;alert(1)&lt;/script&gt; &amp; Co")
            !guestMail.html.contains("<script>")
            guestMail.html.contains(MANAGE_PATH_MARKER)

            adminMail.text.contains(guestName)
            adminMail.text.contains(guestEmail)
            adminMail.text.contains("2 volunteers")
            adminMail.html.contains("Alex &lt;script&gt;alert(1)&lt;/script&gt; &amp; Co")
            !adminMail.html.contains("<script>")
        }
    }

    def "guest management link resend delivers a recovery email with a management link"() {
        given: "a guest who already booked a shift"
        Map<String, Object> scenario = seedActiveShiftScenario()
        String guestEmail = uniqueEmail("guest-resend")
        bookGuestShift(scenario, "Taylor Resend", guestEmail)

        when: "the guest requests a management link resend"
        HttpResponse<String> response = postJson(
                "${shiftSignupsPath(scenario)}/resend-link",
                [email: guestEmail]
        )

        then: "the server accepts the request and delivers the recovery link email"
        verifyAll {
            response.statusCode() == 202
        }
        Map<String, String> resendMail = extractBodies(awaitEmail(guestEmail, "Your signup management link: "))
        verifyAll {
            resendMail.text.contains(MANAGE_PATH_MARKER)
            resendMail.html.contains(MANAGE_PATH_MARKER)
            resendMail.text.contains(scenario.projectTitle as String)
            resendMail.html.contains(scenario.projectTitle as String)
        }
    }

    def "guest cancels signup with management token header and receives cancellation email"() {
        given: "a guest booking with a management token extracted from the confirmation email"
        Map<String, Object> scenario = seedActiveShiftScenario()
        String guestEmail = uniqueEmail("guest-cancel")
        Map<String, String> confirmMail = bookGuestShift(scenario, "Jordan Cancel", guestEmail)
        String manageToken = extractManageToken(confirmMail.text)

        when: "the guest cancels using the X-Signup-Management-Token header"
        HttpResponse<String> response = postEmpty("/signups/manage/cancel", [(MANAGE_TOKEN_HEADER): manageToken])

        then: "the cancellation succeeds and delivers the cancellation email"
        verifyAll {
            response.statusCode() == 200
        }
        Map<String, String> cancelMail = extractBodies(awaitEmail(guestEmail, "Booking cancelled: "))
        verifyAll {
            cancelMail.text.contains("has been cancelled")
            cancelMail.html.contains("has been cancelled")
            cancelMail.text.contains(scenario.projectTitle as String)
            cancelMail.html.contains(scenario.projectTitle as String)
        }
    }

    def "shift reminder scheduler delivers reminder email without a management link"() {
        given: "an upcoming shift signup seeded in one database step inside the reminder window"
        String volunteerEmail = uniqueEmail("reminder-vol")
        String projectTitle = "Native Reminder ${shortTag()}"
        seedDueReminderScenario(volunteerEmail, projectTitle)

        when: "waiting for the reminder scheduler to send the reminder"
        MimeMessage reminderMessage = awaitEmail(volunteerEmail, "Shift reminder: ")
        Map<String, String> bodies = extractBodies(reminderMessage)

        then: "the reminder contains project details in text and HTML without any management link"
        verifyAll {
            bodies.text.contains(projectTitle)
            bodies.html.contains(projectTitle)
            !bodies.text.contains(MANAGE_PATH_MARKER)
            !bodies.html.contains(MANAGE_PATH_MARKER)
        }
    }

    def "global admin submitting a pending project emails the regional director"() {
        given: "a verified organization, a region with a director, and an external global admin"
        Map<String, Object> scenario = seedReviewAssignmentScenario()
        String projectTitle = "Native Pending ${shortTag()}"
        String jwt = signJwt(scenario.adminUserId as UUID, scenario.adminEmail as String, JWT_SECRET)
        Map<String, Object> payload = [
                organizationId  : scenario.orgId.toString(),
                managingRegionId: scenario.regionId.toString(),
                title           : projectTitle,
                description     : "Trail maintenance and native planting across the regional park corridor.",
                projectType     : "STANDARD",
                status          : "PENDING",
                locations       : [[
                        name        : "Trailhead Center",
                        addressLine : "100 Main St",
                        city        : "Denver",
                        stateProvince: "CO",
                        postalCode  : "80202",
                        countryCode : "US",
                        longitude   : -104.9903d,
                        latitude    : 39.7392d
                ]],
                boundaries      : [[
                        name       : "Park Zone",
                        coordinates: [
                                [longitude: -105.0d, latitude: 39.7d],
                                [longitude: -104.9d, latitude: 39.7d],
                                [longitude: -104.9d, latitude: 39.8d],
                                [longitude: -105.0d, latitude: 39.8d],
                                [longitude: -105.0d, latitude: 39.7d]
                        ]
                ]]
        ]

        when: "the global admin submits the pending project"
        HttpResponse<String> response = postJson(PROJECTS_PATH, payload, [(AUTHORIZATION_HEADER): BEARER_PREFIX + jwt])

        then: "the project is created and the regional director receives the review assignment email"
        verifyAll {
            response.statusCode() == 200
        }
        Map<String, String> reviewMail = extractBodies(awaitEmail(scenario.directorEmail as String, "Project review assigned: "))
        verifyAll {
            reviewMail.text.contains(projectTitle)
            reviewMail.text.contains(scenario.regionName as String)
            reviewMail.html.contains(projectTitle)
            reviewMail.html.contains(scenario.regionName as String)
        }
    }

    def "global admin deleting an active project emails the signed-up volunteer with escaped message"() {
        given: "an active project with a signed-up volunteer and a global admin"
        Map<String, Object> scenario = seedProjectDeleteScenario()
        String jwt = signJwt(scenario.adminUserId as UUID, scenario.adminEmail as String, JWT_SECRET)
        String customMessage = "Weather <alert> & safety pause"
        String encodedMessage = URLEncoder.encode(customMessage, StandardCharsets.UTF_8)

        when: "the global admin deletes the project with a custom cancellation message"
        HttpResponse<String> response = delete(
                "/projects/${scenario.projectId}?message=${encodedMessage}",
                [(AUTHORIZATION_HEADER): BEARER_PREFIX + jwt]
        )

        then: "the volunteer receives the project cancellation email with escaped HTML and unescaped text"
        verifyAll {
            response.statusCode() == 200
        }
        Map<String, String> cancelMail = extractBodies(awaitEmail(scenario.volunteerEmail as String, "Project cancelled: "))
        verifyAll {
            cancelMail.text.contains(customMessage)
            !cancelMail.text.contains(ESCAPED_AMP)
            cancelMail.html.contains("Weather &lt;alert&gt; &amp; safety pause")
            !cancelMail.html.contains("<alert>")
        }
    }

    def "global admin verifying a pending organization emails the org admin with status details"() {
        given: "a pending review organization with an org admin and a global admin"
        Map<String, Object> scenario = seedOrgVerificationScenario()
        String jwt = signJwt(scenario.adminUserId as UUID, scenario.adminEmail as String, JWT_SECRET)
        String reason = "Board filings <checked> & approved."

        when: "the global admin verifies the organization"
        HttpResponse<String> response = putJson(
                "/organizations/${scenario.orgId}/verification",
                [status: STATUS_VERIFIED, reason: reason],
                [(AUTHORIZATION_HEADER): BEARER_PREFIX + jwt]
        )

        then: "the org admin receives the endorsement update email with statuses and reason"
        verifyAll {
            response.statusCode() == 200
        }
        Map<String, String> endorsementMail = extractBodies(
                awaitEmail(scenario.orgAdminEmail as String, "Organization endorsement updated: ")
        )
        verifyAll {
            endorsementMail.text.contains("Pending Review")
            endorsementMail.text.contains("Verified")
            endorsementMail.text.contains(reason)
            !endorsementMail.text.contains(ESCAPED_AMP)
            endorsementMail.html.contains("Pending Review")
            endorsementMail.html.contains("Verified")
            endorsementMail.html.contains("Board filings &lt;checked&gt; &amp; approved.")
            !endorsementMail.html.contains("<checked>")
        }
    }

    @Unroll
    def "protected endpoint '#method #pathPattern' rejects '#credentialState' credentials with 401"() {
        given: "a request with #credentialState credentials"
        String uniqueRecipient = uniqueEmail("unauth")
        Map<String, String> headers = credentialState == "wrong signature"
                ? [(AUTHORIZATION_HEADER): BEARER_PREFIX + signJwt(UUID.randomUUID(), uniqueRecipient, WRONG_JWT_SECRET)]
                : [:]
        String targetPath = pathPattern.replace("{id}", UUID.randomUUID().toString())

        when: "calling the protected endpoint"
        HttpResponse<String> response = sendWithMethod(method, targetPath, headers)

        then: "the server rejects with 401 and sends no email"
        verifyAll {
            response.statusCode() == 401
            countOutboxForRecipient(uniqueRecipient) == 0
            findEmailsForRecipient(uniqueRecipient).isEmpty()
        }

        where:
        [endpoint, credentialState] << [
                [
                        [method: "GET", pathPattern: "/administrative-regions"],
                        [method: HTTP_POST, pathPattern: PROJECTS_PATH],
                        [method: HTTP_PUT, pathPattern: "/organizations/{id}/verification"]
                ],
                ["missing", "wrong signature"]
        ].combinations()
        method = endpoint.method
        pathPattern = endpoint.pathPattern
    }

    @Unroll
    def "guest cancel rejects #tokenCase management token with #expectedStatus and sends no email"() {
        given: "a #tokenCase management token header"
        int beforeCancelledCount = countOutboxByEventType("BOOKING_CANCELLED")

        when: "calling POST /signups/manage/cancel"
        HttpResponse<String> response = postEmpty("/signups/manage/cancel", [(MANAGE_TOKEN_HEADER): headerValue])

        then: "the server returns #expectedStatus and queues no cancellation email"
        verifyAll {
            response.statusCode() == expectedStatus
            countOutboxByEventType("BOOKING_CANCELLED") == beforeCancelledCount
        }

        where:
        tokenCase | headerValue                          | expectedStatus
        "blank"   | "   "                                | 400
        "unknown" | "unknown-token-${UUID.randomUUID()}" | 404
    }

    def "guest management link resend for an unknown email returns 202 and sends no email"() {
        given: "an active shift and an email address with no signups"
        Map<String, Object> scenario = seedActiveShiftScenario()
        String unknownEmail = uniqueEmail("unknown-resend")

        when: "requesting a resend for the unknown email"
        HttpResponse<String> response = postJson(
                "${shiftSignupsPath(scenario)}/resend-link",
                [email: unknownEmail]
        )

        then: "the server returns 202 without queueing or sending any email"
        verifyAll {
            response.statusCode() == 202
            countOutboxForRecipient(unknownEmail) == 0
            findEmailsForRecipient(unknownEmail).isEmpty()
        }
    }

    private static String shiftSignupsPath(Map<String, Object> scenario) {
        return "/shifts/${scenario.shiftId}/signups"
    }

    private Map<String, String> bookGuestShift(
            Map<String, Object> scenario,
            String guestName,
            String guestEmail,
            int groupSize = 1
    ) {
        HttpResponse<String> signupResponse = postJson(
                shiftSignupsPath(scenario),
                [guestName: guestName, guestEmail: guestEmail, groupSize: groupSize]
        )
        assert signupResponse.statusCode() == 201
        Map<String, String> confirmMail = extractBodies(awaitEmail(guestEmail, SUBJECT_BOOKING_CONFIRMED))
        awaitEmail(scenario.orgAdminEmail as String, SUBJECT_ORGANIZER_ALERT)
        return confirmMail
    }

    private Map<String, Object> seedActiveShiftScenario() {
        return withDb { Connection conn ->
            UUID orgId = insertOrganization(conn, "Smoke Org ${shortTag()}", true, STATUS_VERIFIED)
            UUID orgAdminId = UUID.randomUUID()
            String orgAdminEmail = uniqueEmail("org-admin")
            insertUser(conn, orgAdminId, orgAdminEmail, ROLE_STANDARD_USER, null, null)
            insertOrgUser(conn, orgAdminId, orgId, "ORG_ADMIN")

            UUID locationId = insertLocation(conn, "Denver Hub")
            String projectTitle = "Smoke Cleanup ${shortTag()}"
            UUID projectId = insertProject(conn, orgId, null, projectTitle, PROJECT_ACTIVE)
            insertProjectLocation(conn, projectId, locationId)

            Instant start = Instant.now().plus(Duration.ofDays(2))
            Instant end = start.plus(Duration.ofHours(3))
            UUID shiftId = insertShift(conn, projectId, locationId, start, end)

            return [
                    orgId        : orgId,
                    orgAdminEmail: orgAdminEmail,
                    projectId    : projectId,
                    projectTitle : projectTitle,
                    shiftId      : shiftId
            ]
        }
    }

    private void seedDueReminderScenario(String volunteerEmail, String projectTitle) {
        withDb { Connection conn ->
            UUID orgId = insertOrganization(conn, "Reminder Org ${shortTag()}", true, STATUS_VERIFIED)
            UUID locationId = insertLocation(conn, "Reminder Hub")
            UUID projectId = insertProject(conn, orgId, null, projectTitle, PROJECT_ACTIVE)
            insertProjectLocation(conn, projectId, locationId)

            UUID shiftId = UUID.randomUUID()
            executeUpdate(
                    conn,
                    """
                    INSERT INTO shifts (id, project_id, is_virtual, location_id, start_time, end_time, capacity)
                    VALUES (?, ?, FALSE, ?, NOW() + INTERVAL '4 hours', NOW() + INTERVAL '6 hours', 10)
                    """,
                    shiftId, projectId, locationId
            )
            executeUpdate(
                    conn,
                    """
                    INSERT INTO shift_signups (id, shift_id, guest_name, guest_email, group_size, status, created_at)
                    VALUES (?, ?, 'Reminder Guest', ?, 1, 'REGISTERED', NOW() - INTERVAL '3 hours')
                    """,
                    UUID.randomUUID(), shiftId, volunteerEmail
            )
            return null
        }
    }

    private Map<String, Object> seedReviewAssignmentScenario() {
        return withDb { Connection conn ->
            UUID orgId = insertOrganization(conn, "Review Org ${shortTag()}", true, STATUS_VERIFIED)
            String regionName = "Denver Review ${shortTag()}"
            UUID regionId = insertRegion(conn, regionName)

            UUID directorId = UUID.randomUUID()
            String directorEmail = uniqueEmail("director")
            insertUser(conn, directorId, directorEmail, "REGION_DIRECTOR", null, null)
            insertRegionUser(conn, directorId, regionId, "REGION_DIRECTOR")

            UUID adminId = UUID.randomUUID()
            String adminEmail = uniqueEmail("global-admin")
            insertUser(conn, adminId, adminEmail, ROLE_GLOBAL_ADMIN, JWT_ISSUER, adminId.toString())

            return [
                    orgId        : orgId,
                    regionId     : regionId,
                    regionName   : regionName,
                    directorEmail: directorEmail,
                    adminUserId  : adminId,
                    adminEmail   : adminEmail
            ]
        }
    }

    private Map<String, Object> seedProjectDeleteScenario() {
        return withDb { Connection conn ->
            UUID orgId = insertOrganization(conn, "Delete Org ${shortTag()}", true, STATUS_VERIFIED)
            UUID locationId = insertLocation(conn, "Delete Hub")
            String projectTitle = "Cancelled Project ${shortTag()}"
            UUID projectId = insertProject(conn, orgId, null, projectTitle, PROJECT_ACTIVE)
            insertProjectLocation(conn, projectId, locationId)

            Instant start = Instant.now().plus(Duration.ofDays(3))
            UUID shiftId = insertShift(conn, projectId, locationId, start, start.plus(Duration.ofHours(2)))

            UUID volunteerId = UUID.randomUUID()
            String volunteerEmail = uniqueEmail("volunteer")
            insertUser(conn, volunteerId, volunteerEmail, ROLE_STANDARD_USER, null, null)
            insertUserSignup(conn, shiftId, volunteerId)

            UUID adminId = UUID.randomUUID()
            String adminEmail = uniqueEmail("delete-admin")
            insertUser(conn, adminId, adminEmail, ROLE_GLOBAL_ADMIN, JWT_ISSUER, adminId.toString())

            return [
                    projectId     : projectId,
                    volunteerEmail: volunteerEmail,
                    adminUserId   : adminId,
                    adminEmail    : adminEmail
            ]
        }
    }

    private Map<String, Object> seedOrgVerificationScenario() {
        return withDb { Connection conn ->
            UUID orgId = insertOrganization(conn, "Verify Org ${shortTag()}", true, "PENDING_REVIEW")
            UUID orgAdminId = UUID.randomUUID()
            String orgAdminEmail = uniqueEmail("verify-org-admin")
            insertUser(conn, orgAdminId, orgAdminEmail, ROLE_STANDARD_USER, null, null)
            insertOrgUser(conn, orgAdminId, orgId, "ORG_ADMIN")

            UUID adminId = UUID.randomUUID()
            String adminEmail = uniqueEmail("verify-global-admin")
            insertUser(conn, adminId, adminEmail, ROLE_GLOBAL_ADMIN, JWT_ISSUER, adminId.toString())

            return [
                    orgId        : orgId,
                    orgAdminEmail: orgAdminEmail,
                    adminUserId  : adminId,
                    adminEmail   : adminEmail
            ]
        }
    }

    private <T> T withDb(Closure<T> work) {
        try (Connection conn = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)) {
            conn.autoCommit = false
            try {
                T result = work.call(conn)
                conn.commit()
                return result
            } catch (Throwable t) {
                conn.rollback()
                throw t
            }
        }
    }

    private static void executeUpdate(Connection conn, String sql, Object... params) {
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            params.eachWithIndex { Object param, int idx ->
                stmt.setObject(idx + 1, param)
            }
            stmt.executeUpdate()
        }
    }

    private int countOutboxByEventType(String eventType) {
        return queryCount("SELECT COUNT(*) FROM notification_outbox WHERE event_type = ?", eventType)
    }

    private int countOutboxForRecipient(String recipientEmail) {
        return queryCount(
                "SELECT COUNT(*) FROM notification_outbox WHERE LOWER(recipient_email) = LOWER(?)",
                recipientEmail
        )
    }

    private int queryCount(String sql, String param) {
        return withDb { Connection conn ->
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, param)
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0
                }
            }
        }
    }

    private static UUID insertUser(
            Connection conn,
            UUID id,
            String email,
            String role,
            String issuer,
            String subject
    ) {
        executeUpdate(
                conn,
                "INSERT INTO users (id, email, role, issuer, subject) VALUES (?, ?, ?, ?, ?)",
                id, email, role, issuer, subject
        )
        return id
    }

    private static UUID insertOrganization(Connection conn, String name, boolean isPublic, String verificationStatus) {
        UUID id = UUID.randomUUID()
        executeUpdate(
                conn,
                """
                INSERT INTO organizations (id, name, website_url, is_public, verification_status, organization_type)
                VALUES (?, ?, 'https://volunteer.monster', ?, ?, 'PARTNER')
                """,
                id, name, isPublic, verificationStatus
        )
        return id
    }

    private static void insertOrgUser(Connection conn, UUID userId, UUID orgId, String role) {
        executeUpdate(
                conn,
                "INSERT INTO organization_users (user_id, organization_id, role) VALUES (?, ?, ?)",
                userId, orgId, role
        )
    }

    private static UUID insertRegion(Connection conn, String name) {
        UUID id = UUID.randomUUID()
        executeUpdate(
                conn,
                """
                INSERT INTO administrative_regions (id, name, geom, level, country_code, state_code, time_zone)
                VALUES (?, ?, ST_GeogFromText(?), 2, 'US', 'CO', 'America/Denver')
                """,
                id, name, TEST_REGION_WKT
        )
        return id
    }

    private static void insertRegionUser(Connection conn, UUID userId, UUID regionId, String role) {
        executeUpdate(
                conn,
                "INSERT INTO region_users (user_id, region_id, role) VALUES (?, ?, ?)",
                userId, regionId, role
        )
    }

    private static UUID insertLocation(Connection conn, String name) {
        UUID id = UUID.randomUUID()
        executeUpdate(
                conn,
                """
                INSERT INTO locations (id, name, address_line, city, state_province, postal_code, country_code, geom, timezone)
                VALUES (?, ?, '450 Oak Ave', 'Denver', 'CO', '80203', 'US', ST_GeogFromText(?), 'America/Denver')
                """,
                id, name, TEST_POINT_WKT
        )
        return id
    }

    private static UUID insertProject(Connection conn, UUID orgId, UUID regionId, String title, String status) {
        UUID id = UUID.randomUUID()
        executeUpdate(
                conn,
                """
                INSERT INTO projects (id, organization_id, managing_region_id, title, description, project_type, status)
                VALUES (?, ?, ?, ?, 'Community volunteer project for native smoke validation.', 'STANDARD', ?)
                """,
                id, orgId, regionId, title, status
        )
        return id
    }

    private static void insertProjectLocation(Connection conn, UUID projectId, UUID locationId) {
        executeUpdate(
                conn,
                "INSERT INTO project_locations (project_id, location_id) VALUES (?, ?)",
                projectId, locationId
        )
    }

    private static UUID insertShift(Connection conn, UUID projectId, UUID locationId, Instant start, Instant end) {
        UUID id = UUID.randomUUID()
        executeUpdate(
                conn,
                """
                INSERT INTO shifts (id, project_id, is_virtual, location_id, start_time, end_time, capacity)
                VALUES (?, ?, FALSE, ?, ?::timestamptz, ?::timestamptz, 10)
                """,
                id, projectId, locationId, start.toString(), end.toString()
        )
        return id
    }

    private static void insertUserSignup(Connection conn, UUID shiftId, UUID userId) {
        executeUpdate(
                conn,
                """
                INSERT INTO shift_signups (id, shift_id, user_id, group_size, status)
                VALUES (?, ?, ?, 1, 'REGISTERED')
                """,
                UUID.randomUUID(), shiftId, userId
        )
    }

    private static String signJwt(UUID userId, String email, String secret) {
        Instant now = Instant.now()
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(JWT_ISSUER)
                .subject(userId.toString())
                .audience(JWT_AUDIENCE)
                .claim("email", email)
                .claim("email_verified", true)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600)))
                .build()
        SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims)
        signedJwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)))
        return signedJwt.serialize()
    }

    private MimeMessage awaitEmail(String recipient, String subjectPrefix) {
        PollingConditions conditions = new PollingConditions(timeout: 10, initialDelay: 0.1, delay: 0.1)
        AtomicReference<MimeMessage> matched = new AtomicReference<>()
        try {
            conditions.eventually {
                MimeMessage found = findEmailsForRecipient(recipient).find { MimeMessage msg ->
                    msg.subject != null && msg.subject.startsWith(subjectPrefix)
                }
                assert found != null
                matched.set(found)
            }
            return matched.get()
        } catch (Throwable t) {
            String appLog = Files.exists(logFile) ? Files.readString(logFile) : "<no log file>"
            throw new AssertionError(
                    "Timed out waiting for email to '${recipient}' with subject '${subjectPrefix}'. App log:\n${appLog}",
                    t
            )
        }
    }

    private List<MimeMessage> findEmailsForRecipient(String recipient) {
        return greenMail.getReceivedMessages().findAll { MimeMessage msg ->
            msg.getRecipients(Message.RecipientType.TO)?.any { Address address ->
                String addressValue = address instanceof InternetAddress
                        ? address.address
                        : address.toString()
                addressValue != null && addressValue.equalsIgnoreCase(recipient)
            }
        }
    }

    private static Map<String, String> extractBodies(MimeMessage message) {
        Map<String, String> bodies = [text: "", html: ""]
        collectPartBodies(message, bodies)
        return bodies
    }

    private static void collectPartBodies(Part part, Map<String, String> bodies) {
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = part.content as Multipart
            for (int i = 0; i < multipart.count; i++) {
                BodyPart bodyPart = multipart.getBodyPart(i)
                collectPartBodies(bodyPart, bodies)
            }
            return
        }
        if (part.isMimeType("text/plain")) {
            bodies.text = part.content?.toString() ?: ""
        } else if (part.isMimeType("text/html")) {
            bodies.html = part.content?.toString() ?: ""
        }
    }

    private static String extractManageToken(String textBody) {
        Matcher matcher = textBody =~ /\/signups\/manage\?token=([^\s"<>]+)/
        assert matcher.find(): "Expected management URL in email body:\n${textBody}"
        return URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8)
    }

    private String baseUrl() {
        return "http://localhost:${serverPort}"
    }

    private HttpRequest.Builder requestBuilder(String path, Map<String, String> headers = [:]) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("${baseUrl()}${path}"))
                .timeout(REQUEST_TIMEOUT)
        headers.each { String key, String value -> builder.header(key, value) }
        return builder
    }

    private HttpResponse<String> get(String path, Map<String, String> headers = [:]) {
        HttpRequest request = requestBuilder(path, headers).GET().build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private HttpResponse<String> postJson(String path, Map<String, Object> body, Map<String, String> headers = [:]) {
        return sendJson(HTTP_POST, path, body, headers)
    }

    private HttpResponse<String> putJson(String path, Map<String, Object> body, Map<String, String> headers = [:]) {
        return sendJson(HTTP_PUT, path, body, headers)
    }

    private HttpResponse<String> sendJson(
            String method,
            String path,
            Map<String, Object> body,
            Map<String, String> headers
    ) {
        String json = JSON_MAPPER.writeValueAsString(Argument.mapOf(String, Object), body)
        HttpRequest request = requestBuilder(path, headers)
                .header(CONTENT_TYPE_HEADER, APPLICATION_JSON)
                .method(method, HttpRequest.BodyPublishers.ofString(json))
                .build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private HttpResponse<String> postEmpty(String path, Map<String, String> headers = [:]) {
        HttpRequest request = requestBuilder(path, headers)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private HttpResponse<String> delete(String path, Map<String, String> headers = [:]) {
        HttpRequest request = requestBuilder(path, headers).DELETE().build()
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private HttpResponse<String> sendWithMethod(String method, String path, Map<String, String> headers) {
        return switch (method) {
            case "GET" -> get(path, headers)
            case HTTP_POST -> postJson(path, [:], headers)
            case HTTP_PUT -> putJson(path, [:], headers)
            default -> throw new IllegalArgumentException("Unsupported method: ${method}")
        }
    }

    private void waitForReady() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            if (!nativeProcess.isAlive()) {
                String output = Files.readString(logFile)
                throw new IllegalStateException(
                        "Native binary exited with code ${nativeProcess.exitValue()} before becoming ready.\nOutput:\n${output}"
                )
            }
            try {
                HttpResponse<String> response = get(PROJECTS_PATH)
                if (response.statusCode() == 200) {
                    return
                }
            } catch (Exception ignored) {
                // Server is still starting up
            }
            Thread.sleep(200)
        }
        String output = Files.readString(logFile)
        throw new IllegalStateException("Timed out waiting for native binary on port ${serverPort}.\nOutput:\n${output}")
    }

    private static int findFreePort() {
        new ServerSocket(0).withCloseable { ServerSocket socket ->
            return socket.localPort
        }
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().take(8)
    }

    private static String uniqueEmail(String prefix) {
        return "${prefix}-${shortTag()}${EMAIL_DOMAIN}"
    }
}
