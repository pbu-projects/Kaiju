package lol.pbu.kaiju.shift;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

public interface ShiftLocation {

    boolean isVirtual();

    UUID locationId();

    @Nullable
    String timezone();
}
