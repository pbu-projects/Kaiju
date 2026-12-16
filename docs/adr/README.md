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

- [0001: Package by Feature for New Code](0001-package-by-feature-for-new-code.md) - Keep existing layered packages in place while organizing new features by what they do.
