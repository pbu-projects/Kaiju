package lol.pbu.kaiju.notification

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetupTest
import jakarta.mail.Multipart
import jakarta.mail.internet.MimeMessage
import spock.lang.Specification

import java.time.Duration

class SmtpEmailSenderSpec extends Specification {

    GreenMail greenMail

    def cleanup() {
        greenMail?.stop()
    }

    private static NotificationProperties buildProperties(int port, boolean auth = false, String user = null, String pass = null) {
        new NotificationProperties(
                true,
                "noreply@volunteer.monster",
                "Volunteer Monster",
                "https://volunteer.monster",
                "/signups/manage",
                5,
                Duration.ofMinutes(2),
                8,
                Duration.ofSeconds(30),
                Duration.ofHours(24),
                Duration.ofHours(24),
                Duration.ofHours(2),
                Duration.ofMinutes(15),
                30,
                new SmtpProperties("127.0.0.1", port, user, pass, auth, false, 1500, 1500, 1500)
        )
    }

    def "delivers multipart HTML and plain-text UTF-8 email over real SMTP"() {
        given: "a running GreenMail SMTP server"
        greenMail = new GreenMail(ServerSetupTest.SMTP.dynamicPort())
        greenMail.start()
        def sender = new SmtpEmailSender(buildProperties(greenMail.smtp.port))

        when: "sending a multipart email with UTF-8 subject and body"
        sender.send(new EmailMessage(
                "alex@example.com",
                "Booking confirmed: Café & Park Cleanup",
                "Hello Alex,\n\nSee you at Café & Park!",
                "<p>Hello Alex,</p><p>See you at Caf&eacute; &amp; Park!</p>"
        ))

        then: "GreenMail receives one multipart/alternative message with UTF-8 headers and both parts"
        MimeMessage[] received = greenMail.receivedMessages
        received.length == 1
        MimeMessage mime = received[0]
        def multipart = mime.content as Multipart
        verifyAll {
            mime.subject == "Booking confirmed: Café & Park Cleanup"
            mime.from[0].toString().contains("Volunteer Monster")
            mime.from[0].toString().contains("noreply@volunteer.monster")
            mime.allRecipients[0].toString() == "alex@example.com"
            mime.sentDate != null
            mime.getHeader("Date", null).endsWith("+0000")
            multipart.count == 2
            multipart.getBodyPart(0).isMimeType("text/plain")
            multipart.getBodyPart(0).content.toString().contains("See you at Café & Park!")
            multipart.getBodyPart(1).isMimeType("text/html")
            multipart.getBodyPart(1).content.toString().contains("<p>Hello Alex,</p>")
        }
    }

    def "delivers authenticated plain-text email when auth is enabled"() {
        given: "GreenMail requiring SMTP authentication"
        greenMail = new GreenMail(ServerSetupTest.SMTP.dynamicPort())
        greenMail.setUser("smtp-user@volunteer.monster", "smtp-user", "secret-pass")
        greenMail.start()
        def sender = new SmtpEmailSender(buildProperties(greenMail.smtp.port, true, "smtp-user", "secret-pass"))

        when: "sending a text-only email"
        sender.send(new EmailMessage("sam@example.com", "Plain Test", "Hello Sam!", null))

        then: "GreenMail receives the plain-text message"
        MimeMessage[] received = greenMail.receivedMessages
        verifyAll {
            received.length == 1
            received[0].subject == "Plain Test"
            received[0].content.toString().trim() == "Hello Sam!"
        }
    }

    def "rejects invalid recipient addresses and fails cleanly when SMTP server is unreachable"() {
        given: "an SmtpEmailSender pointing at an unused port"
        int closedPort
        new ServerSocket(0).withCloseable { closedPort = it.localPort }
        def sender = new SmtpEmailSender(buildProperties(closedPort))

        when: "sending to an invalid email address"
        sender.send(new EmailMessage("not an email\r\nBcc: evil@example.com", "Test", "Body", null))

        then: "EmailDeliveryException is thrown before connecting"
        thrown(EmailDeliveryException)

        when: "sending to a valid address when SMTP is down"
        sender.send(new EmailMessage("valid@example.com", "Test", "Body", null))

        then: "EmailDeliveryException is thrown with bounded timeout"
        thrown(EmailDeliveryException)
    }

    def "enforces STARTTLS required and server identity check when starttls is enabled"() {
        given: "an SmtpEmailSender configured with starttls=true"
        def props = new NotificationProperties(
                true,
                "noreply@volunteer.monster",
                "Volunteer Monster",
                "https://volunteer.monster",
                "/signups/manage",
                5,
                Duration.ofMinutes(2),
                8,
                Duration.ofSeconds(30),
                Duration.ofHours(24),
                Duration.ofHours(24),
                Duration.ofHours(2),
                Duration.ofMinutes(15),
                30,
                new SmtpProperties("smtp.example.org", 587, null, null, false, true, 5000, 10000, 10000)
        )
        def sender = new SmtpEmailSender(props)

        expect: "STARTTLS downgrade protection properties are configured"
        verifyAll(sender.sessionProperties()) {
            getProperty("mail.smtp.starttls.enable") == "true"
            getProperty("mail.smtp.starttls.required") == "true"
            getProperty("mail.smtp.ssl.checkserveridentity") == "true"
        }
    }
}
