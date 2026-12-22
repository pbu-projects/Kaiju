package lol.pbu.kaiju.moderation;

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
import lol.pbu.kaiju.moderation.ModerationProperties.ContactRateLimitProperties;
import lol.pbu.kaiju.shared.ClientIpResolver;
import lol.pbu.kaiju.shared.FixedWindowRateLimiter;
import lol.pbu.kaiju.shared.RateLimitError;
import org.reactivestreams.Publisher;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Limits how fast one client IP can hit the public contact routing endpoint.
 */
@Filter(patterns = {"/contact", "/contact/"})
public class ContactRateLimitFilter implements HttpServerFilter {

    private static final String CONTACT_PATH = "/contact";

    private final ContactRateLimitProperties properties;
    private final FixedWindowRateLimiter<String> rateLimiter;

    @Inject
    public ContactRateLimitFilter(ContactRateLimitProperties properties) {
        this(properties, FixedWindowRateLimiter.DEFAULT_MAX_TRACKED_KEYS, System::nanoTime);
    }

    ContactRateLimitFilter(ContactRateLimitProperties properties, int maxTrackedKeys, LongSupplier nanoClock) {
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
        if (!isContactRequest(request)
                || !properties.enabled()
                || properties.windowSeconds() <= 0
                || properties.maxRequests() <= 0) {
            return chain.proceed(request);
        }

        String clientIp = ClientIpResolver.resolve(
                request,
                properties.trustForwardedHeaders(),
                properties.trustedProxyCount()
        );
        long retryAfterSeconds = rateLimiter.tryAcquire(
                clientIp,
                properties.maxRequests(),
                properties.windowSeconds(),
                ignored -> properties.maxRequests()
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

    private static boolean isContactRequest(HttpRequest<?> request) {
        HttpMethod method = request.getMethod();
        if (method != HttpMethod.GET && method != HttpMethod.HEAD) {
            return false;
        }
        String path = request.getPath();
        String normalized = path.length() > 1 && path.endsWith("/")
                ? path.substring(0, path.length() - 1)
                : path;
        return CONTACT_PATH.equals(normalized);
    }
}
