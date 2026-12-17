package lol.pbu.kaiju.boundary;

import io.micronaut.data.annotation.GeneratedValue;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lol.pbu.kaiju.converter.JtsPolygonConverter;
import org.locationtech.jts.geom.Geometry;

import java.util.UUID;

import static io.micronaut.data.model.DataType.OBJECT;

@Serdeable
@MappedEntity("boundaries")
public record Boundary(
        @Id
        @GeneratedValue
        UUID id,

        @NotBlank(message = "Boundary name is required.")
        @Size(min = 1, max = 255, message = "Boundary name must be between 1 and 255 characters.")
        String name,

        @NotNull(message = "Boundary geometry is required.")
        @TypeDef(type = OBJECT, converter = JtsPolygonConverter.class)
        Geometry geom
) {
    @TypeDef(type = OBJECT, converter = JtsPolygonConverter.class)
    @Override
    public Geometry geom() {
        return geom;
    }
    public static Boundary forId(@NotNull UUID id) {
        return new Boundary(id, null, null);
    }

    public static Boundary forCreation(@NotNull String name, @NotNull Geometry geom) {
        return new Boundary(null, name, geom);
    }

    public static Boundary forUpdate(@NotNull UUID id, @NotNull String name, @NotNull Geometry geom) {
        return new Boundary(id, name, geom);
    }

    /**
     * Instead of using setters, this method gives the opportunity to take an existing boundary ID and assign that to
     * the boundary properties in this boundary record.
     *
     * @param newId The UUID to assign to the boundary.
     * @return A new {@link Boundary} with the given ID.
     */
    public Boundary withId(@NotNull UUID newId) {
        return new Boundary(
                newId,
                this.name(),
                this.geom()
        );
    }
}
