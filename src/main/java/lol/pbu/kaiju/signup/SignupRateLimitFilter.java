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
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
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

    private static final int MAX_TRACKED_KEYS = 10_000;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final String HEADER_X_FORWARDED_FOR = "X-Forwarded-For";
    private static final Pattern BOOKING_PATH_PATTERN = Pattern.compile("^/shifts/[^/]+/signups$");
    private static final Pattern RESEND_PATH_PATTERN = Pattern.compile("^/shifts/[^/]+/signups/resend-link$");
    private static final String MANAGE_PATH = "/signups/manage";
    @SuppressWarnings("java:S1075")
    private static final String MANAGE_CANCEL_PATH = "/signups/manage/cancel";

    private final SignupRateLimitProperties properties;
    private final int maxTrackedKeys;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap<RateLimitKey, WindowCounter> counters = new ConcurrentHashMap<>();
    private final AtomicBoolean pruning = new AtomicBoolean(false);

    @Inject
    public SignupRateLimitFilter(SignupRateLimitProperties properties) {
        this(properties, MAX_TRACKED_KEYS, System::nanoTime);
    }

    SignupRateLimitFilter(SignupRateLimitProperties properties, int maxTrackedKeys, LongSupplier nanoClock) {
        this.properties = Objects.requireNonNull(properties);
        this.maxTrackedKeys = Math.max(1, maxTrackedKeys);
        this.nanoClock = Objects.requireNonNull(nanoClock);
    }

    public void reset() {
        counters.clear();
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

        long windowNanos = Math.multiplyExact(properties.windowSeconds(), NANOS_PER_SECOND);
        long nowNanos = nanoClock.getAsLong();
        RateLimitKey key = new RateLimitKey(bucket, resolveClientIp(request));
        pruneIfNeeded(key, nowNanos, windowNanos);

        long retryAfterSeconds = checkAndIncrement(key, maxRequests, nowNanos, windowNanos);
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

    private String resolveClientIp(HttpRequest<?> request) {
        if (properties.trustForwardedHeaders()) {
            String forwardedIp = resolveForwardedIp(request);
            if (forwardedIp != null) {
                return forwardedIp;
            }
        }
        return resolveRemoteAddressIp(request);
    }

    // Netty channels can return a null remote address even though Micronaut marks requests non-null.
    @SuppressWarnings("java:S2583")
    private static String resolveRemoteAddressIp(HttpRequest<?> request) {
        InetSocketAddress remoteAddress = request.getRemoteAddress();
        if (remoteAddress == null) {
            return "unknown";
        }
        if (remoteAddress.getAddress() != null) {
            return remoteAddress.getAddress().getHostAddress();
        }
        String host = remoteAddress.getHostString();
        return host != null && !host.isBlank() ? host : "unknown";
    }

    @Nullable
    private String resolveForwardedIp(HttpRequest<?> request) {
        int proxyHops = properties.trustedProxyCount();
        List<@Nullable String> hops = request.getHeaders().getAll(HEADER_X_FORWARDED_FOR).stream()
                .flatMap(header -> Arrays.stream(header.split(",", -1)))
                .map(String::trim)
                .map(SignupRateLimitFilter::parseIpLiteral)
                .toList();
        if (hops.size() < proxyHops) {
            return null;
        }
        int targetIndex = hops.size() - proxyHops;
        boolean allTrustedRightmostValid = hops.subList(targetIndex, hops.size()).stream()
                .allMatch(Objects::nonNull);
        return allTrustedRightmostValid ? hops.get(targetIndex) : null;
    }

    @Nullable
    private static String parseIpLiteral(String candidate) {
        if (candidate.isEmpty()) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(candidate).getHostAddress();
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private void pruneIfNeeded(RateLimitKey currentKey, long nowNanos, long windowNanos) {
        if (counters.containsKey(currentKey) || counters.size() < maxTrackedKeys) {
            return;
        }
        if (!pruning.compareAndSet(false, true)) {
            return;
        }
        try {
            counters.entrySet().removeIf(entry ->
                    !entry.getKey().equals(currentKey)
                            && nowNanos - entry.getValue().windowStartNanos() >= windowNanos);
            if (counters.size() >= maxTrackedKeys) {
                evictBoundedBatch(currentKey, nowNanos);
            }
        } finally {
            pruning.set(false);
        }
    }

    private void evictBoundedBatch(RateLimitKey currentKey, long nowNanos) {
        int evictLimit = Math.max(1, maxTrackedKeys / 10);
        List<RateLimitKey> victims = counters.entrySet().stream()
                .filter(entry -> !entry.getKey().equals(currentKey))
                .map(entry -> new EvictionCandidate(
                        entry.getKey(),
                        entry.getValue().count() >= maxRequestsFor(entry.getKey().bucket()),
                        entry.getValue().windowStartNanos() - nowNanos
                ))
                .sorted(Comparator.comparing(EvictionCandidate::throttled)
                        .thenComparingLong(EvictionCandidate::relativeStartNanos))
                .limit(evictLimit)
                .map(EvictionCandidate::key)
                .toList();
        victims.forEach(counters::remove);
    }

    private long checkAndIncrement(RateLimitKey key, int maxRequests, long nowNanos, long windowNanos) {
        long[] retryAfterHolder = {0L};
        counters.compute(key, (ignored, existing) -> {
            if (existing == null || nowNanos - existing.windowStartNanos() >= windowNanos) {
                return new WindowCounter(nowNanos, 1);
            }
            if (existing.count() < maxRequests) {
                return new WindowCounter(existing.windowStartNanos(), existing.count() + 1);
            }
            long elapsedNanos = Math.max(0L, nowNanos - existing.windowStartNanos());
            long remainingNanos = Math.max(1L, windowNanos - elapsedNanos);
            retryAfterHolder[0] = Math.ceilDiv(remainingNanos, NANOS_PER_SECOND);
            return existing;
        });
        return retryAfterHolder[0];
    }

    private enum RateLimitBucket {
        BOOKING,
        MANAGE,
        RESEND
    }

    private record RateLimitKey(RateLimitBucket bucket, String clientIp) {
    }

    private record EvictionCandidate(RateLimitKey key, boolean throttled, long relativeStartNanos) {
    }

    private record WindowCounter(long windowStartNanos, int count) {
    }
}
