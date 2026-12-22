package lol.pbu.kaiju.notification

import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.VerificationStatus
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.project.ProjectType
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftSlot
import lol.pbu.kaiju.signup.ShiftSignup
import lol.pbu.kaiju.signup.SignupStatus
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRole
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset

class EmailTemplateRendererSpec extends Specification {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326)

    EmailTemplateRenderer renderer = new EmailTemplateRenderer(new NotificationProperties(
            true,
            "noreply@volunteer.monster",
            "Volunteer Monster",
            "https://volunteer.monster/",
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
            SmtpProperties.defaults()
    ))

    private static Organization buildOrg(String name = "Helping Hands", String websiteUrl = "https://helpinghands.org") {
        new Organization(
                UUID.randomUUID(),
                name,
                websiteUrl,
                null,
                null,
                true,
                VerificationStatus.VERIFIED,
                null,
                List.of()
        )
    }

    private static Location buildLocation(String timezone = "America/Denver", String state = "CO", String postal = "80203") {
        new Location(
                UUID.randomUUID(),
                "Denver Hub",
                "450 Oak Ave",
                "Denver",
                state,
                postal,
                "US",
                GEOMETRY_FACTORY.createPoint(new Coordinate(-104.9903, 39.7392)),
                timezone,
                "Ramp at east entrance."
        )
    }

    private static Project buildProject(Organization org, String title = "Community Food Pantry", String prepNotes = "Bring closed-toe shoes.") {
        new Project(
                UUID.randomUUID(),
                org,
                null,
                title,
                "Sorting and packing boxes.",
                ProjectType.STANDARD,
                ProjectStatus.ACTIVE,
                OffsetDateTime.now(ZoneOffset.UTC),
                null,
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                10,
                null,
                prepNotes,
                List.of()
        )
    }

    def "renders user confirmation without name or guest token and falls back when address parts are null"() {
        given: "an authenticated user signup at a location with null state and postal code"
        def org = buildOrg()
        def project = buildProject(org)
        def location = buildLocation("America/Denver", null, null)
        def shiftStart = OffsetDateTime.of(2026, 7, 15, 15, 0, 0, 0, ZoneOffset.UTC)
        def shift = new Shift(UUID.randomUUID(), project, false, location, shiftStart, shiftStart.plusHours(3), 10, List.of())
        def user = new User(UUID.randomUUID(), "volunteer@example.com", UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC))
        def signup = ShiftSignup.forUser(shift, null, user, 2, null).withId(UUID.randomUUID())

        when: "rendering booking confirmation without a guest manage URL"
        EmailMessage msg = renderer.renderBookingConfirmation(signup, null)

        then: "greeting uses fallback, local Denver time is shown, and no manage link or literal null appears"
        verifyAll(msg) {
            recipientEmail() == "volunteer@example.com"
            subject() == "Booking confirmed: Community Food Pantry"
            bodyText().startsWith("Hello,\n")
            bodyText().contains("9:00 AM - 12:00 PM MDT")
            bodyText().contains("Denver Hub - 450 Oak Ave, Denver, US")
            !bodyText().contains("null")
            !bodyText().contains("/signups/manage")
            bodyText().contains("2 volunteers")
            bodyHtml().contains("Hello,")
            bodyHtml().contains("9:00 AM - 12:00 PM MDT")
            !bodyHtml().contains("Manage or Cancel Signup")
            !bodyHtml().contains("null")
        }
    }

    def "uses slot times and slot title instead of parent shift times when slot is booked"() {
        given: "a guest signup on a specific 2-hour slot inside an 8-hour shift"
        def org = buildOrg()
        def project = buildProject(org)
        def location = buildLocation("America/New_York", "NY", "10001")
        def shiftStart = OffsetDateTime.of(2026, 7, 15, 13, 0, 0, 0, ZoneOffset.UTC)
        def shift = new Shift(UUID.randomUUID(), project, false, location, shiftStart, shiftStart.plusHours(8), 20, List.of())
        def slot = ShiftSlot.forCreation("Afternoon Packing", shiftStart.plusHours(4), shiftStart.plusHours(6), 5, null)
                .withId(UUID.randomUUID())
                .withShift(shift)
        def signup = ShiftSignup.forGuest(shift, slot, "Alex Rivera", "alex@example.com", 1, null, "hash")
                .withId(UUID.randomUUID())

        when: "rendering booking confirmation with a guest manage URL"
        EmailMessage msg = renderer.renderBookingConfirmation(signup, "https://volunteer.monster/signups/manage?token=abc-123")

        then: "slot title, slot window in EDT, and manage URL are included"
        verifyAll(msg) {
            recipientEmail() == "alex@example.com"
            bodyText().contains("Hello Alex Rivera,")
            bodyText().contains("Slot: Afternoon Packing")
            bodyText().contains("1:00 PM - 3:00 PM EDT")
            !bodyText().contains("9:00 AM")
            bodyText().contains("1 volunteer\n")
            bodyText().contains("https://volunteer.monster/signups/manage?token=abc-123")
            bodyHtml().contains("Afternoon Packing")
            bodyHtml().contains("1:00 PM - 3:00 PM EDT")
            bodyHtml().contains("https://volunteer.monster/signups/manage?token=abc-123")
        }
    }

    def "renders virtual shifts without location and falls back to UTC with zone label for invalid timezones"() {
        given: "a virtual shift and a physical shift with an invalid timezone"
        def org = buildOrg()
        def project = buildProject(org)
        def shiftStart = OffsetDateTime.of(2026, 7, 15, 18, 0, 0, 0, ZoneOffset.UTC)
        def virtualShift = new Shift(UUID.randomUUID(), project, true, null, shiftStart, shiftStart.plusHours(2), 10, List.of())
        def virtualSignup = ShiftSignup.forGuest(virtualShift, null, "Sam", "sam@example.com", 1, null, "h1").withId(UUID.randomUUID())

        def badZoneLocation = buildLocation("Mars/Olympus", "CO", "80203")
        def badZoneShift = new Shift(UUID.randomUUID(), project, false, badZoneLocation, shiftStart, shiftStart.plusHours(2), 10, List.of())
        def badZoneSignup = ShiftSignup.forGuest(badZoneShift, null, "Sam", "sam@example.com", 1, null, "h2").withId(UUID.randomUUID())

        when: "rendering both confirmations"
        EmailMessage virtualMsg = renderer.renderBookingConfirmation(virtualSignup, "https://volunteer.monster/signups/manage?token=v1")
        EmailMessage badZoneMsg = renderer.renderBookingConfirmation(badZoneSignup, "https://volunteer.monster/signups/manage?token=b1")

        then: "virtual shift renders remote label in UTC and invalid timezone falls back to UTC"
        verifyAll(virtualMsg) {
            bodyText().contains("Where: Virtual / Remote")
            bodyText().contains("6:00 PM - 8:00 PM UTC")
            bodyHtml().contains("Virtual / Remote")
            bodyHtml().contains("6:00 PM - 8:00 PM UTC")
        }
        verifyAll(badZoneMsg) {
            bodyText().contains("6:00 PM - 8:00 PM UTC")
            bodyHtml().contains("6:00 PM - 8:00 PM UTC")
        }
    }

    @Unroll
    def "renders virtual shift booking, cancellation, and organizer alert in '#shiftTimezone' across '#season'"() {
        given: "a virtual shift with timezone '#shiftTimezone' at a UTC-date-crossing instant"
        def org = buildOrg()
        def project = buildProject(org)
        def shift = Shift.forSubmission(UUID.randomUUID(), project, true, null, shiftStart, shiftStart.plusHours(2), 10, shiftTimezone, List.of())
        def signup = ShiftSignup.forGuest(shift, null, "Sam", "sam@example.com", 1, null, "h1")
                .withId(UUID.randomUUID())
                .withStatus(SignupStatus.CANCELLED, cancelledAt)

        when: "rendering confirmation, cancellation, and organizer signup alert"
        EmailMessage confirmed = renderer.renderBookingConfirmation(signup, "https://volunteer.monster/signups/manage?token=v1")
        EmailMessage cancelled = renderer.renderBookingCancellation(signup)
        EmailMessage alert = renderer.renderOrganizerSignupAlert("organizer@example.com", signup)

        then: "all three emails format dates and times in the expected zone"
        verifyAll {
            confirmed.bodyText().contains("Where: Virtual / Remote")
            confirmed.bodyText().contains(expectedDate)
            confirmed.bodyText().contains(expectedTimeRange)
            confirmed.bodyHtml().contains(expectedTimeRange)

            cancelled.bodyText().contains(expectedDate)
            cancelled.bodyText().contains(expectedTimeRange)
            cancelled.bodyText().contains(expectedCancelledLabel)

            alert.bodyText().contains("Where: Virtual / Remote")
            alert.bodyText().contains(expectedDate)
            alert.bodyText().contains(expectedTimeRange)
            alert.bodyHtml().contains(expectedTimeRange)
        }

        where:
        season          | shiftTimezone    | shiftStart                                                | cancelledAt                                               | expectedDate        | expectedTimeRange         | expectedCancelledLabel
        "summer MDT"    | "America/Denver" | OffsetDateTime.of(2026, 7, 16, 1, 0, 0, 0, ZoneOffset.UTC) | OffsetDateTime.of(2026, 7, 15, 22, 30, 0, 0, ZoneOffset.UTC) | "Wed, Jul 15, 2026" | "7:00 PM - 9:00 PM MDT"   | "Wed, Jul 15, 2026, 4:30 PM MDT"
        "winter MST"    | "America/Denver" | OffsetDateTime.of(2026, 1, 16, 1, 0, 0, 0, ZoneOffset.UTC) | OffsetDateTime.of(2026, 1, 15, 22, 30, 0, 0, ZoneOffset.UTC) | "Thu, Jan 15, 2026" | "6:00 PM - 8:00 PM MST"   | "Thu, Jan 15, 2026, 3:30 PM MST"
        "invalid zone"  | "Old/Bad_Zone"   | OffsetDateTime.of(2026, 7, 16, 1, 0, 0, 0, ZoneOffset.UTC) | OffsetDateTime.of(2026, 7, 15, 22, 30, 0, 0, ZoneOffset.UTC) | "Thu, Jul 16, 2026" | "1:00 AM - 3:00 AM UTC"   | "Wed, Jul 15, 2026, 10:30 PM UTC"
    }

    def "escapes HTML without double-escaping plain text and strips CR LF control characters"() {
        given: "a project title and guest name containing HTML tags, ampersands, and CR/LF header injection"
        def org = buildOrg("Parks & Rec", "https://parks.example.org")
        def project = buildProject(org, "River <script>alert(1)</script>\r\nBcc: evil@attacker.com & Cleanup")
        def shiftStart = OffsetDateTime.of(2026, 8, 1, 16, 0, 0, 0, ZoneOffset.UTC)
        def shift = new Shift(UUID.randomUUID(), project, true, null, shiftStart, shiftStart.plusHours(2), 10, List.of())
        def signup = ShiftSignup.forGuest(shift, null, "Jo\r\nX-Injected: yes", "jo@example.com", 1, null, "h1")
                .withId(UUID.randomUUID())

        when: "rendering booking confirmation"
        EmailMessage msg = renderer.renderBookingConfirmation(signup, null)

        then: "headers contain no CR/LF, HTML is escaped, and plain text is not double-escaped"
        verifyAll(msg) {
            !subject().contains("\r")
            !subject().contains("\n")
            !recipientEmail().contains("\r")
            !recipientEmail().contains("\n")
            bodyText().contains("Parks & Rec")
            !bodyText().contains("&amp;")
            bodyText().contains("Hello Jo X-Injected: yes,")
            bodyHtml().contains("Parks &amp; Rec")
            bodyHtml().contains("&lt;script&gt;alert(1)&lt;/script&gt;")
            !bodyHtml().contains("<script>")
        }
    }

    def "truncates subject safely for max-length 255-character project titles"() {
        given: "a project with a 255-character title"
        def org = buildOrg()
        def longTitle = "A" * 255
        def project = buildProject(org, longTitle)
        def shiftStart = OffsetDateTime.of(2026, 8, 1, 16, 0, 0, 0, ZoneOffset.UTC)
        def shift = new Shift(UUID.randomUUID(), project, true, null, shiftStart, shiftStart.plusHours(2), 10, List.of())
        def signup = ShiftSignup.forGuest(shift, null, "Taylor", "taylor@example.com", 1, null, "h1")
                .withId(UUID.randomUUID())

        when: "rendering confirmation and cancellation emails"
        EmailMessage confirmed = renderer.renderBookingConfirmation(signup, null)
        EmailMessage cancelled = renderer.renderBookingCancellation(
                signup.withStatus(SignupStatus.CANCELLED, OffsetDateTime.now(ZoneOffset.UTC))
        )

        then: "subjects are capped at 255 chars with ellipsis while full title remains in body"
        verifyAll {
            confirmed.subject().length() == EmailTemplateRenderer.MAX_SUBJECT_LENGTH
            confirmed.subject().endsWith("...")
            confirmed.bodyText().contains(longTitle)
            cancelled.subject().length() == EmailTemplateRenderer.MAX_SUBJECT_LENGTH
            cancelled.subject().endsWith("...")
            cancelled.bodyText().contains(longTitle)
        }
    }

    @Unroll
    def "rejects unsafe organization website URL '#unsafeUrl'"() {
        given: "an organization with an unsafe website URL"
        def org = buildOrg("Sketchy Org", unsafeUrl)
        def project = buildProject(org)
        def shiftStart = OffsetDateTime.of(2026, 8, 1, 16, 0, 0, 0, ZoneOffset.UTC)
        def shift = new Shift(UUID.randomUUID(), project, true, null, shiftStart, shiftStart.plusHours(2), 10, List.of())
        def signup = ShiftSignup.forGuest(shift, null, "Pat", "pat@example.com", 1, null, "h1")
                .withId(UUID.randomUUID())

        when: "rendering confirmation and cancellation emails"
        EmailMessage confirmed = renderer.renderBookingConfirmation(signup, null)
        EmailMessage cancelled = renderer.renderBookingCancellation(signup)

        then: "unsafe URL is never rendered as an href or link"
        verifyAll {
            !confirmed.bodyHtml().contains(unsafeUrl)
            !confirmed.bodyText().contains(unsafeUrl)
            !cancelled.bodyHtml().contains(unsafeUrl)
            !cancelled.bodyText().contains(unsafeUrl)
        }

        where:
        unsafeUrl << [
                "javascript:alert(1)",
                "JAVASCRIPT:alert('xss')",
                "data:text/html,<script>alert(1)</script>",
                "ftp://example.org/file",
                "https://evil.com\" onclick=\"alert(1)"
        ]
    }

    @Unroll
    def "validates NotificationProperties when enabled for #scenario"() {
        when: "constructing NotificationProperties with enabled=true"
        new NotificationProperties(
                true,
                fromAddress,
                "Volunteer Monster",
                publicBaseUrl,
                "/signups/manage",
                5,
                Duration.ofMinutes(2),
                8,
                Duration.ofSeconds(30),
                Duration.ofHours(24),
                Duration.ofHours(24),
                minBookingLeadTime,
                Duration.ofMinutes(15),
                retentionDays,
                new SmtpProperties("smtp.example.org", smtpPort, smtpUser, smtpPass, smtpAuth, false, connectMs, readMs, writeMs)
        )

        then: "IllegalArgumentException is thrown"
        thrown(IllegalArgumentException)

        where:
        scenario                     | fromAddress                             | publicBaseUrl               | minBookingLeadTime     | retentionDays | smtpPort | smtpAuth | smtpUser | smtpPass | connectMs | readMs | writeMs
        "invalid fromAddress"        | "not-an-email"                          | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "fromAddress display name"   | "Monster <noreply@volunteer.monster>"   | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "fromAddress with CRLF"      | "noreply@volunteer.monster\r\nBcc: x"   | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "invalid publicBaseUrl"      | "noreply@volunteer.monster"             | "ftp://volunteer.monster"   | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "negative minBookingLead"    | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofMinutes(-1) | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "minBookingLead >= leadTime" | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(24)   | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "retentionDays <= lead time" | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 1             | 1025     | false    | null     | null     | 5000      | 10000  | 10000
        "invalid SMTP port 0"        | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 0        | false    | null     | null     | 5000      | 10000  | 10000
        "invalid SMTP port 70000"    | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 70000    | false    | null     | null     | 5000      | 10000  | 10000
        "auth missing username"      | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 587      | true     | null     | "secret" | 5000      | 10000  | 10000
        "auth missing password"      | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 587      | true     | "user"   | "   "    | 5000      | 10000  | 10000
        "non-positive connect timeout" | "noreply@volunteer.monster"           | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 0         | 10000  | 10000
        "non-positive read timeout"  | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 5000      | -1     | 10000
        "non-positive write timeout" | "noreply@volunteer.monster"             | "https://volunteer.monster" | Duration.ofHours(2)    | 30            | 1025     | false    | null     | null     | 5000      | 10000  | 0
    }

    def "formats multi-day shifts across dates and defaults blank location name to Site location"() {
        given: "an overnight shift spanning two local dates at a location with a blank name"
        def org = buildOrg()
        def project = buildProject(org)
        def location = new Location(
                UUID.randomUUID(),
                "   ",
                "100 Main St",
                "Denver",
                "CO",
                "80202",
                "US",
                GEOMETRY_FACTORY.createPoint(new Coordinate(-104.9903, 39.7392)),
                "America/Denver",
                null
        )
        def start = OffsetDateTime.of(2026, 7, 19, 3, 0, 0, 0, ZoneOffset.UTC) // 9:00 PM MDT Jul 18
        def end = start.plusHours(4)                                           // 1:00 AM MDT Jul 19
        def shift = new Shift(UUID.randomUUID(), project, false, location, start, end, 10, List.of())
        def signup = ShiftSignup.forGuest(shift, null, "Casey", "casey@example.com", 1, null, "h1")
                .withId(UUID.randomUUID())

        when: "rendering booking confirmation"
        EmailMessage msg = renderer.renderBookingConfirmation(signup, null)

        then: "date range spans both dates and blank location name defaults to Site location in HTML and text"
        verifyAll(msg) {
            bodyText().contains("Date: Sat, Jul 18, 2026 - Sun, Jul 19, 2026")
            bodyText().contains("Time: Sat, Jul 18, 2026, 9:00 PM - Sun, Jul 19, 2026, 1:00 AM MDT")
            bodyText().contains("Where: Site location - 100 Main St, Denver, CO 80202, US")
            bodyHtml().contains("Sat, Jul 18, 2026 - Sun, Jul 19, 2026")
            bodyHtml().contains("Sat, Jul 18, 2026, 9:00 PM - Sun, Jul 19, 2026, 1:00 AM MDT")
            bodyHtml().contains("Site location")
        }
    }

    def "renders shift reminder for guest slot signup without management link and escapes HTML"() {
        given: "an upcoming slot signup reminder with accessibility and prep notes"
        def start = OffsetDateTime.of(2026, 7, 15, 17, 0, 0, 0, ZoneOffset.UTC) // 1:00 PM EDT
        def reminder = new UpcomingShiftReminder(
                UUID.randomUUID(),
                "alex@example.com",
                "Alex <script>Rivera</script>",
                2,
                "Park & Trail Cleanup",
                "Bring water bottle.",
                "Helping Hands",
                "https://helpinghands.org",
                "Afternoon Slot",
                start,
                start.plusHours(2),
                false,
                "City Park Pavilion",
                "100 Park Rd",
                "Albany",
                "NY",
                "12207",
                "US",
                "America/New_York",
                "Paved path from parking lot."
        )

        when: "rendering the shift reminder"
        EmailMessage msg = renderer.renderShiftReminder(reminder)

        then: "subject, details, and HTML escaping are applied without any management link"
        verifyAll(msg) {
            recipientEmail() == "alex@example.com"
            subject() == "Shift reminder: Park & Trail Cleanup"
            bodyText().contains("Hello Alex <script>Rivera</script>,")
            bodyText().contains("Slot: Afternoon Slot")
            bodyText().contains("1:00 PM - 3:00 PM EDT")
            bodyText().contains("City Park Pavilion - 100 Park Rd, Albany, NY 12207, US")
            bodyText().contains("2 volunteers")
            bodyText().contains("Paved path from parking lot.")
            bodyText().contains("Bring water bottle.")
            !bodyText().contains("/signups/manage")
            !bodyText().contains("null")
            bodyHtml().contains("Upcoming volunteer shift")
            bodyHtml().contains("Park &amp; Trail Cleanup")
            bodyHtml().contains("&lt;script&gt;Rivera&lt;/script&gt;")
            !bodyHtml().contains("<script>")
            !bodyHtml().contains("/signups/manage")
            !bodyHtml().contains("Manage or Cancel Signup")
        }
    }

    def "renders virtual user shift reminder with safe greeting and filters unsafe org URL"() {
        given: "a virtual member signup reminder with null guestName and unsafe org URL"
        def start = OffsetDateTime.of(2026, 7, 15, 18, 0, 0, 0, ZoneOffset.UTC)
        def reminder = new UpcomingShiftReminder(
                UUID.randomUUID(),
                "member@example.com",
                null,
                1,
                "A" * 255,
                null,
                "Remote Org",
                "javascript:alert(1)",
                null,
                start,
                start.plusHours(1),
                true,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        )

        when: "rendering the shift reminder"
        EmailMessage msg = renderer.renderShiftReminder(reminder)

        then: "fallback greeting, virtual location, UTC time, truncated subject, and no unsafe URL are rendered"
        verifyAll(msg) {
            recipientEmail() == "member@example.com"
            subject().length() == EmailTemplateRenderer.MAX_SUBJECT_LENGTH
            subject().endsWith("...")
            bodyText().startsWith("Hello,\n")
            bodyText().contains("Where: Virtual / Remote")
            bodyText().contains("6:00 PM - 7:00 PM UTC")
            bodyText().contains("1 volunteer\n")
            !bodyText().contains("javascript:")
            !bodyHtml().contains("javascript:")
            !bodyHtml().contains("null")
        }
    }

    @Unroll
    def "renderShiftReminder rejects missing or control-only recipientEmail '#label'"() {
        given: "an UpcomingShiftReminder with an invalid recipientEmail"
        def start = OffsetDateTime.of(2026, 7, 15, 18, 0, 0, 0, ZoneOffset.UTC)
        def reminder = new UpcomingShiftReminder(
                UUID.randomUUID(),
                badEmail,
                null,
                1,
                "Park Cleanup",
                null,
                "Helping Hands",
                null,
                null,
                start,
                start.plusHours(2),
                true,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        )

        when: "rendering the shift reminder"
        renderer.renderShiftReminder(reminder)

        then: "IllegalArgumentException is thrown"
        thrown(IllegalArgumentException)

        where:
        label          | badEmail
        "null"         | null
        "empty"        | ""
        "whitespace"   | "   \t  "
        "crlf"         | "\r\n\t"
        "control only" | "\u0007\u001B\u007F"
    }

    def "renderShiftReminder suppresses populated location fields when virtualShift is true"() {
        given: "a virtual shift reminder that still has physical location fields populated"
        def start = OffsetDateTime.of(2026, 7, 15, 18, 0, 0, 0, ZoneOffset.UTC)
        def reminder = new UpcomingShiftReminder(
                UUID.randomUUID(),
                "virtual@example.com",
                "Sam",
                1,
                "Remote Phone Bank",
                null,
                "Civic Action",
                null,
                null,
                start,
                start.plusHours(2),
                true,
                "Secret HQ",
                "999 Hidden Ln",
                "Denver",
                "CO",
                "80202",
                "US",
                "America/Denver",
                "Freight elevator in back"
        )

        when: "rendering the shift reminder"
        EmailMessage msg = renderer.renderShiftReminder(reminder)

        then: "virtual label is shown and all physical location and accessibility fields are suppressed"
        verifyAll(msg) {
            bodyText().contains("Where: Virtual / Remote")
            !bodyText().contains("Secret HQ")
            !bodyText().contains("999 Hidden Ln")
            !bodyText().contains("Freight elevator in back")
            bodyHtml().contains("Virtual / Remote")
            !bodyHtml().contains("Secret HQ")
            !bodyHtml().contains("999 Hidden Ln")
            !bodyHtml().contains("Freight elevator in back")
        }
    }

    def "renders organizer signup alert for guest slot signup and registered shift signup"() {
        given: "a guest slot signup and a registered user virtual signup"
        def org = buildOrg("Parks & Rec")
        def project = buildProject(org, "Park <script>alert(1)</script> Cleanup")
        def location = buildLocation("America/Denver", "CO", "80203")
        def shiftStart = OffsetDateTime.of(2026, 7, 15, 15, 0, 0, 0, ZoneOffset.UTC)
        def shift = new Shift(UUID.randomUUID(), project, false, location, shiftStart, shiftStart.plusHours(4), 10, List.of())
        def slot = ShiftSlot.forCreation("Morning Setup", shiftStart, shiftStart.plusHours(2), 5, null)
                .withId(UUID.randomUUID())
                .withShift(shift)
        def guestSignup = ShiftSignup.forGuest(shift, slot, "Jordan <img src=x onerror=alert(1)> Lee", "jordan@example.com", 3, null, "hash")
                .withId(UUID.randomUUID())

        def virtualShift = new Shift(UUID.randomUUID(), project, true, null, shiftStart, shiftStart.plusHours(2), 10, List.of())
        def user = new User(UUID.randomUUID(), "member@example.com", UserRole.STANDARD_USER, OffsetDateTime.now(ZoneOffset.UTC))
        def userSignup = ShiftSignup.forUser(virtualShift, null, user, 1, null).withId(UUID.randomUUID())

        when: "rendering organizer signup alerts"
        EmailMessage guestAlert = renderer.renderOrganizerSignupAlert("organizer@example.com", guestSignup)
        EmailMessage userAlert = renderer.renderOrganizerSignupAlert("organizer@example.com", userSignup)

        then: "both render volunteer details, group size, shift/slot times, location, and escape HTML"
        verifyAll(guestAlert) {
            recipientEmail() == "organizer@example.com"
            subject() == "New volunteer signup: Park <script>alert(1)</script> Cleanup"
            bodyText().contains("Jordan <img src=x onerror=alert(1)> Lee")
            bodyText().contains("jordan@example.com")
            bodyText().contains("3 volunteers")
            bodyText().contains("Slot: Morning Setup")
            bodyText().contains("9:00 AM - 11:00 AM MDT")
            bodyText().contains("Denver Hub - 450 Oak Ave, Denver, CO 80203, US")
            bodyHtml().contains("New volunteer signup")
            bodyHtml().contains("&lt;script&gt;alert(1)&lt;/script&gt;")
            bodyHtml().contains("&lt;img src=x onerror=alert(1)&gt;")
            !bodyHtml().contains("<script>")
            !bodyHtml().contains("<img ")
        }
        verifyAll(userAlert) {
            recipientEmail() == "organizer@example.com"
            bodyText().contains("Email: member@example.com")
            bodyText().contains("1 volunteer\n")
            bodyText().contains("Where: Virtual / Remote")
            !bodyText().contains("null")
            !bodyHtml().contains("null")
        }
    }

    def "renders project cancellation notice with and without custom message and escapes XSS"() {
        given: "a project with an organization and unsafe custom message"
        def org = buildOrg("City Helpers", "https://cityhelpers.org")
        def project = buildProject(org, "River Cleanup\r\nX-Header: bad")

        when: "rendering cancellation notices with and without custom message"
        EmailMessage withMsg = renderer.renderProjectCancellation(
                "volunteer@example.com",
                project,
                "Heavy rain expected.\nPlease join us next week <script>alert(1)</script>."
        )
        EmailMessage withoutMsg = renderer.renderProjectCancellation("volunteer@example.com", project, "   ")

        then: "custom message is included when non-blank, sanitized, and XSS-escaped"
        verifyAll(withMsg) {
            recipientEmail() == "volunteer@example.com"
            subject() == "Project cancelled: River Cleanup X-Header: bad"
            !subject().contains("\r")
            !subject().contains("\n")
            bodyText().contains("River Cleanup X-Header: bad")
            bodyText().contains("Message from the organizer:")
            bodyText().contains("Heavy rain expected.")
            bodyText().contains("https://volunteer.monster/projects")
            bodyHtml().contains("Project cancelled")
            bodyHtml().contains("&lt;script&gt;alert(1)&lt;/script&gt;")
            !bodyHtml().contains("<script>")
        }
        verifyAll(withoutMsg) {
            !bodyText().contains("Message from the organizer:")
            !bodyHtml().contains("Message from the organizer:")
            !bodyText().contains("null")
            !bodyHtml().contains("null")
        }
    }

    def "renders review assignment and reassignment notices with escaped region and project names"() {
        given: "a project under review"
        def org = buildOrg("Metro Care")
        def project = buildProject(org, "Neighborhood Food Drive")

        when: "rendering initial assignment and reassignment notices"
        EmailMessage assigned = renderer.renderReviewAssignment("agent@example.com", project, "Front Range <Region>", false)
        EmailMessage reassigned = renderer.renderReviewAssignment("director@example.com", project, "Western Slope", true)

        then: "subject and body reflect assigned vs reassigned and escape HTML"
        verifyAll(assigned) {
            recipientEmail() == "agent@example.com"
            subject() == "Project review assigned: Neighborhood Food Drive"
            bodyText().contains("assigned to Front Range <Region> for regional review")
            bodyText().contains("Organization: Metro Care")
            bodyHtml().contains("Project review assigned")
            bodyHtml().contains("Front Range &lt;Region&gt;")
            !bodyHtml().contains("<Region>")
        }
        verifyAll(reassigned) {
            recipientEmail() == "director@example.com"
            subject() == "Project review reassigned: Neighborhood Food Drive"
            bodyText().contains("reassigned to Western Slope for regional review")
            bodyHtml().contains("Project review reassigned")
        }
    }

    def "renders organization endorsement update with and without reason and escapes HTML"() {
        given: "an organization whose verification status changed"
        def org = buildOrg("Community Builders <b>Co</b>")

        when: "rendering endorsement updates with and without a reason"
        EmailMessage withReason = renderer.renderOrgEndorsementUpdate(
                "admin@example.com",
                org,
                VerificationStatus.PENDING_REVIEW,
                VerificationStatus.VERIFIED,
                "All 501(c)(3) docs checked <script>bad()</script>."
        )
        EmailMessage withoutReason = renderer.renderOrgEndorsementUpdate(
                "admin@example.com",
                org,
                VerificationStatus.VERIFIED,
                VerificationStatus.SUSPENDED,
                null
        )

        then: "status transition and optional reason are rendered and escaped"
        verifyAll(withReason) {
            recipientEmail() == "admin@example.com"
            subject() == "Organization endorsement updated: Community Builders <b>Co</b>"
            bodyText().contains("Previous status: Pending Review")
            bodyText().contains("New status: Verified")
            bodyText().contains("All 501(c)(3) docs checked <script>bad()</script>.")
            bodyHtml().contains("Organization status updated")
            bodyHtml().contains("Community Builders &lt;b&gt;Co&lt;/b&gt;")
            bodyHtml().contains("&lt;script&gt;bad()&lt;/script&gt;")
            !bodyHtml().contains("<script>")
        }
        verifyAll(withoutReason) {
            bodyText().contains("Previous status: Verified")
            bodyText().contains("New status: Suspended")
            !bodyText().contains("Notes:")
            !bodyHtml().contains("Notes:")
            !bodyText().contains("null")
            !bodyHtml().contains("null")
        }
    }

    def "ProjectCancelledView 5-arg constructor preserves default message heading"() {
        when: "constructing ProjectCancelledView with the 5-arg compatibility constructor"
        def view = new ProjectCancelledView(
                "Park Cleanup",
                "City Helpers",
                "https://cityhelpers.org",
                "Heavy rain expected.",
                "https://volunteer.monster/projects"
        )

        then: "messageHeading defaults to DEFAULT_MESSAGE_HEADING"
        verifyAll(view) {
            messageHeading() == ProjectCancelledView.DEFAULT_MESSAGE_HEADING
            customMessage() == "Heavy rain expected."
        }
    }

    @Unroll
    def "renders project cancellation heading '#label' and escapes HTML"() {
        given: "a project and an organizer/rejection/update message"
        def org = buildOrg("City Helpers", "https://cityhelpers.org")
        def project = buildProject(org, "Park Cleanup")

        when: "rendering project cancellation with heading '#rawHeading'"
        EmailMessage msg = renderer.renderProjectCancellation(
                "recipient@example.com",
                project,
                "Reason with <b>Unsafe</b> tag.",
                rawHeading
        )

        then: "expected heading appears in text and HTML with HTML escaped"
        verifyAll(msg) {
            bodyText().contains("\n${expectedHeading}\nReason with <b>Unsafe</b> tag.\n")
            bodyHtml().contains("<strong>${expectedHtmlHeading}</strong>")
            bodyHtml().contains("Reason with &lt;b&gt;Unsafe&lt;/b&gt; tag.")
            !bodyHtml().contains("<b>Unsafe</b>")
            !bodyHtml().contains("<script>")
        }

        where:
        label          | rawHeading                       || expectedHeading                 | expectedHtmlHeading
        "custom rej"   | "Rejection reason:"              || "Rejection reason:"             | "Rejection reason:"
        "custom upd"   | "Update from Volunteer Monster:" || "Update from Volunteer Monster:" | "Update from Volunteer Monster:"
        "null fallback"| null                             || "Message from the organizer:"   | "Message from the organizer:"
        "blank fallback"| "   \t\r\n  "                   || "Message from the organizer:"   | "Message from the organizer:"
        "xss heading"  | "Note <script>x()</script>:"     || "Note <script>x()</script>:"    | "Note &lt;script&gt;x()&lt;/script&gt;:"
    }
}
