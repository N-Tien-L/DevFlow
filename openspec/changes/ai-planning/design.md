## Context

`TaskBreakdownService` plans from the first ten titles. `ai-project-ask` already reads all titles of a workspace (at most 2,000).

## Decisions

- **Similarity in code, not `pg_trgm`.** The titles are loaded anyway for access and context, so trigrams of folded titles are compared in `ai-impl`. That is the same measure as `pg_trgm`, works in both runners and in H2 tests, and needs no new private read, no `unaccent` and no free text in a URL.
- **Threshold from labelled pairs.** A test holds pairs of titles with a label. It states precision and recall and fails when they drop.
- **Questions once.** A request with answers is always planned, so nobody is asked twice.
- **One transaction for one reviewed plan.** The client chooses a `planId`; the receipt stores the created task IDs. The same ID with other content is refused with 409.
- **Points stay empty** until a person enters them.
- **Feasibility of a board draft** is only a comparison of tasks, people and days. Without points no conclusion is certain, and the text says so.

## Risks / Trade-offs

- Titles with the same meaning and other words are not found. The model still sees the closest five.
