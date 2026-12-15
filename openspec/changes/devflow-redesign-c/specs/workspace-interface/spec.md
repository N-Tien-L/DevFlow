## ADDED Requirements
### Requirement: Responsive workspace
The frontend SHALL provide consistent light and dark layouts and keyboard-accessible navigation for existing routes.
#### Scenario: Mobile access
- **WHEN** an authenticated user opens a narrow workspace
- **THEN** navigation remains available without consuming permanent board width
#### Scenario: Authentication
- **WHEN** a user opens a public form
- **THEN** the form uses the shared identity and retains validation and verification controls
### Requirement: Board review
The board SHALL retain existing operations and let desktop users inspect task details alongside the list.
#### Scenario: Inspect a task
- **WHEN** a user selects a task for preview
- **THEN** details are visible without losing list context and full editing remains reachable
