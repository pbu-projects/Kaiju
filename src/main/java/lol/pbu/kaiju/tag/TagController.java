package lol.pbu.kaiju.tag;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import lol.pbu.kaiju.config.CursoredQueryParams;
import lol.pbu.kaiju.security.Permission;
import lol.pbu.kaiju.shared.PageRequests;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static io.micronaut.security.rules.SecurityRule.IS_AUTHENTICATED;
import static lol.pbu.kaiju.security.Permission.REGION_MANAGE_CLAIM;
import static lol.pbu.kaiju.security.Permission.SYSTEM_ADMIN_CLAIM;

/**
 * REST controller for managing tags.
 *
 * <p>Enforces a two-tier security model: read operations require general authentication,
 * while mutating operations are restricted to platform administrators and regional managers.</p>
 *
 * @see Permission#SYSTEM_ADMIN_CLAIM
 * @see Permission#REGION_MANAGE_CLAIM
 * @see TagRepository
 */
@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_AUTHENTICATED)
@Controller("/tags")
public class TagController {

    public static final String DEFAULT_SORT_FIELD = "name";
    public static final Set<String> ALLOWED_SORT_FIELDS = Set.of("id", DEFAULT_SORT_FIELD);
    private static final String TAG_NOT_FOUND = "Tag not found";

    private final TagRepository tagRepository;

    public TagController(TagRepository tagRepository) {
        this.tagRepository = tagRepository;
    }

    /**
     * Retrieves a paginated list of tags.
     *
     * @param pageable pagination and sorting parameters
     * @return a cursored page of tags
     */
    @CursoredQueryParams
    @Get
    public CursoredPage<Tag> getTags(@Parameter(hidden = true) @Nullable @Valid CursoredPageable pageable) {
        return tagRepository.findAll(PageRequests.resolvePageable(pageable, DEFAULT_SORT_FIELD, ALLOWED_SORT_FIELDS));
    }

    /**
     * Retrieves a specific tag by its identifier.
     *
     * @param id the unique identifier of the tag
     * @return an optional containing the tag if found
     */
    @Get("/{id}")
    public Optional<Tag> getTag(@PathVariable UUID id) {
        return tagRepository.findById(id);
    }

    /**
     * Creates a new tag.
     * Restricted to platform administrators and regional managers.
     *
     * @param request the payload containing tag details
     * @return the persisted tag
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Post
    public Tag addTag(@Valid @Body CreateTagRequest request) {
        return tagRepository.save(new Tag(null, request.name()));
    }

    /**
     * Updates an existing tag by its ID.
     * Restricted to platform administrators and regional managers.
     * Throws 404 NOT_FOUND if the tag does not exist.
     *
     * @param id      the ID of the tag to update
     * @param request the updated tag details
     * @return the updated tag
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Put("/{id}")
    public Tag updateTag(@PathVariable UUID id, @Valid @Body UpdateTagRequest request) {
        long updatedCount = tagRepository.updateName(id, request.name());
        if (updatedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, TAG_NOT_FOUND);
        }
        return new Tag(id, request.name());
    }

    /**
     * Deletes a tag by its ID after validating that it exists.
     * Restricted to platform administrators and regional managers.
     * Throws 404 NOT_FOUND if the tag does not exist.
     *
     * @param id the ID of the tag to delete
     */
    @Secured({SYSTEM_ADMIN_CLAIM, REGION_MANAGE_CLAIM})
    @Delete("/{id}")
    public void deleteTag(@PathVariable UUID id) {
        long deletedCount = tagRepository.removeById(id);
        if (deletedCount == 0) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, TAG_NOT_FOUND);
        }
    }
}
