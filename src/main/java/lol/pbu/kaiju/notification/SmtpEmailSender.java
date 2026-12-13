package lol.pbu.kaiju.notification;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Properties;

@Singleton
@Requires(property = "kaiju.notifications.enabled", value = "true")
public class SmtpEmailSender implements EmailSender {

    private static final DateTimeFormatter EMAIL_DATE_FORMAT =
            DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.US);

    private final NotificationProperties properties;
    private final Session session;

    public SmtpEmailSender(NotificationProperties properties) {
        this.properties = properties;
        this.session = createSession(properties.smtp());
    }

    @Override
    public void send(EmailMessage message) {
        InternetAddress recipient = parseSingleAddress(message.recipientEmail(), "recipient");
        InternetAddress from = buildFromAddress();
        String subject = EmailTemplateRenderer.sanitizeHeaderText(message.subject());
        if (subject == null || subject.isBlank()) {
            throw new EmailDeliveryException("Email subject must not be blank.");
        }

        try {
            MimeMessage mimeMessage = new MimeMessage(session);
            mimeMessage.setFrom(from);
            mimeMessage.setRecipient(Message.RecipientType.TO, recipient);
            mimeMessage.setSubject(subject, StandardCharsets.UTF_8.name());
            mimeMessage.setHeader("Date", EMAIL_DATE_FORMAT.format(OffsetDateTime.now(ZoneOffset.UTC)));

            String bodyText = message.bodyText() != null ? message.bodyText() : "";
            String bodyHtml = message.bodyHtml();
            if (bodyHtml != null && !bodyHtml.isBlank()) {
                MimeMultipart alternative = new MimeMultipart("alternative");
                MimeBodyPart textPart = new MimeBodyPart();
                textPart.setText(bodyText, StandardCharsets.UTF_8.name());
                MimeBodyPart htmlPart = new MimeBodyPart();
                htmlPart.setContent(bodyHtml, "text/html; charset=UTF-8");
                alternative.addBodyPart(textPart);
                alternative.addBodyPart(htmlPart);
                mimeMessage.setContent(alternative);
            } else {
                mimeMessage.setText(bodyText, StandardCharsets.UTF_8.name());
            }

            mimeMessage.saveChanges();
            sendOverSmtp(mimeMessage);
        } catch (MessagingException e) {
            throw new EmailDeliveryException("Failed to send email via SMTP: " + e.getMessage(), e);
        }
    }

    private void sendOverSmtp(MimeMessage mimeMessage) throws MessagingException {
        SmtpProperties smtp = properties.smtp();
        try (Transport transport = session.getTransport("smtp")) {
            if (smtp.auth()) {
                transport.connect(smtp.host(), smtp.port(), smtp.username(), smtp.password());
            } else {
                transport.connect(smtp.host(), smtp.port(), null, null);
            }
            transport.sendMessage(mimeMessage, mimeMessage.getAllRecipients());
        }
    }

    private InternetAddress buildFromAddress() {
        InternetAddress parsed = parseSingleAddress(properties.fromAddress(), "sender");
        String safeName = EmailTemplateRenderer.sanitizeHeaderText(properties.fromName());
        if (safeName == null) {
            return parsed;
        }
        try {
            return new InternetAddress(parsed.getAddress(), safeName, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new EmailDeliveryException("Invalid sender display name encoding.", e);
        }
    }

    private static InternetAddress parseSingleAddress(String rawAddress, String role) {
        String sanitized = EmailTemplateRenderer.sanitizeHeaderText(rawAddress);
        if (sanitized == null || !sanitized.equals(rawAddress != null ? rawAddress.trim() : null)) {
            throw new EmailDeliveryException("Invalid " + role + " email address.");
        }
        try {
            InternetAddress[] addresses = InternetAddress.parse(sanitized, true);
            if (addresses.length != 1) {
                throw new EmailDeliveryException("Expected a single " + role + " email address.");
            }
            addresses[0].validate();
            return addresses[0];
        } catch (AddressException e) {
            throw new EmailDeliveryException("Invalid " + role + " email address: " + e.getMessage(), e);
        }
    }

    private static Session createSession(SmtpProperties smtp) {
        Properties props = new Properties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.host", smtp.host() != null ? smtp.host() : "localhost");
        props.put("mail.smtp.port", String.valueOf(smtp.port()));
        props.put("mail.smtp.auth", String.valueOf(smtp.auth()));
        props.put("mail.smtp.starttls.enable", String.valueOf(smtp.starttls()));
        props.put("mail.smtp.connectiontimeout", String.valueOf(smtp.connectionTimeoutMs()));
        props.put("mail.smtp.timeout", String.valueOf(smtp.readTimeoutMs()));
        props.put("mail.smtp.writetimeout", String.valueOf(smtp.writeTimeoutMs()));
        if (smtp.starttls()) {
            props.put("mail.smtp.starttls.required", "true");
            props.put("mail.smtp.ssl.checkserveridentity", "true");
        }
        if (smtp.auth() && smtp.username() != null && smtp.password() != null) {
            return Session.getInstance(props, new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return new PasswordAuthentication(smtp.username(), smtp.password());
                }
            });
        }
        return Session.getInstance(props);
    }

    Properties sessionProperties() {
        return session.getProperties();
    }
}
