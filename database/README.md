# Tables, Spatial Data & Search

This folder has the PostgreSQL and PostGIS table setup, starter data, and import scripts for Volunteer Monster. It also explains how we store places, check areas, and run search.

## Places & Map Areas

### `locations` Table

Stores the exact spots where in-person volunteer work happens.

- **Points only**: Stores exact coordinates (`GEOGRAPHY(Point, 4326)`, [4326]), not map shapes.
- **Global addresses**: Uses [ISO 3166-1 alpha-2] country codes. `state_province` and `postal_code` can be left blank for countries that do not use them.
- **Time zones**: When coordinates are given, Kaiju looks up the time zone from `timezone_boundaries` and falls back to the provided time zone if no shape matches.
- **Reading**: [PostGIS Geography Type]

### `boundaries` & `administrative_regions` Tables

> [!WARNING]
> Keep `boundaries` out of normal radius searches so local lookups stay fast.

Stores map shapes for cities, counties, chapters, and wider service areas.

- **`administrative_regions`**: Defines areas (like a city or county, `Polygon` and `MultiPolygon`) and links them to regional helpers (`region_users`) and partner groups (`organization_regions`).
- **`boundaries`**: Stores project coverage polygons (`GEOGRAPHY(Polygon, 4326)`) used for wide service areas or reporting.
- **Reading**: [PostGIS ST_Intersects]

### `timezone_boundaries` Table

Stores US and US-territory time zone shapes (11 zones) so Kaiju can look up the local time zone from a location's coordinates.

## Projects & Groups

### `organizations` & `organization_users` Tables

Holds partner groups and the people in them (`ORG_ADMIN`, `ORG_MANAGER`, and `ORG_MEMBER`).

### `projects` Table

Holds the main details for a volunteer project, whether it happens at one address, across many spots, or online.

- Uses a `project_type` [discriminator] (`STANDARD`, `OPEN_DOOR`, `REGIONAL`) so we do not need separate tables for each kind of project.
- Uses soft deletes (`deleted_at`, `deleted_by`) so deleted projects are hidden from normal reads while keeping their history.
- **Reading**: [Single Table Inheritance Pattern]

### `project_locations` Join Table

Lets one project list many street addresses without copying the project details over and over.

- Connects a single project (like "Statewide Park Cleanup") to multiple spots in `locations`.

### `project_boundaries` Join Table

Connects a project to rows in `boundaries` when there is no single street address, like a county-wide food drive or storm cleanup.

## Shifts & Sign-Ups

### `shifts` & `shift_signups` Tables

Holds the dates, times, volunteer spots, and sign-ups for a project.

- **Remote work**: Uses `is_virtual` together with `location_id`. Virtual shifts have `is_virtual = TRUE`, `location_id IS NULL`, and an optional IANA `timezone` (defaulting to UTC when left blank); in-person shifts have `is_virtual = FALSE`, a `location_id`, and a null shift `timezone` (they use the venue's time zone).
- **Fast paging**: Indexed on `start_time` and `id` for keyset paging instead of `OFFSET`.
- **Reading**: [Why OFFSET is Bad (Keyset Pagination)]

### `tags` & `shift_tags` Tables

Adds labels to shifts (like `VIRTUAL/ONLINE` or `AT_HOME_DIY`) so volunteers can filter them easily.

## Users & Activity Logs

### `users` & `region_users` Tables

Holds app profiles and roles (`GLOBAL_ADMIN`, `REGION_DIRECTOR`, `REGION_AGENT`, `STANDARD_USER`), separate from the external sign-in provider. `region_users` tracks which regional helpers oversee which `administrative_regions`.

### Audit Log Tables

Three audit tables track changes so moderators and admins can see what happened and when:

- **`project_audit_logs`**: Records `CREATED`, `APPROVED`, `REJECTED`, and `EDITED` actions by `actor_id` (kept for soft-deleted projects).
- **`organization_audit_logs`**: Records `previous_status`, `new_status`, and `reason` by `actor_id`.
- **`administrative_region_audit_logs`**: Records `CREATE`, `UPDATE`, `DELETE`, and `BOUNDARY_INGEST` actions with `JSONB` metadata, and keeps rows even if the region is deleted.
- **Reading**: [Event Sourcing & Audit Logs]

## Points vs. Map Shapes

Spatial data is split into two parts so we can query it quickly:

1. **Exact Work Sites (`locations`)**:
   * Stores exact points (`GEOGRAPHY(Point, 4326)`) for street addresses where volunteers meet.
   * Radius searches only scan these lightweight points, without touching large map shapes.

2. **Regional Areas & Wide Campaigns (`administrative_regions` & `boundaries`)**:
   * Stores map shapes (`Polygon` and `MultiPolygon` on `administrative_regions`; `Polygon` on `boundaries`) for city/county areas and wide campaigns with no single street address.
   * Regional helpers only approve projects inside their area, and real borders are not simple circles. Storing real shapes lets PostGIS check if an address is inside an area and match it to the right city, county, and state.

### How Shape Checks Stay Fast

PostGIS uses a two-step [GiST](https://postgis.net/workshops/postgis-intro/indexing.html) index to check shapes quickly:

1. **Quick Box Check**: PostGIS checks a simple rectangle around each shape first, skipping most non-matching areas right away.
2. **Exact Border Check**: Only for shapes whose box overlaps the point does PostGIS run the exact border check (`ST_Covers` or `ST_Intersects`).

## How Search Works

Volunteer search is designed around three paths:

1. **Nearby Search (live)**: Finds in-person spots within a chosen distance using `ST_DWithin(locations.geom, :user_point, :radius_meters)`.
2. **Area Search (schema-ready)**: Matches wide campaigns that cover the volunteer's spot by joining `project_boundaries` to `boundaries` with `ST_Intersects(boundaries.geom, :user_point)`.
3. **Remote Search (schema-ready)**: Finds online, phone, or at-home shifts using `WHERE shifts.is_virtual = TRUE` (`location_id IS NULL`).

For more details, see [Places, City Borders, and Map Lookups](../src/docs/asciidoc/architecture/location-and-boundaries.adoc).

## Local Dev Data & Extra US Test Projects

When you start the local database with `docker compose -f database/compose.yml up -d --wait db` and run `./gradlew run`, Flyway applies all migrations in `database/init/` automatically. These include a small set of Colorado and international sample projects so tests run fast.

If you want thousands of US test projects for local browsing and demos, run this import script after Kaiju has started once (so the tables already exist):

```bash
python3 database/scripts/import_justserve_beta.py
```

- **No token needed**: The script pulls public US organizations, locations, projects, and shifts from `https://beta.justserve.org/graphql` into the running `volunteer_db` container.
- **Data stays saved**: The `pg_data` Docker volume keeps imported data across restarts. Only `docker compose -f database/compose.yml down -v` or removing the volume clears it.
- **Custom settings**: Set `DB_CONTAINER`, `DB_USERNAME`, or `DB_NAME` in your shell if your local setup uses different names from `volunteer_db`, `jimmy`, and `volunteer_monster`.

[4326]: https://epsg.io/4326

[PostGIS Geography Type]: https://postgis.net/workshops/postgis-intro/geography.html

[ISO 3166-1 alpha-2]: https://en.wikipedia.org/wiki/ISO_3166-1_alpha-2

[PostGIS ST_Intersects]: https://postgis.net/docs/ST_Intersects.html

[Single Table Inheritance Pattern]: https://martinfowler.com/eaaCatalog/singleTableInheritance.html

[Why OFFSET is Bad (Keyset Pagination)]: https://use-the-index-luke.com/no-offset

[discriminator]: Project_Discriminator.md

[Event Sourcing & Audit Logs]: https://microservices.io/patterns/data/event-sourcing.html
