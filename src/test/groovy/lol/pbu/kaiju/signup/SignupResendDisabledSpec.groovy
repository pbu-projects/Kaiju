package lol.pbu.kaiju.signup

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shift.Shift
import spock.lang.Unroll

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@Property(name = "kaiju.notifications.enabled", value = "false")
@MicronautTest(transactional = false)
class SignupResendDisabledSpec extends BaseControllerSpec {

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ManagementTokenService managementTokenService

    private Shift createPublicShift() {
        Organization org = dataBuilder.organization()
                .withName("Resend Disabled Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Resend Disabled Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for fail-closed resend test.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        return dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(start, start.plusHours(3))
                .withCapacity(10)
                .persist()
    }

    private int countOutboxForEmail(String email) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT COUNT(*) FROM notification_outbox WHERE LOWER(recipient_email) = LOWER(?)"
             )) {
            stmt.setString(1, email)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0
            }
        }
    }

    private int countRecoveryTokensForSignup(UUID signupId) {
        try (Connection conn = rawDataSource.connection;
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT COUNT(*) FROM shift_signup_recovery_tokens WHERE signup_id = ?"
             )) {
            stmt.setObject(1, signupId)
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0
            }
        }
    }

    @Unroll
    def "resend-link fails closed with 503 Service Unavailable when notifications are disabled (#scenario)"() {
        given: "an active public shift"
        Shift shift = createPublicShift()
        String email = "disabled-${UUID.randomUUID().toString().take(8)}@example.com"
        UUID signupId = null
        if (hasGuestSignup) {
            String rawToken = managementTokenService.generateToken()
            ShiftSignup saved = shiftSignupRepository.save(ShiftSignup.forGuest(
                    shift,
                    null,
                    "Disabled Test Guest",
                    email,
                    1,
                    null,
                    managementTokenService.hashToken(rawToken)
            ))
            dataBuilder.trackShiftSignup(saved.id())
            signupId = saved.id()
        }

        when: "calling POST /shifts/{id}/signups/resend-link"
        client.exchange(
                HttpRequest.POST("/shifts/${shift.id()}/signups/resend-link", [email: email]),
                ResendManagementLinkResponse
        )

        then: "503 Service Unavailable is returned with Cache-Control no-store and nothing is queued"
        def ex = thrown(HttpClientResponseException)
        verifyAll {
            ex.status == HttpStatus.SERVICE_UNAVAILABLE
            ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            countOutboxForEmail(email) == 0
            signupId == null || countRecoveryTokensForSignup(signupId) == 0
        }

        where:
        scenario             | hasGuestSignup
        "valid guest signup" | true
        "unknown email"      | false
    }
}
