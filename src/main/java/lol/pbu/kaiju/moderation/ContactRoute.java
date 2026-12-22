package lol.pbu.kaiju.moderation;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

@Introspected
@Serdeable
public record ContactRoute(
        ContactRoutingTarget target,
        @Nullable UUID regionId,
        @Nullable String regionName,
        @Nullable Integer regionLevel,
        @Nullable Double distanceMeters,
        @Nullable Boolean insideRegion
) {
    public static ContactRoute hq() {
        return new ContactRoute(ContactRoutingTarget.HQ, null, null, null, null, null);
    }

    public static ContactRoute regional(
            UUID regionId,
            String regionName,
            @Nullable Integer regionLevel,
            double distanceMeters,
            boolean insideRegion
    ) {
        return new ContactRoute(
                ContactRoutingTarget.REGIONAL_SPECIALIST,
                regionId,
                regionName,
                regionLevel,
                distanceMeters,
                insideRegion
        );
    }
}
