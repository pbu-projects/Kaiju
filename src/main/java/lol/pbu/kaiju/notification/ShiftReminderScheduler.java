package lol.pbu.kaiju.notification;

import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.Scheduled;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.repository.ShiftReminderRepository;
import lol.pbu.kaiju.repository.UpcomingShiftReminder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Singleton
@Requires(property = "kaiju.notifications.enabled", value = "true")
public class ShiftReminderScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(ShiftReminderScheduler.class);
    static final int BATCH_SIZE = 100;
    static final int MAX_BATCHES_PER_RUN = 20;

    private final NotificationProperties properties;
    private final ShiftReminderRepository shiftReminderRepository;
    private final NotificationService notificationService;
    private final TransactionOperations<Connection> transactionOperations;

    public ShiftReminderScheduler(
            NotificationProperties properties,
            ShiftReminderRepository shiftReminderRepository,
            NotificationService notificationService,
            TransactionOperations<Connection> transactionOperations
    ) {
        this.properties = properties;
        this.shiftReminderRepository = shiftReminderRepository;
        this.notificationService = notificationService;
        this.transactionOperations = transactionOperations;
    }

    @Scheduled(
            fixedDelay = "${kaiju.notifications.reminder-poll-interval:15m}",
            initialDelay = "${kaiju.notifications.reminder-poll-interval:15m}",
            scheduler = TaskExecutors.SCHEDULED
    )
    public void enqueueDueReminders() {
        enqueueDueReminders(BATCH_SIZE, MAX_BATCHES_PER_RUN);
    }

    void enqueueDueReminders(int batchSize, int maxBatches) {
        if (batchSize <= 0 || maxBatches <= 0) {
            return;
        }
        OffsetDateTime now = nowUtc();
        OffsetDateTime windowEnd = now.plus(properties.reminderLeadTime());
        OffsetDateTime afterStartTime = null;
        UUID afterSignupId = null;
        long totalQueued = 0;

        boolean hasMore = true;
        for (int batch = 0; batch < maxBatches && hasMore; batch++) {
            List<UpcomingShiftReminder> dueReminders = shiftReminderRepository.findDueReminders(
                    now,
                    windowEnd,
                    properties.reminderMinBookingLeadTime(),
                    afterStartTime,
                    afterSignupId,
                    batchSize
            );
            totalQueued += dueReminders.stream()
                    .filter(this::queueReminderSafely)
                    .count();
            if (dueReminders.size() < batchSize) {
                hasMore = false;
            } else {
                UpcomingShiftReminder last = dueReminders.getLast();
                afterStartTime = last.startTime();
                afterSignupId = last.signupId();
            }
        }
        if (totalQueued > 0) {
            LOG.info("Queued {} shift reminder notification(s).", totalQueued);
        }
    }

    private boolean queueReminderSafely(UpcomingShiftReminder reminder) {
        try {
            return Boolean.TRUE.equals(transactionOperations.execute(
                    TransactionDefinition.of(Propagation.REQUIRES_NEW),
                    status -> notificationService.queueShiftReminder(reminder)
            ));
        } catch (Exception e) {
            LOG.error("Failed queuing shift reminder for signup {}: {}",
                    reminder.signupId(), e.getMessage(), e);
            return false;
        }
    }

    private static OffsetDateTime nowUtc() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
