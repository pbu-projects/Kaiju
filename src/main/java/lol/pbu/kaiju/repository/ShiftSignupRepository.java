package lol.pbu.kaiju.repository;

import io.micronaut.data.annotation.Join;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;
import lol.pbu.kaiju.domain.ShiftSignup;
import lol.pbu.kaiju.model.SignupStatus;
import org.jspecify.annotations.NonNull;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.micronaut.data.annotation.Join.Type.LEFT_FETCH;

@JdbcRepository(dialect = Dialect.POSTGRES)
public interface ShiftSignupRepository extends CrudRepository<ShiftSignup, UUID> {

    @Override
    @NonNull
    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findById(@NonNull UUID id);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findByManagementTokenHash(@NonNull String managementTokenHash);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    Optional<ShiftSignup> findByShiftIdAndIdempotencyKey(@NonNull UUID shiftId, @NonNull String idempotencyKey);

    @Join("shift")
    @Join("shift.project")
    @Join("shift.project.organization")
    @Join(value = "shift.location", type = LEFT_FETCH)
    @Join(value = "slot", type = LEFT_FETCH)
    @Join(value = "slot.shift", type = LEFT_FETCH)
    @Join(value = "slot.shift.project", type = LEFT_FETCH)
    @Join(value = "slot.shift.project.organization", type = LEFT_FETCH)
    @Join(value = "slot.shift.location", type = LEFT_FETCH)
    @Join(value = "user", type = LEFT_FETCH)
    List<ShiftSignup> findByShiftIdAndStatus(@NonNull UUID shiftId, @NonNull SignupStatus status);
}
