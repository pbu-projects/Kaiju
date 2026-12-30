package lol.pbu.kaiju.location;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.shared.SpatialMappingService;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.locationtech.jts.geom.Point;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.NOT_FOUND;

/**
 * Manages location reads, writes, coordinate checks, and timezone lookups.
 */
@Singleton
public class LocationService {

    public static final String DEFAULT_SORT_FIELD = "name";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", DEFAULT_SORT_FIELD, "addressLine", "city", "stateProvince", "postalCode", "countryCode", "timezone"
    );
    private static final String LOCATION_NOT_FOUND = "Location not found";
    private static final String COORDINATES_REQUIRED = "Location coordinates are required.";

    private final LocationRepository locationRepository;
    private final SpatialMappingService spatialMappingService;
    private final AuthorizationService authorizationService;

    public LocationService(
            LocationRepository locationRepository,
            SpatialMappingService spatialMappingService,
            AuthorizationService authorizationService
    ) {
        this.locationRepository = locationRepository;
        this.spatialMappingService = spatialMappingService;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    public CursoredPage<Location> getLocations(@Nullable CursoredPageable pageable) {
        return locationRepository.findAll(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        );
    }

    @Transactional(readOnly = true)
    public Optional<Location> getLocation(@NonNull UUID id) {
        return locationRepository.findById(id);
    }

    @Transactional
    public Location createLocation(@NonNull CreateLocationRequest request, @NonNull UUID actorId) {
        Point point = toRequiredPoint(request.longitude(), request.latitude());
        authorizationService.authorizeLocationCreate(actorId, point);
        Location location = Location.forCreation(
                request.name(),
                request.addressLine(),
                request.city(),
                request.stateProvince(),
                request.postalCode(),
                request.countryCode(),
                point,
                resolveTimezone(point, request.timezone()),
                request.accessibilityNotes()
        );
        return locationRepository.save(location);
    }

    @Transactional
    public Location updateLocation(
            @NonNull UUID id,
            @NonNull UpdateLocationRequest request,
            @NonNull UUID actorId
    ) {
        Point point = toRequiredPoint(request.longitude(), request.latitude());
        // Check region access before lookup so directors cannot probe missing IDs via 404.
        authorizationService.authorizeLocationUpdate(actorId, id, point);
        Location existing = locationRepository.findById(id)
                .orElseThrow(() -> new HttpStatusException(NOT_FOUND, LOCATION_NOT_FOUND));
        String timezone = resolveUpdatedTimezone(existing, point, request.timezone());
        Location location = existing.withUpdatedDetails(
                request.name(),
                request.addressLine(),
                request.city(),
                request.stateProvince(),
                request.postalCode(),
                request.countryCode(),
                point,
                timezone,
                request.accessibilityNotes()
        );
        return locationRepository.update(location);
    }

    @Transactional
    public void deleteLocation(@NonNull UUID id, @NonNull UUID actorId) {
        // Check region access before delete so directors cannot probe missing IDs via 404.
        authorizationService.authorizeLocationDelete(actorId, id);
        long deletedCount = locationRepository.removeById(id);
        if (deletedCount == 0) {
            throw new HttpStatusException(NOT_FOUND, LOCATION_NOT_FOUND);
        }
    }

    @Transactional(readOnly = true)
    @Nullable
    public String resolveTimezone(@Nullable Point point, @Nullable String fallbackTimezone) {
        return LocationTimezones.resolveTimezone(locationRepository, point, fallbackTimezone);
    }

    private Point toRequiredPoint(@Nullable Double longitude, @Nullable Double latitude) {
        Point point;
        try {
            point = spatialMappingService.toPoint(longitude, latitude);
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(BAD_REQUEST, e.getMessage());
        }
        if (point == null) {
            throw new HttpStatusException(BAD_REQUEST, COORDINATES_REQUIRED);
        }
        return point;
    }

    private String resolveUpdatedTimezone(
            Location existing,
            Point point,
            @Nullable String requestedTimezone
    ) {
        String normalizedTimezone = LocationTimezones.normalizeTimezone(requestedTimezone);
        if (existing.geom() != null && existing.geom().equalsExact(point) && existing.timezone() != null) {
            return normalizedTimezone != null ? normalizedTimezone : existing.timezone();
        }
        return resolveTimezone(point, normalizedTimezone);
    }
}
