# 0002 - Restructure Existing Packages by Feature

- **Status:** Accepted (supersedes [ADR 0001](0001-package-by-feature-for-new-code.md))

## Context

[ADR 0001](0001-package-by-feature-for-new-code.md) introduced feature packages only for new code while leaving Kaiju's older layered packages (`controller`, `service`, `repository`, `domain`, `dto`, `model`, `validation`, and `util`) in place.

Having two layouts at once made code harder to find and maintain. Contributors had to jump between layer folders for older code and feature folders for newer code, and shared helpers stayed `public` across layers even when only one feature used them.

## Decision

1. **Organize existing code by feature:** Move the older layered packages into feature packages under `lol.pbu.kaiju`: `project`, `discovery`, `location`, `shift`, `tag`, `signup`, `organization`, `region`, `boundary`, `user`, `audit`, `notification`, `plan`, `savedproject`, and `security`. Keep each feature's controllers, services, repositories, entities, request and response records, view models, enums, and validators together. Mirror test packages in `src/test/groovy/lol/pbu/kaiju/`.
2. **Keep small `shared` and framework packages:** Put small helpers used by two or more features in `lol.pbu.kaiju.shared`. Keep framework wiring packages (`config`, `converter`, and `serde`) at the top level. Keep `Application` and `KaijuSpec` in `lol.pbu`, generated OpenAPI test clients in `lol.pbu.kaiju.client`, and shared test helpers in `lol.pbu.kaiju.fixtures`.
3. **Keep helpers private to the feature:** Make classes [package-private](https://docs.oracle.com/javase/tutorial/java/javaOO/accesscontrol.html) (visible only inside their own package) by default. Only mark a class `public` when it is used by another package, web routes, templates, framework wiring, or cross-package tests.
4. **Retire catch-all and layered folders:** Do not create `util`, `helper`, or `misc` packages. Delete the old layered folders once their classes move.
5. **Describe each main package:** Add a `package-info.java` file with a short [Javadoc](https://docs.oracle.com/en/java/javase/25/docs/specs/javadoc/doc-comment-spec.html) comment to every feature package and `shared`, explaining what the package does and its main entry-point class, if any.

## Why

- **One place per feature:** Anyone reading or changing a feature can find all of its files in one folder.
- **One clear rule:** Contributors do not have to guess whether a class belongs in a layer folder or a feature folder.
- **Safer boundaries:** Package-private classes stop other features from calling internal helpers by accident.
