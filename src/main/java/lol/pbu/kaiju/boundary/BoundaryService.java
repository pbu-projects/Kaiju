package lol.pbu.kaiju.boundary;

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
import org.locationtech.jts.geom.Polygon;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.http.HttpStatus.NOT_FOUND;

/**
 * Manages geographic boundary reads, writes, and geometry checks.
 */
@Singleton
public class BoundaryService {

    public static final String DEFAULT_SORT_FIELD = "name";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of("id", DEFAULT_SORT_FIELD);
    private static final String BOUNDARY_NOT_FOUND = "Boundary not found";
    public static final String INVALID_GEOMETRY = "Boundary geometry is topologically invalid";

    private final BoundaryRepository boundaryRepository;
    private final SpatialMappingService spatialMappingService;
    private final AuthorizationService authorizationService;

    public BoundaryService(
            BoundaryRepository boundaryRepository,
            SpatialMappingService spatialMappingService,
            AuthorizationService authorizationService
    ) {
        this.boundaryRepository = boundaryRepository;
        this.spatialMappingService = spatialMappingService;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    public CursoredPage<Boundary> getBoundaries(@Nullable CursoredPageable pageable) {
        return boundaryRepository.findAll(
                PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS)
        );
    }

    @Transactional(readOnly = true)
    public Optional<Boundary> getBoundary(@NonNull UUID id) {
        return boundaryRepository.findById(id);
    }

    @Transactional
    public Boundary createBoundary(@NonNull CreateBoundaryRequest request, @NonNull UUID actorId) {
        Polygon polygon = spatialMappingService.toValidPolygon(request.coordinates(), INVALID_GEOMETRY);
        authorizationService.authorizeBoundaryCreate(actorId, polygon);
        return boundaryRepository.save(Boundary.forCreation(request.name(), polygon));
    }

    @Transactional
    public Boundary updateBoundary(
            @NonNull UUID id,
            @NonNull UpdateBoundaryRequest request,
            @NonNull UUID actorId
    ) {
        Polygon polygon = spatialMappingService.toValidPolygon(request.coordinates(), INVALID_GEOMETRY);
        // Check region access before update so directors cannot probe missing IDs via 404.
        authorizationService.authorizeBoundaryUpdate(actorId, id, polygon);
        long updatedCount = boundaryRepository.updateBoundary(id, request.name(), polygon);
        if (updatedCount == 0) {
            throw new HttpStatusException(NOT_FOUND, BOUNDARY_NOT_FOUND);
        }
        return Boundary.forUpdate(id, request.name(), polygon);
    }

    @Transactional
    public void deleteBoundary(@NonNull UUID id, @NonNull UUID actorId) {
        // Check region access before delete so directors cannot probe missing IDs via 404.
        authorizationService.authorizeBoundaryDelete(actorId, id);
        long deletedCount = boundaryRepository.removeById(id);
        if (deletedCount == 0) {
            throw new HttpStatusException(NOT_FOUND, BOUNDARY_NOT_FOUND);
        }
    }
}
