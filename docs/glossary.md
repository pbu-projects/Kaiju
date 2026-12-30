# Kaiju Glossary

Plain-language definitions of domain words used in Kaiju's code and docs. For table columns and spatial SQL details, see [Tables, Spatial Data & Search](../database/README.md).

## People & Roles

- **User (`User`):** A local Kaiju account stored in the `users` table and linked to an external sign-in provider ([Authentik](https://goauthentik.io/)) by `issuer` (who signed the person in) and `subject` (their user ID there). Seeded or admin-created users get linked to these values on their first Authentik sign-in. See [Signing In and Volunteer Accounts](../src/docs/asciidoc/architecture/security-oauth.adoc).
- **System Role (`UserRole`):** A user's platform-wide role, which sets their base permissions: `STANDARD_USER`, `REGION_AGENT`, `REGION_DIRECTOR`, or `GLOBAL_ADMIN`.
- **Organization Role (`OrganizationUserRole`):** A user's role inside a specific organization: `LEAD_ORG_ADMIN` (primary owner who cannot be removed until transferred), `ORG_ADMIN` (leads the group), `ORG_MANAGER` (runs schedules, shifts, and rosters), `ORG_SPONSOR` (supports the group without admin or schedule rights), or `ORG_MEMBER` (helps with local tasks and check-in).
- **Region Role (`RegionUserRole`):** A regional helper's role inside an administrative region. Both `REGION_AGENT` and `REGION_DIRECTOR` can approve or reject projects with locations in their assigned region. `REGION_DIRECTOR` can also manage the region (members, locations and boundaries, and virtual projects without street addresses).
- **Project User Role (`ProjectUserRole`):** A project-level assignment; currently defines `PROJECT_SPONSOR`.
- **Persona:** A named test user (such as Victor Volunteer 1, Daniel County Director 1, Sarah Admin 1, or Jenny Niu) used in the test suite to model real-world roles, handoffs, and privacy boundaries. See [Testing Guidelines](../TESTING.md#4-community-hierarchies--paired-test-personas).

## Organizations & Places

- **Organization (`Organization`):** A charity, nonprofit, community group, or private `PERSONAL_WORKSPACE` (`OrganizationType`) that owns projects. Organizations can form parent-child trees (such as national umbrella, state chapter, and local branch) and track a `VerificationStatus` (`UNVERIFIED`, `PENDING_REVIEW`, `VERIFIED`, `SUSPENDED`, `REVOKED`).
- **Organization Endorsement (`OrganizationEndorsement`):** A trust record stored in `organization_endorsements` where a verified `PARTNER` organization reviews and approves, rejects, or revokes a sponsorship request from another organization.
- **Administrative Region (`AdministrativeRegion`):** A geographic area with a saved [PostGIS](https://postgis.net/) border shape ([PostGIS geography](https://postgis.net/workshops/postgis-intro/geography.html) `Polygon` or `MultiPolygon`, meaning a single closed outline or a group of outlines), organized in three levels: state/province (Level 1), county/district (Level 2), and city/local area (Level 3). Used to fence regional helpers and check where projects sit. Backend summary lookups navigate by country, level, and parent region using `subdivisionCode` (such as `CA-ON`, `FR-IDF`, `AU-NSW`, or `US-CO`). Frontends should display each country's local labels (for example, State/County/City in the US, Province/City in Canada, Région/Département/Commune in France, or State/Council/Suburb in Australia) and prefer city, suburb, postal code, or coordinate lookup over Level 2 pickers for volunteers.
- **Location (`Location`):** A physical street address saved as a single map [Point](https://postgis.net/workshops/postgis-intro/geography.html) (one latitude and longitude spot) with city, country code, optional state/province, postal code, time zone, and accessibility notes.
- **Boundary (`Boundary`):** A custom map shape ([Polygon](https://postgis.net/workshops/postgis-intro/geography.html), a closed outline) linked to a project through `project_boundaries` for wide area work (such as a county food drive or storm cleanup) with no single street address.

## Projects, Shifts & Sign-Ups

- **Project (`Project`):** A volunteer effort owned by an organization and optionally overseen by a managing administrative region. Projects use soft deletes (`deletedAt`, `deletedBy`), meaning they are marked as deleted instead of removed so history stays, and track a `ProjectStatus` (`DRAFT`, `PENDING`, `PENDING_UPDATE`, `ACTIVE`, `FLAGGED`, or `REJECTED`), an optional `rejectionReason`, and a `ModerationTier` (`TIER_1`, `TIER_2`, or `HQ`) with escalation timestamps (`escalationDeadlineAt`, `escalatedAt`) while waiting for review.
- **Project Type (`ProjectType`):** Sets how a project handles places and schedules (see [Project Discriminator](../database/Project_Discriminator.md)):
  - `STANDARD`: Scheduled tasks at exact locations using shifts and sign-ups.
  - `OPEN_DOOR`: Flexible drop-in or donation opportunities at exact locations without shifts.
  - `REGIONAL`: Area-wide work (such as home-based tasks or disaster waitlists) linked to `boundaries` instead of street addresses.
- **Project Contribution (`ProjectContribution`):** A way someone can help a project, defined by a `ContributionType` (`IN_PERSON`, `REMOTE`, `DONATION`, `GROUP_PROJECT`, `SKILL_BASED`, `EVENT_SUPPORT`) and an `AvailabilityUnit` (`SPOT`, `SLOT`, `ITEM`, `HOURS`, defaulting to `SPOT`).
- **Shift (`Shift`):** A scheduled block of volunteer time for a project, with start and end times, optional volunteer capacity, tags, and either a physical `Location` (`isVirtual = false`) or no location for remote work (`isVirtual = true`).
- **Shift Slot (`ShiftSlot`):** An optional sub-slot inside a shift with its own title, start and end time, capacity, and optional contribution type.
- **Shift Signup (`ShiftSignup`):** A spot reserved on a shift (or shift slot) by either a signed-in `User` or a guest (using guest name, guest email, and a management token hash, which is a stored scrambled code that lets a guest manage their own sign-up later), with group size and a `SignupStatus`: `REGISTERED`, `CANCELLED`, `ATTENDED`, or `NO_SHOW`. A registered user can later claim a guest sign-up onto their own account.
- **Tag (`Tag`):** A label attached to shifts for grouping them (filtering projects by tag is not supported yet).
