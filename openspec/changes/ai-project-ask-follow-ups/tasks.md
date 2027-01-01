# Tasks

## 1. Measure first

- [ ] 1.1 Add the labelled question set and the CI test of the rules; verify that the test reports answered, open and wrong, with wrong at 0
- [ ] 1.2 Add the opt-in model run; verify that it refuses to start without the property and is not part of `check`
- [ ] 1.3 Tag the reason of unknown answers; verify each reason in `ProjectAskServiceTest`

## 2. Follow-ups and turns

- [ ] 2.1 Give the model the shape of the previous filter and merge a follow-up in code; verify in a prompt test that no name, label, text or ID is present, and both spec scenarios
- [ ] 2.2 Start the explanation by itself only when no turn was used; verify with vitest for both states

## 3. Explanation

- [ ] 3.1 Add remaining work and percentage to the data and refuse other numbers; verify a given number, an invented one, a date and a number inside a task title

## 4. Dashboard

- [ ] 4.1 Switch on buckets for the AI timer and add the panels; verify that the dashboard JSON loads in the local Grafana and each query returns data after a few calls

## 5. Verification

- [ ] 5.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-project-ask-follow-ups --strict`; all pass
- [ ] 5.2 With the owner's OK for paid calls, run the model set before and after task 2.1 and record accuracy per field and tokens
- [ ] 5.3 Update the affected Product Registry records and open the PR against `develop`
