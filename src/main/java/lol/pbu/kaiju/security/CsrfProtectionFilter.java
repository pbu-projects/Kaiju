package lol.pbu.kaiju.security;

import io.micronaut.context.annotation.Requires;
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
import io.micronaut.http.hateoas.JsonError;
import io.micronaut.security.token.bearer.BearerTokenConfiguration;
import io.micronaut.security.token.cookie.AccessTokenCookieConfiguration;
import io.micronaut.security.token.cookie.CookieTokenReader;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Blocks cross-site state-changing requests that rely on browser session cookies.
 */
@Requires(beans = CookieTokenReader.class)
@Filter(Filter.MATCH_ALL_PATTERN)
public class CsrfProtectionFilter implements HttpServerFilter {

    private static final Set<HttpMethod> SAFE_METHODS = EnumSet.of(
            HttpMethod.GET,
            HttpMethod.HEAD,
            HttpMethod.OPTIONS,
            HttpMethod.TRACE
    );
    private static final String HEADER_SEC_FETCH_SITE = "Sec-Fetch-Site";
    private static final String DEFAULT_AUTH_COOKIE_NAME = "JWT";
    private static final String FETCH_SITE_SAME_ORIGIN = "same-origin";
    private static final String FETCH_SITE_SAME_SITE = "same-site";
    private static final String FETCH_SITE_CROSS_SITE = "cross-site";
    private static final String REJECT_MESSAGE = "Cross-site request rejected";

    private final CsrfProperties properties;
    private final AccessTokenCookieConfiguration accessTokenCookieConfiguration;
    private final @Nullable BearerTokenConfiguration bearerTokenConfiguration;

    public CsrfProtectionFilter(
            CsrfProperties properties,
            AccessTokenCookieConfiguration accessTokenCookieConfiguration,
            @Nullable BearerTokenConfiguration bearerTokenConfiguration
    ) {
        this.properties = properties;
        this.accessTokenCookieConfiguration = accessTokenCookieConfiguration;
        this.bearerTokenConfiguration = bearerTokenConfiguration;
    }

    @Override
    public int getOrder() {
        return ServerFilterPhase.SECURITY.before() + 1;
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if (!requiresCsrfCheck(request) || isAllowedOrigin(request)) {
            return chain.proceed(request);
        }
        return Publishers.just(
                HttpResponse.status(HttpStatus.FORBIDDEN)
                        .body(new JsonError(REJECT_MESSAGE))
        );
    }

    private boolean requiresCsrfCheck(HttpRequest<?> request) {
        if (!properties.enabled() || SAFE_METHODS.contains(request.getMethod())) {
            return false;
        }
        if (BearerPrecedenceTokenResolver.hasBearerAuthorization(request, bearerTokenConfiguration)) {
            return false;
        }
        return request.getCookies().findCookie(resolveAuthCookieName()).isPresent();
    }

    private String resolveAuthCookieName() {
        String configured = Text.normalize(accessTokenCookieConfiguration.getCookieName());
        return configured != null ? configured : DEFAULT_AUTH_COOKIE_NAME;
    }

    private boolean isAllowedOrigin(HttpRequest<?> request) {
        List<String> fetchSiteHeaders = request.getHeaders().getAll(HEADER_SEC_FETCH_SITE);
        List<String> originHeaders = request.getHeaders().getAll(HttpHeaders.ORIGIN);
        if (fetchSiteHeaders.size() > 1 || originHeaders.size() > 1) {
            return false;
        }
        String parsedOrigin = null;
        if (!originHeaders.isEmpty()) {
            parsedOrigin = Origins.parseOrigin(originHeaders.getFirst());
            if (parsedOrigin == null) {
                return false;
            }
        }
        if (!fetchSiteHeaders.isEmpty()) {
            return isAllowedFetchSite(fetchSiteHeaders.getFirst(), parsedOrigin);
        }
        return isTrustedOrSameTargetOrigin(request, parsedOrigin);
    }

    private boolean isAllowedFetchSite(String rawFetchSite, @Nullable String parsedOrigin) {
        String normalized = Text.normalize(rawFetchSite);
        if (normalized == null) {
            return false;
        }
        String fetchSite = normalized.toLowerCase(Locale.ROOT);
        if (FETCH_SITE_SAME_ORIGIN.equals(fetchSite)) {
            return true;
        }
        if (FETCH_SITE_SAME_SITE.equals(fetchSite) || FETCH_SITE_CROSS_SITE.equals(fetchSite)) {
            return parsedOrigin != null && isTrustedOrigin(parsedOrigin);
        }
        return false;
    }

    private boolean isTrustedOrSameTargetOrigin(HttpRequest<?> request, @Nullable String parsedOrigin) {
        if (parsedOrigin == null) {
            return false;
        }
        if (isTrustedOrigin(parsedOrigin)) {
            return true;
        }
        String targetOrigin = Origins.resolveTargetOrigin(request);
        return parsedOrigin.equals(targetOrigin);
    }

    private boolean isTrustedOrigin(String parsedOrigin) {
        return properties.trustedOrigins().contains(parsedOrigin);
    }
}
