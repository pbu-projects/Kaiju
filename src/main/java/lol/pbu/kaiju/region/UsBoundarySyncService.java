package lol.pbu.kaiju.region;

import io.micronaut.context.annotation.Value;
import io.micronaut.data.jdbc.runtime.JdbcOperations;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.region.BoundaryIngestionService.RegionUpsert;
import lol.pbu.kaiju.region.BoundaryIngestionService.RegionUpsertOutcome;
import lol.pbu.kaiju.region.UsStateCatalog.UsStateEntry;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Syncs US state, county, and place boundaries from Census TIGERweb into PostGIS.
 */
@Singleton
public class UsBoundarySyncService {

    private static final Logger LOG = LoggerFactory.getLogger(UsBoundarySyncService.class);

    private static final double STATE_TOLERANCE = BoundaryIngestionService.DEFAULT_TOLERANCE;
    private static final double DETAIL_TOLERANCE = 0.0002;
    private static final int STATE_PAGE_SIZE = 10;
    private static final int DETAIL_PAGE_SIZE = 100;
    private static final long DEFAULT_SYNC_LOCK_TIMEOUT_MS = 5_000L;
    private static final String FEATURES_FIELD = "features";
    private static final String GEOID_FIELD = "GEOID";

    private static final String FIND_STATE_ID_SQL = """
            SELECT id
            FROM administrative_regions
            WHERE level = 1
              AND (geoid = ? OR state_code = ?)
            ORDER BY CASE WHEN geoid = ? THEN 0 ELSE 1 END
            LIMIT 1
            """;

    private static final String INSERT_AUDIT_LOG_PREFIX =
            "INSERT INTO administrative_region_audit_logs (region_id, actor_id, action, metadata) VALUES ";
    private static final String INSERT_AUDIT_LOG_VALUES =
            "(?, ?, 'BOUNDARY_INGEST', CAST(? AS jsonb))";

    private final BoundaryIngestionService boundaryIngestionService;
    private final JdbcOperations jdbcOperations;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final int statesLayerId;
    private final int countiesLayerId;
    private final int placesLayerId;
    private final int cdpsLayerId;
    private final long syncLockTimeoutMs;
    private final Semaphore syncSemaphore = new Semaphore(1);

    @Inject
    public UsBoundarySyncService(
            BoundaryIngestionService boundaryIngestionService,
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper,
            @Value("${kaiju.tigerweb.base-url:https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/tigerWMS_Current/MapServer}") String baseUrl,
            @Value("${kaiju.tigerweb.layers.states:80}") int statesLayerId,
            @Value("${kaiju.tigerweb.layers.counties:82}") int countiesLayerId,
            @Value("${kaiju.tigerweb.layers.places:28}") int placesLayerId,
            @Value("${kaiju.tigerweb.layers.cdps:30}") int cdpsLayerId,
            @Value("${kaiju.tigerweb.sync-lock-timeout-ms:5000}") long syncLockTimeoutMs
    ) {
        this.boundaryIngestionService = boundaryIngestionService;
        this.jdbcOperations = jdbcOperations;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.statesLayerId = statesLayerId;
        this.countiesLayerId = countiesLayerId;
        this.placesLayerId = placesLayerId;
        this.cdpsLayerId = cdpsLayerId;
        this.syncLockTimeoutMs = Math.max(0L, syncLockTimeoutMs);
    }

    public UsBoundarySyncService(
            BoundaryIngestionService boundaryIngestionService,
            JdbcOperations jdbcOperations,
            ObjectMapper objectMapper
    ) {
        this(
                boundaryIngestionService,
                jdbcOperations,
                objectMapper,
                "https://tigerweb.geo.census.gov/arcgis/rest/services/TIGERweb/tigerWMS_Current/MapServer",
                80,
                82,
                28,
                30,
                DEFAULT_SYNC_LOCK_TIMEOUT_MS
        );
    }

    /**
     * Syncs all US states, DC, and territories (Level 1) from TIGERweb.
     */
    public UsSyncResult syncStates(@Nullable UUID actorUserId) {
        return withConcurrencyGuard(() -> {
            SyncCounts counts = new SyncCounts();
            Map<UUID, SyncedState> syncedStates = new LinkedHashMap<>();
            fetchAllPages(
                    statesLayerId,
                    "1=1",
                    STATE_PAGE_SIZE,
                    STATE_TOLERANCE,
                    feature -> processStateFeature(feature, counts, syncedStates)
            );

            UsSyncResult result = counts.toResult("US", 1);
            recordStateAuditLogs(syncedStates.values(), actorUserId, counts);
            return result;
        });
    }

    /**
     * Syncs all counties (Level 2) for a US state or territory.
     */
    public UsSyncResult syncStateCounties(String stateCode, @Nullable UUID actorUserId) {
        UsStateEntry entry = requireStateEntry(stateCode);
        return withConcurrencyGuard(() -> {
            UUID stateId = requireStateRegionId(entry);
            SyncCounts counts = new SyncCounts();
            String where = "STATE='" + entry.fipsCode() + "'";
            fetchAllPages(
                    countiesLayerId,
                    where,
                    DETAIL_PAGE_SIZE,
                    null,
                    feature -> processCountyFeature(feature, entry, stateId, counts)
            );

            UsSyncResult result = counts.toResult(entry.stateCode(), 2);
            recordAuditLog(stateId, actorUserId, result);
            return result;
        });
    }

    /**
     * Syncs incorporated places and optionally Census Designated Places (Level 3) for a state.
     */
    public UsSyncResult syncStatePlaces(String stateCode, boolean includeCdps, @Nullable UUID actorUserId) {
        UsStateEntry entry = requireStateEntry(stateCode);
        return withConcurrencyGuard(() -> {
            UUID stateId = requireStateRegionId(entry);
            SyncCounts counts = new SyncCounts();
            String where = "STATE='" + entry.fipsCode() + "'";

            fetchAllPages(
                    placesLayerId,
                    where,
                    DETAIL_PAGE_SIZE,
                    null,
                    feature -> processPlaceFeature(feature, entry, stateId, counts)
            );
            if (includeCdps || entry.cdpOnlyForPlaces()) {
                fetchAllPages(
                        cdpsLayerId,
                        where,
                        DETAIL_PAGE_SIZE,
                        null,
                        feature -> processPlaceFeature(feature, entry, stateId, counts)
                );
            }

            UsSyncResult result = counts.toResult(entry.stateCode(), 3);
            recordAuditLog(stateId, actorUserId, result);
            return result;
        });
    }

    private void fetchAllPages(
            int layerId,
            String where,
            int pageSize,
            @Nullable Double tolerance,
            Consumer<JsonNode> featureHandler
    ) {
        int offset = 0;
        boolean hasMore = true;
        while (hasMore) {
            String url = buildQueryUrl(layerId, where, offset, pageSize, tolerance);
            JsonNode root = boundaryIngestionService.fetchAndParseJson(url);
            JsonNode features = root.get(FEATURES_FIELD);
            if (features == null || !features.isArray() || features.size() == 0) {
                break;
            }
            features.values().forEach(featureHandler);
            hasMore = isExceededTransferLimit(root);
            offset += features.size();
        }
    }

    private void processStateFeature(JsonNode feature, SyncCounts counts, Map<UUID, SyncedState> syncedStates) {
        String geoid = readProperty(feature, GEOID_FIELD);
        if (geoid == null) {
            geoid = readProperty(feature, "STATE");
        }
        Optional<UsStateEntry> catalogEntry = UsStateCatalog.findByFipsCode(geoid);
        if (catalogEntry.isEmpty()) {
            counts.skipped++;
            return;
        }
        UsStateEntry entry = catalogEntry.get();
        String name = Optional.ofNullable(readProperty(feature, "NAME")).orElse(entry.name());

        try {
            String geomJson = boundaryIngestionService.parseAndValidateFeatureGeometry(feature);
            RegionUpsertOutcome outcome = boundaryIngestionService.upsertRegionByGeoid(new RegionUpsert(
                    entry.fipsCode(),
                    name,
                    null,
                    1,
                    "US",
                    entry.stateCode(),
                    geomJson,
                    STATE_TOLERANCE
            ));
            counts.recordUpsert(outcome.inserted());
            SyncedState current = new SyncedState(outcome.regionId(), entry.stateCode(), entry.fipsCode(), outcome.inserted());
            syncedStates.merge(outcome.regionId(), current, (existing, next) -> {
                LOG.warn("State {} ({}) appeared multiple times in a single syncStates run", next.stateCode(), next.geoid());
                return new SyncedState(
                        existing.regionId(),
                        existing.stateCode(),
                        existing.geoid(),
                        existing.inserted() || next.inserted()
                );
            });
        } catch (Exception e) {
            LOG.warn("Failed syncing state {} ({}): {}", entry.stateCode(), entry.fipsCode(), e.getMessage());
            counts.failed++;
            counts.errors.add(entry.stateCode() + ": " + e.getMessage());
        }
    }

    private void processCountyFeature(JsonNode feature, UsStateEntry entry, UUID stateId, SyncCounts counts) {
        String geoid = readProperty(feature, GEOID_FIELD);
        String name = readProperty(feature, "NAME");
        if (geoid == null || name == null) {
            counts.skipped++;
            return;
        }

        try {
            String geomJson = boundaryIngestionService.parseAndValidateFeatureGeometry(feature);
            RegionUpsertOutcome outcome = boundaryIngestionService.upsertRegionByGeoid(new RegionUpsert(
                    geoid,
                    name,
                    stateId,
                    2,
                    "US",
                    entry.stateCode(),
                    geomJson,
                    DETAIL_TOLERANCE
            ));
            counts.recordUpsert(outcome.inserted());
        } catch (Exception e) {
            LOG.warn("Failed syncing county {} ({}): {}", name, geoid, e.getMessage());
            counts.failed++;
            counts.errors.add(geoid + ": " + e.getMessage());
        }
    }

    private void processPlaceFeature(JsonNode feature, UsStateEntry entry, UUID stateId, SyncCounts counts) {
        String geoid = readProperty(feature, GEOID_FIELD);
        String name = readProperty(feature, "NAME");
        if (geoid == null || name == null) {
            counts.skipped++;
            return;
        }

        try {
            String geomJson = boundaryIngestionService.parseAndValidateFeatureGeometry(feature);
            boolean inserted = boundaryIngestionService.upsertPlaceByGeoid(
                    geoid,
                    name,
                    stateId,
                    entry.stateCode(),
                    geomJson,
                    DETAIL_TOLERANCE
            );
            counts.recordUpsert(inserted);
        } catch (Exception e) {
            LOG.warn("Failed syncing place {} ({}): {}", name, geoid, e.getMessage());
            counts.failed++;
            counts.errors.add(geoid + ": " + e.getMessage());
        }
    }

    private UsStateEntry requireStateEntry(String stateCode) {
        return UsStateCatalog.findByStateCode(stateCode)
                .orElseThrow(() -> new HttpStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Unknown US state or territory code: " + stateCode
                ));
    }

    private UUID requireStateRegionId(UsStateEntry entry) {
        Optional<UUID> stateId = jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(FIND_STATE_ID_SQL)) {
                stmt.setString(1, entry.fipsCode());
                stmt.setString(2, entry.stateCode());
                stmt.setString(3, entry.fipsCode());
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return Optional.ofNullable(rs.getObject("id", UUID.class));
                    }
                }
            } catch (SQLException e) {
                throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed looking up state region: " + e.getMessage());
            }
            return Optional.empty();
        });

        return stateId.orElseThrow(() -> new HttpStatusException(
                HttpStatus.NOT_FOUND,
                "State region not found for " + entry.stateCode() + ". Run state sync first."
        ));
    }

    private String buildQueryUrl(int layerId, String where, int offset, int recordCount, @Nullable Double maxAllowableOffset) {
        StringBuilder sb = new StringBuilder();
        sb.append(baseUrl).append('/').append(layerId).append("/query")
                .append("?where=").append(URLEncoder.encode(where, StandardCharsets.UTF_8))
                .append("&outFields=GEOID,NAME,STATE")
                .append("&orderByFields=GEOID+ASC")
                .append("&resultOffset=").append(offset)
                .append("&resultRecordCount=").append(recordCount)
                .append("&f=geojson");
        if (maxAllowableOffset != null) {
            sb.append("&maxAllowableOffset=").append(maxAllowableOffset);
        }
        return sb.toString();
    }

    private boolean isExceededTransferLimit(JsonNode root) {
        JsonNode direct = root.get("exceededTransferLimit");
        if (direct != null && direct.isBoolean()) {
            return direct.getBooleanValue();
        }
        JsonNode props = root.get("properties");
        if (props != null && props.isObject()) {
            JsonNode nested = props.get("exceededTransferLimit");
            if (nested != null && nested.isBoolean()) {
                return nested.getBooleanValue();
            }
        }
        return false;
    }

    @Nullable
    private String readProperty(JsonNode feature, String key) {
        JsonNode props = feature.get("properties");
        if (props == null || !props.isObject()) {
            return null;
        }
        JsonNode value = props.get(key);
        if (value == null || !value.isString()) {
            return null;
        }
        String text = value.getStringValue();
        return text.isBlank() ? null : text.trim();
    }

    private void recordStateAuditLogs(Collection<SyncedState> syncedStates, @Nullable UUID actorUserId, SyncCounts counts) {
        if (syncedStates.isEmpty()) {
            if (counts.failed > 0 || counts.skipped > 0) {
                LOG.warn("Skipping state boundary sync audit logs because no states synced (skipped={}, failed={})",
                        counts.skipped, counts.failed);
            } else {
                LOG.info("Skipping state boundary sync audit logs because no states were returned");
            }
            return;
        }
        String syncRunId = UUID.randomUUID().toString();
        List<AuditLogEntry> entries = syncedStates.stream()
                .map(state -> new AuditLogEntry(
                        state.regionId(),
                        serializeAuditMetadata(Map.of(
                                "scope", "US_STATES",
                                "syncRunId", syncRunId,
                                "stateCode", state.stateCode(),
                                "geoid", state.geoid(),
                                "level", 1,
                                "outcome", state.inserted() ? "CREATED" : "UPDATED"
                        ))
                ))
                .toList();
        insertAuditLogs(entries, actorUserId);
    }

    private void recordAuditLog(UUID regionId, @Nullable UUID actorUserId, UsSyncResult result) {
        String metadataJson = serializeAuditMetadata(Map.of(
                "stateCode", result.stateCode(),
                "level", result.level(),
                "created", result.created(),
                "updated", result.updated(),
                "skipped", result.skipped(),
                "failed", result.failed()
        ));
        insertAuditLogs(List.of(new AuditLogEntry(regionId, metadataJson)), actorUserId);
    }

    private void insertAuditLogs(List<AuditLogEntry> entries, @Nullable UUID actorUserId) {
        if (entries.isEmpty()) {
            return;
        }
        String sql = entries.stream()
                .map(_ -> INSERT_AUDIT_LOG_VALUES)
                .collect(Collectors.joining(", ", INSERT_AUDIT_LOG_PREFIX, ""));
        jdbcOperations.execute(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                int idx = 1;
                for (AuditLogEntry entry : entries) {
                    stmt.setObject(idx++, entry.regionId());
                    if (actorUserId == null) {
                        stmt.setNull(idx++, Types.OTHER);
                    } else {
                        stmt.setObject(idx++, actorUserId);
                    }
                    stmt.setString(idx++, entry.metadataJson());
                }
                stmt.executeUpdate();
            } catch (SQLException e) {
                LOG.error("Failed recording boundary sync audit log: {}", e.getMessage(), e);
                throw new HttpStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed recording boundary sync audit log.");
            }
            return null;
        });
    }

    private String serializeAuditMetadata(Map<String, Object> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (IOException _) {
            return "{}";
        }
    }

    private record SyncedState(UUID regionId, String stateCode, String geoid, boolean inserted) {}

    private record AuditLogEntry(UUID regionId, String metadataJson) {}

    private <T> T withConcurrencyGuard(Supplier<T> action) {
        boolean acquired = false;
        try {
            acquired = syncSemaphore.tryAcquire(syncLockTimeoutMs, TimeUnit.MILLISECONDS);
            if (!acquired) {
                throw new HttpStatusException(HttpStatus.TOO_MANY_REQUESTS, "Boundary sync is busy. Please try again shortly.");
            }
            return action.get();
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new HttpStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Boundary sync was interrupted.");
        } finally {
            if (acquired) {
                syncSemaphore.release();
            }
        }
    }

    private static final class SyncCounts {
        int created;
        int updated;
        int skipped;
        int failed;
        final List<String> errors = new ArrayList<>();

        void recordUpsert(boolean inserted) {
            if (inserted) {
                created++;
            } else {
                updated++;
            }
        }

        UsSyncResult toResult(String stateCode, int level) {
            return new UsSyncResult(stateCode, level, created, updated, skipped, failed, errors);
        }
    }
}
