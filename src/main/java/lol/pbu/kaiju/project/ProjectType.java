package lol.pbu.kaiju.project;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum ProjectType {
    STANDARD,
    OPEN_DOOR,
    REGIONAL
}
