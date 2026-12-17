# 0001 - Package by Feature for New Code

- **Status:** Superseded by [ADR 0002](0002-restructure-existing-packages-by-feature.md)

## Context

Kaiju's existing codebase under `src/main/java/lol/pbu/kaiju` groups Java classes by technical layer (`controller`, `service`, `repository`, `domain`, `dto`, `model`, `validation`, `security`, `config`, `converter`, `serde`, and `util`). Our [Style Guide](../../STYLEGUIDE.md) also documents `dto`, `model`, and `validation` package rules for this layout.

Moving all existing classes into new packages all at once would create huge code changes, cause merge conflicts with open branches, and slow down reviews without adding value for users. At the same time, adding every new feature into global layer folders makes each folder grow large and forces every helper class to be `public`.

## Decision

1. **Keep existing packages where they are:** Do not move or split existing layered packages unless the team approves a move plan.
2. **Group new features by feature:** Place new features in packages named for what they do (for example `lol.pbu.kaiju.checkin` or `lol.pbu.kaiju.notification`), keeping that feature's request and response records, view models, enums, validators, controllers, services, and repositories together. Test packages mirror the main source packages.
3. **Keep helpers private to the feature:** Make classes [package-private](https://docs.oracle.com/javase/tutorial/java/javaOO/accesscontrol.html) (visible only inside their own package) by default. Only mark a class `public` when it is used by another package, web routes, templates, framework setup, or cross-package tests.
4. **Avoid catch-all folders:** Do not create new `util`, `helper`, or `misc` packages. Put code shared by two or more features in a small `shared` package or in the feature that owns the idea.
5. **Describe each new main package:** Add a `package-info.java` file with a short [Javadoc](https://docs.oracle.com/en/java/javase/25/docs/specs/javadoc/doc-comment-spec.html) comment explaining what the package does and its main entry-point class, if any.

## Why

- **Easier to read and change:** Everything needed for a new feature lives in one place instead of spread across five folders.
- **Safer boundaries:** Package-private classes stop other features from calling internal helpers by accident.
- **No risky file moves:** Leaving existing layered packages alone keeps active work and open pull requests clean.
