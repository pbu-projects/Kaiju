# JustServe web prototype

React, Next.js and TypeScript prototype for the first volunteer journey: home → discovery → project details → guest signup → confirmation → cancellation. Desktop and mobile web share the same components.

## Run

Use Node.js 24 (also recorded in `.nvmrc`); the locked development dependencies require Node.js 22.12 or newer. Run these commands from the repository root:

```sh
cd web
npm ci
npm run dev -- --hostname 0.0.0.0
```

The website runs on port 3000. All photos, portraits, the generated yardwork banner, the JustServe logo, and the favicon are included in `public/`. No Kaiju database, identity provider, API keys, or environment file is needed for this prototype.

For a production-mode Node.js server, run `npm run build` followed by `npm run start -- --hostname 0.0.0.0`. The app uses server rendering and Next.js image optimization; deploy it with a Next.js-compatible Node.js runtime. Copying only `public/` to a static host does not run the website.

## Verify

From `web/`:

```sh
npm run build
npm run typecheck
npm run test:e2e
```

For the shared local/CI frontend command, run `bash scripts/check.sh web` from
the repository root. It runs type checking, a production build and the browser
suite on an isolated test port. See [PR batching and verification](../PR_WORKFLOW.md)
for documentation/backend modes, remaining coverage work and the explicit-request
policy for creating or updating PRs.

Playwright uses an installed `/usr/bin/chromium` when available. Otherwise run `npx playwright install chromium` first, or set `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH`. The test runner starts the production server on port 3000.

Use `PLAYWRIGHT_PORT=3001 npm run test:e2e` to test a separate production build while another preview is using port 3000. CI installs Chromium and runs the production build, type checks, and full browser suite. The full accessibility audit remains enabled; orange actions use large bold white labels as described below.

## Scope and integration

This is a **sample-data prototype**, not a live JustServe client. It never writes to Kaiju, sends email, authenticates users, or reserves real places. Saved opportunities and preview commitments live in this browser’s local storage; entered names and email addresses are not persisted. This browser-local behavior is not a production booking or cancellation security mechanism.

The header's Sign in entry opens a preview placeholder. Real authentication remains pending the Kaiju/OIDC integration.

Public navigation includes Home, Discover, Find Volunteers and Get Inspired. Saved and My Plans render only when `Header` receives a server-verified `user` (`id` and `displayName`); the root layout currently passes `null`, so all visitors remain anonymous. Browser-local saved items and guest commitments do not establish authentication. The authenticated header uses an account entry instead of Sign in. This is navigation visibility, not an authorization boundary: the existing guest plan and saved-item routes remain reachable directly until real session and access rules are integrated.

`/find-volunteers` introduces the organizer experience, explains how to prepare a project and invites organizers to create their first project. At the user's direction, its actions lead to the existing in-app `/sign-in?intent=organize` placeholder with organizer-specific copy and a return link. They do not create or publish a project. `/get-inspired` offers three original practical guides at `/get-inspired/[slug]`, with next steps into discovery or organizer onboarding; these are editorial guides, not claims about actual volunteer outcomes. Both landing pages and the guides render without JavaScript and reuse the bundled illustrative photos.

On mobile, the header shows a hamburger to the left of the JustServe logo and a text-only “Sign in” link on the right. The hamburger opens the main navigation in a dropdown, replacing the bottom navigation. It closes after choosing a link, pressing Escape, clicking outside the header, or moving focus away.

The expanded navigation switches to the hamburger layout at 1100px and below to leave room for all authenticated links on tablet widths.

The sample calendar is fixed to December 2–6, 2026. Location search currently offers Salt Lake City, Provo, and Denver as explicit sample locations. Images are illustrative, and organization names and opportunities are fictional. The prototype is marked `noindex`.

The filters panel begins with a Date dropdown: Any time, Today, This weekend, Date Range and Custom Date. The advanced choices reveal native calendar inputs and an Apply dates action. Ranges include both boundary dates and match occurrence start dates in each venue’s timezone; reversed ranges are rejected. Applied selections survive reloads through `date=range&startDate=YYYY-MM-DD&endDate=YYYY-MM-DD` or `date=custom&customDate=YYYY-MM-DD`. Removing the date chip clears its related parameters without clearing other filters. Existing `date=today` and `date=weekend` links remain supported.

### Projects with multiple locations

Open [Good food, close to home](http://localhost:3000/projects/neighborhood-pantry/good-food-close-to-home) to try three pantry locations. Downtown Pantry and Westside Pantry have three times each; Sugar House Pantry has six. The details page offers a “Choose a location” selector, then shows only that location’s times, address and availability. One downtown time is full so that state can also be explored. Single-location projects keep the simpler time-only layout.

Locations with more than three times initially show three cards and a centered “More times” link above “Sign me up!”. Expanding shows three full cards and half of the fourth in a scrollable area. A later time stays visible after reload or a direct selected-time link. Changing venues resets the initial list for the new location. “Sign me up!” opens signup for the selected venue and time.

The location control shows a pin, venue name and full address both when closed and for each dropdown option. Multi-location projects omit a duplicate address below the control; single-location projects retain their static “Location” summary. The popup supports arrow keys, Home/End, typeahead, Enter/Space selection, Escape dismissal and Tab navigation. It is positioned outside the booking card’s scroll container so its options remain accessible in short viewports.

`Project.locations` contains named venues, each with its own address, coordinates, accessibility, timezone and nonempty `occurrences` list. Project and occurrence IDs remain stable; existing saved plans still resolve their venue without a storage migration. Location and time selections are shareable as `?locationId=...&shiftId=...` and carry through signup, confirmation and My plans. Legacy links with only `shiftId` still work. Mismatched location/time pairs are rejected.

Discovery filters each venue and its schedule together before choosing a matching venue for the project card. Searching for “Sugar House” opens the example at Sugar House Pantry. Capacity and cancellation are tracked per occurrence, so booking one venue does not reduce availability at another.

This increment adds the volunteer experience and frontend data model. The organizer authoring screens remain a later workstream. Kaiju already accepts project locations and a `locationId` for each physical shift; a live adapter must group those shifts under their venues and supply the remaining public schedule fields described in the implementation plan.

See [the first flow implementation plan](docs/first-flow-plan.adoc) for requirements, acceptance criteria, existing API mappings, proposed backend capabilities, and unresolved product decisions. Fixture IDs are local slugs and must never be sent to the real UUID-based Kaiju API.

Public pages render HTML on the server. Preview state is isolated in `src/components/preview-state.tsx`; project data and formatting live in `src/lib/projects.ts`. Replacing fixtures with a live adapter requires the contract decisions in the plan, not simply changing a URL.

## Design references and assets

The layout borrows Mavely’s top navigation, modular discovery cards, category shortcuts and saved-item interactions. Branding uses JustServe’s official, unmodified wordmark and favicon, with the orange (`#EF5E39`), blue (`#0081A0`) and dark blue (`#002838`) found in JustServe’s live styles. Orange actions use white labels at the user's direction, and light surfaces use blue and orange tints.

The homepage uses a full-width community photo from the top edge of the page, with a transparent overlaid masthead, white navigation, layered dark gradients and a floating search panel. Other routes use the standard header. The gradient and photograph adapt to desktop and mobile layouts.

The bottom homepage invitation banner uses its own service photo on its right half, with a CSS mask softening the left edge into the blue background. On phones, the photo sits below the copy and fades at its top edge.

The white/orange label pairing has a 3.32:1 contrast ratio. Orange actions use 19px bold labels, meeting the WCAG AA large-text threshold of 3:1 while preserving the requested brand orange and white text. Hover keeps that same orange instead of lightening it below the threshold. Search actions span their own row on mobile to accommodate the larger labels. The full accessibility audit remains enabled.

The canonical Nick Fewings Unsplash photo-credit page currently redirects automated clients to an HTTP 401 challenge. `.lycheeignore` exempts only that exact page; its original photo CDN URL remains independently checked and the attribution is retained.

Official branding sources:

- https://www.justserve.org/
- https://justserve-static-assets-shared-prod.justserve.org/static/images/justserve-logo.svg
- https://justserve-static-assets-shared-prod.justserve.org/static/images/favicon.ico

Layout references:

- https://www.joinmavely.com/blog/mavely-desktop-dashboard/
- https://www.joinmavely.com/platform/

Illustrative photography is downloaded from these Unsplash sources:

- `community.jpg`: https://images.unsplash.com/photo-1559027615-cd4628902d4a
- `hero-community.jpg`: a higher-resolution version of the same community photo for the full-width banner.
- `garden.jpg`: https://images.unsplash.com/photo-1416879595882-3373a0480b5b
- `food.jpg`: https://images.unsplash.com/photo-1593113598332-cd288d649433
- `pantry-produce.jpg` (Good food, close to home): [Nick Fewings on Unsplash](https://unsplash.com/photos/a-couple-of-boxes-filled-with-different-types-of-vegetables-yrf7EwzaSDU), downloaded from https://images.unsplash.com/photo-1635450370155-d6a650322fa5 under the Unsplash License.
- `nature.jpg`: https://images.unsplash.com/photo-1472396961693-142e6e269027

The invitation banner’s [`service-yardwork.png`](public/images/service-yardwork.png) is a generated lifestyle image of fictional neighbors enjoying yardwork together, created for this prototype. The complete image is included in the repository.

Organizer avatars and the small volunteer portrait group use locally stored sample profile photos. They are illustrative images for the fictional preview organizations, not real organizer identities. Exact source URLs are recorded in [organizer-photo-sources.json](docs/organizer-photo-sources.json).

DM Sans is loaded from Google Fonts with a system-font fallback. Replace or self-host the approved production fonts and photography before release.
