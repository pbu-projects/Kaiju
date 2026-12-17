package lol.pbu.kaiju.location

import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Point
import spock.lang.Specification

class LocationSpec extends Specification {

    private final GeometryFactory geometryFactory = new GeometryFactory()

    private Point createPoint(double lon = -104.9903, double lat = 39.7392) {
        return geometryFactory.createPoint(new Coordinate(lon, lat))
    }

    def "positive testing | constructor without timezone defaults to null"() {
        given: "location parameters"
        def id = UUID.randomUUID()
        def point = createPoint()

        when: "creating a location using the eight parameter constructor"
        def location = new Location(id, "Community Center", "123 Main St", "Denver", "CO", "80202", "US", point)

        then: "all fields are populated and timezone is null"
        verifyAll(location) {
            it.id() == id
            name() == "Community Center"
            addressLine() == "123 Main St"
            city() == "Denver"
            stateProvince() == "CO"
            postalCode() == "80202"
            countryCode() == "US"
            geom() == point
            timezone() == null
        }
    }

    def "positive testing | constructor with timezone stores given value"() {
        given: "location parameters with timezone"
        def id = UUID.randomUUID()
        def point = createPoint()

        when: "creating a location with all nine parameters"
        def location = new Location(id, "Community Center", "123 Main St", "Denver", "CO", "80202", "US", point, "America/Denver")

        then: "timezone is properly set"
        location.timezone() == "America/Denver"
    }

    def "positive testing | withId creates a new copy with the updated identifier"() {
        given: "an existing location"
        def originalId = UUID.randomUUID()
        def newId = UUID.randomUUID()
        def point = createPoint()
        def location = new Location(originalId, "Food Hub", "456 Market St", "Denver", "CO", "80202", "US", point, "America/Denver")

        when: "calling withId with a new identifier"
        def updated = location.withId(newId)

        then: "the new location has the new id while preserving all other properties"
        verifyAll(updated) {
            id() == newId
            name() == "Food Hub"
            addressLine() == "456 Market St"
            city() == "Denver"
            stateProvince() == "CO"
            postalCode() == "80202"
            countryCode() == "US"
            geom() == point
            timezone() == "America/Denver"
        }
    }

    def "positive testing | withTimezone creates a new copy with the updated timezone"() {
        given: "an existing location"
        def id = UUID.randomUUID()
        def point = createPoint()
        def location = new Location(id, "Food Hub", "456 Market St", "Denver", "CO", "80202", "US", point, null)

        when: "calling withTimezone with America/Denver"
        def updated = location.withTimezone("America/Denver")

        then: "the new location has the updated timezone while keeping everything else identical"
        verifyAll(updated) {
            it.id() == id
            name() == "Food Hub"
            addressLine() == "456 Market St"
            city() == "Denver"
            stateProvince() == "CO"
            postalCode() == "80202"
            countryCode() == "US"
            geom() == point
            timezone() == "America/Denver"
            accessibilityNotes() == null
        }
    }

    def "positive testing | forCreation and withUpdatedDetails normalize and preserve accessibilityNotes"() {
        given: "a location created with padded accessibility notes"
        def point = createPoint()
        def created = Location.forCreation(
                "Accessible Hub",
                "789 Broadway",
                "Denver",
                "CO",
                "80203",
                "US",
                point,
                "America/Denver",
                "  Step-free ramp at east entrance  "
        ).withId(UUID.randomUUID())

        when: "creating with the eight-parameter forCreation overload and updating with eight-parameter withUpdatedDetails"
        def eightArgCreated = Location.forCreation(
                "Basic Hub",
                "100 Main St",
                "Denver",
                "CO",
                "80202",
                "US",
                point,
                "America/Denver"
        )
        def preserved = created.withUpdatedDetails(
                "Accessible Hub Updated",
                "789 Broadway",
                "Denver",
                "CO",
                "80203",
                "US",
                point,
                "America/Denver"
        )

        and: "updating details with blank accessibility notes"
        def cleared = created.withUpdatedDetails(
                "Accessible Hub",
                "789 Broadway",
                "Denver",
                "CO",
                "80203",
                "US",
                point,
                "America/Denver",
                "   "
        )

        then: "created notes are trimmed, eight-arg overloads default to null or preserve existing notes, and blank update clears notes"
        verifyAll {
            created.accessibilityNotes() == "Step-free ramp at east entrance"
            eightArgCreated.accessibilityNotes() == null
            preserved.name() == "Accessible Hub Updated"
            preserved.accessibilityNotes() == "Step-free ramp at east entrance"
            cleared.accessibilityNotes() == null
        }
    }
}
