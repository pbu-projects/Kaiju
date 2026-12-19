package lol.pbu.kaiju.shift;

import io.micronaut.core.annotation.Nullable;

import java.util.UUID;

public interface ShiftLocation {

    boolean isVirtual();

    UUID locationId();

    @Nullable
    String timezone();
}
