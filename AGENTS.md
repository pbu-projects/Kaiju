# Project working agreements

These rules apply to work throughout this repository. Also read
[CONTRIBUTING.md](CONTRIBUTING.md), [STYLEGUIDE.md](STYLEGUIDE.md),
[TESTING.md](TESTING.md), and [PR_WORKFLOW.md](PR_WORKFLOW.md).

## PRs require an explicit request

- Build, fix, test, and preview requested changes without automatically creating
  a PR. A request to change the site is not a request to publish a PR.
- Keep changes in an unpublished working branch until the user explicitly asks
  for a PR or asks to update a particular existing PR with a particular batch.
  Do not push unrelated new edits into an existing PR because a previous task
  authorized that PR. If the current branch backs an existing PR, switch to an
  unpublished branch before accumulating the next batch. Preserve existing edits.
- Local commits are allowed when useful and consistent with repository checks.
  They do not authorize pushing, opening a PR, marking one ready, or merging.
- After completing a significant site change, summarize the completed batch and its
  validation, then ask whether the user wants a PR or wants to keep building.
  Significant changes include a new page, a complete feature or user journey,
  a substantial redesign, or an integration. Do the work before asking.
- Do not ask about a PR after every copy, icon, spacing, or small styling change.
  Combine related small edits into the same local batch. Ask once per meaningful
  milestone; do not repeat a declined or unanswered offer without new scope.
- Treat an unanswered PR offer as no authorization. Do not create a PR based on
  elapsed time, an assumed preference, or an automatically selected option.
- A PR request covers the agreed batch and its necessary CI fixes, not all later
  site changes. Never merge, enable auto-merge, or bypass protections unless the
  user separately authorizes that action.

## Validate work before proposing a PR

- Use the applicable modes of `bash scripts/check.sh`; see the workflow guide for
  prerequisites. Run checks appropriate to the change and preserve existing audits.
- Use meaningful behavior tests for functional changes. Do not add superficial
  tests solely to raise coverage, or new tests for every reversible visual tweak.
- For UI work, check desktop and mobile behavior and offer the current preview.
  Open the preview only when requested. Keep implementation limitations in the
  documentation rather than adding unsolicited notices to the product.
- Stage exact paths. Do not use `git add -A`, `git commit -a`, or `git commit -am`.
- Record failures and missing prerequisites honestly. A missing JDK, Docker,
  credential, coverage report, or quality-gate result is not a passing check.

## Follow through on authorized PRs

1. Confirm the batch, target branch, current base, and PR state. Use the repository
   PR template and create a draft while checks are incomplete unless the user
   specifies otherwise. Attach the PR to the current Codex task.
2. After every authorized push, record the latest head commit SHA. Inspect both
   GitHub Actions checks and Sonar's final result for that SHA. Commit statuses
   alone can omit checks; a successful build does not prove Sonar's asynchronous
   quality gate passed. Older successful runs do not validate a newer commit.
3. Wait for applicable checks, inspect failing logs, fix the cause, verify locally,
   and push the correction to the same authorized batch. Repeat until checks pass
   or a specific external dependency or required user decision blocks progress.
4. Fix code, documentation, or configuration instead of deleting tests, disabling
   accessibility rules, broadly excluding links, suppressing findings, reducing
   coverage targets, or skipping required checks to manufacture a green result.
   A transient service error may justify a limited retry; investigate repeated
   failures and distinguish them from code defects.
5. Target at least 80% measured coverage on new code and zero new code smells.
   Ensure coverage reports actually include the changed language and source files.
   Passing browser journeys or Java coverage alone does not establish React
   coverage. Do not claim this target is enforced until reports and Sonar's actual
   quality gate have been configured and verified.
6. Keep a blocked PR in draft and report the exact failing or unavailable check,
   its latest commit, evidence, and what is needed. Describing a known failure does
   not make a PR ready. Mark ready only for the authorized batch after required
   checks pass, unless the user asks to keep it as a draft.
7. Report the PR link, verified commit, final check results, measured coverage when
   available, and any unresolved limitations. End the batch there; subsequent work
   stays local until the user requests another PR publication or update.

## Monitoring and administrative boundaries

- These instructions govern active work; they are not a background watcher.
  Continuous monitoring after a task ends requires a separately configured
  automation explicitly requested by the user.
- Repository administrators manage required checks and Sonar quality-gate
  settings. Do not silently weaken these settings or describe inaccessible settings
  as verified. The guide records configuration that still requires follow-up.
