package lol.pbu.kaiju.notification;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.Scheduled;
import io.micronaut.transaction.TransactionDefinition;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.TransactionOperations;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

@Singleton
@Requires(property = "kaiju.notifications.enabled", value = "true")
public class NotificationRetryScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(NotificationRetryScheduler.class);
    private static final int BATCH_SIZE = 50;

    private final NotificationProperties properties;
    private final NotificationOutboxRepository outboxRepository;
    private final NotificationService notificationService;
    private final TransactionOperations<Connection> transactionOperations;
    private final ExecutorService virtualExecutor;

    public NotificationRetryScheduler(
            NotificationProperties properties,
            NotificationOutboxRepository outboxRepository,
            NotificationService notificationService,
            TransactionOperations<Connection> transactionOperations,
            @Named(TaskExecutors.VIRTUAL) ExecutorService virtualExecutor
    ) {
        this.properties = properties;
        this.outboxRepository = outboxRepository;
        this.notificationService = notificationService;
        this.transactionOperations = transactionOperations;
        this.virtualExecutor = virtualExecutor;
    }

    @Scheduled(
            fixedDelay = "${kaiju.notifications.retry-poll-interval:30s}",
            initialDelay = "${kaiju.notifications.retry-poll-interval:30s}",
            scheduler = TaskExecutors.SCHEDULED
    )
    public void pollDueNotifications() {
        List<NotificationOutbox> claimed = transactionOperations.execute(
                TransactionDefinition.of(Propagation.REQUIRES_NEW),
                status -> {
                    OffsetDateTime now = nowUtc();
                    outboxRepository.failExpiredTerminalLeases(now, properties.maxAttempts());
                    return outboxRepository.claimDueBatch(
                            now,
                            now.plus(properties.leaseDuration()),
                            properties.maxAttempts(),
                            BATCH_SIZE
                    );
                }
        );
        if (claimed.isEmpty()) {
            return;
        }
        List<CompletableFuture<Void>> futures = claimed.stream()
                .map(item -> CompletableFuture.runAsync(
                        () -> PropagatedContext.empty().propagate(() -> {
                            try {
                                notificationService.deliverClaimedItem(item);
                            } catch (Exception e) {
                                LOG.error("Unexpected failure delivering batch outbox item {}: {}",
                                        item.id(), e.getMessage(), e);
                            }
                        }),
                        virtualExecutor
                ))
                .toList();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
    }

    @Scheduled(
            fixedDelay = "${kaiju.notifications.cleanup-interval:24h}",
            initialDelay = "5m",
            scheduler = TaskExecutors.SCHEDULED
    )
    public void cleanupExpiredNotifications() {
        OffsetDateTime now = nowUtc();
        OffsetDateTime cutoff = now.minusDays(properties.retentionDays());
        CleanupCounts counts = transactionOperations.execute(
                TransactionDefinition.of(Propagation.REQUIRES_NEW),
                status -> new CleanupCounts(
                        outboxRepository.deleteExpiredCompleted(cutoff, properties.maxAttempts()),
                        outboxRepository.deleteExpiredRecoveryTokens(now)
                )
        );
        if (counts.outboxRows() > 0) {
            LOG.info("Cleaned up {} expired notification outbox row(s).", counts.outboxRows());
        }
        if (counts.recoveryTokens() > 0) {
            LOG.info("Cleaned up {} expired recovery token(s).", counts.recoveryTokens());
        }
    }

    private record CleanupCounts(int outboxRows, int recoveryTokens) {
    }

    private static OffsetDateTime nowUtc() {
        return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
