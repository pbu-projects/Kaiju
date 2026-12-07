# Contributing to Kaiju

Guidelines for contributing to Kaiju's backend and website.

---

## 1. Standards & References

Follow these guides instead of inventing new patterns:

* **Code Style, Naming & DTOs:** See [Style Guide](STYLEGUIDE.md) for naming rules, DTO boundaries, import hygiene, and SonarClean quality standards.
* **Testing, Security & Personas:** See [Testing Guidelines](TESTING.md) for Spock and Testcontainers conventions, PostGIS boundary checks, access control rules, and canonical personas.
* **PR Batches & Verification:** Follow [PR Workflow](PR_WORKFLOW.md) and the persistent agent rules in [AGENTS.md](AGENTS.md). Create or update PRs only when the user requests publication of a specific batch.

---

## 2. Local Testing

Run the applicable modes of `bash scripts/check.sh` before publishing a batch. Use `web` for frontend verification, `docs` for documentation, `backend` for backend tests and JaCoCo, or `all` for everything. See [PR Workflow](PR_WORKFLOW.md#run-the-same-checks-locally) for prerequisites and [Testing Guidelines](TESTING.md#6-running-tests-locally) for backend setup. A failing or unavailable check must be reported and must not be described as passing.

---

## 3. Pull Request Expectations

Pull requests must follow [`.github/pull_request_template.md`](.github/pull_request_template.md) and include:

1. **Why the Change is Proposed:** State the problem, goal, or issue being solved.
2. **File-by-File Breakdown:** Explain *why* each file changed and *what* changed.
3. **Test Validation (Journeys & Personas):** Describe the new or updated tests using the personas and user journeys in [Testing Guidelines](TESTING.md). Include negative authorization checks (`401`/`403`) and client context where needed.
4. **Latest Commit Evidence:** Record the verified SHA, check results/links, measured coverage when available and any blockers. Follow through on checks after each authorized push; a successful backend build alone is not a successful Sonar result.

Keep a PR in draft until its required checks pass. Fix failures instead of suppressing tests or weakening gates. Marking ready for review does not merge the PR.

---

## 4. Git Workflow

* Stage exact files explicitly with `git add <file>`. Do not use `git commit -a` or `git commit -am`.
* Run the applicable checks before committing; backend changes require `./gradlew test`. Record missing prerequisites instead of bypassing checks.
* Link relevant GitHub issues in the PR description (e.g., `Fixes #12` or `Refs #59`).
* Keep new work on an unpublished branch until the user asks to create or update a PR. Offer a PR after a significant completed feature, not after every small edit. Publication approval applies to the agreed batch and its CI fixes.
