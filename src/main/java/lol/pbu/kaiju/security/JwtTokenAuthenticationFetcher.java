package lol.pbu.kaiju.security;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.server.util.HttpHostResolver;
import io.micronaut.http.server.util.locale.HttpLocaleResolver;
import io.micronaut.security.event.TokenValidatedEvent;
import io.micronaut.security.token.TokenAuthenticationFetcher;
import io.micronaut.security.token.jwt.validator.ReactiveJsonWebTokenValidator;
import io.micronaut.security.token.reader.TokenResolver;
import io.micronaut.security.token.validator.TokenValidator;
import jakarta.inject.Singleton;

import java.util.List;

/**
 * Restricts request token authentication to validated JWTs so remote UserInfo lookups cannot bypass audience checks.
 */
@Requires(classes = HttpRequest.class)
@Requires(beans = HttpHostResolver.class)
@Singleton
@Replaces(TokenAuthenticationFetcher.class)
public class JwtTokenAuthenticationFetcher extends TokenAuthenticationFetcher {

    public JwtTokenAuthenticationFetcher(
            List<TokenValidator<HttpRequest<?>>> tokenValidators,
            TokenResolver<HttpRequest<?>> tokenResolver,
            ApplicationEventPublisher<TokenValidatedEvent> tokenValidatedEventPublisher,
            HttpHostResolver httpHostResolver,
            HttpLocaleResolver httpLocaleResolver
    ) {
        super(
                tokenValidators.stream()
                        .filter(ReactiveJsonWebTokenValidator.class::isInstance)
                        .toList(),
                tokenResolver,
                tokenValidatedEventPublisher,
                httpHostResolver,
                httpLocaleResolver
        );
    }
}
