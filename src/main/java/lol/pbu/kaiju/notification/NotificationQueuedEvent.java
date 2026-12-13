package lol.pbu.kaiju.notification;

import java.util.UUID;

public record NotificationQueuedEvent(UUID outboxId) {
}
