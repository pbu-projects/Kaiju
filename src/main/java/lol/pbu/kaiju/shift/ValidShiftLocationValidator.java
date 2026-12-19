package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Introspected;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import lol.pbu.kaiju.shared.Text;

@Introspected
public class ValidShiftLocationValidator implements ConstraintValidator<ValidShiftLocation, ShiftLocation> {

    /** Null inputs are left for @NotNull or @Body checks so this rule only checks location pairing. */
    @Override
    public boolean isValid(ShiftLocation value, ConstraintValidatorContext context) {
        if (value == null) {
            return true;
        }
        boolean validPairing = (value.isVirtual() && value.locationId() == null)
                || (!value.isVirtual() && value.locationId() != null);
        if (!validPairing) {
            return false;
        }
        if (!value.isVirtual() && Text.normalize(value.timezone()) != null) {
            if (context != null) {
                context.disableDefaultConstraintViolation();
                context.buildConstraintViolationWithTemplate("Timezone can only be set for virtual shifts.")
                        .addPropertyNode("timezone")
                        .addConstraintViolation();
            }
            return false;
        }
        return true;
    }
}
