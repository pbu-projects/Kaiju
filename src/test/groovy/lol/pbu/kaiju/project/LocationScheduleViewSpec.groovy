package lol.pbu.kaiju.project

import lol.pbu.kaiju.location.Location
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Specification
import spock.lang.Unroll

class LocationScheduleViewSpec extends Specification {

    @Unroll
    def "LocationScheduleView.from handles #caseLabel cleanly"(String caseLabel, def geom) {
        given: "a location with #caseLabel and null timezone"
        UUID locId = UUID.randomUUID()
        Location location = new Location(
                locId,
                "Fallback Location",
                "10 Downing St",
                "London",
                null,
                "SW1A 2AA",
                "GB",
                geom,
                null,
                null
        )

        when: "building a LocationScheduleView with null shifts"
        LocationScheduleView view = LocationScheduleView.from(location, null)

        then: "coordinates and timezone are null and shifts defaults to empty list"
        verifyAll(view) {
            id() == locId
            name() == "Fallback Location"
            coordinates() == null
            timezone() == null
            accessibilityNotes() == null
            shifts() != null
            shifts().isEmpty()
        }

        where:
        caseLabel         | geom
        "null geometry"   | null
        "empty JTS Point" | new GeometryFactory(new PrecisionModel(), 4326).createPoint((Coordinate) null)
    }
}
