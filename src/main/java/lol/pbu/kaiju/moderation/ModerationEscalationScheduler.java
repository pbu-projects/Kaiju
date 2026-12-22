package lol.pbu.kaiju.moderation;

import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
@Requires(property = "kaiju.moderation.scheduler-enabled", value = "true", defaultValue = "true")
public class ModerationEscalationScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(ModerationEscalationScheduler.class);

    private final ModerationService moderationService;

    public ModerationEscalationScheduler(ModerationService moderationService) {
        this.moderationService = moderationService;
    }

    @Scheduled(
            fixedDelay = "${kaiju.moderation.escalation-poll-interval:1h}",
            initialDelay = "${kaiju.moderation.escalation-poll-interval:1h}",
            scheduler = TaskExecutors.SCHEDULED
    )
    public void processDueEscalations() {
        int escalatedCount = moderationService.processDueEscalations();
        if (escalatedCount > 0) {
            LOG.info("Escalated {} overdue pending project(s).", escalatedCount);
        }
    }
}
