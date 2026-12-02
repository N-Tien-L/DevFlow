---
name: devflow-apply
description: Implement a DevFlow OpenSpec change (openspec/changes/<name>/) end to end - the openspec-apply-change task loop plus DevFlow gates, optional Sonnet coders for disjoint slices and a fresh Opus reviewer before the PR. Use when the user says "devflow apply", "làm/triển khai change <name>", or wants a ticket's OpenSpec change implemented and verified. For only ticking tasks without gates or review, use openspec-apply-change directly.
---

<!-- Claude Code entry point. The source of truth is .agents/skills/devflow-apply/ (shared with Codex, Cursor and Antigravity). Edit that file, not this one. -->

Read `.agents/skills/devflow-apply/SKILL.md` in full and follow it. Paths inside it are relative to the repository root.
