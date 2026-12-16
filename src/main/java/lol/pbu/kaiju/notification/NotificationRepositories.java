package lol.pbu.kaiju.notification;

import jakarta.inject.Singleton;
import lol.pbu.kaiju.repository.NotificationOutboxRepository;
import lol.pbu.kaiju.repository.NotificationRecipientRepository;
import lol.pbu.kaiju.repository.ShiftReminderRepository;

@Singleton
public class NotificationRepositories {

    private final NotificationOutboxRepository outbox;
    private final NotificationRecipientRepository recipients;
    private final ShiftReminderRepository shiftReminders;

    public NotificationRepositories(
            NotificationOutboxRepository outbox,
            NotificationRecipientRepository recipients,
            ShiftReminderRepository shiftReminders
    ) {
        this.outbox = outbox;
        this.recipients = recipients;
        this.shiftReminders = shiftReminders;
    }

    public NotificationOutboxRepository outbox() {
        return outbox;
    }

    public NotificationRecipientRepository recipients() {
        return recipients;
    }

    public ShiftReminderRepository shiftReminders() {
        return shiftReminders;
    }
}
