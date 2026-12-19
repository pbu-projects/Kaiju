package lol.pbu.kaiju.security;

import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpRequest;
import io.micronaut.security.oauth2.configuration.OauthClientConfiguration;
import io.micronaut.security.token.Claims;
import io.micronaut.security.token.bearer.BearerTokenConfiguration;
import io.micronaut.security.token.jwt.validator.GenericJwtClaimsValidator;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.shared.Text;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Validates JWT audience claims separately for API Bearer tokens and browser OIDC tokens.
 */
@Singleton
public class AudienceClaimsValidator implements GenericJwtClaimsValidator<HttpRequest<?>> {

    static final String AUTHORIZED_PARTY = "azp";

    private final String apiAudience;
    private final Collection<OauthClientConfiguration> oauthClientConfigurations;
    private final BearerTokenConfiguration bearerTokenConfiguration;

    @Inject
    public AudienceClaimsValidator(
            @Nullable SecurityProperties securityProperties,
            @Nullable Collection<OauthClientConfiguration> oauthClientConfigurations,
            @Nullable BearerTokenConfiguration bearerTokenConfiguration,
            @Value("${micronaut.security.oauth2.clients.authentik.client-id:kaiju-client}") @Nullable String fallbackClientId
    ) {
        this.oauthClientConfigurations = oauthClientConfigurations != null ? oauthClientConfigurations : List.of();
        this.bearerTokenConfiguration = bearerTokenConfiguration;
        this.apiAudience = resolveApiAudience(securityProperties, this.oauthClientConfigurations, fallbackClientId);
    }

    @Override
    public boolean validate(@NonNull Claims claims, @Nullable HttpRequest<?> request) {
        Optional<List<String>> audiencesOpt = parseAudiences(claims);
        if (audiencesOpt.isEmpty()) {
            return false;
        }
        List<String> audiences = audiencesOpt.get();

        if (BearerPrecedenceTokenResolver.hasBearerAuthorization(request, bearerTokenConfiguration)) {
            return apiAudience != null && audiences.contains(apiAudience);
        }

        if (oauthClientConfigurations.isEmpty()) {
            return false;
        }

        return oauthClientConfigurations.stream()
                .map(OauthClientConfiguration::getClientId)
                .map(Text::normalize)
                .filter(Objects::nonNull)
                .anyMatch(clientId -> matchesClientAudience(claims, audiences, clientId));
    }

    private static String resolveApiAudience(
            @Nullable SecurityProperties securityProperties,
            Collection<OauthClientConfiguration> oauthClientConfigurations,
            @Nullable String fallbackClientId
    ) {
        String configuredApiAudience = securityProperties != null ? Text.normalize(securityProperties.apiAudience()) : null;
        if (configuredApiAudience != null) {
            return configuredApiAudience;
        }
        return oauthClientConfigurations.stream()
                .map(OauthClientConfiguration::getClientId)
                .map(Text::normalize)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(Text.normalize(fallbackClientId));
    }

    private static boolean matchesClientAudience(Claims claims, List<String> audiences, String clientId) {
        if (!audiences.contains(clientId)) {
            return false;
        }
        Object azp = claims.get(AUTHORIZED_PARTY);
        if (audiences.size() == 1 && azp == null) {
            return true;
        }
        return azp instanceof String azpString
                && !azpString.isBlank()
                && azpString.equalsIgnoreCase(clientId);
    }

    private static Optional<List<String>> parseAudiences(Claims claims) {
        Object rawAud = claims.get(Claims.AUDIENCE);
        if (rawAud instanceof String audString) {
            return audString.isBlank() ? Optional.empty() : Optional.of(List.of(audString));
        }
        if (rawAud instanceof Collection<?> collection && !collection.isEmpty()) {
            boolean allValidStrings = collection.stream()
                    .allMatch(element -> element instanceof String s && !s.isBlank());
            if (!allValidStrings) {
                return Optional.empty();
            }
            return Optional.of(collection.stream().map(String.class::cast).toList());
        }
        return Optional.empty();
    }
}
