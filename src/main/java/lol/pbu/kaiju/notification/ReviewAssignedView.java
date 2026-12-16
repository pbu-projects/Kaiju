package lol.pbu.kaiju.notification;

public record ReviewAssignedView(
        String projectTitle,
        String organizationName,
        String regionName,
        boolean reassigned,
        String projectStatusLabel,
        String directoryUrl
) {
}
