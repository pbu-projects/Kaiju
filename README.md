# Kaiju

This is the backend service for Volunteer Monster. It helps connect volunteers with local projects.

## Project Status

> [!NOTE]
> **Work in Progress**: We are still building Kaiju. Use the Docker guide below to run the API locally with PostgreSQL and Authentik.

<details>
<summary><b>Run with Docker</b>: Start Kaiju, PostgreSQL (PostGIS), and Authentik with Docker Compose.</summary>
<dl>
<dd>

Save this as `compose.yml` in the Kaiju repo root (so `./database/authentik-blueprints.yaml` exists, or use [`database/compose.yml`](database/compose.yml) for the database and Authentik services alone) and run `docker compose up` to pull `ghcr.io/pbu-projects/kaiju:latest` and start the services. If pulling from the registry does not work, you can download `kaiju-docker-native-linux-amd64-<tag>.tar.gz` from a GitHub Release and run `docker load -i kaiju-docker-native-linux-amd64-<tag>.tar.gz`, or build the image locally with `./gradlew dockerBuildNative -x internalStartTestResourcesService -x verifyAuthentikAvailable`. Then run `docker tag kaiju:latest ghcr.io/pbu-projects/kaiju:latest` (or change `image:` in `compose.yml` to `kaiju:latest`):

```yaml
services:
  db:
    image: postgis/postgis:15-3.5
    environment:
      POSTGRES_USER: kaiju
      POSTGRES_PASSWORD: changeme
      POSTGRES_DB: volunteer_monster
    ports:
      - "5432:5432"
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -h 127.0.0.1 -d volunteer_monster -U kaiju"]
      interval: 10s
      timeout: 5s
      retries: 5

  authentik-db:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: authentik
      POSTGRES_USER: authentik
      POSTGRES_PASSWORD: changeme
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -h 127.0.0.1 -d authentik -U authentik"]
      interval: 10s
      timeout: 5s
      retries: 5

  authentik-redis:
    image: redis:alpine
    healthcheck:
      test: ["CMD-SHELL", "redis-cli ping | grep PONG"]
      interval: 10s
      timeout: 3s
      retries: 5

  authentik-server:
    image: ghcr.io/goauthentik/server:2025.6
    command: server
    environment:
      AUTHENTIK_REDIS__HOST: authentik-redis
      AUTHENTIK_POSTGRESQL__HOST: authentik-db
      AUTHENTIK_POSTGRESQL__NAME: authentik
      AUTHENTIK_POSTGRESQL__USER: authentik
      AUTHENTIK_POSTGRESQL__PASSWORD: changeme
      AUTHENTIK_SECRET_KEY: kaiju-test-authentik-secret-key-32chars
      AUTHENTIK_BOOTSTRAP__BLUEPRINT_FILES: /blueprints/kaiju-test-personas.yaml
    ports:
      - "9000:9000"
    volumes:
      - ./database/authentik-blueprints.yaml:/blueprints/kaiju-test-personas.yaml:ro,z
    healthcheck:
      test: ["CMD", "/ak-root/.venv/bin/python3", "-c", "import urllib.request; urllib.request.urlopen('http://localhost:9000/application/o/kaiju/.well-known/openid-configuration')"]
      interval: 10s
      timeout: 5s
      retries: 18
      start_period: 30s
    depends_on:
      authentik-db:
        condition: service_healthy
      authentik-redis:
        condition: service_healthy

  authentik-worker:
    image: ghcr.io/goauthentik/server:2025.6
    command: worker
    environment:
      AUTHENTIK_REDIS__HOST: authentik-redis
      AUTHENTIK_POSTGRESQL__HOST: authentik-db
      AUTHENTIK_POSTGRESQL__NAME: authentik
      AUTHENTIK_POSTGRESQL__USER: authentik
      AUTHENTIK_POSTGRESQL__PASSWORD: changeme
      AUTHENTIK_SECRET_KEY: kaiju-test-authentik-secret-key-32chars
      AUTHENTIK_BOOTSTRAP__BLUEPRINT_FILES: /blueprints/kaiju-test-personas.yaml
    volumes:
      - ./database/authentik-blueprints.yaml:/blueprints/kaiju-test-personas.yaml:ro,z
    depends_on:
      authentik-db:
        condition: service_healthy
      authentik-redis:
        condition: service_healthy

  kaiju:
    image: ghcr.io/pbu-projects/kaiju:latest
    environment:
      DATASOURCES_DEFAULT_URL: jdbc:postgresql://db:5432/volunteer_monster
      DB_USERNAME: kaiju
      DB_PASSWORD: changeme
      OAUTH_ISSUER: http://authentik-server:9000/application/o/kaiju/
      MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER: http://localhost:9000/application/o/kaiju/
      OAUTH_CLIENT_ID: kaiju-client
      OAUTH_CLIENT_SECRET: kaiju-secret
      OAUTH_API_AUDIENCE: kaiju-client
      KAIJU_ALLOW_IDP_ELEVATED_ROLES: "false"
      KAIJU_SECURITY_COOKIE_SECURE: "false"
    ports:
      - "8080:8080"
    depends_on:
      db:
        condition: service_healthy
      authentik-server:
        condition: service_healthy
      authentik-worker:
        condition: service_started
```

### Connecting a Frontend

1. **API Base URL & Cookies**: Point your frontend at `http://localhost:8080`. Kaiju runs Flyway migrations automatically on startup. Session cookies default to `KAIJU_SECURITY_COOKIE_SECURE=true` (HTTPS only, so set `"false"` for local plain-HTTP Docker Compose) and `KAIJU_SECURITY_COOKIE_SAME_SITE=Lax` (`Lax` or `Strict`; use exact title-case `Lax` or `Strict`, and invalid values silently drop the `SameSite` attribute from cookies). If a browser frontend on another port (such as `http://localhost:3000`) sends cookies directly to Kaiju, turn on all of: `MICRONAUT_SERVER_CORS_ENABLED=true`, matching [CORS](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/CORS) `allowed-origins`, `allow-credentials: true`, `credentials: "include"` on browser requests, and `KAIJU_SECURITY_CSRF_TRUSTED_ORIGINS=http://localhost:3000`.
2. **Sign-In ([OpenID Connect (OIDC)](https://openid.net/developers/how-connect-works/))**: Point your server-side OIDC client (such as Next.js) at `http://localhost:9000/application/o/kaiju/` with client ID `kaiju-client` and client secret `kaiju-secret` (loaded from [`database/authentik-blueprints.yaml`](database/authentik-blueprints.yaml)). Set `OAUTH_API_AUDIENCE` when API Bearer tokens use a separate audience from `OAUTH_CLIENT_ID`, and keep `KAIJU_ALLOW_IDP_ELEVATED_ROLES` set to `false` in production so new accounts start as `STANDARD_USER`.
3. **Callback URLs & Admin**: The blueprint allows `http://localhost:<port>/oauth/callback/authentik`. To add callback URLs or manage users, sign in to Authentik at `http://localhost:9000/if/admin/` with `sarah.admin1@kaiju.local` / `KaijuCommunity2026!`.
4. **Server-to-Server Guest Management & Rate Limits**: Send guest signup management tokens in the `X-Signup-Management-Token` header or `POST /signups/manage` JSON body instead of `?token=` query strings. When proxying traffic from a frontend server like Next.js, enable `KAIJU_SIGNUP_RATE_LIMIT_TRUST_FORWARDED_HEADERS=true` and set `KAIJU_SIGNUP_RATE_LIMIT_TRUSTED_PROXY_COUNT`. See the [proxy rate limiting and guest token guide](src/docs/asciidoc/architecture/security-oauth.adoc) for details.

</dd>
</dl>
</details>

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
- **Sign-In & Security**: [Micronaut Security](https://micronaut-projects.github.io/micronaut-security/latest/guide/index.html) login tokens with [Authentik](https://goauthentik.io/).
- **Data & Checks**: Java 25 Records with [Micronaut Serialization](https://micronaut-projects.github.io/micronaut-serialization/latest/guide/) and [Jakarta Validation](https://micronaut-projects.github.io/micronaut-validation/latest/guide/).
- **Build Tools**: Gradle with [Micronaut AOT](https://micronaut-projects.github.io/micronaut-aot/latest/guide/) and [GraalVM](https://graalvm.github.io/native-build-tools/latest/gradle-plugin.html).
- **Want to Help?** See [Contributing](./CONTRIBUTING.md).
