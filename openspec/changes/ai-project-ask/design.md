## Context

The design was approved by the owner on 2027-01-01, see the documents named in the proposal. This file records how it is built.

## Goals / Non-Goals

**Goals:** exact answers with links, no AI for lookups, one implementation for the monolith and the split AI service.
**Non-Goals:** intent model, forecasts of a finish date, review requests (GitHub data that DevFlow does not store).

## Decisions

1. **Facts are read once per request.** `BoardApi.findProjectFacts` and `GitCiApi.findProjectGitFacts` return the whole workspace. Rules, counts and suggestions then run in memory over at most 2,000 tasks. A longer workspace is refused instead of answered wrongly.
2. **The answer is data, not prose.** `ProjectAnswer` carries kinds, numbers and tasks. The client writes the sentences, so both languages and every number are exact.
3. **Rules must consume the whole question.** A leftover word sends it to the model instead of a guess. Names come from people who have tasks and from the caller.
4. **The model never sees the board.** Its input is the question, the fields and the fixed values. A name it returns is looked up by code; an unknown one becomes a choice or "nobody has that name".
5. **REST, not the chat socket.** Nothing is streamed, so the request can be aborted and is easy to test. Greetings and planning requests return the kind `CHAT`, and the client sends them to the existing chat.
6. **Git failures do not fail an answer** unless the filter needs Git data. `gitKnown=false` tells the reader.
7. **Flag.** `GET /api/v1/ai/features` tells the client. With the flag off the ask routes answer 404 and the old panel is used.

## Risks / Trade-offs

- A rule that understands a question wrongly → every condition is visible and can be edited.
- Two owner reads per question → about 100 ms on the split stack, measured in the PR.

## Migration Plan

Deploy Board and GitCI before AI. Switch the flag off to go back.
