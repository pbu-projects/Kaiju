# Kaiju

This is the backend service for Volunteer Monster. It helps connect volunteers with local projects.

## Project Status

> [!NOTE]
> **Work in Progress**: We are still building Kaiju. We will add setup and run guides here as things settle down.

## Web Prototype

The responsive React and Next.js website lives in [`web/`](web/README.md). It includes the JustServe home, opportunity discovery, project details, saved opportunities, and a complete preview signup and cancellation flow. See its README for Node.js setup, production commands, asset sources, and browser checks.

The website currently uses sample data and browser-local preview state. Live Kaiju authentication, availability, and booking integration are described in the [frontend implementation plan](web/docs/first-flow-plan.adoc).

## Why Volunteer Monster?

Nonprofits should not have to pick between old, slow tools and software that costs too much. Kaiju is built to help real people get things done:

<details>
<summary><b>Find Help Nearby</b>: Volunteers can find projects right in their neighborhood without guessing zip codes.</summary>
<dl>
<dd>

We use [PostGIS](https://postgis.net/) for map math, along with [Micronaut](https://micronaut.io/) and [GraalVM](https://www.graalvm.org/latest/reference-manual/native-image/) for speed. Both tools work great together, so we do not have to build map search from scratch.

</dd>
</dl>
</details>

<details>
<summary><b>Save Money</b>: Small server needs keep hosting bills very low.</summary>
<dl>
<dd>

Many servers waste memory even when no one is using them. By building the app ahead of time with [Micronaut AOT](https://micronaut-projects.github.io/micronaut-aot/latest/guide/) and [GraalVM](https://www.graalvm.org/latest/reference-manual/native-image/), Kaiju starts fast and uses very little memory. Nonprofits can run it on cheap hosting plans and spend their money on their mission instead.

</dd>
</dl>
</details>

<details>
<summary><b>Safe & Trusted</b>: Clear checks, review steps, and activity logs help keep everyone safe.</summary>
<dl>
<dd>

Staying safe should not mean lots of paperwork. Trusted groups can post projects right away. New projects go to local helpers who know the area before they show up on the site. Important changes, like approving volunteers or changing roles, are saved in a log. Volunteer sign-up details are also kept private.

</dd>
</dl>
</details>

<details>
<summary><b>Fast & Steady</b>: Quick answers even when lots of people sign up at once.</summary>
<dl>
<dd>

When a big event or storm brings thousands of volunteers to the site at the same time, the app keeps working smoothly. With [Java 25](https://openjdk.org/projects/jdk/25/), [Generational ZGC](https://openjdk.org/jeps/439), and [PostgreSQL](https://www.postgresql.org/), searching and signing up stay fast without freezing or crashing.

</dd>
</dl>
</details>

## Code Quality & Tools

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=PeanutButter-Unicorn_kaiju&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=PeanutButter-Unicorn_kaiju)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=PeanutButter-Unicorn_kaiju&metric=security_rating)](https://sonarcloud.io/summary/new_code?id=PeanutButter-Unicorn_kaiju)
[![Maintainability Rating](https://sonarcloud.io/api/project_badges/measure?project=PeanutButter-Unicorn_kaiju&metric=sqale_rating)](https://sonarcloud.io/summary/new_code?id=PeanutButter-Unicorn_kaiju)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=PeanutButter-Unicorn_kaiju&metric=coverage)](https://sonarcloud.io/summary/new_code?id=PeanutButter-Unicorn_kaiju)

- **App Framework**: [Micronaut 5](https://micronaut.io/) (Java 25)
- **Testing**: [Spock](https://spockframework.org/) and [Testcontainers](https://testcontainers.com/) with real PostgreSQL and PostGIS databases. See [Testing Guidelines](./TESTING.md).
- **Database**: PostgreSQL and PostGIS using [Flyway](https://documentation.red-gate.com/fd) and [HikariCP](https://micronaut-projects.github.io/micronaut-sql/latest/guide/index.html#jdbc). See [Tables, Spatial Data & Search](./database/README.md) and [Platform Architecture Guide](./src/docs/asciidoc/architecture.adoc).
- **Sign-In & Security**: [Micronaut Security](https://micronaut-projects.github.io/micronaut-security/latest/guide/index.html) login tokens with [authentik](https://goauthentik.io/).
- **Data & Checks**: Java 25 Records with [Micronaut Serialization](https://micronaut-projects.github.io/micronaut-serialization/latest/guide/) and [Jakarta Validation](https://micronaut-projects.github.io/micronaut-validation/latest/guide/).
- **Build Tools**: Gradle with [Micronaut AOT](https://micronaut-projects.github.io/micronaut-aot/latest/guide/) and [GraalVM](https://graalvm.github.io/native-build-tools/latest/gradle-plugin.html).
- **Want to Help?** See [Contributing](./CONTRIBUTING.md).

<details>
<summary><b>Watch Our Tests Run</b>: See Spock and Testcontainers start a real database and run security tests in about a minute.</summary>
<dl>
<dd>

![Live terminal recording of Spock and Testcontainers running auth tests](./testing-call.gif)

#### Why This Matters

* **Real Database Tests**: We test against a real database, not fake ones. One Gradle command starts a real [PostgreSQL](https://www.postgresql.org/) and [PostGIS](https://postgis.net/) database with [Testcontainers](https://testcontainers.com/).
* **Auto Database Setup**: [Flyway](https://documentation.red-gate.com/fd) sets up all tables, map indexes, sample users, and time zones on its own.
* **Thorough Checks**: The tests check who is allowed to view or change data across regions, groups, and map areas.
* **Done in About a Minute**: The video is sped up a little, but the timer in the terminal shows the whole run takes about a minute from start to finish.
* **One Easy Command**: You do not need to set up a database by hand, and nothing is left behind when the tests finish.

</dd>
</dl>
</details>
