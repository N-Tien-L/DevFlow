# task-detail-tabs Specification

## Purpose

Show the data of a task and its AI, comment, Git and history content apart, so that a member finds each without scrolling through all others.

## Requirements

### Requirement: Task data stays on top
The dialog SHALL always show key, status, title, assignee, due date, priority, a shortened description and the progress of the checklist above the tabs. Watching SHALL be a bell in the header, and rare actions SHALL be in a menu.

#### Scenario: Change the tab
- **WHEN** a member changes the tab
- **THEN** the task data stays visible and unsaved edits stay

#### Scenario: Long description
- **WHEN** the description is longer than the short form
- **THEN** the member can expand it in place

### Requirement: Four tabs
Below the task data the dialog SHALL have the tabs AI, Comments, Git and CI, and Activity. It SHALL open on AI when CI of the task is failing, otherwise on Comments. A link that names a tab SHALL open that tab.

#### Scenario: CI is failing
- **WHEN** a member opens a task whose latest run failed
- **THEN** the AI tab is open and has the badge "CI failing"

#### Scenario: No failure
- **WHEN** a member opens a task without a failing run
- **THEN** the Comments tab is open and the AI is not called

#### Scenario: CI state arrives late or fails
- **WHEN** the CI state arrives after the member has chosen a tab, or cannot be read
- **THEN** the chosen tab stays open, and the AI tab offers a retry

#### Scenario: Keyboard and small screens
- **WHEN** a member uses only the keyboard or a screen of 390 pixels
- **THEN** every tab can be reached with the arrow keys, announces its state and causes no horizontal scrolling of the page

### Requirement: The AI tab is for reading
The AI tab SHALL show what failed, where, the cause, the steps and what the result is based on, with "Discuss with AI" as its one main button. "Not right" SHALL be a small button. A new analysis, copying the text and the command for another AI tool SHALL be in a menu.

#### Scenario: Team has a fix
- **WHEN** the state names the team's fix
- **THEN** the tab shows the fix, who saved it, when, whether CI proved it, its source task and a button for a new analysis

#### Scenario: Analysis is running
- **WHEN** the analysis is not ready
- **THEN** the tab shows the summary and that the analysis is on its way, and updates without a reload

#### Scenario: Analysis cannot be loaded
- **WHEN** reading the analysis fails
- **THEN** the tab shows the reason and a retry, and the rest of the dialog keeps working
