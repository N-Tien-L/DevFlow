## 1. Facts

- [x] 1.1 `ProjectFacts` from Board and `ProjectGitFacts` from GitCI, with Postgres tests for foreign workspaces, archived tasks and an empty project
- [x] 1.2 Split reads `ai-facts` and `project-git`, allowed for AI only

## 2. Answers in ai-impl

- [x] 2.1 Rules for Vietnamese and English that must understand the whole question
- [x] 2.2 Filter, counts, dropped conditions, choices
- [x] 2.3 Changes, sprint figures, tasks at risk, home
- [x] 2.4 Model fills a filter; model explains figures; limits, timeouts and injection guards
- [x] 2.5 Routes, flag, wiring of both runners, route matrix

## 3. Frontend

- [x] 3.1 Panel like the approved wireframe, in both languages and themes and on a phone
- [x] 3.2 Filter the board by an answer
- [x] 3.3 Product Registry; the panel is not in the Component Gallery yet

## 4. Verification

- [x] 4.1 All gates green, independent review without a blocking finding
- [x] 4.2 Every scene tested on the split stack, wireframe and app side by side
- [x] 4.3 AI calls, tokens and waiting time measured before and after
- [x] 4.4 Flag on by default once 4.1 to 4.3 pass
