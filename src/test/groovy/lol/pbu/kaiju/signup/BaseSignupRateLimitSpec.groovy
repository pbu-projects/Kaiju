package lol.pbu.kaiju.signup

import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.uri.UriBuilder
import jakarta.inject.Inject
import lol.pbu.kaiju.fixtures.BaseControllerSpec
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.shared.RateLimitError
import lol.pbu.kaiju.shift.Shift

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

abstract class BaseSignupRateLimitSpec extends BaseControllerSpec {

    protected static final String RATE_LIMIT_MESSAGE = "Too many requests. Please try again later."

    @Inject
    SignupRateLimitFilter signupRateLimitFilter

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ManagementTokenService managementTokenService

    def setup() {
        signupRateLimitFilter.reset()
    }

    protected Shift createPublicShift() {
        Organization org = dataBuilder.organization()
                .withName("Rate Limit Org ${UUID.randomUUID().toString().take(8)}")
                .asPublic()
                .verified()
                .persist()
        Project project = dataBuilder.project()
                .forOrg(org)
                .withTitle("Rate Limit Project ${UUID.randomUUID().toString().take(8)}")
                .withDescription("Project for signup rate limit tests.")
                .withStatus(ProjectStatus.ACTIVE)
                .persist()
        OffsetDateTime start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        return dataBuilder.shift()
                .forProject(project)
                .asVirtual()
                .withTimes(start, start.plusHours(3))
                .withCapacity(20)
                .persist()
    }

    protected String insertGuestSignup(Shift shift) {
        String rawToken = managementTokenService.generateToken()
        String tokenHash = managementTokenService.hashToken(rawToken)
        ShiftSignup signup = shiftSignupRepository.save(ShiftSignup.forGuest(
                shift,
                null,
                "Rate Limit Guest",
                "guest-${UUID.randomUUID().toString().take(6)}@example.com",
                1,
                null,
                tokenHash
        ))
        dataBuilder.trackShiftSignup(signup.id())
        return rawToken
    }

    protected static MutableHttpRequest<?> applyForwardedFor(MutableHttpRequest<?> request, Object forwardedFor) {
        if (forwardedFor instanceof Collection) {
            forwardedFor.each { value ->
                if (value != null) {
                    request.header("X-Forwarded-For", value.toString())
                }
            }
        } else if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor.toString())
        }
        return request
    }

    protected HttpResponse<ShiftSignupView> postGuestSignup(
            UUID shiftId,
            String email,
            Object forwardedFor = null,
            String pathSuffix = ""
    ) {
        MutableHttpRequest<?> request = applyForwardedFor(
                HttpRequest.POST("/shifts/${shiftId}/signups${pathSuffix}", [
                        guestName : "Guest Volunteer",
                        guestEmail: email,
                        groupSize : 1
                ]),
                forwardedFor
        )
        HttpResponse<ShiftSignupView> response = client.exchange(request, ShiftSignupView)
        if (response.body()?.id() != null) {
            dataBuilder.trackShiftSignup(response.body().id())
        }
        return response
    }

    protected HttpResponse<ManagedSignupView> getManagedSignup(
            String token,
            Object forwardedFor = null,
            String pathSuffix = ""
    ) {
        String uri = UriBuilder.of("/signups/manage${pathSuffix}").queryParam("token", token).build().toString()
        return client.exchange(applyForwardedFor(HttpRequest.GET(uri), forwardedFor), ManagedSignupView)
    }

    protected HttpResponse<ManagedSignupView> postManagedSignup(
            String token,
            Object forwardedFor = null,
            String pathSuffix = ""
    ) {
        MutableHttpRequest<?> request = HttpRequest.POST("/signups/manage${pathSuffix}", null)
                .header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
        return client.exchange(applyForwardedFor(request, forwardedFor), ManagedSignupView)
    }

    protected HttpResponse<String> headManagedSignup(String token, Object forwardedFor = null) {
        String uri = UriBuilder.of("/signups/manage").queryParam("token", token).build().toString()
        return client.exchange(applyForwardedFor(HttpRequest.HEAD(uri), forwardedFor), String)
    }

    protected HttpResponse<ManagedSignupView> cancelManagedSignup(
            String token,
            Object forwardedFor = null,
            String pathSuffix = ""
    ) {
        MutableHttpRequest<?> request = HttpRequest.POST("/signups/manage/cancel${pathSuffix}", null)
                .header(SignupController.MANAGEMENT_TOKEN_HEADER, token)
        return client.exchange(applyForwardedFor(request, forwardedFor), ManagedSignupView)
    }

    protected HttpResponse<ResendManagementLinkResponse> postResendLink(
            UUID shiftId,
            String email,
            Object forwardedFor = null,
            String pathSuffix = ""
    ) {
        MutableHttpRequest<?> request = applyForwardedFor(
                HttpRequest.POST("/shifts/${shiftId}/signups/resend-link${pathSuffix}", [email: email]),
                forwardedFor
        )
        return client.exchange(request, ResendManagementLinkResponse)
    }

    protected HttpResponse<?> sendRateLimitedEndpoint(
            String endpoint,
            UUID shiftId,
            String token,
            Object forwardedFor = null
    ) {
        return switch (endpoint) {
            case "POST /shifts/{id}/signups" ->
                postGuestSignup(shiftId, "visitor-${UUID.randomUUID().toString().take(8)}@example.com", forwardedFor)
            case "POST /shifts/{id}/signups/resend-link" ->
                postResendLink(shiftId, "resend-${UUID.randomUUID().toString().take(8)}@example.com", forwardedFor)
            case "POST /shifts/{id}/signups/resend-link/" ->
                postResendLink(shiftId, "resend-${UUID.randomUUID().toString().take(8)}@example.com", forwardedFor, "/")
            case "GET /signups/manage" -> getManagedSignup(token, forwardedFor)
            case "HEAD /signups/manage" -> headManagedSignup(token, forwardedFor)
            case "POST /signups/manage" -> postManagedSignup(token, forwardedFor)
            case "POST /signups/manage/" -> postManagedSignup(token, forwardedFor, "/")
            case "POST /signups/manage/cancel" -> cancelManagedSignup(token, forwardedFor)
            default -> throw new IllegalArgumentException("Unknown endpoint: ${endpoint}")
        }
    }

    protected void verifyRateLimitResponse(
            HttpClientResponseException ex,
            boolean expectBody = true,
            boolean expectNoStore = false
    ) {
        String retryAfter = ex.response.header(HttpHeaders.RETRY_AFTER)
        RateLimitError errorBody = expectBody ? ex.response.getBody(RateLimitError).orElse(null) : null
        verifyAll {
            ex.status == HttpStatus.TOO_MANY_REQUESTS
            retryAfter != null
            !retryAfter.isBlank()
            Integer.parseInt(retryAfter) >= 1
            !expectBody || errorBody != null
            !expectBody || errorBody?.message() == RATE_LIMIT_MESSAGE
            !expectNoStore || ex.response.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }
    }
}
