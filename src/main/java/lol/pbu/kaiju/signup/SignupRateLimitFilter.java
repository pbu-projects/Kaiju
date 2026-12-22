package lol.pbu.kaiju.signup;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import io.micronaut.http.filter.ServerFilterPhase;
import jakarta.inject.Inject;
import lol.pbu.kaiju.shared.ClientIpResolver;
import lol.pbu.kaiju.shared.FixedWindowRateLimiter;
import lol.pbu.kaiju.shared.RateLimitError;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Limits how fast one client IP can hit public signup booking and guest management endpoints.
 */
@Filter(patterns = {
        "/shifts/*/signups",
        "/shifts/*/signups/",
        "/shifts/*/signups/resend-link",
        "/shifts/*/signups/resend-link/",
        "/signups/manage",
        "/signups/manage/",
        "/signups/manage/cancel",
        "/signups/manage/cancel/"
})
public class SignupRateLimitFilter implements HttpServerFilter {

    private static final Pattern BOOKING_PATH_PATTERN = Pattern.compile("^/shifts/[^/]+/signups$");
    private static final Pattern RESEND_PATH_PATTERN = Pattern.compile("^/shifts/[^/]+/signups/resend-link$");
    private static final String MANAGE_PATH = "/signups/manage";
    @SuppressWarnings("java:S1075")
    private static final String MANAGE_CANCEL_PATH = "/signups/manage/cancel";

    private final SignupRateLimitProperties properties;
    private final FixedWindowRateLimiter<RateLimitKey> rateLimiter;

    @Inject
    public SignupRateLimitFilter(SignupRateLimitProperties properties) {
        this(properties, FixedWindowRateLimiter.DEFAULT_MAX_TRACKED_KEYS, System::nanoTime);
    }

    SignupRateLimitFilter(SignupRateLimitProperties properties, int maxTrackedKeys, LongSupplier nanoClock) {
        this.properties = Objects.requireNonNull(properties);
        this.rateLimiter = new FixedWindowRateLimiter<>(maxTrackedKeys, nanoClock);
    }

    public void reset() {
        rateLimiter.reset();
    }

    @Override
    public int getOrder() {
        return ServerFilterPhase.SECURITY.before();
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        RateLimitBucket bucket = resolveBucket(request);
        if (bucket == null || !properties.enabled() || properties.windowSeconds() <= 0) {
            return chain.proceed(request);
        }

        int maxRequests = maxRequestsFor(bucket);
        if (maxRequests <= 0) {
            return chain.proceed(request);
        }

        String clientIp = ClientIpResolver.resolve(
                request,
                properties.trustForwardedHeaders(),
                properties.trustedProxyCount()
        );
        RateLimitKey key = new RateLimitKey(bucket, clientIp);
        long retryAfterSeconds = rateLimiter.tryAcquire(
                key,
                maxRequests,
                properties.windowSeconds(),
                k -> maxRequestsFor(k.bucket())
        );
        if (retryAfterSeconds > 0) {
            return Publishers.just(
                    HttpResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                            .header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds))
                            .body(new RateLimitError("Too many requests. Please try again later."))
            );
        }
        return chain.proceed(request);
    }

    private int maxRequestsFor(RateLimitBucket bucket) {
        return switch (bucket) {
            case BOOKING -> properties.bookingMaxRequests();
            case MANAGE -> properties.manageMaxRequests();
            case RESEND -> properties.resendMaxRequests();
        };
    }

    @Nullable
    private RateLimitBucket resolveBucket(HttpRequest<?> request) {
        HttpMethod method = request.getMethod();
        String path = normalizePath(request.getPath());
        if (method == HttpMethod.POST && BOOKING_PATH_PATTERN.matcher(path).matches()) {
            return RateLimitBucket.BOOKING;
        }
        if (method == HttpMethod.POST && RESEND_PATH_PATTERN.matcher(path).matches()) {
            return RateLimitBucket.RESEND;
        }
        if (((method == HttpMethod.GET || method == HttpMethod.HEAD || method == HttpMethod.POST)
                && MANAGE_PATH.equals(path))
                || (method == HttpMethod.POST && MANAGE_CANCEL_PATH.equals(path))) {
            return RateLimitBucket.MANAGE;
        }
        return null;
    }

    private static String normalizePath(String path) {
        return path.length() > 1 && path.endsWith("/")
                ? path.substring(0, path.length() - 1)
                : path;
    }

    private enum RateLimitBucket {
        BOOKING,
        MANAGE,
        RESEND
    }

    private record RateLimitKey(RateLimitBucket bucket, String clientIp) {
    }
}
