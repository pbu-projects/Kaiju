package lol.pbu.kaiju.shared;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;

/**
 * In-memory fixed-window rate limiter with bounded key tracking.
 *
 * @param <K> key type identifying a rate-limit bucket and caller
 */
public class FixedWindowRateLimiter<K> {

    public static final int DEFAULT_MAX_TRACKED_KEYS = 10_000;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final int maxTrackedKeys;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap<K, WindowCounter> counters = new ConcurrentHashMap<>();
    private final AtomicBoolean pruning = new AtomicBoolean(false);

    public FixedWindowRateLimiter() {
        this(DEFAULT_MAX_TRACKED_KEYS, System::nanoTime);
    }

    public FixedWindowRateLimiter(int maxTrackedKeys, LongSupplier nanoClock) {
        this.maxTrackedKeys = Math.max(1, maxTrackedKeys);
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
    }

    public void reset() {
        counters.clear();
    }

    /**
     * Checks and increments the counter for {@code key}.
     *
     * @return 0 if the request is allowed, or seconds until retry when rate limited
     */
    public long tryAcquire(
            K key,
            int maxRequests,
            int windowSeconds,
            ToIntFunction<K> maxRequestsResolver
    ) {
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(maxRequestsResolver, "maxRequestsResolver must not be null");
        if (windowSeconds <= 0 || maxRequests <= 0) {
            return 0L;
        }
        long windowNanos = Math.multiplyExact(windowSeconds, NANOS_PER_SECOND);
        long nowNanos = nanoClock.getAsLong();
        pruneIfNeeded(key, nowNanos, windowNanos, maxRequestsResolver);
        return checkAndIncrement(key, maxRequests, nowNanos, windowNanos);
    }

    private void pruneIfNeeded(
            K currentKey,
            long nowNanos,
            long windowNanos,
            ToIntFunction<K> maxRequestsResolver
    ) {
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
                evictBoundedBatch(currentKey, nowNanos, maxRequestsResolver);
            }
        } finally {
            pruning.set(false);
        }
    }

    private void evictBoundedBatch(
            K currentKey,
            long nowNanos,
            ToIntFunction<K> maxRequestsResolver
    ) {
        int evictLimit = Math.max(1, maxTrackedKeys / 10);
        List<K> victims = counters.entrySet().stream()
                .filter(entry -> !entry.getKey().equals(currentKey))
                .map(entry -> new EvictionCandidate<>(
                        entry.getKey(),
                        entry.getValue().count() >= maxRequestsResolver.applyAsInt(entry.getKey()),
                        entry.getValue().windowStartNanos() - nowNanos
                ))
                .sorted(Comparator.comparing(EvictionCandidate<K>::throttled)
                        .thenComparingLong(EvictionCandidate::relativeStartNanos))
                .limit(evictLimit)
                .map(EvictionCandidate::key)
                .toList();
        victims.forEach(counters::remove);
    }

    private long checkAndIncrement(K key, int maxRequests, long nowNanos, long windowNanos) {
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

    private record EvictionCandidate<K>(K key, boolean throttled, long relativeStartNanos) {
    }

    private record WindowCounter(long windowStartNanos, int count) {
    }
}
