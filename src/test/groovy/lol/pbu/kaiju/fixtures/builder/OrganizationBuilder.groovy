package lol.pbu.kaiju.fixtures.builder

import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.organization.OrganizationType
import lol.pbu.kaiju.organization.VerificationStatus
import net.datafaker.Faker

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class OrganizationBuilder {

    private final OrganizationRepository organizationRepository
    private final KaijuDataBuilder dataBuilder
    private final Faker faker

    private UUID id
    private String name
    private String websiteUrl = "https://example.org"
    private String logoUrl
    private UUID parentId
    private Boolean isPublic = true
    private VerificationStatus verificationStatus = VerificationStatus.VERIFIED
    private OffsetDateTime verificationExpiresAt
    private String slug
    private String description
    private String contactEmail
    private String contactPhone
    private OrganizationType organizationType = OrganizationType.PARTNER
    private final List<Location> locations = []

    OrganizationBuilder(
            OrganizationRepository organizationRepository,
            KaijuDataBuilder dataBuilder,
            Faker faker
    ) {
        this.organizationRepository = organizationRepository
        this.dataBuilder = dataBuilder
        this.faker = faker
    }

    OrganizationBuilder withId(UUID id) {
        this.id = id
        return this
    }

    OrganizationBuilder withName(String name) {
        this.name = name
        return this
    }

    OrganizationBuilder withWebsiteUrl(String websiteUrl) {
        this.websiteUrl = websiteUrl
        return this
    }

    OrganizationBuilder withLogoUrl(String logoUrl) {
        this.logoUrl = logoUrl
        return this
    }

    OrganizationBuilder withParent(UUID parentId) {
        this.parentId = parentId
        return this
    }

    OrganizationBuilder withParent(Organization parent) {
        this.parentId = parent?.id()
        return this
    }

    OrganizationBuilder asPublic() {
        this.isPublic = true
        return this
    }

    OrganizationBuilder asPrivate() {
        this.isPublic = false
        return this
    }

    OrganizationBuilder withPublic(Boolean isPublic) {
        this.isPublic = isPublic
        return this
    }

    OrganizationBuilder verified() {
        this.verificationStatus = VerificationStatus.VERIFIED
        return this
    }

    OrganizationBuilder unverified() {
        this.verificationStatus = VerificationStatus.UNVERIFIED
        return this
    }

    OrganizationBuilder withVerificationStatus(VerificationStatus verificationStatus) {
        this.verificationStatus = verificationStatus
        return this
    }

    OrganizationBuilder withVerificationExpiresAt(OffsetDateTime verificationExpiresAt) {
        this.verificationExpiresAt = verificationExpiresAt
        return this
    }

    OrganizationBuilder withSlug(String slug) {
        this.slug = slug
        return this
    }

    OrganizationBuilder withDescription(String description) {
        this.description = description
        return this
    }

    OrganizationBuilder withContactEmail(String contactEmail) {
        this.contactEmail = contactEmail
        return this
    }

    OrganizationBuilder withContactPhone(String contactPhone) {
        this.contactPhone = contactPhone
        return this
    }

    OrganizationBuilder withOrganizationType(OrganizationType organizationType) {
        this.organizationType = organizationType ?: OrganizationType.PARTNER
        return this
    }

    OrganizationBuilder asPersonalWorkspace() {
        this.organizationType = OrganizationType.PERSONAL_WORKSPACE
        this.isPublic = false
        this.verificationStatus = VerificationStatus.UNVERIFIED
        return this
    }

    OrganizationBuilder withRestrictedMode(String orgMode) {
        switch (orgMode.toLowerCase()) {
            case "private" -> asPrivate().verified()
            case "unverified" -> asPublic().unverified()
            case "pending_review" -> asPublic().withVerificationStatus(VerificationStatus.PENDING_REVIEW)
            case "suspended" -> asPublic().withVerificationStatus(VerificationStatus.SUSPENDED)
            case "revoked" -> asPublic().withVerificationStatus(VerificationStatus.REVOKED)
            case "expired" -> asPublic().verified()
                    .withVerificationExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(10))
            default -> throw new IllegalArgumentException("Unknown orgMode: ${orgMode}")
        }
        return this
    }

    OrganizationBuilder withLocation(Location location) {
        if (location != null) {
            this.locations.add(location)
        }
        return this
    }

    OrganizationBuilder withLocation(UUID locationId) {
        if (locationId != null) {
            this.locations.add(new Location(locationId, null, null, null, null, null, null, null, null))
        }
        return this
    }

    Organization build() {
        String orgName = name ?: "Org ${faker.company().name()} ${UUID.randomUUID().toString().substring(0, 8)}"
        return new Organization(
                id,
                orgName,
                websiteUrl,
                logoUrl,
                parentId,
                isPublic,
                verificationStatus,
                verificationExpiresAt,
                slug,
                description,
                contactEmail,
                contactPhone,
                organizationType,
                new ArrayList<>(locations)
        )
    }

    Organization persist() {
        assert organizationRepository != null : "Cannot persist organization without an OrganizationRepository"
        Organization orgToSave = new Organization(
                id,
                name ?: "Org ${faker.company().name()} ${UUID.randomUUID().toString().substring(0, 8)}",
                websiteUrl,
                logoUrl,
                parentId,
                isPublic,
                verificationStatus,
                verificationExpiresAt,
                slug,
                description,
                contactEmail,
                contactPhone,
                organizationType,
                []
        )
        Organization saved = organizationRepository.save(orgToSave)
        dataBuilder?.trackOrganization(saved.id())
        if (!locations.isEmpty()) {
            assert dataBuilder != null : "Cannot persist organization locations without a KaijuDataBuilder instance"
            locations.each { loc ->
                dataBuilder.linkOrganizationToLocation(saved.id(), loc.id())
            }
        }
        return new Organization(
                saved.id(),
                saved.name(),
                saved.websiteUrl(),
                saved.logoUrl(),
                saved.parentId(),
                saved.isPublic(),
                saved.verificationStatus(),
                saved.verificationExpiresAt(),
                saved.slug(),
                saved.description(),
                saved.contactEmail(),
                saved.contactPhone(),
                saved.organizationType(),
                new ArrayList<>(locations)
        )
    }
}
