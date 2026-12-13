package lol.pbu.kaiju.notification;

import io.micronaut.context.annotation.Secondary;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
@Secondary
public class NoopEmailSender implements EmailSender {

    private static final Logger LOG = LoggerFactory.getLogger(NoopEmailSender.class);

    @Override
    public void send(EmailMessage message) {
        // Never log email bodies or links because they can hold private guest tokens.
        LOG.debug("Email delivery is disabled; skipped message to {}", message.recipientEmail());
    }
}
