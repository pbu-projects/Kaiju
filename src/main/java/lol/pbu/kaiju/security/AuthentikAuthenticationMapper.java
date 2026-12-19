package lol.pbu.kaiju.security;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.authentication.AuthenticationResponse;
import io.micronaut.security.oauth2.endpoint.authorization.state.State;
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdAuthenticationMapper;
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdClaims;
import io.micronaut.security.oauth2.endpoint.token.response.OpenIdTokenResponse;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.shared.SqlErrors;
import lol.pbu.kaiju.user.User;
import lol.pbu.kaiju.user.UserRole;
import lol.pbu.kaiju.user.UserService;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Named("authentik")
@Singleton
@ExecuteOn(TaskExecutors.VIRTUAL)
public class AuthentikAuthenticationMapper implements OpenIdAuthenticationMapper {

    private static final Logger LOG = LoggerFactory.getLogger(AuthentikAuthenticationMapper.class);

    private final UserService userService;
    private final IdentityProviderRoleMapper identityProviderRoleMapper;

    public AuthentikAuthenticationMapper(@NonNull UserService userService, @NonNull IdentityProviderRoleMapper identityProviderRoleMapper) {
        this.userService = userService;
        this.identityProviderRoleMapper = identityProviderRoleMapper;
    }

    @Override
    @NonNull
    public Publisher<AuthenticationResponse> createAuthenticationResponse(
            @NonNull String providerName,
            @NonNull OpenIdTokenResponse tokenResponse,
            @NonNull OpenIdClaims openIdClaims,
            @Nullable State state) {
        String email = openIdClaims.getEmail();
        if (email == null || email.isBlank()) {
            return Publishers.just(AuthenticationResponse.failure("No email present in OpenID claims"));
        }

        if (!ClaimExtractor.isEmailVerified(openIdClaims.get("email_verified"))) {
            return Publishers.just(AuthenticationResponse.failure("Email is not verified in OpenID claims"));
        }

        Optional<String> issuerOpt = ClaimExtractor.extractTextClaim(openIdClaims.get("iss"), ClaimExtractor.MAX_ISSUER_LENGTH);
        if (issuerOpt.isEmpty()) {
            return Publishers.just(AuthenticationResponse.failure("Missing or invalid issuer in OpenID claims"));
        }

        Optional<String> subjectOpt = ClaimExtractor.extractTextClaim(openIdClaims.get("sub"), ClaimExtractor.MAX_SUBJECT_LENGTH);
        if (subjectOpt.isEmpty()) {
            return Publishers.just(AuthenticationResponse.failure("Missing or invalid subject in OpenID claims"));
        }

        String issuer = issuerOpt.get();
        String subject = subjectOpt.get();
        String canonicalEmail = email.toLowerCase(Locale.ROOT).trim();
        Object groupsObj = openIdClaims.get(IdentityProviderRoleMapper.CLAIMS_GROUPS_KEY);
        UserRole initialRole = identityProviderRoleMapper.resolveRoleFromGroupObject(groupsObj);

        User user;
        try {
            user = userService.provisionOrGetUser(issuer, subject, canonicalEmail, initialRole);
        } catch (Exception e) {
            LOG.warn("Failed to provision or authenticate user for issuer {}: {}", issuer, SqlErrors.summarize(e));
            String message = e instanceof HttpStatusException
                    && e.getMessage() != null
                    && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : "Authentication failed";
            return Publishers.just(AuthenticationResponse.failure(message));
        }

        // Using the user's UUID as the principal name is best practice since emails can change
        List<String> roles = ClaimExtractor.buildRoleClaims(user);

        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("email", user.email());
        attributes.put("email_verified", true);
        attributes.put(OPENID_TOKEN_KEY, tokenResponse.getIdToken());
        attributes.values().removeIf(value -> value == null || (value instanceof String s && s.isBlank()));

        AuthenticationResponse response = AuthenticationResponse.success(
                user.id().toString(),
                roles,
                attributes
        );

        return Publishers.just(response);
    }
}
