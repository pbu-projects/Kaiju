package lol.pbu.kaiju.shared;

import io.micronaut.http.HttpRequest;
import org.jspecify.annotations.Nullable;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Resolves the caller's IP address from a request, with optional trusted-proxy header handling.
 */
public final class ClientIpResolver {

    private static final String HEADER_X_FORWARDED_FOR = "X-Forwarded-For";

    private ClientIpResolver() {
    }

    public static String resolve(
            HttpRequest<?> request,
            boolean trustForwardedHeaders,
            int trustedProxyCount
    ) {
        if (trustForwardedHeaders && trustedProxyCount >= 1) {
            String forwardedIp = resolveForwardedIp(request, trustedProxyCount);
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
    private static String resolveForwardedIp(HttpRequest<?> request, int trustedProxyCount) {
        List<@Nullable String> hops = request.getHeaders().getAll(HEADER_X_FORWARDED_FOR).stream()
                .flatMap(header -> Arrays.stream(header.split(",", -1)))
                .map(String::trim)
                .map(ClientIpResolver::parseIpLiteral)
                .toList();
        if (hops.size() < trustedProxyCount) {
            return null;
        }
        int targetIndex = hops.size() - trustedProxyCount;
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
}
