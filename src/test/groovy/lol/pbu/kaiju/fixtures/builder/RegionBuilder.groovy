package lol.pbu.kaiju.fixtures.builder

import lol.pbu.kaiju.region.AdministrativeRegion
import lol.pbu.kaiju.region.AdministrativeRegionRepository
import lol.pbu.kaiju.region.CreateAdministrativeRegionRequest
import lol.pbu.kaiju.shared.Coordinates
import net.datafaker.Faker
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel

import java.util.UUID

class RegionBuilder {

    private final AdministrativeRegionRepository regionRepository
    private final GeometryFactory geometryFactory
    private final Faker faker
    private final KaijuDataBuilder dataBuilder

    private UUID id
    private String name
    private UUID parentRegionId
    private Geometry geom

    RegionBuilder(
            AdministrativeRegionRepository regionRepository = null,
            GeometryFactory geometryFactory = null,
            Faker faker = null,
            KaijuDataBuilder dataBuilder = null
    ) {
        this.regionRepository = regionRepository
        this.geometryFactory = geometryFactory ?: new GeometryFactory(new PrecisionModel(), 4326)
        this.faker = faker ?: new Faker()
        this.dataBuilder = dataBuilder
    }

    RegionBuilder withName(String name) {
        this.name = name
        return this
    }

    RegionBuilder withParent(UUID parentRegionId) {
        this.parentRegionId = parentRegionId
        return this
    }

    RegionBuilder withParent(AdministrativeRegion parent) {
        this.parentRegionId = parent?.id()
        return this
    }

    RegionBuilder withGeometry(Geometry geom) {
        if (geom != null && geom.getSRID() == 0) {
            geom.setSRID(4326)
        }
        this.geom = geom
        return this
    }

    RegionBuilder withId(UUID id) {
        this.id = id
        return this
    }

    AdministrativeRegion build() {
        String regionName = name ?: "Region ${faker.address().state()} ${UUID.randomUUID().toString().substring(0, 8)}"
        Geometry geometry = geom ?: defaultPolygon()
        return new AdministrativeRegion(id, regionName, parentRegionId, geometry)
    }

    AdministrativeRegion persist() {
        assert regionRepository != null : "Cannot persist region without an AdministrativeRegionRepository"
        AdministrativeRegion saved = regionRepository.save(build())
        dataBuilder?.trackRegion(saved.id())
        return saved
    }

    CreateAdministrativeRegionRequest asRequest() {
        AdministrativeRegion region = build()
        List<Coordinates> coordinates = region.geom().getCoordinates().collect { c ->
            new Coordinates(c.getX(), c.getY())
        }
        return new CreateAdministrativeRegionRequest(region.name(), region.parentRegionId(), coordinates)
    }

    private Geometry defaultPolygon() {
        Coordinate[] coords = [
                new Coordinate(-105.0, 39.0),
                new Coordinate(-104.0, 39.0),
                new Coordinate(-104.0, 40.0),
                new Coordinate(-105.0, 40.0),
                new Coordinate(-105.0, 39.0)
        ]
        return geometryFactory.createPolygon(coords)
    }
}
