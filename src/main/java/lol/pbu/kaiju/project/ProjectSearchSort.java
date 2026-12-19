package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;

/**
 * Sort options for public project search results.
 */
@Serdeable
public enum ProjectSearchSort {
    NEAREST,
    SOONEST,
    NEWEST
}
