package lol.pbu.kaiju.savedproject;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.annotation.Status;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import jakarta.validation.Valid;
import lol.pbu.kaiju.project.ProjectSearchCard;

import java.security.Principal;
import java.util.UUID;

/**
 * Endpoints for signed-in users to list, save, and remove saved projects.
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(SecurityRule.IS_AUTHENTICATED)
@Controller("/users/me/saved-projects")
public class SavedProjectController {

    private final SavedProjectService savedProjectService;

    public SavedProjectController(SavedProjectService savedProjectService) {
        this.savedProjectService = savedProjectService;
    }

    /**
     * Lists public projects saved by the signed-in user, newest saved first.
     *
     * @param pageable  pagination settings
     * @param principal the signed-in user
     * @return a page of saved project cards
     */
    @Get
    public Page<ProjectSearchCard> getSavedProjects(@Nullable @Valid Pageable pageable, Principal principal) {
        UUID userId = UUID.fromString(principal.getName());
        return savedProjectService.listSavedProjects(userId, pageable);
    }

    /**
     * Saves a public project for the signed-in user.
     *
     * @param projectId the project ID to save
     * @param principal the signed-in user
     */
    @Put("/{projectId}")
    @Status(HttpStatus.NO_CONTENT)
    public void saveProject(@PathVariable UUID projectId, Principal principal) {
        UUID userId = UUID.fromString(principal.getName());
        savedProjectService.saveProject(userId, projectId);
    }

    /**
     * Removes a saved project for the signed-in user.
     *
     * @param projectId the project ID to remove
     * @param principal the signed-in user
     */
    @Delete("/{projectId}")
    @Status(HttpStatus.NO_CONTENT)
    public void removeSavedProject(@PathVariable UUID projectId, Principal principal) {
        UUID userId = UUID.fromString(principal.getName());
        savedProjectService.removeSavedProject(userId, projectId);
    }
}
