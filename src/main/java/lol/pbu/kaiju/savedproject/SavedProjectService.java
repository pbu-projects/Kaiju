package lol.pbu.kaiju.savedproject;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.exceptions.DataAccessException;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lol.pbu.kaiju.project.ProjectReadService;
import lol.pbu.kaiju.project.ProjectSearchCard;
import lol.pbu.kaiju.project.ProjectSearchCardRow;
import lol.pbu.kaiju.security.AuthorizationService;
import lol.pbu.kaiju.shared.PageRequests;
import lol.pbu.kaiju.user.UserRepository;
import org.jspecify.annotations.NonNull;
import org.postgresql.util.PSQLState;

import java.sql.SQLException;
import java.util.UUID;

@Singleton
public class SavedProjectService {

    private static final String ACTOR_NOT_FOUND = "Actor user not found";
    private static final String PROJECT_NOT_FOUND = "Project not found";
    private static final String SQL_STATE_FOREIGN_KEY_VIOLATION = PSQLState.FOREIGN_KEY_VIOLATION.getState();

    private final SavedProjectRepository savedProjectRepository;
    private final UserRepository userRepository;
    private final ProjectReadService projectReadService;
    private final AuthorizationService authorizationService;

    public SavedProjectService(
            SavedProjectRepository savedProjectRepository,
            UserRepository userRepository,
            ProjectReadService projectReadService,
            AuthorizationService authorizationService
    ) {
        this.savedProjectRepository = savedProjectRepository;
        this.userRepository = userRepository;
        this.projectReadService = projectReadService;
        this.authorizationService = authorizationService;
    }

    @Transactional(readOnly = true)
    @NonNull
    public Page<ProjectSearchCard> listSavedProjects(@NonNull UUID actorUserId, @Nullable Pageable pageable) {
        authorizationService.requireActor(actorUserId);
        Pageable normalized = PageRequests.normalizePageable(pageable);
        Page<ProjectSearchCardRow> rows = savedProjectRepository.findSavedProjectCards(actorUserId, normalized);
        return projectReadService.hydrateSearchCards(rows, false);
    }

    @Transactional
    public void saveProject(@NonNull UUID actorUserId, @NonNull UUID projectId) {
        if (userRepository.lockActiveByIdForShare(actorUserId).isEmpty()) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, ACTOR_NOT_FOUND);
        }
        try {
            if (!savedProjectRepository.saveIfVisible(actorUserId, projectId)) {
                throw new HttpStatusException(HttpStatus.NOT_FOUND, PROJECT_NOT_FOUND);
            }
        } catch (DataAccessException ex) {
            if (isForeignKeyViolation(ex)) {
                throw new HttpStatusException(HttpStatus.NOT_FOUND, PROJECT_NOT_FOUND);
            }
            throw ex;
        }
    }

    @Transactional
    public void removeSavedProject(@NonNull UUID actorUserId, @NonNull UUID projectId) {
        authorizationService.requireActor(actorUserId);
        savedProjectRepository.deleteSavedProject(actorUserId, projectId);
    }

    private static boolean isForeignKeyViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sqlException
                    && SQL_STATE_FOREIGN_KEY_VIOLATION.equals(sqlException.getSQLState())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
