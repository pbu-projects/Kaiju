package lol.pbu.kaiju.notification;

import gg.jte.generated.precompiled.emails.JtebookingcancelledGenerated;
import gg.jte.generated.precompiled.emails.JtebookingconfirmedGenerated;
import gg.jte.generated.precompiled.emails.JteshiftreminderGenerated;
import gg.jte.html.OwaspHtmlTemplateOutput;
import gg.jte.output.StringOutput;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.domain.Location;
import lol.pbu.kaiju.domain.Organization;
import lol.pbu.kaiju.domain.Project;
import lol.pbu.kaiju.domain.Shift;
import lol.pbu.kaiju.domain.ShiftSignup;
import lol.pbu.kaiju.domain.ShiftSlot;
import lol.pbu.kaiju.repository.UpcomingShiftReminder;

import java.net.URI;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Singleton
public class EmailTemplateRenderer {

    static final int MAX_SUBJECT_LENGTH = 255;

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\u0000-\\u001F\\u007F]+");
    private static final Pattern WHITESPACE_RUNS = Pattern.compile("\\s{2,}");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy, h:mm a", Locale.US);
    private static final DateTimeFormatter ZONE_FORMAT = DateTimeFormatter.ofPattern("z", Locale.US);

    private final NotificationProperties properties;

    public EmailTemplateRenderer(NotificationProperties properties) {
        this.properties = properties;
    }

    public EmailMessage renderBookingConfirmation(ShiftSignup signup, @Nullable String manageUrl) {
        String recipientEmail = resolveRecipientEmail(signup);
        BookingEmailView view = buildView(signup, manageUrl, null);
        String subject = buildSubject("Booking confirmed: ", view.projectTitle());
        String bodyText = buildBookingConfirmedText(view);
        StringOutput htmlOutput = new StringOutput();
        JtebookingconfirmedGenerated.render(new OwaspHtmlTemplateOutput(htmlOutput), null, view);
        return new EmailMessage(recipientEmail, subject, bodyText, htmlOutput.toString());
    }

    public EmailMessage renderBookingCancellation(ShiftSignup signup) {
        String recipientEmail = resolveRecipientEmail(signup);
        BookingEmailView view = buildView(signup, null, signup.cancelledAt());
        String subject = buildSubject("Booking cancelled: ", view.projectTitle());
        String bodyText = buildBookingCancelledText(view);
        StringOutput htmlOutput = new StringOutput();
        JtebookingcancelledGenerated.render(new OwaspHtmlTemplateOutput(htmlOutput), null, view);
        return new EmailMessage(recipientEmail, subject, bodyText, htmlOutput.toString());
    }

    public EmailMessage renderShiftReminder(UpcomingShiftReminder reminder) {
        Objects.requireNonNull(reminder, "Shift reminder is required.");
        String recipientEmail = sanitizeHeaderText(reminder.recipientEmail());
        if (recipientEmail == null) {
            throw new IllegalArgumentException("Recipient email is required to render shift reminder.");
        }
        BookingEmailView view = buildView(reminder);
        String subject = buildSubject("Shift reminder: ", view.projectTitle());
        String bodyText = buildShiftReminderText(view);
        StringOutput htmlOutput = new StringOutput();
        JteshiftreminderGenerated.render(new OwaspHtmlTemplateOutput(htmlOutput), null, view);
        return new EmailMessage(recipientEmail, subject, bodyText, htmlOutput.toString());
    }

    @Nullable
    public static String sanitizeHeaderText(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = CONTROL_CHARS.matcher(raw).replaceAll(" ");
        cleaned = WHITESPACE_RUNS.matcher(cleaned).replaceAll(" ").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    @Nullable
    public static String sanitizeHttpUrl(@Nullable String rawUrl) {
        String cleaned = sanitizeHeaderText(rawUrl);
        if (cleaned == null) {
            return null;
        }
        for (int i = 0; i < cleaned.length(); i++) {
            if (Character.isWhitespace(cleaned.charAt(i))) {
                return null;
            }
        }
        try {
            URI uri = URI.create(cleaned);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || host == null
                    || host.isBlank()) {
                return null;
            }
            return uri.toASCIIString();
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    public static ZoneId resolveZoneId(@Nullable String rawTimezone) {
        String normalized = Location.normalizeText(rawTimezone);
        if (normalized == null) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(normalized);
        } catch (DateTimeException _) {
            return ZoneOffset.UTC;
        }
    }

    private BookingEmailView buildView(
            ShiftSignup signup,
            @Nullable String manageUrl,
            @Nullable OffsetDateTime cancelledAt
    ) {
        Shift shift = Objects.requireNonNull(signup.shift(), "Signup shift is required.");
        ShiftSlot slot = signup.slot();
        Project project = Objects.requireNonNull(shift.project(), "Shift project is required.");
        Organization organization = project.organization();
        Location location = shift.location();

        return buildEmailView(new EmailViewInput(
                signup.user() != null ? null : signup.guestName(),
                project.title(),
                organization != null ? organization.name() : null,
                organization != null ? organization.websiteUrl() : null,
                slot != null ? slot.title() : null,
                slot != null ? slot.startTime() : shift.startTime(),
                slot != null ? slot.endTime() : shift.endTime(),
                shift.isVirtual() || location == null,
                location != null ? location.name() : null,
                location != null ? location.addressLine() : null,
                location != null ? location.city() : null,
                location != null ? location.stateProvince() : null,
                location != null ? location.postalCode() : null,
                location != null ? location.countryCode() : null,
                location != null ? location.timezone() : null,
                location != null ? location.accessibilityNotes() : null,
                signup.groupSize(),
                project.preparationNotes(),
                manageUrl,
                cancelledAt
        ));
    }

    private BookingEmailView buildView(UpcomingShiftReminder reminder) {
        return buildEmailView(new EmailViewInput(
                reminder.guestName(),
                reminder.projectTitle(),
                reminder.organizationName(),
                reminder.organizationWebsiteUrl(),
                reminder.slotTitle(),
                reminder.startTime(),
                reminder.endTime(),
                reminder.virtualShift(),
                reminder.locationName(),
                reminder.addressLine(),
                reminder.city(),
                reminder.stateProvince(),
                reminder.postalCode(),
                reminder.countryCode(),
                reminder.timezone(),
                reminder.accessibilityNotes(),
                reminder.groupSize(),
                reminder.preparationNotes(),
                null,
                null
        ));
    }

    private BookingEmailView buildEmailView(EmailViewInput input) {
        String recipientName = sanitizeHeaderText(input.guestName());
        String greeting = recipientName != null ? "Hello " + recipientName + "," : "Hello,";

        String projectTitle = Objects.requireNonNullElse(
                sanitizeHeaderText(input.projectTitle()),
                "Volunteer Opportunity"
        );
        String orgName = Objects.requireNonNullElse(
                sanitizeHeaderText(input.organizationName()),
                "Partner Organization"
        );
        String orgWebsiteUrl = sanitizeHttpUrl(input.organizationWebsiteUrl());
        String slotTitle = sanitizeHeaderText(input.slotTitle());

        ZoneId zoneId = resolveZoneId(input.timezone());
        ZonedDateTime localStart = input.startTime().atZoneSameInstant(zoneId);
        ZonedDateTime localEnd = input.endTime().atZoneSameInstant(zoneId);
        String zoneLabel = formatZoneLabel(zoneId, localStart);

        String dateRangeLabel;
        String timeRangeLabel;
        if (localStart.toLocalDate().equals(localEnd.toLocalDate())) {
            dateRangeLabel = DATE_FORMAT.format(localStart);
            timeRangeLabel = TIME_FORMAT.format(localStart) + " - " + TIME_FORMAT.format(localEnd) + " " + zoneLabel;
        } else {
            dateRangeLabel = DATE_FORMAT.format(localStart) + " - " + DATE_FORMAT.format(localEnd);
            timeRangeLabel = DATE_TIME_FORMAT.format(localStart) + " - " + DATE_TIME_FORMAT.format(localEnd) + " " + zoneLabel;
        }

        boolean virtualShift = input.virtualShift();
        String locationName = virtualShift
                ? null
                : Objects.requireNonNullElse(Location.normalizeText(input.locationName()), "Site location");
        String locationAddress = virtualShift
                ? null
                : formatLocationAddress(
                        input.addressLine(),
                        input.city(),
                        input.stateProvince(),
                        input.postalCode(),
                        input.countryCode()
                );
        String accessibilityNotes = virtualShift ? null : Location.normalizeText(input.accessibilityNotes());
        String preparationNotes = Location.normalizeText(input.preparationNotes());
        String safeManageUrl = sanitizeHttpUrl(input.manageUrl());

        String cancelledAtLabel = null;
        if (input.cancelledAt() != null) {
            ZonedDateTime localCancelled = input.cancelledAt().atZoneSameInstant(zoneId);
            cancelledAtLabel = DATE_TIME_FORMAT.format(localCancelled) + " " + formatZoneLabel(zoneId, localCancelled);
        }

        return new BookingEmailView(
                greeting,
                projectTitle,
                orgName,
                orgWebsiteUrl,
                slotTitle,
                dateRangeLabel,
                timeRangeLabel,
                virtualShift,
                locationName,
                locationAddress,
                accessibilityNotes,
                input.groupSize(),
                preparationNotes,
                safeManageUrl,
                cancelledAtLabel,
                properties.directoryUrl()
        );
    }

    private static String resolveRecipientEmail(ShiftSignup signup) {
        String rawEmail = signup.user() != null ? signup.user().email() : signup.guestEmail();
        String sanitized = sanitizeHeaderText(rawEmail);
        if (sanitized == null) {
            throw new IllegalArgumentException("Recipient email is required to render signup notification.");
        }
        return sanitized;
    }

    private static String buildSubject(String prefix, String projectTitle) {
        String combined = sanitizeHeaderText(prefix + projectTitle);
        if (combined == null) {
            return prefix.trim();
        }
        if (combined.length() <= MAX_SUBJECT_LENGTH) {
            return combined;
        }
        return combined.substring(0, MAX_SUBJECT_LENGTH - 3).stripTrailing() + "...";
    }

    private static String formatZoneLabel(ZoneId zoneId, ZonedDateTime zonedDateTime) {
        return zoneId.equals(ZoneOffset.UTC) ? "UTC" : ZONE_FORMAT.format(zonedDateTime);
    }

    @Nullable
    private static String formatLocationAddress(
            @Nullable String addressLine,
            @Nullable String city,
            @Nullable String stateProvince,
            @Nullable String postalCode,
            @Nullable String countryCode
    ) {
        String stateAndZip = Stream.of(
                        Location.normalizeText(stateProvince),
                        Location.normalizeText(postalCode)
                )
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "));

        List<String> parts = Stream.of(
                        Location.normalizeText(addressLine),
                        Location.normalizeText(city),
                        stateAndZip.isEmpty() ? null : stateAndZip,
                        Location.normalizeText(countryCode)
                )
                .filter(Objects::nonNull)
                .toList();

        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    private static String buildBookingConfirmedText(BookingEmailView view) {
        StringBuilder sb = new StringBuilder();
        appendIntroAndDetailsText(sb, view, "Your volunteer spot is confirmed for ");
        if (view.manageUrl() != null) {
            sb.append("\nManage or cancel your signup:\n").append(view.manageUrl()).append("\n");
        }
        sb.append("\nBrowse more opportunities: ").append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildShiftReminderText(BookingEmailView view) {
        StringBuilder sb = new StringBuilder();
        appendIntroAndDetailsText(sb, view, "Just a friendly reminder that you are signed up for ");
        sb.append("\nBrowse more opportunities: ").append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static void appendIntroAndDetailsText(StringBuilder sb, BookingEmailView view, String leadSentence) {
        sb.append(view.greeting()).append("\n\n");
        sb.append(leadSentence)
                .append(view.projectTitle())
                .append(" with ")
                .append(view.organizationName())
                .append(".\n");
        if (view.organizationWebsiteUrl() != null) {
            sb.append("Organization website: ").append(view.organizationWebsiteUrl()).append("\n");
        }
        sb.append("\n");
        appendShiftSummaryText(sb, view);
        if (view.accessibilityNotes() != null) {
            sb.append("\nAccessibility notes:\n").append(view.accessibilityNotes()).append("\n");
        }
        if (view.preparationNotes() != null) {
            sb.append("\nWhat to know before you go:\n").append(view.preparationNotes()).append("\n");
        }
    }

    private static String buildBookingCancelledText(BookingEmailView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(view.greeting()).append("\n\n");
        sb.append("Your volunteer signup for ")
                .append(view.projectTitle())
                .append(" with ")
                .append(view.organizationName())
                .append(" has been cancelled.\n\n");
        appendShiftSummaryText(sb, view);
        if (view.cancelledAtLabel() != null) {
            sb.append("Cancelled at: ").append(view.cancelledAtLabel()).append("\n");
        }
        sb.append("\nFind another opportunity: ").append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static void appendShiftSummaryText(StringBuilder sb, BookingEmailView view) {
        if (view.slotTitle() != null) {
            sb.append("Slot: ").append(view.slotTitle()).append("\n");
        }
        sb.append("Date: ").append(view.dateRangeLabel()).append("\n");
        sb.append("Time: ").append(view.timeRangeLabel()).append("\n");
        if (view.virtualShift()) {
            sb.append("Where: Virtual / Remote\n");
        } else {
            sb.append("Where: ").append(Objects.requireNonNullElse(view.locationName(), "Site location"));
            if (view.locationAddress() != null) {
                sb.append(" - ").append(view.locationAddress());
            }
            sb.append("\n");
        }
        sb.append("Group size: ")
                .append(view.groupSize())
                .append(view.groupSize() == 1 ? " volunteer\n" : " volunteers\n");
    }

    private record EmailViewInput(
            @Nullable String guestName,
            String projectTitle,
            @Nullable String organizationName,
            @Nullable String organizationWebsiteUrl,
            @Nullable String slotTitle,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            boolean virtualShift,
            @Nullable String locationName,
            @Nullable String addressLine,
            @Nullable String city,
            @Nullable String stateProvince,
            @Nullable String postalCode,
            @Nullable String countryCode,
            @Nullable String timezone,
            @Nullable String accessibilityNotes,
            int groupSize,
            @Nullable String preparationNotes,
            @Nullable String manageUrl,
            @Nullable OffsetDateTime cancelledAt
    ) {
    }
}
