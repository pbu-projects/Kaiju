package lol.pbu.kaiju.security;

import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * Parses and compares HTTP origin values for CSRF checks.
 */
final class Origins {

    private static final String SCHEME_HTTP = "http";
    private static final String SCHEME_HTTPS = "https";
    private static final int DEFAULT_HTTP_PORT = 80;
    private static final int DEFAULT_HTTPS_PORT = 443;
    private static final int MAX_PORT = 65535;

    private Origins() {
    }

    static @Nullable String parseOrigin(@Nullable String rawOrigin) {
        String trimmed = Text.normalize(rawOrigin);
        if (trimmed == null || "null".equalsIgnoreCase(trimmed)) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException _) {
            return null;
        }
        String rawScheme = uri.getScheme();
        if (rawScheme == null) {
            return null;
        }
        String scheme = rawScheme.toLowerCase(Locale.ROOT);
        if (!SCHEME_HTTP.equals(scheme) && !SCHEME_HTTPS.equals(scheme)) {
            return null;
        }
        String rawAuthority = uri.getRawAuthority();
        String host = uri.getHost();
        if (rawAuthority == null
                || rawAuthority.endsWith(":")
                || host == null
                || host.isBlank()
                || uri.getRawUserInfo() != null
                || !uri.getRawPath().isEmpty()
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            return null;
        }
        int port = uri.getPort();
        if (port < -1 || port == 0 || port > MAX_PORT) {
            return null;
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (port == -1 || isDefaultPort(scheme, port)) {
            return scheme + "://" + normalizedHost;
        }
        return scheme + "://" + normalizedHost + ":" + port;
    }

    static @Nullable String resolveTargetOrigin(HttpRequest<?> request) {
        List<String> hostHeaders = request.getHeaders().getAll(HttpHeaders.HOST);
        if (hostHeaders.size() != 1) {
            return null;
        }
        String host = Text.normalize(hostHeaders.getFirst());
        if (host == null) {
            return null;
        }
        String scheme = request.isSecure() ? SCHEME_HTTPS : SCHEME_HTTP;
        return parseOrigin(scheme + "://" + host);
    }

    private static boolean isDefaultPort(String scheme, int port) {
        return (SCHEME_HTTP.equals(scheme) && port == DEFAULT_HTTP_PORT)
                || (SCHEME_HTTPS.equals(scheme) && port == DEFAULT_HTTPS_PORT);
    }
}
