package lol.pbu.kaiju.security;

import com.nimbusds.jwt.JWT;
import com.nimbusds.jwt.JWTClaimsSet;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.token.RolesFinder;
import io.micronaut.security.token.config.TokenConfiguration;
import io.micronaut.security.token.jwt.validator.DefaultJwtAuthenticationFactory;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.shared.SqlErrors;
import lol.pbu.kaiju.user.User;
import lol.pbu.kaiju.user.UserRole;
import lol.pbu.kaiju.user.UserService;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.text.ParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Singleton
@Replaces(DefaultJwtAuthenticationFactory.class)
public class KaijuJwtAuthenticationFactory extends DefaultJwtAuthenticationFactory {

    private static final Logger LOG = LoggerFactory.getLogger(KaijuJwtAuthenticationFactory.class);

    private final UserService userService;
    private final IdentityProviderRoleMapper identityProviderRoleMapper;

    public KaijuJwtAuthenticationFactory(@NonNull TokenConfiguration tokenConfiguration,
                                         @NonNull RolesFinder rolesFinder,
                                         @NonNull UserService userService,
                                         @NonNull IdentityProviderRoleMapper identityProviderRoleMapper) {
        super(tokenConfiguration, rolesFinder);
        this.userService = userService;
        this.identityProviderRoleMapper = identityProviderRoleMapper;
    }

    @Override
    @NonNull
    public Optional<Authentication> createAuthentication(@NonNull JWT token) {
        try {
            JWTClaimsSet claimsSet = token.getJWTClaimsSet();
            if (claimsSet == null) {
                return Optional.empty();
            }
            Map<String, Object> claims = claimsSet.getClaims();
            Object emailObj = claims.get("email");
            if (!(emailObj instanceof String email) || email.isBlank()) {
                LOG.warn("Rejecting JWT: missing or invalid email claim");
                return Optional.empty();
            }

            if (!ClaimExtractor.isEmailVerified(claims.get("email_verified"))) {
                LOG.warn("Rejecting JWT: email is not verified or verification claim is missing");
                return Optional.empty();
            }

            Optional<String> issuerOpt = ClaimExtractor.extractTextClaim(claims.get("iss"), ClaimExtractor.MAX_ISSUER_LENGTH);
            if (issuerOpt.isEmpty()) {
                LOG.warn("Rejecting JWT: missing or invalid iss claim");
                return Optional.empty();
            }

            Optional<String> subjectOpt = ClaimExtractor.extractTextClaim(claims.get("sub"), ClaimExtractor.MAX_SUBJECT_LENGTH);
            if (subjectOpt.isEmpty()) {
                LOG.warn("Rejecting JWT: missing or invalid sub claim");
                return Optional.empty();
            }

            return authenticateUser(issuerOpt.get(), subjectOpt.get(), email, claims);
        } catch (ParseException e) {
            LOG.error("Failed to parse JWT claims when creating authentication", e);
            return Optional.empty();
        }
    }

    @NonNull
    private Optional<Authentication> authenticateUser(
            @NonNull String issuer,
            @NonNull String subject,
            @NonNull String email,
            @NonNull Map<String, Object> claims
    ) {
        try {
            String canonicalEmail = email.toLowerCase(Locale.ROOT).trim();
            UserRole initialRole = identityProviderRoleMapper.resolveRoleFromClaims(claims);
            User user = userService.provisionOrGetUser(issuer, subject, canonicalEmail, initialRole);
            List<String> roles = ClaimExtractor.buildRoleClaims(user);
            return Optional.of(Authentication.build(
                    user.id().toString(),
                    roles,
                    claims
            ));
        } catch (Exception e) {
            LOG.error("Failed to authenticate user due to database or service error: {}", SqlErrors.summarize(e));
            return Optional.empty();
        }
    }
}
