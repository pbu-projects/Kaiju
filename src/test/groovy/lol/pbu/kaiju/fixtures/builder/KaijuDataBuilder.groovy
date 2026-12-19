package lol.pbu.kaiju.fixtures.builder

import io.micronaut.data.connection.jdbc.advice.DelegatingDataSource
import jakarta.inject.Inject
import jakarta.inject.Singleton
import lol.pbu.kaiju.boundary.Boundary
import lol.pbu.kaiju.boundary.BoundaryRepository
import lol.pbu.kaiju.fixtures.TestPersonas
import lol.pbu.kaiju.location.Location
import lol.pbu.kaiju.location.LocationRepository
import lol.pbu.kaiju.notification.NotificationOutbox
import lol.pbu.kaiju.organization.Organization
import lol.pbu.kaiju.organization.OrganizationRepository
import lol.pbu.kaiju.organization.OrganizationUser
import lol.pbu.kaiju.organization.OrganizationUserRepository
import lol.pbu.kaiju.project.AvailabilityUnit
import lol.pbu.kaiju.project.ContributionType
import lol.pbu.kaiju.project.Project
import lol.pbu.kaiju.project.ProjectContribution
import lol.pbu.kaiju.project.ProjectRepository
import lol.pbu.kaiju.project.ProjectStatus
import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.region.AdministrativeRegionRepository
import lol.pbu.kaiju.region.RegionUser
import lol.pbu.kaiju.region.RegionUserRepository
import lol.pbu.kaiju.shared.Text
import lol.pbu.kaiju.shift.Shift
import lol.pbu.kaiju.shift.ShiftRepository
import lol.pbu.kaiju.shift.ShiftSlot
import lol.pbu.kaiju.shift.ShiftSlotView
import lol.pbu.kaiju.signup.ShiftSignup
import lol.pbu.kaiju.tag.Tag
import lol.pbu.kaiju.tag.TagRepository
import lol.pbu.kaiju.user.User
import lol.pbu.kaiju.user.UserRepository
import net.datafaker.Faker
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Types
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource

@Singleton
class KaijuDataBuilder {

    final Set<UUID> trackedShiftIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedShiftSlotIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedShiftSignupIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedNotificationOutboxIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedProjectIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedOrganizationIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedRegionIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedLocationIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedBoundaryIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedTagIds = ConcurrentHashMap.newKeySet()
    final Set<UUID> trackedUserIds = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedOrgUsers = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedRegionUsers = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedShiftSignups = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedShiftTags = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedProjectLocations = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedProjectBoundaries = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedOrgRegions = ConcurrentHashMap.newKeySet()
    final Set<Map<String, UUID>> trackedOrgLocations = ConcurrentHashMap.newKeySet()

    private final UserRepository userRepository
    private final AdministrativeRegionRepository regionRepository
    private final LocationRepository locationRepository
    private final TagRepository tagRepository
    private final BoundaryRepository boundaryRepository
    private final OrganizationRepository organizationRepository
    private final OrganizationUserRepository organizationUserRepository
    private final RegionUserRepository regionUserRepository
    private final ProjectRepository projectRepository
    private final ShiftRepository shiftRepository
    private final DataSource dataSource
    private final GeometryFactory geometryFactory
    private final Faker faker

    KaijuDataBuilder() {
        this(null, null, null, null, null, null, null, null, null, null, null)
    }

    @Inject
    KaijuDataBuilder(
            UserRepository userRepository,
            AdministrativeRegionRepository regionRepository,
            LocationRepository locationRepository,
            TagRepository tagRepository,
            BoundaryRepository boundaryRepository,
            OrganizationRepository organizationRepository,
            OrganizationUserRepository organizationUserRepository,
            RegionUserRepository regionUserRepository,
            ProjectRepository projectRepository,
            ShiftRepository shiftRepository,
            DataSource dataSource
    ) {
        this.userRepository = userRepository
        this.regionRepository = regionRepository
        this.locationRepository = locationRepository
        this.tagRepository = tagRepository
        this.boundaryRepository = boundaryRepository
        this.organizationRepository = organizationRepository
        this.organizationUserRepository = organizationUserRepository
        this.regionUserRepository = regionUserRepository
        this.projectRepository = projectRepository
        this.shiftRepository = shiftRepository
        this.dataSource = dataSource
        this.geometryFactory = new GeometryFactory(new PrecisionModel(), 4326)
        this.faker = new Faker()
    }

    UserBuilder user() {
        return new UserBuilder(userRepository, faker, this)
    }

    RegionBuilder region() {
        return new RegionBuilder(regionRepository, geometryFactory, faker, this)
    }

    LocationBuilder location() {
        return new LocationBuilder(locationRepository, geometryFactory, faker, this)
    }

    TagBuilder tag() {
        return new TagBuilder(tagRepository, this)
    }

    BoundaryBuilder boundary() {
        return new BoundaryBuilder(boundaryRepository, geometryFactory, this)
    }

    OrganizationBuilder organization() {
        return new OrganizationBuilder(organizationRepository, this, faker)
    }

    OrganizationUserBuilder organizationUser() {
        return new OrganizationUserBuilder(organizationUserRepository, this)
    }

    RegionUserBuilder regionUser() {
        return new RegionUserBuilder(regionUserRepository, this)
    }

    ProjectBuilder project() {
        return new ProjectBuilder(projectRepository, this, faker)
    }

    ShiftBuilder shift() {
        return new ShiftBuilder(shiftRepository, this, faker)
    }

    void trackUser(UUID id) {
        if (id != null && !TestPersonas.SEEDED_PERSONA_IDS.contains(id) && id != TestPersonas.GLOBAL_ADMIN_ID) {
            trackedUserIds.add(id)
        }
    }

    void trackOrganization(UUID id) {
        if (id != null && !TestPersonas.SEEDED_ORGANIZATION_IDS.contains(id)) {
            trackedOrganizationIds.add(id)
        }
    }

    void trackRegion(UUID id) {
        if (id != null && !TestPersonas.SEEDED_REGION_IDS.contains(id)) {
            trackedRegionIds.add(id)
        }
    }

    void trackLocation(UUID id) {
        if (id != null) {
            trackedLocationIds.add(id)
        }
    }

    void trackTag(UUID id) {
        if (id != null) {
            trackedTagIds.add(id)
        }
    }

    void trackBoundary(UUID id) {
        if (id != null) {
            trackedBoundaryIds.add(id)
        }
    }

    void trackProject(UUID id) {
        if (id != null) {
            trackedProjectIds.add(id)
        }
    }

    void trackShift(UUID id) {
        if (id != null) {
            trackedShiftIds.add(id)
        }
    }

    void trackShiftSlot(UUID id) {
        if (id != null) {
            trackedShiftSlotIds.add(id)
        }
    }

    void trackOrganizationUser(UUID userId, UUID orgId) {
        if (userId != null && orgId != null) {
            def persona = TestPersonas.findById(userId)
            if (persona != null && persona.isSeededInDb && persona.organizationId == orgId) {
                return
            }
            trackedOrgUsers.add([userId: userId, organizationId: orgId])
        }
    }

    void trackRegionUser(UUID userId, UUID regionId) {
        if (userId != null && regionId != null) {
            def persona = TestPersonas.findById(userId)
            if (persona != null && persona.isSeededInDb && persona.regionId == regionId) {
                return
            }
            trackedRegionUsers.add([userId: userId, regionId: regionId])
        }
    }

    void trackShiftSignup(UUID id) {
        if (id != null) {
            trackedShiftSignupIds.add(id)
        }
    }

    void trackNotificationOutbox(UUID id) {
        if (id != null) {
            trackedNotificationOutboxIds.add(id)
        }
    }

    void trackShiftSignup(UUID shiftId, UUID userId) {
        if (shiftId != null && userId != null) {
            trackedShiftSignups.add([shiftId: shiftId, userId: userId])
        }
    }

    void trackShiftTag(UUID shiftId, UUID tagId) {
        if (shiftId != null && tagId != null) {
            trackedShiftTags.add([shiftId: shiftId, tagId: tagId])
        }
    }

    void trackProjectLocation(UUID projectId, UUID locationId) {
        if (projectId != null && locationId != null) {
            trackedProjectLocations.add([projectId: projectId, locationId: locationId])
        }
    }

    void trackProjectBoundary(UUID projectId, UUID boundaryId) {
        if (projectId != null && boundaryId != null) {
            trackedProjectBoundaries.add([projectId: projectId, boundaryId: boundaryId])
        }
    }

    void trackOrganizationRegion(UUID orgId, UUID regionId) {
        if (orgId != null && regionId != null) {
            if (TestPersonas.SEEDED_ORGANIZATION_IDS.contains(orgId) && TestPersonas.SEEDED_REGION_IDS.contains(regionId)) {
                return
            }
            trackedOrgRegions.add([organizationId: orgId, regionId: regionId])
        }
    }

    void trackOrganizationLocation(UUID orgId, UUID locationId) {
        if (orgId != null && locationId != null) {
            trackedOrgLocations.add([organizationId: orgId, locationId: locationId])
        }
    }

    <T> T track(T entity) {
        if (entity == null) {
            return null
        }
        if (entity instanceof Project) {
            trackProject(entity.id())
        } else if (entity instanceof Shift) {
            trackShift(entity.id())
        } else if (entity instanceof ShiftSignup) {
            trackShiftSignup(entity.id())
        } else if (entity instanceof NotificationOutbox) {
            trackNotificationOutbox(entity.id())
        } else if (entity instanceof ShiftSlot) {
            trackShiftSlot(entity.id())
        } else if (entity instanceof ShiftSlotView) {
            trackShiftSlot(entity.id())
        } else if (entity instanceof Organization) {
            trackOrganization(entity.id())
        } else if (entity instanceof User) {
            trackUser(entity.id())
        } else if (entity instanceof Location) {
            trackLocation(entity.id())
        } else if (entity instanceof Tag) {
            trackTag(entity.id())
        } else if (entity instanceof Boundary) {
            trackBoundary(entity.id())
        } else if (entity instanceof AdministrativeRegion) {
            trackRegion(entity.id())
        } else if (entity instanceof OrganizationUser) {
            trackOrganizationUser(entity.id().userId(), entity.id().organizationId())
        } else if (entity instanceof RegionUser) {
            trackRegionUser(entity.id().userId(), entity.id().regionId())
        }
        return entity
    }

    void linkOrganizationToRegion(UUID orgId, UUID regionId) {
        assert dataSource != null : "Cannot link organization to region without a DataSource"
        String sql = "INSERT INTO organization_regions (organization_id, region_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, orgId)
            stmt.setObject(2, regionId)
            stmt.executeUpdate()
        }
        trackOrganizationRegion(orgId, regionId)
    }

    void linkOrganizationToRegion(Organization org, AdministrativeRegion region) {
        linkOrganizationToRegion(org?.id(), region?.id())
    }

    void linkOrganizationToLocation(UUID orgId, UUID locationId) {
        assert dataSource != null : "Cannot link organization to location without a DataSource"
        String sql = "INSERT INTO organization_locations (organization_id, location_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, orgId)
            stmt.setObject(2, locationId)
            stmt.executeUpdate()
        }
        trackOrganizationLocation(orgId, locationId)
    }

    void linkOrganizationToLocation(Organization org, Location location) {
        linkOrganizationToLocation(org?.id(), location?.id())
    }

    void addProjectLocation(UUID projectId, UUID locationId) {
        assert dataSource != null : "Cannot link project to location without a DataSource"
        String sql = "INSERT INTO project_locations (project_id, location_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, projectId)
            stmt.setObject(2, locationId)
            stmt.executeUpdate()
        }
        trackProjectLocation(projectId, locationId)
    }

    void addProjectLocation(Project project, Location location) {
        addProjectLocation(project?.id(), location?.id())
    }

    void addProjectBoundary(UUID projectId, UUID boundaryId) {
        assert dataSource != null : "Cannot link project to boundary without a DataSource"
        String sql = "INSERT INTO project_boundaries (project_id, boundary_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, projectId)
            stmt.setObject(2, boundaryId)
            stmt.executeUpdate()
        }
        trackProjectBoundary(projectId, boundaryId)
    }

    void addProjectBoundary(Project project, Boundary boundary) {
        addProjectBoundary(project?.id(), boundary?.id())
    }

    ProjectContribution addProjectContribution(
            UUID projectId,
            ContributionType contributionType,
            AvailabilityUnit availabilityUnit = AvailabilityUnit.SPOT,
            String title = null,
            String description = null
    ) {
        assert dataSource != null : "Cannot add project contribution without a DataSource"
        UUID id = UUID.randomUUID()
        AvailabilityUnit resolvedUnit = availabilityUnit ?: AvailabilityUnit.SPOT
        String normalizedTitle = Text.normalize(title)
        String normalizedDescription = Text.normalize(description)
        String sql = """
            INSERT INTO project_contributions (id, project_id, contribution_type, availability_unit, title, description)
            VALUES (?, ?, ?, ?, ?, ?)
        """
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, id)
            stmt.setObject(2, projectId)
            stmt.setString(3, contributionType.name())
            stmt.setString(4, resolvedUnit.name())
            if (normalizedTitle != null) {
                stmt.setString(5, normalizedTitle)
            } else {
                stmt.setNull(5, Types.VARCHAR)
            }
            if (normalizedDescription != null) {
                stmt.setString(6, normalizedDescription)
            } else {
                stmt.setNull(6, Types.VARCHAR)
            }
            stmt.executeUpdate()
        }
        return new ProjectContribution(
                id,
                Project.forId(projectId),
                contributionType,
                resolvedUnit,
                normalizedTitle,
                normalizedDescription
        )
    }

    UUID addShiftSlot(
            UUID shiftId,
            OffsetDateTime startTime,
            OffsetDateTime endTime,
            String title = null,
            Integer capacity = null,
            ContributionType contributionType = null
    ) {
        assert dataSource != null : "Cannot add shift slot without a DataSource"
        UUID id = UUID.randomUUID()
        String normalizedTitle = Text.normalize(title)
        String sql = """
            INSERT INTO shift_slots (id, shift_id, title, start_time, end_time, capacity, contribution_type)
            VALUES (?, ?, ?, ?, ?, ?, ?)
        """
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, id)
            stmt.setObject(2, shiftId)
            if (normalizedTitle != null) {
                stmt.setString(3, normalizedTitle)
            } else {
                stmt.setNull(3, Types.VARCHAR)
            }
            stmt.setObject(4, startTime)
            stmt.setObject(5, endTime)
            if (capacity != null) {
                stmt.setInt(6, capacity)
            } else {
                stmt.setNull(6, Types.INTEGER)
            }
            if (contributionType != null) {
                stmt.setString(7, contributionType.name())
            } else {
                stmt.setNull(7, Types.VARCHAR)
            }
            stmt.executeUpdate()
        }
        trackShiftSlot(id)
        return id
    }

    void addShiftSignup(
            UUID shiftId,
            UUID userId,
            String status = "REGISTERED",
            UUID slotId = null,
            int groupSize = 1
    ) {
        assert dataSource != null : "Cannot add shift signup without a DataSource"
        try (Connection conn = rawDataSource.connection) {
            int updated = updateShiftSignup(conn, shiftId, userId, status, slotId, groupSize)
            if (updated == 0) {
                insertShiftSignup(conn, shiftId, userId, status, slotId, groupSize)
            }
        }
        trackShiftSignup(shiftId, userId)
    }

    UUID addGuestShiftSignup(
            UUID shiftId,
            String guestName = "Guest Volunteer",
            String guestEmail = null,
            String status = "REGISTERED",
            UUID slotId = null,
            int groupSize = 1
    ) {
        assert dataSource != null : "Cannot add guest shift signup without a DataSource"
        UUID id = UUID.randomUUID()
        String resolvedEmail = Text.normalize(guestEmail) ?: "guest-${id.toString().take(8)}@example.org"
        String sql = """
            INSERT INTO shift_signups (id, shift_id, user_id, guest_name, guest_email, group_size, status, slot_id, cancelled_at)
            VALUES (?, ?, NULL, ?, ?, ?, ?, ?, CASE WHEN ? = 'CANCELLED' THEN NOW() ELSE NULL END)
        """
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, id)
            stmt.setObject(2, shiftId)
            stmt.setString(3, Text.normalize(guestName) ?: "Guest Volunteer")
            stmt.setString(4, resolvedEmail)
            stmt.setInt(5, groupSize)
            stmt.setString(6, status)
            setSlotIdParameter(stmt, 7, slotId)
            stmt.setString(8, status)
            stmt.executeUpdate()
        }
        trackShiftSignup(id)
        return id
    }

    private int updateShiftSignup(Connection conn, UUID shiftId, UUID userId, String status, UUID slotId, int groupSize) {
        String updateSql = """
            UPDATE shift_signups
            SET status = ?, group_size = ?, cancelled_at = CASE WHEN ? = 'CANCELLED' THEN NOW() ELSE NULL END
            WHERE shift_id = ? AND user_id = ? AND slot_id IS NOT DISTINCT FROM ? AND status IN ('REGISTERED', 'ATTENDED')
        """
        try (PreparedStatement updateStmt = conn.prepareStatement(updateSql)) {
            updateStmt.setString(1, status)
            updateStmt.setInt(2, groupSize)
            updateStmt.setString(3, status)
            updateStmt.setObject(4, shiftId)
            updateStmt.setObject(5, userId)
            setSlotIdParameter(updateStmt, 6, slotId)
            return updateStmt.executeUpdate()
        }
    }

    private void insertShiftSignup(Connection conn, UUID shiftId, UUID userId, String status, UUID slotId, int groupSize) {
        String insertSql = """
            INSERT INTO shift_signups (shift_id, user_id, group_size, status, slot_id, cancelled_at)
            VALUES (?, ?, ?, ?, ?, CASE WHEN ? = 'CANCELLED' THEN NOW() ELSE NULL END)
        """
        try (PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {
            insertStmt.setObject(1, shiftId)
            insertStmt.setObject(2, userId)
            insertStmt.setInt(3, groupSize)
            insertStmt.setString(4, status)
            setSlotIdParameter(insertStmt, 5, slotId)
            insertStmt.setString(6, status)
            insertStmt.executeUpdate()
        }
    }

    private void setSlotIdParameter(PreparedStatement stmt, int idx, UUID slotId) {
        if (slotId != null) {
            stmt.setObject(idx, slotId)
        } else {
            stmt.setNull(idx, Types.OTHER)
        }
    }

    void addShiftSignup(Shift shift, User user, String status = "REGISTERED", UUID slotId = null, int groupSize = 1) {
        addShiftSignup(shift?.id(), user?.id(), status, slotId, groupSize)
    }

    void addShiftTag(UUID shiftId, UUID tagId) {
        assert dataSource != null : "Cannot link shift to tag without a DataSource"
        String sql = "INSERT INTO shift_tags (shift_id, tag_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, shiftId)
            stmt.setObject(2, tagId)
            stmt.executeUpdate()
        }
        trackShiftTag(shiftId, tagId)
    }

    void updateShiftCapacity(UUID shiftId, Integer capacity) {
        assert dataSource != null : "Cannot update shift capacity without a DataSource"
        String sql = "UPDATE shifts SET capacity = ? WHERE id = ?"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            if (capacity != null) {
                stmt.setInt(1, capacity)
            } else {
                stmt.setNull(1, Types.INTEGER)
            }
            stmt.setObject(2, shiftId)
            stmt.executeUpdate()
        }
    }

    void updateProjectStatus(UUID projectId, ProjectStatus status) {
        assert dataSource != null : "Cannot update project status without a DataSource"
        String sql = "UPDATE projects SET status = ? WHERE id = ?"
        try (Connection conn = rawDataSource.connection; PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, status?.name() ?: ProjectStatus.PENDING.name())
            stmt.setObject(2, projectId)
            stmt.executeUpdate()
        }
    }

    void cleanupTrackedEntities() {
        try {
            if (dataSource == null) {
                return
            }
            try (Connection conn = rawDataSource.connection) {
                deleteSingle(conn, "DELETE FROM notification_outbox WHERE id = ?", trackedNotificationOutboxIds)
                deletePairs(conn, "DELETE FROM shift_signups WHERE shift_id = ? AND user_id = ?", trackedShiftSignups, "shiftId", "userId")
                deleteSingle(conn, "DELETE FROM shift_signups WHERE id = ?", trackedShiftSignupIds)
                deleteSingle(conn, "DELETE FROM shift_slots WHERE id = ?", trackedShiftSlotIds)
                deletePairs(conn, "DELETE FROM shift_tags WHERE shift_id = ? AND tag_id = ?", trackedShiftTags, "shiftId", "tagId")
                deleteSingle(conn, "DELETE FROM shifts WHERE id = ?", trackedShiftIds)
                deleteSingle(conn, "DELETE FROM project_audit_logs WHERE project_id = ?", trackedProjectIds)
                deletePairs(conn, "DELETE FROM project_locations WHERE project_id = ? AND location_id = ?", trackedProjectLocations, "projectId", "locationId")
                deletePairs(conn, "DELETE FROM project_boundaries WHERE project_id = ? AND boundary_id = ?", trackedProjectBoundaries, "projectId", "boundaryId")
                deleteSingle(conn, "DELETE FROM project_users WHERE project_id = ?", trackedProjectIds)
                deleteSingle(conn, "DELETE FROM projects WHERE id = ?", trackedProjectIds)
                deleteSingle(conn, "DELETE FROM organization_audit_logs WHERE organization_id = ?", trackedOrganizationIds)
                deletePairs(conn, "DELETE FROM organization_regions WHERE organization_id = ? AND region_id = ?", trackedOrgRegions, "organizationId", "regionId")
                deletePairs(conn, "DELETE FROM organization_locations WHERE organization_id = ? AND location_id = ?", trackedOrgLocations, "organizationId", "locationId")
                deletePairs(conn, "DELETE FROM region_users WHERE user_id = ? AND region_id = ?", trackedRegionUsers, "userId", "regionId")
                deletePairs(conn, "DELETE FROM organization_users WHERE user_id = ? AND organization_id = ?", trackedOrgUsers, "userId", "organizationId")
                executeSingle(conn, "UPDATE organizations SET parent_id = NULL WHERE id = ?", trackedOrganizationIds)
                deleteSingle(conn, "DELETE FROM organizations WHERE id = ?", trackedOrganizationIds)
                deleteSingle(conn, "DELETE FROM locations WHERE id = ?", trackedLocationIds)
                deleteSingle(conn, "DELETE FROM boundaries WHERE id = ?", trackedBoundaryIds)
                deleteSingle(conn, "DELETE FROM administrative_region_audit_logs WHERE region_id = ?", trackedRegionIds)
                executeSingle(conn, "UPDATE administrative_regions SET parent_region_id = NULL WHERE id = ?", trackedRegionIds)
                deleteSingle(conn, "DELETE FROM administrative_regions WHERE id = ?", trackedRegionIds)
                deleteSingle(conn, "DELETE FROM tags WHERE id = ?", trackedTagIds)
                deleteSingle(conn, "DELETE FROM project_audit_logs WHERE actor_id = ?", trackedUserIds)
                deleteSingle(conn, "DELETE FROM organization_audit_logs WHERE actor_id = ?", trackedUserIds)
                deleteSingle(conn, "DELETE FROM administrative_region_audit_logs WHERE actor_id = ?", trackedUserIds)
                deleteSingle(conn, "DELETE FROM users WHERE id = ?", trackedUserIds)
            }
        } finally {
            clearTrackedEntities()
        }
    }

    void clearTrackedEntities() {
        trackedShiftIds.clear()
        trackedShiftSlotIds.clear()
        trackedShiftSignupIds.clear()
        trackedNotificationOutboxIds.clear()
        trackedProjectIds.clear()
        trackedOrganizationIds.clear()
        trackedRegionIds.clear()
        trackedLocationIds.clear()
        trackedBoundaryIds.clear()
        trackedTagIds.clear()
        trackedUserIds.clear()
        trackedOrgUsers.clear()
        trackedRegionUsers.clear()
        trackedShiftSignups.clear()
        trackedShiftTags.clear()
        trackedProjectLocations.clear()
        trackedProjectBoundaries.clear()
        trackedOrgRegions.clear()
        trackedOrgLocations.clear()
    }

    private void executeSingle(Connection conn, String sql, Set<UUID> ids) {
        if (ids.isEmpty()) {
            return
        }
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            for (UUID id : ids) {
                stmt.setObject(1, id)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    private void deleteSingle(Connection conn, String sql, Set<UUID> ids) {
        executeSingle(conn, sql, ids)
    }

    private void deletePairs(Connection conn, String sql, Set<Map<String, UUID>> pairs, String key1, String key2) {
        if (pairs.isEmpty()) {
            return
        }
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            for (Map<String, UUID> pair : pairs) {
                stmt.setObject(1, pair[key1])
                stmt.setObject(2, pair[key2])
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    DataSource getRawDataSource() {
        return DelegatingDataSource.unwrapDataSource(dataSource)
    }

    GeometryFactory getGeometryFactory() {
        return geometryFactory
    }

    Faker getFaker() {
        return faker
    }
}
