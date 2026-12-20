package lol.pbu.kaiju.config;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import io.micronaut.http.filter.ServerFilterPhase;
import org.reactivestreams.Publisher;

import java.util.regex.Pattern;

/**
 * Adds browser security headers to every HTTP response.
 *
 * <p>Sets {@code X-Content-Type-Options}, {@code X-Frame-Options}, {@code Referrer-Policy}, and a
 * <a href="https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/CSP">Content-Security-Policy</a>
 * that only allows scripts, styles, fonts, images, and API calls from our own
 * site and the trusted map and font hosts we use. Also sets {@code Cache-Control: no-store} on
 * guest signup management and link resend routes so proxies do not store personal details.
 */
@Filter(Filter.MATCH_ALL_PATTERN)
public class SecurityHeadersFilter implements HttpServerFilter {

    private static final String HEADER_X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";
    private static final String HEADER_X_FRAME_OPTIONS = "X-Frame-Options";
    private static final String HEADER_REFERRER_POLICY = "Referrer-Policy";
    private static final String HEADER_CONTENT_SECURITY_POLICY = "Content-Security-Policy";

    private static final String VALUE_NOSNIFF = "nosniff";
    private static final String VALUE_DENY = "DENY";
    private static final String VALUE_REFERRER_POLICY = "strict-origin-when-cross-origin";
    private static final String VALUE_NO_STORE = "no-store";
    private static final String SIGNUPS_MANAGE_PATH = "/signups/manage";
    private static final String SIGNUPS_MANAGE_PREFIX = "/signups/manage/";
    private static final Pattern RESEND_LINK_PATH_PATTERN = Pattern.compile("^/shifts/[^/]+/signups/resend-link/?$");
    private static final String VALUE_CSP = "default-src 'self'; "
            + "script-src 'self' https://unpkg.com/leaflet@1.9.4/dist/leaflet.js; "
            + "style-src 'self' 'unsafe-inline' https://unpkg.com/leaflet@1.9.4/dist/leaflet.css https://fonts.googleapis.com; "
            + "font-src 'self' https://fonts.gstatic.com; "
            + "img-src 'self' data: https://*.tile.openstreetmap.org https://unpkg.com/leaflet@1.9.4/dist/images/; "
            + "connect-src 'self' https://nominatim.openstreetmap.org; "
            + "frame-ancestors 'none'; "
            + "base-uri 'self'; "
            + "form-action 'self'";

    @Override
    public int getOrder() {
        return ServerFilterPhase.FIRST.order();
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        String path = request.getPath();
        boolean isNoStorePath = SIGNUPS_MANAGE_PATH.equals(path)
                || path.startsWith(SIGNUPS_MANAGE_PREFIX)
                || RESEND_LINK_PATH_PATTERN.matcher(path).matches();
        return Publishers.map(chain.proceed(request), response -> {
            MutableHttpHeaders headers = response.getHeaders();
            headers.set(HEADER_X_CONTENT_TYPE_OPTIONS, VALUE_NOSNIFF);
            headers.set(HEADER_X_FRAME_OPTIONS, VALUE_DENY);
            headers.set(HEADER_REFERRER_POLICY, VALUE_REFERRER_POLICY);
            headers.set(HEADER_CONTENT_SECURITY_POLICY, VALUE_CSP);
            if (isNoStorePath) {
                headers.set(HttpHeaders.CACHE_CONTROL, VALUE_NO_STORE);
            }
            return response;
        });
    }
}
