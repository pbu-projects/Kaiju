package lol.pbu.kaiju.shared;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import org.jspecify.annotations.Nullable;

import java.net.InetAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Validates and normalizes public HTTP and HTTPS URLs.
 */
public final class PublicUrls {

    private static final Pattern DNS_LABEL_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern TLD_PATTERN = Pattern.compile("^(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})$");

    private PublicUrls() {
    }

    public static @Nullable String normalizeAndValidate(
            @Nullable String rawUrl,
            int maxLength,
            String errorMessage
    ) {
        String value = Text.normalize(rawUrl);
        if (value == null) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, errorMessage);
        }
        URI parsed;
        try {
            parsed = URI.create(value);
        } catch (IllegalArgumentException _) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, errorMessage);
        }
        String scheme = parsed.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || parsed.getRawUserInfo() != null
                || !isAllowedPublicHost(parsed.getHost())) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, errorMessage);
        }
        return scheme.toLowerCase(Locale.ROOT) + value.substring(scheme.length());
    }

    private static boolean isAllowedPublicHost(@Nullable String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String candidate = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        if (candidate.isEmpty()) {
            return false;
        }
        if (candidate.startsWith("[") && candidate.endsWith("]")) {
            String literal = candidate.substring(1, candidate.length() - 1);
            if (literal.contains("%")) {
                return false;
            }
            try {
                return !isDisallowedIpAddress(InetAddress.ofLiteral(literal));
            } catch (IllegalArgumentException _) {
                return false;
            }
        }
        try {
            return !isDisallowedIpAddress(InetAddress.ofLiteral(candidate));
        } catch (IllegalArgumentException _) {
            // Not an IP literal; validate as a public DNS hostname below.
        }
        String lower = candidate.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lower)
                || lower.endsWith(".localhost")
                || lower.endsWith(".local")
                || lower.endsWith(".internal")) {
            return false;
        }
        String[] labels = lower.split("\\.", -1);
        if (labels.length < 2) {
            return false;
        }
        return Arrays.stream(labels).allMatch(label -> DNS_LABEL_PATTERN.matcher(label).matches())
                && TLD_PATTERN.matcher(labels[labels.length - 1]).matches();
    }

    private static boolean isDisallowedIpAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) {
            return (bytes[0] & 0xfe) == 0xfc;
        }
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        return first == 0 || (first == 100 && (second & 0xc0) == 64);
    }
}
