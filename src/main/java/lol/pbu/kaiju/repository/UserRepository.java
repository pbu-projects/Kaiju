package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.repository.PageableRepository;
import lol.pbu.kaiju.domain.User;
import lol.pbu.kaiju.model.UserRole;
import org.jspecify.annotations.NonNull;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.model.query.builder.sql.Dialect.POSTGRES;

@JdbcRepository(dialect = POSTGRES)
public interface UserRepository extends PageableRepository<User, UUID> {
    @NonNull
    CursoredPage<User> findAll(@NonNull CursoredPageable pageable);

    @NonNull
    CursoredPage<User> findByDeletedAtIsNull(@NonNull CursoredPageable pageable);

    long countByDeletedAtIsNull();

    @Query("UPDATE users SET role = :role WHERE id = :id AND deleted_at IS NULL")
    long updateRole(UUID id, UserRole role);

    Optional<User> findByEmail(String email);

    Optional<User> findByEmailAndDeletedAtIsNull(String email);

    Optional<User> findByIssuerAndSubject(String issuer, String subject);

    @Query("UPDATE users SET deleted_at = :deletedAt WHERE id = :id AND deleted_at IS NULL")
    long softDeleteById(UUID id, OffsetDateTime deletedAt);

    @Query("UPDATE users SET issuer = :issuer, subject = :subject WHERE id = :id AND email = :email AND issuer IS NULL AND subject IS NULL AND deleted_at IS NULL")
    long bindIdentity(UUID id, String email, String issuer, String subject);

    @Query("UPDATE users SET email = :email WHERE id = :id AND deleted_at IS NULL")
    long updateEmailIfActive(UUID id, String email);

    @Query("UPDATE users SET email = :email WHERE id = :id AND issuer IS NULL AND subject IS NULL AND deleted_at IS NULL")
    long updateUnboundEmailIfActive(UUID id, String email);

    @Query("DELETE FROM organization_users WHERE user_id = :userId")
    void deleteOrganizationUsersByUserId(@NonNull UUID userId);

    @Query("DELETE FROM region_users WHERE user_id = :userId")
    void deleteRegionUsersByUserId(@NonNull UUID userId);

    @Query("DELETE FROM project_users WHERE user_id = :userId")
    void deleteProjectUsersByUserId(@NonNull UUID userId);

    @Query("SELECT id FROM users WHERE id = :id AND deleted_at IS NULL FOR SHARE")
    Optional<UUID> lockActiveByIdForShare(@NonNull UUID id);

    @Query("DELETE FROM saved_projects WHERE user_id = :userId")
    void deleteSavedProjectsByUserId(@NonNull UUID userId);

    @Query("UPDATE shift_signups SET status = 'CANCELLED', cancelled_at = COALESCE(cancelled_at, NOW()) WHERE user_id = :userId AND status IN ('REGISTERED', 'ATTENDED')")
    void cancelActiveShiftSignupsByUserId(@NonNull UUID userId);

    long removeById(@NonNull UUID id);
}
