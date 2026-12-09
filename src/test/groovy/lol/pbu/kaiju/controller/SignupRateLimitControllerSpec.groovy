package lol.pbu.kaiju.controller

import io.micronaut.context.annotation.Property
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.http.uri.UriBuilder
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import lol.pbu.kaiju.config.SignupRateLimitFilter
import lol.pbu.kaiju.config.SignupRateLimitProperties
import lol.pbu.kaiju.domain.Organization
import lol.pbu.kaiju.domain.Project
import lol.pbu.kaiju.domain.Shift
import lol.pbu.kaiju.domain.ShiftSignup
import lol.pbu.kaiju.model.ManagedSignupView
import lol.pbu.kaiju.model.ProjectStatus
import lol.pbu.kaiju.model.RateLimitError
import lol.pbu.kaiju.model.ShiftSignupView
import lol.pbu.kaiju.repository.ShiftSignupRepository
import lol.pbu.kaiju.service.ManagementTokenService
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import spock.lang.Unroll

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier

@Property(name = "kaiju.signup.rate-limit.booking-max-requests", value = "2")
@Property(name = "kaiju.signup.rate-limit.manage-max-requests", value = "2")
@MicronautTest(transactional = false)
class SignupRateLimitControllerSpec extends BaseControllerSpec {

    private static final String RATE_LIMIT_MESSAGE = "Too many requests. Please try again later."

    @Inject
    SignupRateLimitFilter signupRateLimitFilter

    @Inject
    ShiftSignupRepository shiftSignupRepository

    @Inject
    ManagementTokenService managementTokenService

    def setup() {
        signupRateLimitFilter.reset()
    }

    private Shift createPublicShift() {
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
                .withCapacity(10)
                .persist()
    }

    private String insertGuestSignup(Shift shift) {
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

    private HttpResponse<ShiftSignupView> postGuestSignup(
            UUID shiftId,
            String email,
            String forwardedFor = null,
            String pathSuffix = ""
    ) {
        def request = HttpRequest.POST("/shifts/${shiftId}/signups${pathSuffix}", [
                guestName : "Guest Volunteer",
                guestEmail: email,
                groupSize : 1
        ])
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor)
        }
        HttpResponse<ShiftSignupView> response = client.exchange(request, ShiftSignupView)
        if (response.body()?.id() != null) {
            dataBuilder.trackShiftSignup(response.body().id())
        }
        return response
    }

    private HttpResponse<ManagedSignupView> getManagedSignup(
            String token,
            String forwardedFor = null,
            String pathSuffix = ""
    ) {
        String uri = UriBuilder.of("/signups/manage${pathSuffix}").queryParam("token", token).build().toString()
        def request = HttpRequest.GET(uri)
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor)
        }
        return client.exchange(request, ManagedSignupView)
    }

    private HttpResponse<String> headManagedSignup(String token) {
        String uri = UriBuilder.of("/signups/manage").queryParam("token", token).build().toString()
        return client.exchange(HttpRequest.HEAD(uri), String)
    }

    private HttpResponse<ManagedSignupView> cancelManagedSignup(String token, String pathSuffix = "") {
        String uri = UriBuilder.of("/signups/manage/cancel${pathSuffix}").queryParam("token", token).build().toString()
        return client.exchange(HttpRequest.POST(uri, null), ManagedSignupView)
    }

    private void verifyRateLimitResponse(HttpClientResponseException ex, boolean expectBody = true) {
        String retryAfter = ex.response.header(HttpHeaders.RETRY_AFTER)
        RateLimitError errorBody = expectBody ? ex.response.getBody(RateLimitError).orElse(null) : null
        verifyAll {
            ex.status == HttpStatus.TOO_MANY_REQUESTS
            retryAfter != null
            !retryAfter.isBlank()
            Integer.parseInt(retryAfter) >= 1
            !expectBody || errorBody != null
            !expectBody || errorBody?.message() == RATE_LIMIT_MESSAGE
        }
    }

    private static MutableHttpResponse<?> awaitFilterResponse(Publisher<MutableHttpResponse<?>> publisher) {
        CompletableFuture<MutableHttpResponse<?>> future = new CompletableFuture<>()
        publisher.subscribe(new Subscriber<MutableHttpResponse<?>>() {
            @Override
            void onSubscribe(Subscription s) {
                s.request(1)
            }

            @Override
            void onNext(MutableHttpResponse<?> response) {
                future.complete(response)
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

    private static ServerFilterChain allowChain() {
        return { HttpRequest<?> req -> Publishers.just(HttpResponse.created([:])) } as ServerFilterChain
    }

    private static MutableHttpResponse<?> filterPost(
            SignupRateLimitFilter filter,
            String path,
            String forwardedFor = null
    ) {
        def request = HttpRequest.POST(path, [:])
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor)
        }
        return awaitFilterResponse(filter.doFilter(request, allowChain()))
    }

    def "POST /shifts/{id}/signups allows 2 requests and returns 429 on the 3rd request"() {
        given: "an active public shift"
        Shift shift = createPublicShift()

        when: "two guest signups are submitted within the rate limit"
        HttpResponse<ShiftSignupView> first = postGuestSignup(shift.id(), "first-${UUID.randomUUID().toString().take(6)}@example.com")
        HttpResponse<ShiftSignupView> second = postGuestSignup(shift.id(), "second-${UUID.randomUUID().toString().take(6)}@example.com")

        then: "both requests succeed"
        verifyAll {
            first.status == HttpStatus.CREATED
            second.status == HttpStatus.CREATED
        }

        when: "a third booking request is submitted from the same client"
        postGuestSignup(shift.id(), "third-${UUID.randomUUID().toString().take(6)}@example.com")

        then: "429 Too Many Requests is returned with Retry-After and the limit message"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex)
    }

    def "booking 429 does not block manage endpoints and GET + cancel share the manage limit"() {
        given: "an active public shift with an existing guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)

        and: "the booking bucket is exhausted"
        postGuestSignup(shift.id(), "b1-${UUID.randomUUID().toString().take(6)}@example.com")
        postGuestSignup(shift.id(), "b2-${UUID.randomUUID().toString().take(6)}@example.com")
        try {
            postGuestSignup(shift.id(), "b3-${UUID.randomUUID().toString().take(6)}@example.com")
            assert false : "Expected booking rate limit on 3rd request"
        } catch (HttpClientResponseException ex) {
            assert ex.status == HttpStatus.TOO_MANY_REQUESTS
        }

        when: "the guest checks and cancels their signup using the manage endpoints"
        HttpResponse<ManagedSignupView> lookup = getManagedSignup(token)
        HttpResponse<ManagedSignupView> cancel = cancelManagedSignup(token)

        then: "both manage requests succeed because the manage bucket is independent"
        verifyAll {
            lookup.status == HttpStatus.OK
            cancel.status == HttpStatus.OK
        }

        when: "a third manage request is sent"
        getManagedSignup(token)

        then: "429 Too Many Requests is returned with Retry-After and the limit message"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex)
    }

    @Unroll
    def "X-Forwarded-For is ignored by default when trust-forwarded-headers is false (#endpoint)"() {
        given: "an active public shift with a guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)

        when: "two requests are sent with one X-Forwarded-For header and a third uses a different IP"
        if (endpoint == "booking") {
            postGuestSignup(shift.id(), "xf1-${UUID.randomUUID().toString().take(6)}@example.com", "203.0.113.10")
            postGuestSignup(shift.id(), "xf2-${UUID.randomUUID().toString().take(6)}@example.com", "203.0.113.10")
            postGuestSignup(shift.id(), "xf3-${UUID.randomUUID().toString().take(6)}@example.com", "198.51.100.77")
        } else {
            getManagedSignup(token, "203.0.113.10")
            getManagedSignup(token, "203.0.113.10")
            getManagedSignup(token, "198.51.100.77")
        }

        then: "the third request is still rate limited because forwarded headers are ignored"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex)

        where:
        endpoint << ["booking", "manage"]
    }

    def "SignupRateLimitFilter uses rightmost trusted proxy IP and falls back on invalid headers"() {
        given: "a filter trusting 1 proxy hop with a limit of 2"
        SignupRateLimitFilter filter = new SignupRateLimitFilter(
                new SignupRateLimitProperties(true, 2, 2, 60, true, 1)
        )
        ServerFilterChain allowChain = { HttpRequest<?> req -> Publishers.just(HttpResponse.created([:])) } as ServerFilterChain
        String path = "/shifts/${UUID.randomUUID()}/signups"

        when: "requests send spoofed leftmost IPs with the same rightmost IP 198.51.100.10"
        MutableHttpResponse<?> a1 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "1.2.3.4, 198.51.100.10"), allowChain))
        MutableHttpResponse<?> a2 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "9.9.9.9, 198.51.100.10"), allowChain))
        MutableHttpResponse<?> a3 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "5.5.5.5, 198.51.100.10"), allowChain))

        and: "requests with a different rightmost IP or invalid X-Forwarded-For values use separate buckets"
        MutableHttpResponse<?> b1 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "198.51.100.10, 203.0.113.25"), allowChain))
        MutableHttpResponse<?> invalid1 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "not-an-ip, still-bad"), allowChain))
        MutableHttpResponse<?> invalid2 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "bad-host"), allowChain))
        MutableHttpResponse<?> invalid3 = awaitFilterResponse(filter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "also-invalid"), allowChain))

        then: "198.51.100.10 is throttled on its 3rd request, 203.0.113.25 is separate, and invalid headers fall back to remoteAddress"
        verifyAll {
            a1.status == HttpStatus.CREATED
            a2.status == HttpStatus.CREATED
            a3.status == HttpStatus.TOO_MANY_REQUESTS
            a3.header(HttpHeaders.RETRY_AFTER) != null
            a3.getBody(RateLimitError).orElse(null)?.message() == RATE_LIMIT_MESSAGE
            b1.status == HttpStatus.CREATED
            invalid1.status == HttpStatus.CREATED
            invalid2.status == HttpStatus.CREATED
            invalid3.status == HttpStatus.TOO_MANY_REQUESTS
        }

        when: "a filter trusts 2 proxy hops"
        SignupRateLimitFilter twoProxyFilter = new SignupRateLimitFilter(
                new SignupRateLimitProperties(true, 2, 2, 60, true, 2)
        )
        MutableHttpResponse<?> p1 = awaitFilterResponse(twoProxyFilter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "1.2.3.4, 198.51.100.10, 10.0.0.1"), allowChain))
        MutableHttpResponse<?> p2 = awaitFilterResponse(twoProxyFilter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "8.8.8.8, 198.51.100.10, 10.0.0.2"), allowChain))
        MutableHttpResponse<?> p3 = awaitFilterResponse(twoProxyFilter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "7.7.7.7, 198.51.100.10, 10.0.0.3"), allowChain))
        MutableHttpResponse<?> shortHeader = awaitFilterResponse(twoProxyFilter.doFilter(HttpRequest.POST(path, [:]).header("X-Forwarded-For", "198.51.100.10"), allowChain))

        then: "it selects the IP before the rightmost trusted proxy and falls back if too few hops exist"
        verifyAll {
            p1.status == HttpStatus.CREATED
            p2.status == HttpStatus.CREATED
            p3.status == HttpStatus.TOO_MANY_REQUESTS
            shortHeader.status == HttpStatus.CREATED
        }

        when: "rightmost forwarded hop slots are invalid or trailing-empty with a valid leftmost IP"
        filter.reset()
        MutableHttpResponse<?> badRight1 = filterPost(filter, path, "1.2.3.4, not-an-ip")
        MutableHttpResponse<?> badRight2 = filterPost(filter, path, "1.2.3.4, ")
        MutableHttpResponse<?> fallback3 = filterPost(filter, path, "still-bad")
        MutableHttpResponse<?> validLeft1 = filterPost(filter, path, "1.2.3.4")

        then: "it falls back to remoteAddress without shifting left to 1.2.3.4"
        verifyAll {
            badRight1.status == HttpStatus.CREATED
            badRight2.status == HttpStatus.CREATED
            fallback3.status == HttpStatus.TOO_MANY_REQUESTS
            validLeft1.status == HttpStatus.CREATED
        }
    }

    def "filter resets counter after window expires on monotonic clock"() {
        given: "a filter with a 10-second window and a controlled clock"
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L)
        SignupRateLimitFilter filter = new SignupRateLimitFilter(
                new SignupRateLimitProperties(true, 2, 2, 10, true, 1),
                100,
                { clockNanos.get() } as LongSupplier
        )
        String path = "/shifts/${UUID.randomUUID()}/signups"
        String clientIp = "198.51.100.40"

        when: "2 requests exhaust the limit and a 3rd arrives after 9 seconds"
        MutableHttpResponse<?> first = filterPost(filter, path, clientIp)
        MutableHttpResponse<?> second = filterPost(filter, path, clientIp)
        clockNanos.addAndGet(9_000_000_000L)
        MutableHttpResponse<?> blocked = filterPost(filter, path, clientIp)

        then: "the 3rd request is blocked with Retry-After of 1 second"
        verifyAll {
            first.status == HttpStatus.CREATED
            second.status == HttpStatus.CREATED
            blocked.status == HttpStatus.TOO_MANY_REQUESTS
            blocked.header(HttpHeaders.RETRY_AFTER) == "1"
        }

        when: "the clock advances past the 10-second window"
        clockNanos.addAndGet(1_000_000_000L)
        MutableHttpResponse<?> reset1 = filterPost(filter, path, clientIp)
        MutableHttpResponse<?> reset2 = filterPost(filter, path, clientIp)
        MutableHttpResponse<?> reset3 = filterPost(filter, path, clientIp)

        then: "the counter resets to 1 and allows 2 new requests before blocking"
        verifyAll {
            reset1.status == HttpStatus.CREATED
            reset2.status == HttpStatus.CREATED
            reset3.status == HttpStatus.TOO_MANY_REQUESTS
        }
    }

    def "filter prunes expired keys before evicting active keys when table is full"() {
        given: "a filter that tracks at most 2 keys over a 10-second window"
        AtomicLong clockNanos = new AtomicLong(0L)
        SignupRateLimitFilter filter = new SignupRateLimitFilter(
                new SignupRateLimitProperties(true, 2, 2, 10, true, 1),
                2,
                { clockNanos.get() } as LongSupplier
        )
        String path = "/shifts/${UUID.randomUUID()}/signups"

        and: "one throttled key at t=0s and one active key at t=5s"
        filterPost(filter, path, "198.51.100.1")
        filterPost(filter, path, "198.51.100.1")
        clockNanos.set(5_000_000_000L)
        MutableHttpResponse<?> ip2First = filterPost(filter, path, "198.51.100.2")

        when: "the first key expires at t=11s and a 3rd key arrives"
        clockNanos.set(11_000_000_000L)
        MutableHttpResponse<?> ip3First = filterPost(filter, path, "198.51.100.3")
        MutableHttpResponse<?> ip2Second = filterPost(filter, path, "198.51.100.2")
        MutableHttpResponse<?> ip2Third = filterPost(filter, path, "198.51.100.2")

        then: "the expired key was pruned and the active non-throttled key kept its count"
        verifyAll {
            ip2First.status == HttpStatus.CREATED
            ip3First.status == HttpStatus.CREATED
            ip2Second.status == HttpStatus.CREATED
            ip2Third.status == HttpStatus.TOO_MANY_REQUESTS
        }
    }

    def "filter evicts oldest non-throttled keys first when full of active entries"() {
        given: "a filter that tracks at most 3 keys over a 60-second window"
        AtomicLong clockNanos = new AtomicLong(0L)
        SignupRateLimitFilter filter = new SignupRateLimitFilter(
                new SignupRateLimitProperties(true, 2, 2, 60, true, 1),
                3,
                { clockNanos.get() } as LongSupplier
        )
        String path = "/shifts/${UUID.randomUUID()}/signups"

        and: "ip1 is throttled at t=0s, ip2 is active at t=1s, and ip3 is active at t=2s"
        filterPost(filter, path, "198.51.100.1")
        filterPost(filter, path, "198.51.100.1")
        clockNanos.set(1_000_000_000L)
        filterPost(filter, path, "198.51.100.2")
        clockNanos.set(2_000_000_000L)
        filterPost(filter, path, "198.51.100.3")

        when: "a 4th active key arrives at t=3s"
        clockNanos.set(3_000_000_000L)
        MutableHttpResponse<?> ip4First = filterPost(filter, path, "198.51.100.4")
        MutableHttpResponse<?> ip1StillBlocked = filterPost(filter, path, "198.51.100.1")
        MutableHttpResponse<?> ip3Second = filterPost(filter, path, "198.51.100.3")
        MutableHttpResponse<?> ip3Blocked = filterPost(filter, path, "198.51.100.3")
        MutableHttpResponse<?> ip2Reset1 = filterPost(filter, path, "198.51.100.2")
        MutableHttpResponse<?> ip2Reset2 = filterPost(filter, path, "198.51.100.2")

        then: "ip1 stays blocked, ip3 stays active, and oldest non-throttled ip2 was evicted"
        verifyAll {
            ip4First.status == HttpStatus.CREATED
            ip1StillBlocked.status == HttpStatus.TOO_MANY_REQUESTS
            ip3Second.status == HttpStatus.CREATED
            ip3Blocked.status == HttpStatus.TOO_MANY_REQUESTS
            ip2Reset1.status == HttpStatus.CREATED
            ip2Reset2.status == HttpStatus.CREATED
        }
    }

    @Unroll
    def "filter bypasses rate limiting when #label"() {
        given: "a filter configured with #label"
        SignupRateLimitFilter filter = new SignupRateLimitFilter(properties)
        String shiftId = UUID.randomUUID()
        HttpRequest<?> request = switch (method) {
            case "DELETE" -> HttpRequest.DELETE("/shifts/${shiftId}/signups")
            case "GET_MANAGE" -> HttpRequest.GET("/signups/manage?token=abc")
            default -> HttpRequest.POST("/shifts/${shiftId}/signups", [:])
        }

        when: "three identical requests pass through the filter"
        List<HttpStatus> statuses = (1..3).collect {
            awaitFilterResponse(filter.doFilter(request, allowChain())).status
        }

        then: "every request passes through without throttling"
        statuses.every { it == HttpStatus.CREATED }

        where:
        label                              | properties                                                 | method
        "enabled is false"                 | new SignupRateLimitProperties(false, 1, 1, 60, false, 1)   | "POST"
        "windowSeconds is 0"               | new SignupRateLimitProperties(true, 1, 1, 0, false, 1)     | "POST"
        "booking maxRequests is 0"         | new SignupRateLimitProperties(true, 0, 1, 60, false, 1)    | "POST"
        "manage maxRequests is 0"          | new SignupRateLimitProperties(true, 1, 0, 60, false, 1)    | "GET_MANAGE"
        "HTTP method is DELETE on signups" | new SignupRateLimitProperties(true, 1, 1, 60, false, 1)    | "DELETE"
    }

    @Unroll
    def "trailing slash and HEAD requests cannot bypass rate limiting (#label)"() {
        given: "an active public shift with an existing guest signup"
        Shift shift = createPublicShift()
        String token = insertGuestSignup(shift)

        when: "2 requests exhaust the bucket and a 3rd uses #label"
        if (bucket == "booking") {
            postGuestSignup(shift.id(), "t1-${UUID.randomUUID().toString().take(6)}@example.com")
            postGuestSignup(shift.id(), "t2-${UUID.randomUUID().toString().take(6)}@example.com")
            postGuestSignup(shift.id(), "t3-${UUID.randomUUID().toString().take(6)}@example.com", null, "/")
        } else if (action == "getSlash") {
            getManagedSignup(token)
            getManagedSignup(token)
            getManagedSignup(token, null, "/")
        } else if (action == "cancelSlash") {
            getManagedSignup(token)
            getManagedSignup(token)
            cancelManagedSignup(token, "/")
        } else {
            headManagedSignup(token)
            headManagedSignup(token)
            headManagedSignup(token)
        }

        then: "429 Too Many Requests is returned"
        def ex = thrown(HttpClientResponseException)
        verifyRateLimitResponse(ex, action != "head")

        where:
        label                          | bucket    | action
        "POST /shifts/{id}/signups/"   | "booking" | "postSlash"
        "GET /signups/manage/"         | "manage"  | "getSlash"
        "POST /signups/manage/cancel/" | "manage"  | "cancelSlash"
        "HEAD /signups/manage"         | "manage"  | "head"
    }

    def "filter falls back to unknown key when request remoteAddress is null"() {
        given: "a filter with a limit of 2 and a request whose remoteAddress is null"
        SignupRateLimitFilter filter = new SignupRateLimitFilter(
                new SignupRateLimitProperties(true, 2, 2, 60, false, 1)
        )
        String path = "/shifts/${UUID.randomUUID()}/signups"
        HttpRequest<?> request = Stub(HttpRequest) {
            getMethod() >> HttpMethod.POST
            getPath() >> path
            getRemoteAddress() >> null
        }

        when: "three requests arrive without a remote address"
        MutableHttpResponse<?> first = awaitFilterResponse(filter.doFilter(request, allowChain()))
        MutableHttpResponse<?> second = awaitFilterResponse(filter.doFilter(request, allowChain()))
        MutableHttpResponse<?> third = awaitFilterResponse(filter.doFilter(request, allowChain()))

        then: "all three share the unknown fallback bucket and the 3rd is rate limited"
        verifyAll {
            first.status == HttpStatus.CREATED
            second.status == HttpStatus.CREATED
            third.status == HttpStatus.TOO_MANY_REQUESTS
        }
    }
}
