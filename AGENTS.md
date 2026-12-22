# Kaiju Contributor & Agent Index

Kaiju is the backend service for Volunteer Monster, built with [Java 25](https://openjdk.org/projects/jdk/25/), [Micronaut 5](https://micronaut.io/), [PostgreSQL](https://www.postgresql.org/) with [PostGIS](https://postgis.net/), and [Authentik](https://goauthentik.io/). It connects volunteers with local projects and checks area boundaries.

## Key Docs

- **Run Locally:** [README.md](README.md) (Docker Compose setup and frontend connection details).
- **Testing:** [TESTING.md](TESTING.md) (run `./gradlew test` with Docker and Authentik); see [the Markdown check workflow](.github/workflows/links.yml) for `./gradlew validateMarkdown`.
- **Style Rules:** [STYLEGUIDE.md](STYLEGUIDE.md) and [CONTRIBUTING.md](CONTRIBUTING.md).
- **Architecture & Database:** [Architecture Guide](src/docs/asciidoc/architecture.adoc) and [Tables, Spatial Data & Search](database/README.md).
- **Domain Words & Decisions:** [Glossary](docs/glossary.md) and [Architecture Decision Records](docs/adr/README.md).

## Search Before Writing

Before writing new code, search the codebase first so you do not duplicate existing work. Prefer solutions in this order:

1. Standard Java ([JDK](https://docs.oracle.com/en/java/javase/25/)) APIs.
2. Libraries already declared in [build.gradle.kts](build.gradle.kts) (do not add a second library for the same job).
3. Existing helpers or services in the codebase (extend carefully if it almost fits).
4. A new helper, only when nothing above works.

## Package Rules

- Group features by what they do (`project`, `location`, `shift`, `tag`, `signup`, `organization`, `region`, `boundary`, `moderation`, `user`, `audit`, `notification`, `plan`, `savedproject`, `security`), place small cross-feature helpers in `shared`, and keep framework wiring in `config`, `converter`, and `serde`.
- Follow the full package layout, [package-private](https://docs.oracle.com/javase/tutorial/java/javaOO/accesscontrol.html) visibility (visible only inside its own package), and `package-info.java` rules in [STYLEGUIDE.md](STYLEGUIDE.md#1-naming-conventions) and [ADR 0002](docs/adr/0002-restructure-existing-packages-by-feature.md).
