package lol.pbu.kaiju.model

import lol.pbu.kaiju.domain.Location
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import spock.lang.Specification
import spock.lang.Unroll

class VenueScheduleViewSpec extends Specification {

    @Unroll
    def "VenueScheduleView.from handles #caseLabel cleanly"(String caseLabel, def geom) {
        given: "a location with #caseLabel and null timezone"
        UUID locId = UUID.randomUUID()
        Location location = new Location(
                locId,
                "Fallback Venue",
                "10 Downing St",
                "London",
                null,
                "SW1A 2AA",
                "GB",
                geom,
                null,
                null
        )

        when: "building a VenueScheduleView with null shifts"
        VenueScheduleView view = VenueScheduleView.from(location, null)

        then: "coordinates and timezone are null and shifts defaults to empty list"
        verifyAll(view) {
            id() == locId
            name() == "Fallback Venue"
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
