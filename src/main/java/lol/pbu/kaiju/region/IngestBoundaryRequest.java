package lol.pbu.kaiju.region;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import org.jspecify.annotations.Nullable;

@Serdeable
public record IngestBoundaryRequest(
        @NotBlank(message = "Source URL is required.")
        String sourceUrl,

        @Nullable
        Double tolerance
) {
}
