package lol.pbu.kaiju.shift;

import java.time.OffsetDateTime;

public interface ShiftTimeRange {

    OffsetDateTime startTime();

    OffsetDateTime endTime();
}
