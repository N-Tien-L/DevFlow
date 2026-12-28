## ADDED Requirements

### Requirement: Notifications follow the language of the app
The inbox SHALL show the title and body of every known notification type in the current app language, and the server text for an unknown type.

#### Scenario: Vietnamese app
- **WHEN** a member with the Vietnamese app receives an assignment
- **THEN** its title and body are Vietnamese

### Requirement: The bell is on every signed-in page
Every signed-in page SHALL show one notification bell backed by one realtime subscription.

#### Scenario: Reports page
- **WHEN** a member on the reports page is assigned a task
- **THEN** the bell's unread count grows without a reload
