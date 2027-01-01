# ci-failure-analysis Delta

## ADDED Requirements

### Requirement: Analyse from the evidence of the log
While the switch for levels is on, the system SHALL make the analysis from the stored evidence of the run, each fact with its ID, and SHALL pass it as marked data. An automatic run without evidence SHALL be handed over without an AI call and without using the daily limit.

#### Scenario: Evidence without a summary
- **WHEN** a run has evidence but its summary is missing or only the fallback text
- **THEN** the analysis is made from the evidence

#### Scenario: Automatic run without evidence
- **WHEN** the evidence was read and there is none
- **THEN** the level is `HANDOFF`, the AI is not called, the daily limit is not used and other runs of the group do not use this result

#### Scenario: Person asks about a run without evidence
- **WHEN** a member asks for an analysis of a run whose evidence expired or cannot be read
- **THEN** it is made from the summary, has the level `HANDOFF` and holds no diff

#### Scenario: More evidence than fits
- **WHEN** the evidence is larger than the prompt allows
- **THEN** whole facts are left out, the AI is told how many, and an ID that was left out does not count as known

### Requirement: Three levels set by code
While the switch is on, each new analysis SHALL have the level `FIX`, `LOCATE` or `HANDOFF`. Code SHALL check the answer of the AI and SHALL only keep or lower the level that the AI asked for. The analysis SHALL NOT hold a diff while the AI has not read the code.

#### Scenario: Cause without proof
- **WHEN** the cause names no evidence, or an ID that was not sent
- **THEN** the level is `HANDOFF` and the cause of the AI is not shown

#### Scenario: Place of the failure
- **WHEN** the cause is proven and the answer points to facts with a place
- **THEN** the level is at least `LOCATE`, and path and line come from the evidence

#### Scenario: No place
- **WHEN** the cause is proven but no fact it points to has a place
- **THEN** the level is `HANDOFF` and the cause stays

#### Scenario: Command from the log
- **WHEN** the run failed only for format or lint, and the answer gives an allowed command that stands in the evidence and a way to verify
- **THEN** the level is `FIX`, and DevFlow does not run the command

#### Scenario: Command that is not proven
- **WHEN** the command is not allowed, does not stand in the evidence, or the run also has a failed test or a compiler error
- **THEN** the command is removed and the level is at most `LOCATE`

### Requirement: Levels are off by default
An operator SHALL be able to turn the levels on for the whole installation, and the default SHALL be off.

#### Scenario: Switch is off
- **WHEN** a run is analysed while the switch is off
- **THEN** the analysis is made from the summary as before and has no level
