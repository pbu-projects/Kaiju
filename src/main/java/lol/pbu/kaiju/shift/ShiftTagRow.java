package lol.pbu.kaiju.shift;

import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

@Serdeable
public record ShiftTagRow(
        UUID shiftId,
        UUID tagId,
        String tagName
) {
}
