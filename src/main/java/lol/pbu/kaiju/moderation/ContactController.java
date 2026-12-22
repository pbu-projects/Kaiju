package lol.pbu.kaiju.moderation;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import org.jspecify.annotations.Nullable;

import static io.micronaut.security.rules.SecurityRule.IS_ANONYMOUS;

@ExecuteOn(TaskExecutors.VIRTUAL)
@Secured(IS_ANONYMOUS)
@Controller("/contact")
public class ContactController {

    private final ModerationService moderationService;

    public ContactController(ModerationService moderationService) {
        this.moderationService = moderationService;
    }

    /**
     * Routes a visitor or organizer question to the nearest active regional specialist or HQ.
     *
     * @param lat optional latitude in degrees (-90 to 90)
     * @param lon optional longitude in degrees (-180 to 180)
     * @return the routing target and matched region metadata without personal specialist identifiers
     */
    @Get
    public ContactRoute routeContact(
            @QueryValue @Nullable @DecimalMin("-90") @DecimalMax("90") Double lat,
            @QueryValue @Nullable @DecimalMin("-180") @DecimalMax("180") Double lon
    ) {
        return moderationService.routeContact(lat, lon);
    }
}
