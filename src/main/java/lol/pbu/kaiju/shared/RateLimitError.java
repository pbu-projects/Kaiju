package lol.pbu.kaiju.shared;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public record RateLimitError(String message) {
}
