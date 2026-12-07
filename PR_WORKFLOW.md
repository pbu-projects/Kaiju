# PR batching and verification

## Choose the batch first

Site edits stay local until the user explicitly asks for a PR. A new page,
complete feature, substantial redesign, or integration is a useful point to
offer a PR after the work is reviewable. Small copy and visual changes accumulate
without repeated PR questions. An unanswered offer does not authorize publishing.

Keep the next batch on an unpublished branch. Pushing to a branch with an open
PR changes that PR, so updates to an existing PR also require a request covering
the batch. Once authorized, necessary corrections to that batch's CI failures
can continue without asking again. Later unrelated edits require a new request.
Creating a PR does not authorize merging it.

## Run the same checks locally

Run commands from the repository root:

| Command | Checks | Prerequisites |
| --- | --- | --- |
| `bash scripts/check.sh web` | TypeScript, production build, browser journeys and accessibility | Node 24, `npm ci` in `web/`, Playwright Chromium or installed Chromium |
| `bash scripts/check.sh markdown` | Markdown structure, relative paths and anchors | JDK 25 and the Gradle wrapper |
| `bash scripts/check.sh links` | External Markdown links using the existing ignore list | Lychee CLI |
| `bash scripts/check.sh docs` | Both documentation checks | JDK 25 and Lychee CLI |
| `bash scripts/check.sh backend` | Backend tests and JaCoCo report | JDK 25, Docker, PostgreSQL/PostGIS test resources and Authentik as described in [TESTING.md](TESTING.md) |
| `bash scripts/check.sh all` | All the above | All prerequisites |

The script stops and returns a failing exit code when a check fails or a required
tool is missing. It never installs tools, publishes code, creates PRs, changes
branch protections, or relaxes checks. Web tests start a separate production
server on port 3001 by default; override `PLAYWRIGHT_PORT` if needed. A production
build replaces `web/.next`, so restart a running preview after rebuilding it.

Local link validation includes tracked and new non-ignored project Markdown.
It excludes installed dependencies and ignored build output, matching source
documentation in a clean CI checkout.

The web Actions workflow calls the same web command. The documentation workflow
uses the same Markdown command and the pinned Lychee action to supply the link
checker. Backend CI retains its existing Java, container and Sonar setup.

## Inspect the latest published commit

After an authorized push:

1. Read the PR's latest head SHA and wait for its checks.
2. Inspect Web Prototype, Markdown and Links, backend CI, and Sonar's final result
   where applicable. Read check runs as well as commit statuses. A backend build
   can finish successfully before Sonar completes or fails.
3. Read failure logs, distinguish code defects from infrastructure problems, fix
   the cause, and rerun. Each new push requires checking the new SHA again.
4. Keep failures and unavailable results visible. Do not disable audits, broadly
   whitelist HTTP errors, or lower quality targets to get green checks.
5. Complete the PR template with the verified SHA, check links, results, coverage,
   and remaining blockers. Only mark the authorized batch ready when required
   checks pass; keep it as a draft if requested or blocked. Human review and merge
   remain separate actions.

These steps apply during an active coding task. Background monitoring needs a
separately requested automation; this file does not create one.

## Coverage and enforcement follow-up

The agreed target is at least 80% coverage on new code and zero new code smells.
Coverage measures code executed by tests, not the percentage of tests that pass.
Tests must still verify useful behavior and failures.

The current frontend has browser tests but no React coverage report. JaCoCo covers
the Java backend. Before claiming the frontend meets the coverage target:

1. Add frontend coverage instrumentation and an LCOV report for the actual React
   sources, including an honest account of uncovered files.
2. Configure Sonar to analyze `web/` and import that report alongside Java coverage.
3. Have the Sonar administrator verify the new-code definition and enforce the
   agreed coverage and code-smell thresholds in the project's quality gate.
4. Verify the final gate result on a real PR, not only scanner submission success.

A repository administrator must also verify that required GitHub checks include
the applicable web, documentation, backend and Sonar results. If checks are made
conditional by changed paths, preserve an always-reporting required gate so a
frontend-only or documentation-only PR is not stuck awaiting a skipped workflow.
Do not skip backend checks as an optimization until that design is agreed.

## Previous review findings

The review of [PR #204](https://github.com/pbu-projects/Kaiju/pull/204) at commit
`3b0c32a42d304eaf5c1d22bc787695429e158d5d` found:

- Web: 46 tests passed and two homepage contrast audits failed. Preserve the
  requested white labels on orange while finding a contrast-compliant treatment;
  do not remove the audit. Fixing the first screen can expose later issues.
- Links: an Unsplash photo-credit page returned HTTP 401. Check the source before
  deciding whether a narrow documented bot-blocking exception is justified.
- Backend: the GitHub test job passed. This workspace currently has JDK 21 rather
  than the required JDK 25, so that is not evidence of a successful local run.
- Sonar: the latest analysis failed/cancelled and logs included service errors.
  A passing backend job did not establish a passing Sonar gate.

These are a dated baseline, not permanent exemptions. The latest publication batch
addresses action-label contrast and adds an exact-page exception for the blocked
photo credit while retaining its checked CDN source. Frontend coverage reporting
and administrator-controlled gates still require follow-up. Verify the final
checks for each published commit rather than carrying these old results forward.
