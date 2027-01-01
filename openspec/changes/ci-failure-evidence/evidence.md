# Evidence

Measured on 2027-01-01 with the production classes `CiLogSanitizer` and `CiEvidenceExtractor`. No AI call was made.

## Failed runs of DevFlow

The newest failed runs of this repository whose logs GitHub still served: 52.

| Result | Runs |
|---|---:|
| Evidence found | 51 |
| With at least one place in a file | 42 |
| Of these, all places also in the lines kept today | 4 |
| Of these, any place also in the lines kept today | 5 |

The run without evidence holds only warnings of containers. The short JUnit output of Gradle gives the name of a file without its folder.

## Public failures (CI-Repair-Bench, 565)

Share of failures where the text names files that the real fix changed. A file is matched by its name and last folder.

| Text | Any file | All files | A line within 5 lines of the fix |
|---|---:|---:|---:|
| Full log | 90% | 57% | 62% |
| Lines kept today | 40% | 15% | 23% |
| Evidence | 55% | 24% | 42% |
| Both | 57% | 27% | 43% |

## Limits of this measurement

- Most public failures come from Python projects, for which there are no special rules. None of them has a test read by the JUnit or Vitest rules.
- 97 of the 565 are refused by the existing limit of 2 MB for one file, so they have neither lines nor evidence. They count as misses.
- An earlier simulation gave 54% for the lines kept today. It left out that limit and did not use the production code.
- The table says whether a place is in the text. It does not say whether an agent repairs more failures with it.
