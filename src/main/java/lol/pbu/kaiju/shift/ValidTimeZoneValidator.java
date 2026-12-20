package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import lol.pbu.kaiju.shared.Text;

import java.time.ZoneId;
import java.util.Set;

@Introspected
public class ValidTimeZoneValidator implements ConstraintValidator<ValidTimeZone, String> {

    private static final Set<String> VALID_ZONE_IDS = Set.copyOf(ZoneId.getAvailableZoneIds());

    @Override
    public boolean isValid(@Nullable String value, ConstraintValidatorContext context) {
        return isValidTimeZoneId(value);
    }

    static boolean isValidTimeZoneId(@Nullable String value) {
        String normalized = Text.normalize(value);
        return normalized == null || VALID_ZONE_IDS.contains(normalized);
    }
}
