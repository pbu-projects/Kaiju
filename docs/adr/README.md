# Architecture Decision Records (ADRs)

This folder holds short notes about important design and structure choices in Kaiju. Recording why a choice was made helps new contributors and AI agents understand what to keep and what not to change by surprise.

We follow the [Architecture Decision Record (ADR)](https://adr.github.io/) format.

## How to Write an ADR

1. Name the file `NNNN-short-title.md` (for example, `0001-package-by-feature-for-new-code.md`).
2. Keep it short and plainspoken. Include:
   - **Status:** Proposed, Accepted, or Superseded.
   - **Context:** What problem or setup we had at the time.
   - **Decision:** What we chose to do.
   - **Why (Consequences):** The benefits, tradeoffs, and what contributors should do next.
3. Add a link to the new file in the list below.

## Decisions

- [0001: Package by Feature for New Code](0001-package-by-feature-for-new-code.md) - Superseded by ADR 0002. Kept existing layered packages in place while organizing new features by what they do.
- [0002: Restructure Existing Packages by Feature](0002-restructure-existing-packages-by-feature.md) - Organize all features by what they do and retire the old layered packages.
- [0003: In-Memory Signup Rate Limiting](0003-in-memory-signup-rate-limiting.md) - Use a bounded in-memory rate limiter per IP for public signup routes, and move to a shared store before scaling past one replica.
