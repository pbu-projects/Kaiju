package lol.pbu.kaiju.signup

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.notification.EmailSender
import lol.pbu.kaiju.notification.NoopEmailSender
import lol.pbu.kaiju.shift.Shift
import spock.lang.Unroll

@Property(name = "kaiju.signup.rate-limit.trust-forwarded-headers", value = "true")
@Property(name = "kaiju.signup.rate-limit.trusted-proxy-count", value = "1")
@Property(name = "kaiju.signup.rate-limit.booking-max-requests", value = "2")
@Property(name = "kaiju.signup.rate-limit.manage-max-requests", value = "2")
@Property(name = "kaiju.signup.rate-limit.resend-max-requests", value = "2")
@Property(name = "kaiju.notifications.enabled", value = "true")
@Property(name = "kaiju.notifications.retry-poll-interval", value = "1h")
@Property(name = "kaiju.notifications.cleanup-interval", value = "24h")
@MicronautTest(transactional = false)
class SignupRateLimitTrustedProxySpec extends BaseSignupRateLimitSpec {

    @Inject
    SignupRateLimitProperties rateLimitProperties

    @MockBean(EmailSender)
    EmailSender emailSender() {
        return new NoopEmailSender()
    }

    private static boolean expectsNoStore(String endpoint) {
        return !endpoint.startsWith("POST /shifts") || endpoint.contains("/resend-link")
    }

    private static HttpStatus expectedSuccessStatus(String endpoint) {
        if (endpoint.contains("/resend-link")) {
            return HttpStatus.ACCEPTED
        }
        return endpoint.startsWith("POST /shifts") ? HttpStatus.CREATED : HttpStatus.OK
    }

    @Unroll
    def "visitors behind trusted proxy get independent rate-limit buckets on #endpoint"() {
        given: "a public shift and a guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)
        boolean isNoStore = expectsNoStore(endpoint)
        HttpStatus expectedOk = expectedSuccessStatus(endpoint)

        when: "visitor A sends two requests through the proxy"
        HttpResponse<?> a1 = sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.10")
        HttpResponse<?> a2 = sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.10")

        then: "both requests succeed"
        verifyAll {
            rateLimitProperties.trustForwardedHeaders()
            rateLimitProperties.trustedProxyCount() == 1
            a1.status == expectedOk
            a2.status == expectedOk
            !isNoStore || a1.header(HttpHeaders.CACHE_CONTROL) == "no-store"
            !isNoStore || a2.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        when: "visitor A sends a third request"
        sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.10")

        then: "visitor A is throttled with 429 and Retry-After"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex, true, isNoStore)

        when: "visitor B sends a request through the same proxy"
        HttpResponse<?> b1 = sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.11")

        then: "visitor B succeeds in their own bucket"
        verifyAll {
            b1.status == expectedOk
            !isNoStore || b1.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        where:
        endpoint << [
                "POST /shifts/{id}/signups",
                "POST /shifts/{id}/signups/resend-link",
                "POST /shifts/{id}/signups/resend-link/",
                "GET /signups/manage",
                "POST /signups/manage",
                "POST /signups/manage/",
                "POST /signups/manage/cancel"
        ]
    }

    @Unroll
    def "spoofed leftmost X-Forwarded-For values map to rightmost visitor IP on #endpoint (#headerStyle)"() {
        given: "a public shift and a guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)
        boolean isNoStore = expectsNoStore(endpoint)
        HttpStatus expectedOk = expectedSuccessStatus(endpoint)
        def h1 = headerStyle == "single header" ? "198.51.100.1, 203.0.113.10" : ["198.51.100.1", "203.0.113.10"]
        def h2 = headerStyle == "single header" ? "198.51.100.2, 203.0.113.10" : ["198.51.100.2", "203.0.113.10"]
        def h3 = headerStyle == "single header" ? "198.51.100.3, 203.0.113.10" : ["198.51.100.3", "203.0.113.10"]

        when: "two requests arrive with different spoofed leftmost IPs but the same rightmost IP"
        HttpResponse<?> r1 = sendRateLimitedEndpoint(endpoint, shift.id(), token, h1)
        HttpResponse<?> r2 = sendRateLimitedEndpoint(endpoint, shift.id(), token, h2)

        then: "both succeed"
        verifyAll {
            r1.status == expectedOk
            r2.status == expectedOk
        }

        when: "a third request arrives with another spoofed leftmost IP and the same rightmost IP"
        sendRateLimitedEndpoint(endpoint, shift.id(), token, h3)

        then: "the third request is throttled in the 203.0.113.10 bucket"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex, true, isNoStore)

        where:
        [endpoint, headerStyle] << [
                ["POST /shifts/{id}/signups", "POST /shifts/{id}/signups/resend-link", "POST /signups/manage"],
                ["single header", "multiple headers"]
        ].combinations()
    }

    @Unroll
    def "malformed rightmost and missing X-Forwarded-For headers share remoteAddress fallback on #endpoint"() {
        given: "a public shift and a guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)
        boolean isNoStore = expectsNoStore(endpoint)
        HttpStatus expectedOk = expectedSuccessStatus(endpoint)

        when: "two requests arrive with invalid or trailing-empty rightmost hops"
        HttpResponse<?> malformed1 = sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.10, not-an-ip")
        HttpResponse<?> malformed2 = sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.10, ")

        then: "both succeed in the remoteAddress fallback bucket"
        verifyAll {
            malformed1.status == expectedOk
            malformed2.status == expectedOk
        }

        when: "a third request arrives without X-Forwarded-For"
        sendRateLimitedEndpoint(endpoint, shift.id(), token, null)

        then: "it shares the remoteAddress fallback bucket and gets 429"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex, true, isNoStore)

        when: "a valid forwarded request for 203.0.113.10 arrives"
        HttpResponse<?> validVisitor = sendRateLimitedEndpoint(endpoint, shift.id(), token, "203.0.113.10")

        then: "203.0.113.10 was untouched by the malformed requests and succeeds"
        validVisitor.status == expectedOk

        where:
        endpoint << ["POST /shifts/{id}/signups", "POST /shifts/{id}/signups/resend-link", "POST /signups/manage"]
    }

    @Unroll
    def "GET, HEAD, POST /signups/manage, and cancel share the manage bucket per visitor IP (#first -> #second -> #blocked)"() {
        given: "a public shift and a guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)
        boolean expectBody = !blocked.startsWith("HEAD ")

        when: "visitor A sends two manage requests across different methods"
        HttpResponse<?> r1 = sendRateLimitedEndpoint(first, shift.id(), token, "203.0.113.10")
        HttpResponse<?> r2 = sendRateLimitedEndpoint(second, shift.id(), token, "203.0.113.10")

        then: "both succeed"
        verifyAll {
            r1.status == HttpStatus.OK
            r2.status == HttpStatus.OK
        }

        when: "visitor A sends a third manage request on #blocked"
        sendRateLimitedEndpoint(blocked, shift.id(), token, "203.0.113.10")

        then: "visitor A is throttled with 429 and Cache-Control no-store"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex, expectBody, true)

        when: "visitor B calls #blocked"
        HttpResponse<?> visitorB = sendRateLimitedEndpoint(blocked, shift.id(), token, "203.0.113.11")

        then: "visitor B succeeds in their own manage bucket"
        verifyAll {
            visitorB.status == HttpStatus.OK
            visitorB.header(HttpHeaders.CACHE_CONTROL) == "no-store"
        }

        where:
        first                        | second                       | blocked
        "GET /signups/manage"        | "POST /signups/manage"       | "POST /signups/manage/cancel"
        "HEAD /signups/manage"       | "POST /signups/manage/cancel"| "POST /signups/manage"
        "POST /signups/manage"       | "POST /signups/manage/cancel"| "HEAD /signups/manage"
    }

    @Unroll
    def "SignupRateLimitProperties rejects trustedProxyCount=#count when trustForwardedHeaders is true"() {
        when: "binding SignupRateLimitProperties via ApplicationContext with trustForwardedHeaders=true and invalid proxy count"
        ApplicationContext ctx = ApplicationContext.builder([
                "micronaut.security.oauth2.enabled"              : "false",
                "datasources.default.enabled"                    : "false",
                "flyway.enabled"                                 : "false",
                "kaiju.signup.rate-limit.trust-forwarded-headers": "true",
                "kaiju.signup.rate-limit.trusted-proxy-count"    : count
        ]).packages("lol.pbu.kaiju.signup").deduceEnvironment(false).start()
        try {
            ctx.getBean(SignupRateLimitProperties)
        } finally {
            ctx.close()
        }

        then: "BeanInstantiationException is thrown with an IllegalArgumentException cause"
        def ex = thrown(BeanInstantiationException)
        verifyAll {
            ex.cause instanceof IllegalArgumentException
            ex.cause.message.contains("trusted-proxy-count")
        }

        where:
        count << [0, -1]
    }

    def "SignupRateLimitProperties allows trustedProxyCount=0 when trustForwardedHeaders is false"() {
        when: "constructing properties with trustForwardedHeaders=false and proxy count 0"
        SignupRateLimitProperties props = new SignupRateLimitProperties(true, 2, 2, 10, 60, false, 0)

        then: "construction succeeds"
        verifyAll(props) {
            !trustForwardedHeaders()
            trustedProxyCount() == 0
        }
    }
}
