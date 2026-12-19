package lol.pbu.kaiju.security;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.token.bearer.BearerTokenConfiguration;
import io.micronaut.security.token.bearer.BearerTokenReader;
import io.micronaut.security.token.reader.DefaultTokenResolver;
import io.micronaut.security.token.reader.TokenReader;
import jakarta.inject.Singleton;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Ensures an Authorization Bearer header takes precedence over browser session cookies.
 */
@Requires(classes = HttpRequest.class)
@Singleton
@Replaces(DefaultTokenResolver.class)
public class BearerPrecedenceTokenResolver extends DefaultTokenResolver {

    private final List<TokenReader<HttpRequest<?>>> bearerReaders;
    private final BearerTokenConfiguration bearerTokenConfiguration;

    public BearerPrecedenceTokenResolver(
            List<TokenReader<HttpRequest<?>>> tokenReaders,
            @Nullable BearerTokenConfiguration bearerTokenConfiguration
    ) {
        super(tokenReaders);
        this.bearerReaders = tokenReaders.stream()
                .filter(BearerTokenReader.class::isInstance)
                .toList();
        this.bearerTokenConfiguration = bearerTokenConfiguration;
    }

    @Override
    @NonNull
    public List<String> resolveTokens(@NonNull HttpRequest<?> request) {
        if (!bearerReaders.isEmpty() && hasBearerAuthorization(request, bearerTokenConfiguration)) {
            return bearerReaders.stream()
                    .map(reader -> reader.findToken(request))
                    .flatMap(Optional::stream)
                    .toList();
        }
        return super.resolveTokens(request);
    }

    static boolean hasBearerAuthorization(
            @Nullable HttpRequest<?> request,
            @Nullable BearerTokenConfiguration bearerTokenConfiguration
    ) {
        if (request == null || bearerTokenConfiguration == null || !bearerTokenConfiguration.isEnabled()) {
            return false;
        }
        String headerName = bearerTokenConfiguration.getHeaderName() != null
                ? bearerTokenConfiguration.getHeaderName()
                : HttpHeaders.AUTHORIZATION;
        String prefix = bearerTokenConfiguration.getPrefix();
        Optional<String> headerValue = request.getHeaders().findFirst(headerName);
        if (headerValue.isEmpty()) {
            return false;
        }
        if (prefix == null || prefix.isEmpty()) {
            return true;
        }
        String normalizedValue = headerValue.get().trim().toLowerCase(Locale.ROOT);
        String normalizedPrefix = prefix.toLowerCase(Locale.ROOT);
        return normalizedValue.equals(normalizedPrefix)
                || normalizedValue.startsWith(normalizedPrefix + " ");
    }
}
