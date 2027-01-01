# Tasks

## 1. Reports

- [ ] 1.1 Return `answerId` from the assistant; verify with the flag on, and that the field is absent with it off
- [ ] 1.2 Report saved, changed and discarded checklists from the web; verify with vitest each case, a failed report and no report without an ID

## 2. Checklist

- [ ] 2.1 Check task, membership and archive before the AI limit, behind the lookup limit; verify in `AiChecklistServiceTest` that refused requests leave the allowance unchanged
- [ ] 2.2 Answer `AI_CHECKLIST_NEEDS_DETAIL` for a title-only task and accept `titleOnly`; verify the three spec scenarios
- [ ] 2.3 Show the two choices in the panel, in Vietnamese and English; verify with vitest

## 3. Summary

- [ ] 3.1 Add checklist, due date and blockers to input and hash and raise the prompt version; verify that a tick makes it old, unchanged content stays current and two clicks still cost one call
- [ ] 3.2 Drop next actions that repeat a ticked item; verify with other case and accents

## 4. Verification

- [ ] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-proposal-feedback --strict`; all pass
- [ ] 4.2 On the split stack with outcomes on, save one checklist, change one and discard one; verify three records with the right values and without text
- [ ] 4.3 Update the affected Product Registry records and open the PR against `develop`
