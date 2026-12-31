# project-assistant Specification

## Purpose

Define which project data the AI assistant sees and how it answers questions about priorities, blocked tasks and lists on boards of any size.

## Requirements

### Requirement: The assistant knows priorities and blocked tasks
The project data given to the assistant SHALL carry each listed task's priority and whether an unfinished task blocks it, and exact counts of unfinished urgent, high priority and blocked tasks.

#### Scenario: Urgent tasks
- **WHEN** a member asks which tasks are urgent
- **THEN** the answer names the urgent tasks that are listed

### Requirement: List questions on large projects get an answer
When not every task fits into the prompt, the assistant SHALL answer a question for a list from the listed tasks, which are ordered by relevance to the question, and SHALL say how many tasks were left out.

#### Scenario: More tasks than fit
- **WHEN** a member asks for the blocked tasks of a project with more tasks than fit
- **THEN** the answer names the listed blocked tasks and says that the list is partial
