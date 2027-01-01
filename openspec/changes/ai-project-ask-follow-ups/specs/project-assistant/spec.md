# Spec Delta

## ADDED Requirements

### Requirement: Unusual follow-ups keep the context
When the rules do not understand a follow-up, the model SHALL be told which conditions the previous answer had, without names, labels, free text or IDs, and the conditions it does not mention SHALL be kept.

#### Scenario: Unusual wording
- **WHEN** a member asks for the unfinished tasks of Minh Anh and then types a follow-up about urgent ones that no rule understands
- **THEN** the answer keeps the person, adds the priority and marks it as changed

#### Scenario: New question
- **WHEN** the next question does not refer to the previous answer
- **THEN** none of the previous conditions is kept

#### Scenario: Model unavailable
- **WHEN** the model cannot be reached
- **THEN** the panel says so and the previous list stays

### Requirement: One question uses one AI turn
One submitted question SHALL use at most one AI turn unless the member asks for more.

#### Scenario: Judgement read by the model
- **WHEN** a turn was used to understand a question about the sprint
- **THEN** the figures are shown with a button for the explanation, and no second turn is used before it is pressed

#### Scenario: Judgement read by rules
- **WHEN** the rules understood the question
- **THEN** the explanation starts by itself and uses one turn

### Requirement: An explanation holds only given numbers
An explanation with a number or task key that is not in the given figures SHALL NOT be shown.

#### Scenario: Invented number
- **WHEN** the model writes that 12 tasks are left and the figures say 9
- **THEN** the text is not shown, the figures and tasks stay, and the member can try again

### Requirement: Failures are counted by reason
The system SHALL count why a question was not understood, without storing or logging the question.

#### Scenario: Off topic
- **WHEN** the model says that a question is not about the project
- **THEN** the counter for that reason grows by one and the question is in neither logs nor metrics
