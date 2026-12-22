package lol.pbu.kaiju.notification;

import gg.jte.generated.precompiled.emails.JtebookingcancelledGenerated;
import gg.jte.generated.precompiled.emails.JtebookingconfirmedGenerated;
import gg.jte.generated.precompiled.emails.JtemanagementlinkresendGenerated;
import gg.jte.generated.precompiled.emails.JteorganizersignupalertGenerated;
import gg.jte.generated.precompiled.emails.JteorgendorsementupdatedGenerated;
import gg.jte.generated.precompiled.emails.JteprojectcancelledGenerated;
import gg.jte.generated.precompiled.emails.JtereviewassignedGenerated;
import gg.jte.generated.precompiled.emails.JteshiftreminderGenerated;
import gg.jte.html.HtmlTemplateOutput;
import gg.jte.html.OwaspHtmlTemplateOutput;
import gg.jte.output.StringOutput;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.location.Location;
import lol.pbu.kaiju.organization.Organization;
import lol.pbu.kaiju.organization.VerificationStatus;
import lol.pbu.kaiju.project.Project;
import lol.pbu.kaiju.project.ProjectStatus;
import lol.pbu.kaiju.shared.Text;
import lol.pbu.kaiju.shift.Shift;
import lol.pbu.kaiju.shift.ShiftSlot;
import lol.pbu.kaiju.signup.ShiftSignup;
import lol.pbu.kaiju.user.User;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Singleton
public class EmailTemplateRenderer {

    static final int MAX_SUBJECT_LENGTH = 255;

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\u0000-\\u001F\\u007F]+");
    private static final Pattern BODY_CONTROL_CHARS = Pattern.compile("[\\u0000-\\u0009\\u000B-\\u001F\\u007F]+");
    private static final Pattern WHITESPACE_RUNS = Pattern.compile("\\s{2,}");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy, h:mm a", Locale.US);
    private static final DateTimeFormatter ZONE_FORMAT = DateTimeFormatter.ofPattern("z", Locale.US);
    private static final String DEFAULT_GREETING_PARAGRAPH = "Hello,\n\n";
    private static final String VIEW_DIRECTORY_PREFIX = "\nView project directory: ";
    private static final String DEFAULT_LOCATION_NAME = "Site location";
    private static final String WITH_SEPARATOR = " with ";
    private static final String ORG_WEBSITE_PREFIX = "Organization website: ";
    private static final String DATE_PREFIX = "Date: ";
    private static final String TIME_PREFIX = "Time: ";
    private static final String BROWSE_OPPORTUNITIES_PREFIX = "\nBrowse more opportunities: ";
    private static final String SIGNUP_SHIFT_REQUIRED = "Signup shift is required.";
    private static final String SHIFT_PROJECT_REQUIRED = "Shift project is required.";

    private final NotificationProperties properties;

    public EmailTemplateRenderer(NotificationProperties properties) {
        this.properties = properties;
    }

    public EmailMessage renderBookingConfirmation(ShiftSignup signup, @Nullable String manageUrl) {
        String recipientEmail = resolveRecipientEmail(signup);
        BookingEmailView view = buildView(signup, manageUrl, null);
        String subject = buildSubject("Booking confirmed: ", view.projectTitle());
        String bodyText = buildBookingConfirmedText(view);
        return renderHtmlMessage(
                recipientEmail,
                subject,
                bodyText,
                output -> JtebookingconfirmedGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderBookingCancellation(ShiftSignup signup) {
        String recipientEmail = resolveRecipientEmail(signup);
        BookingEmailView view = buildView(signup, null, signup.cancelledAt());
        String subject = buildSubject("Booking cancelled: ", view.projectTitle());
        String bodyText = buildBookingCancelledText(view);
        return renderHtmlMessage(
                recipientEmail,
                subject,
                bodyText,
                output -> JtebookingcancelledGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderManagementLinkResend(
            List<ShiftSignup> signups,
            Map<UUID, String> rawTokensBySignupId,
            OffsetDateTime expiresAt
    ) {
        Objects.requireNonNull(signups, "Signups are required.");
        Objects.requireNonNull(rawTokensBySignupId, "Recovery tokens are required.");
        Objects.requireNonNull(expiresAt, "Recovery token expiry is required.");
        if (signups.isEmpty()) {
            throw new IllegalArgumentException("At least one signup is required to render resend email.");
        }
        ShiftSignup primary = signups.getFirst();
        String recipientEmail = resolveRecipientEmail(primary);
        ResendLinksEmailView view = buildResendLinksView(primary, signups, rawTokensBySignupId, expiresAt);
        String prefix = view.links().size() == 1
                ? "Your signup management link: "
                : "Your signup management links: ";
        String subject = buildSubject(prefix, view.projectTitle());
        String bodyText = buildManagementLinkResendText(view);
        return renderHtmlMessage(
                recipientEmail,
                subject,
                bodyText,
                output -> JtemanagementlinkresendGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderShiftReminder(UpcomingShiftReminder reminder) {
        Objects.requireNonNull(reminder, "Shift reminder is required.");
        String recipientEmail = requireRecipientEmail(
                reminder.recipientEmail(),
                "Recipient email is required to render shift reminder."
        );
        BookingEmailView view = buildView(reminder);
        String subject = buildSubject("Shift reminder: ", view.projectTitle());
        String bodyText = buildShiftReminderText(view);
        return renderHtmlMessage(
                recipientEmail,
                subject,
                bodyText,
                output -> JteshiftreminderGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderOrganizerSignupAlert(String recipientEmail, ShiftSignup signup) {
        String safeRecipient = requireRecipientEmail(
                recipientEmail,
                "Recipient email is required to render organizer signup alert."
        );
        Objects.requireNonNull(signup, "Signup is required.");
        OrganizerSignupAlertView view = buildOrganizerSignupAlertView(signup);
        String subject = buildSubject("New volunteer signup: ", view.projectTitle());
        String bodyText = buildOrganizerSignupAlertText(view);
        return renderHtmlMessage(
                safeRecipient,
                subject,
                bodyText,
                output -> JteorganizersignupalertGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderProjectCancellation(
            String recipientEmail,
            Project project,
            @Nullable String customMessage
    ) {
        return renderProjectCancellation(recipientEmail, project, customMessage, null);
    }

    public EmailMessage renderProjectCancellation(
            String recipientEmail,
            Project project,
            @Nullable String customMessage,
            @Nullable String messageHeading
    ) {
        String safeRecipient = requireRecipientEmail(
                recipientEmail,
                "Recipient email is required to render project cancellation."
        );
        Objects.requireNonNull(project, "Project is required.");
        Organization organization = project.organization();
        ProjectCancelledView view = new ProjectCancelledView(
                safeProjectTitle(project.title()),
                safeOrganizationName(organization != null ? organization.name() : null),
                sanitizeHttpUrl(organization != null ? organization.websiteUrl() : null),
                sanitizeBodyText(customMessage),
                messageHeading,
                properties.directoryUrl()
        );
        String subject = buildSubject("Project cancelled: ", view.projectTitle());
        String bodyText = buildProjectCancelledText(view);
        return renderHtmlMessage(
                safeRecipient,
                subject,
                bodyText,
                output -> JteprojectcancelledGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderReviewAssignment(
            String recipientEmail,
            Project project,
            String regionName,
            boolean reassigned
    ) {
        String safeRecipient = requireRecipientEmail(
                recipientEmail,
                "Recipient email is required to render review assignment."
        );
        Objects.requireNonNull(project, "Project is required.");
        Organization organization = project.organization();
        ReviewAssignedView view = new ReviewAssignedView(
                safeProjectTitle(project.title()),
                safeOrganizationName(organization != null ? organization.name() : null),
                Objects.requireNonNullElse(sanitizeHeaderText(regionName), "Assigned Region"),
                reassigned,
                formatProjectStatus(project.status()),
                properties.directoryUrl()
        );
        String prefix = reassigned ? "Project review reassigned: " : "Project review assigned: ";
        String subject = buildSubject(prefix, view.projectTitle());
        String bodyText = buildReviewAssignedText(view);
        return renderHtmlMessage(
                safeRecipient,
                subject,
                bodyText,
                output -> JtereviewassignedGenerated.render(output, null, view)
        );
    }

    public EmailMessage renderOrgEndorsementUpdate(
            String recipientEmail,
            Organization organization,
            VerificationStatus previousStatus,
            VerificationStatus newStatus,
            @Nullable String reason
    ) {
        String safeRecipient = requireRecipientEmail(
                recipientEmail,
                "Recipient email is required to render organization endorsement update."
        );
        Objects.requireNonNull(organization, "Organization is required.");
        Objects.requireNonNull(previousStatus, "Previous status is required.");
        Objects.requireNonNull(newStatus, "New status is required.");
        OrgEndorsementView view = new OrgEndorsementView(
                safeOrganizationName(organization.name()),
                formatVerificationStatus(previousStatus),
                formatVerificationStatus(newStatus),
                sanitizeBodyText(reason),
                properties.directoryUrl()
        );
        String subject = buildSubject("Organization endorsement updated: ", view.organizationName());
        String bodyText = buildOrgEndorsementText(view);
        return renderHtmlMessage(
                safeRecipient,
                subject,
                bodyText,
                output -> JteorgendorsementupdatedGenerated.render(output, null, view)
        );
    }

    @Nullable
    public static String sanitizeBodyText(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String normalizedLineEndings = raw.replace("\r\n", "\n").replace('\r', '\n');
        String cleaned = BODY_CONTROL_CHARS.matcher(normalizedLineEndings).replaceAll(" ").trim();
        return cleaned.isEmpty() ? null : cleaned;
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
        String normalized = Text.normalize(rawTimezone);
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
        Shift shift = Objects.requireNonNull(signup.shift(), SIGNUP_SHIFT_REQUIRED);
        ShiftSlot slot = signup.slot();
        Project project = Objects.requireNonNull(shift.project(), SHIFT_PROJECT_REQUIRED);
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
                shift.effectiveTimezone(),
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

    private OrganizerSignupAlertView buildOrganizerSignupAlertView(ShiftSignup signup) {
        Shift shift = Objects.requireNonNull(signup.shift(), SIGNUP_SHIFT_REQUIRED);
        ShiftSlot slot = signup.slot();
        Project project = Objects.requireNonNull(shift.project(), SHIFT_PROJECT_REQUIRED);
        Organization organization = project.organization();
        Location location = shift.location();

        User user = signup.user();
        boolean guestSignup = user == null;
        String volunteerName = guestSignup ? sanitizeHeaderText(signup.guestName()) : null;
        String volunteerEmail = user == null
                ? sanitizeHeaderText(signup.guestEmail())
                : sanitizeHeaderText(user.email());

        OffsetDateTime startTime = slot != null ? slot.startTime() : shift.startTime();
        OffsetDateTime endTime = slot != null ? slot.endTime() : shift.endTime();
        ScheduleLabels schedule = formatSchedule(startTime, endTime, shift.effectiveTimezone());

        boolean virtualShift = shift.isVirtual() || location == null;
        String locationName = virtualShift
                ? null
                : Objects.requireNonNullElse(Text.normalize(location.name()), DEFAULT_LOCATION_NAME);
        String locationAddress = virtualShift
                ? null
                : formatLocationAddress(
                        location.addressLine(),
                        location.city(),
                        location.stateProvince(),
                        location.postalCode(),
                        location.countryCode()
                );

        return new OrganizerSignupAlertView(
                safeProjectTitle(project.title()),
                safeOrganizationName(organization != null ? organization.name() : null),
                volunteerName,
                volunteerEmail,
                guestSignup,
                signup.groupSize(),
                sanitizeHeaderText(slot != null ? slot.title() : null),
                schedule.dateRangeLabel(),
                schedule.timeRangeLabel(),
                virtualShift,
                locationName,
                locationAddress,
                properties.directoryUrl()
        );
    }

    private BookingEmailView buildEmailView(EmailViewInput input) {
        String recipientName = sanitizeHeaderText(input.guestName());
        String greeting = recipientName != null ? "Hello " + recipientName + "," : "Hello,";

        String projectTitle = safeProjectTitle(input.projectTitle());
        String orgName = safeOrganizationName(input.organizationName());
        String orgWebsiteUrl = sanitizeHttpUrl(input.organizationWebsiteUrl());
        String slotTitle = sanitizeHeaderText(input.slotTitle());

        ScheduleLabels schedule = formatSchedule(input.startTime(), input.endTime(), input.timezone());

        boolean virtualShift = input.virtualShift();
        String locationName = virtualShift
                ? null
                : Objects.requireNonNullElse(Text.normalize(input.locationName()), DEFAULT_LOCATION_NAME);
        String locationAddress = virtualShift
                ? null
                : formatLocationAddress(
                        input.addressLine(),
                        input.city(),
                        input.stateProvince(),
                        input.postalCode(),
                        input.countryCode()
                );
        String accessibilityNotes = virtualShift ? null : Text.normalize(input.accessibilityNotes());
        String preparationNotes = Text.normalize(input.preparationNotes());
        String safeManageUrl = sanitizeHttpUrl(input.manageUrl());

        String cancelledAtLabel = null;
        if (input.cancelledAt() != null) {
            ZonedDateTime localCancelled = input.cancelledAt().atZoneSameInstant(schedule.zoneId());
            cancelledAtLabel = DATE_TIME_FORMAT.format(localCancelled)
                    + " "
                    + formatZoneLabel(schedule.zoneId(), localCancelled);
        }

        return new BookingEmailView(
                greeting,
                projectTitle,
                orgName,
                orgWebsiteUrl,
                slotTitle,
                schedule.dateRangeLabel(),
                schedule.timeRangeLabel(),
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

    private ResendLinksEmailView buildResendLinksView(
            ShiftSignup primary,
            List<ShiftSignup> signups,
            Map<UUID, String> rawTokensBySignupId,
            OffsetDateTime expiresAt
    ) {
        Shift shift = Objects.requireNonNull(primary.shift(), SIGNUP_SHIFT_REQUIRED);
        Project project = Objects.requireNonNull(shift.project(), SHIFT_PROJECT_REQUIRED);
        Organization organization = project.organization();
        Location location = shift.location();

        String recipientName = primary.user() != null ? null : sanitizeHeaderText(primary.guestName());
        String greeting = recipientName != null ? "Hello " + recipientName + "," : "Hello,";

        ScheduleLabels shiftSchedule = formatSchedule(shift.startTime(), shift.endTime(), shift.effectiveTimezone());
        boolean virtualShift = shift.isVirtual() || location == null;
        String locationName = virtualShift
                ? null
                : Objects.requireNonNullElse(Text.normalize(location.name()), DEFAULT_LOCATION_NAME);
        String locationAddress = virtualShift
                ? null
                : formatLocationAddress(
                        location.addressLine(),
                        location.city(),
                        location.stateProvince(),
                        location.postalCode(),
                        location.countryCode()
                );

        ZonedDateTime localExpires = expiresAt.atZoneSameInstant(shiftSchedule.zoneId());
        String expiresAtLabel = DATE_TIME_FORMAT.format(localExpires)
                + " "
                + formatZoneLabel(shiftSchedule.zoneId(), localExpires);

        List<ResendLinksEmailView.BookingLinkItem> links = signups.stream()
                .map(signup -> buildBookingLinkItem(signup, shift, shiftSchedule, rawTokensBySignupId))
                .toList();

        return new ResendLinksEmailView(
                greeting,
                safeProjectTitle(project.title()),
                safeOrganizationName(organization != null ? organization.name() : null),
                sanitizeHttpUrl(organization != null ? organization.websiteUrl() : null),
                shiftSchedule.dateRangeLabel(),
                shiftSchedule.timeRangeLabel(),
                virtualShift,
                locationName,
                locationAddress,
                expiresAtLabel,
                links,
                properties.directoryUrl()
        );
    }

    private ResendLinksEmailView.BookingLinkItem buildBookingLinkItem(
            ShiftSignup signup,
            Shift shift,
            ScheduleLabels shiftSchedule,
            Map<UUID, String> rawTokensBySignupId
    ) {
        String rawToken = rawTokensBySignupId.get(signup.id());
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("Missing recovery token for signup " + signup.id());
        }
        String manageUrl = sanitizeHttpUrl(properties.buildManageUrl(rawToken));
        if (manageUrl == null) {
            throw new IllegalArgumentException("Invalid management URL for signup " + signup.id());
        }
        ShiftSlot slot = signup.slot();
        ScheduleLabels itemSchedule = slot != null
                ? formatSchedule(slot.startTime(), slot.endTime(), shift.effectiveTimezone())
                : shiftSchedule;
        return new ResendLinksEmailView.BookingLinkItem(
                sanitizeHeaderText(slot != null ? slot.title() : null),
                itemSchedule.dateRangeLabel(),
                itemSchedule.timeRangeLabel(),
                signup.groupSize(),
                manageUrl
        );
    }

    private static EmailMessage renderHtmlMessage(
            String recipientEmail,
            String subject,
            String bodyText,
            Consumer<HtmlTemplateOutput> htmlRenderer
    ) {
        StringOutput htmlOutput = new StringOutput();
        htmlRenderer.accept(new OwaspHtmlTemplateOutput(htmlOutput));
        return new EmailMessage(recipientEmail, subject, bodyText, htmlOutput.toString());
    }

    private static String requireRecipientEmail(@Nullable String rawEmail, String errorMessage) {
        String sanitized = sanitizeHeaderText(rawEmail);
        if (sanitized == null) {
            throw new IllegalArgumentException(errorMessage);
        }
        return sanitized;
    }

    private static String safeProjectTitle(@Nullable String rawTitle) {
        return Objects.requireNonNullElse(sanitizeHeaderText(rawTitle), "Volunteer Opportunity");
    }

    private static String safeOrganizationName(@Nullable String rawName) {
        return Objects.requireNonNullElse(sanitizeHeaderText(rawName), "Partner Organization");
    }

    private static ScheduleLabels formatSchedule(
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            @Nullable String rawTimezone
    ) {
        ZoneId zoneId = resolveZoneId(rawTimezone);
        ZonedDateTime localStart = startTime.atZoneSameInstant(zoneId);
        ZonedDateTime localEnd = endTime.atZoneSameInstant(zoneId);
        String zoneLabel = formatZoneLabel(zoneId, localStart);

        if (localStart.toLocalDate().equals(localEnd.toLocalDate())) {
            return new ScheduleLabels(
                    zoneId,
                    DATE_FORMAT.format(localStart),
                    TIME_FORMAT.format(localStart) + " - " + TIME_FORMAT.format(localEnd) + " " + zoneLabel
            );
        }
        return new ScheduleLabels(
                zoneId,
                DATE_FORMAT.format(localStart) + " - " + DATE_FORMAT.format(localEnd),
                DATE_TIME_FORMAT.format(localStart) + " - " + DATE_TIME_FORMAT.format(localEnd) + " " + zoneLabel
        );
    }

    private static String formatProjectStatus(@Nullable ProjectStatus status) {
        if (status == null) {
            return "Pending";
        }
        return switch (status) {
            case DRAFT -> "Draft";
            case PENDING -> "Pending";
            case PENDING_UPDATE -> "Pending Update";
            case ACTIVE -> "Active";
            case FLAGGED -> "Flagged";
            case REJECTED -> "Rejected";
        };
    }

    private static String formatVerificationStatus(VerificationStatus status) {
        return switch (status) {
            case UNVERIFIED -> "Unverified";
            case PENDING_REVIEW -> "Pending Review";
            case VERIFIED -> "Verified";
            case SUSPENDED -> "Suspended";
            case REVOKED -> "Revoked";
        };
    }

    private static String resolveRecipientEmail(ShiftSignup signup) {
        String rawEmail = signup.user() != null ? signup.user().email() : signup.guestEmail();
        return requireRecipientEmail(rawEmail, "Recipient email is required to render signup notification.");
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
                        Text.normalize(stateProvince),
                        Text.normalize(postalCode)
                )
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "));

        List<String> parts = Stream.of(
                        Text.normalize(addressLine),
                        Text.normalize(city),
                        stateAndZip.isEmpty() ? null : stateAndZip,
                        Text.normalize(countryCode)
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
        sb.append(BROWSE_OPPORTUNITIES_PREFIX).append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildShiftReminderText(BookingEmailView view) {
        StringBuilder sb = new StringBuilder();
        appendIntroAndDetailsText(sb, view, "Just a friendly reminder that you are signed up for ");
        sb.append(BROWSE_OPPORTUNITIES_PREFIX).append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static void appendIntroAndDetailsText(StringBuilder sb, BookingEmailView view, String leadSentence) {
        sb.append(view.greeting()).append("\n\n");
        sb.append(leadSentence)
                .append(view.projectTitle())
                .append(WITH_SEPARATOR)
                .append(view.organizationName())
                .append(".\n");
        if (view.organizationWebsiteUrl() != null) {
            sb.append(ORG_WEBSITE_PREFIX).append(view.organizationWebsiteUrl()).append("\n");
        }
        sb.append("\n");
        appendShiftSummaryText(sb, ShiftSummary.from(view));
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
                .append(WITH_SEPARATOR)
                .append(view.organizationName())
                .append(" has been cancelled.\n\n");
        appendShiftSummaryText(sb, ShiftSummary.from(view));
        if (view.cancelledAtLabel() != null) {
            sb.append("Cancelled at: ").append(view.cancelledAtLabel()).append("\n");
        }
        sb.append("\nFind another opportunity: ").append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildManagementLinkResendText(ResendLinksEmailView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(view.greeting()).append("\n\n");
        boolean single = view.links().size() == 1;
        sb.append(single
                        ? "Here is your requested link to view or cancel your volunteer signup for "
                        : "Here are your requested links to view or cancel your volunteer signups for ")
                .append(view.projectTitle())
                .append(WITH_SEPARATOR)
                .append(view.organizationName())
                .append(".\n");
        if (view.organizationWebsiteUrl() != null) {
            sb.append(ORG_WEBSITE_PREFIX).append(view.organizationWebsiteUrl()).append("\n");
        }
        sb.append("\n");
        sb.append(DATE_PREFIX).append(view.dateRangeLabel()).append("\n");
        sb.append(TIME_PREFIX).append(view.timeRangeLabel()).append("\n");
        appendLocationText(sb, view.virtualShift(), view.locationName(), view.locationAddress());
        view.links().forEach(item -> {
            sb.append("\n");
            if (item.slotTitle() != null) {
                sb.append("Slot: ").append(item.slotTitle()).append("\n");
                sb.append(DATE_PREFIX).append(item.dateRangeLabel()).append("\n");
                sb.append(TIME_PREFIX).append(item.timeRangeLabel()).append("\n");
            }
            sb.append("Group size: ")
                    .append(item.groupSize())
                    .append(item.groupSize() == 1 ? " volunteer\n" : " volunteers\n");
            sb.append("Manage or cancel signup:\n").append(item.manageUrl()).append("\n");
        });
        sb.append("\n")
                .append(single ? "This recovery link expires at " : "These recovery links expire at ")
                .append(view.expiresAtLabel())
                .append(". Any earlier management links you still have will keep working.\n");
        sb.append(BROWSE_OPPORTUNITIES_PREFIX).append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildOrganizerSignupAlertText(OrganizerSignupAlertView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(DEFAULT_GREETING_PARAGRAPH);
        sb.append("A new ")
                .append(view.guestSignup() ? "guest" : "registered")
                .append(" volunteer signup was recorded for ")
                .append(view.projectTitle())
                .append(" (")
                .append(view.organizationName())
                .append(").\n\n");
        if (view.volunteerName() != null) {
            sb.append("Volunteer: ").append(view.volunteerName()).append("\n");
        }
        if (view.volunteerEmail() != null) {
            sb.append("Email: ").append(view.volunteerEmail()).append("\n");
        }
        appendShiftSummaryText(sb, ShiftSummary.from(view));
        sb.append(VIEW_DIRECTORY_PREFIX).append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildProjectCancelledText(ProjectCancelledView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(DEFAULT_GREETING_PARAGRAPH);
        sb.append("The project ")
                .append(view.projectTitle())
                .append(WITH_SEPARATOR)
                .append(view.organizationName())
                .append(" has been cancelled.\n");
        if (view.organizationWebsiteUrl() != null) {
            sb.append(ORG_WEBSITE_PREFIX).append(view.organizationWebsiteUrl()).append("\n");
        }
        if (view.customMessage() != null) {
            sb.append("\n").append(view.messageHeading()).append("\n").append(view.customMessage()).append("\n");
        }
        sb.append("\nBrowse volunteer opportunities: ").append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildReviewAssignedText(ReviewAssignedView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(DEFAULT_GREETING_PARAGRAPH);
        sb.append("The project ")
                .append(view.projectTitle())
                .append(" has been ")
                .append(view.reassigned() ? "reassigned" : "assigned")
                .append(" to ")
                .append(view.regionName())
                .append(" for regional review.\n\n");
        sb.append("Project: ").append(view.projectTitle()).append("\n");
        sb.append("Organization: ").append(view.organizationName()).append("\n");
        sb.append("Region: ").append(view.regionName()).append("\n");
        sb.append("Status: ").append(view.projectStatusLabel()).append("\n");
        sb.append(VIEW_DIRECTORY_PREFIX).append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static String buildOrgEndorsementText(OrgEndorsementView view) {
        StringBuilder sb = new StringBuilder();
        sb.append(DEFAULT_GREETING_PARAGRAPH);
        sb.append("The endorsement status for ")
                .append(view.organizationName())
                .append(" has been updated.\n\n");
        sb.append("Organization: ").append(view.organizationName()).append("\n");
        sb.append("Previous status: ").append(view.previousStatusLabel()).append("\n");
        sb.append("New status: ").append(view.newStatusLabel()).append("\n");
        if (view.reason() != null) {
            sb.append("\nNotes:\n").append(view.reason()).append("\n");
        }
        sb.append(VIEW_DIRECTORY_PREFIX).append(view.directoryUrl()).append("\n");
        return sb.toString();
    }

    private static void appendShiftSummaryText(StringBuilder sb, ShiftSummary summary) {
        if (summary.slotTitle() != null) {
            sb.append("Slot: ").append(summary.slotTitle()).append("\n");
        }
        sb.append(DATE_PREFIX).append(summary.dateRangeLabel()).append("\n");
        sb.append(TIME_PREFIX).append(summary.timeRangeLabel()).append("\n");
        appendLocationText(sb, summary.virtualShift(), summary.locationName(), summary.locationAddress());
        sb.append("Group size: ")
                .append(summary.groupSize())
                .append(summary.groupSize() == 1 ? " volunteer\n" : " volunteers\n");
    }

    private static void appendLocationText(
            StringBuilder sb,
            boolean virtualShift,
            @Nullable String locationName,
            @Nullable String locationAddress
    ) {
        if (virtualShift) {
            sb.append("Where: Virtual / Remote\n");
            return;
        }
        sb.append("Where: ").append(Objects.requireNonNullElse(locationName, DEFAULT_LOCATION_NAME));
        if (locationAddress != null) {
            sb.append(" - ").append(locationAddress);
        }
        sb.append("\n");
    }

    private record ShiftSummary(
            @Nullable String slotTitle,
            String dateRangeLabel,
            String timeRangeLabel,
            boolean virtualShift,
            @Nullable String locationName,
            @Nullable String locationAddress,
            int groupSize
    ) {
        private static ShiftSummary from(BookingEmailView view) {
            return new ShiftSummary(
                    view.slotTitle(),
                    view.dateRangeLabel(),
                    view.timeRangeLabel(),
                    view.virtualShift(),
                    view.locationName(),
                    view.locationAddress(),
                    view.groupSize()
            );
        }

        private static ShiftSummary from(OrganizerSignupAlertView view) {
            return new ShiftSummary(
                    view.slotTitle(),
                    view.dateRangeLabel(),
                    view.timeRangeLabel(),
                    view.virtualShift(),
                    view.locationName(),
                    view.locationAddress(),
                    view.groupSize()
            );
        }
    }

    private record ScheduleLabels(ZoneId zoneId, String dateRangeLabel, String timeRangeLabel) {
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
