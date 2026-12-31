# ui-foundations Specification

## Purpose

Keep shared visual meaning and keyboard navigation predictable across supported themes and locales.

## Requirements

### Requirement: Status and chart colors follow the active theme

Shared status badges MUST show a readable label and the approved semantic foreground. Five chart series colors MUST follow the active theme in the same order.

#### Scenario: Theme switch on a populated page

- **WHEN** a user switches from light to dark and back
- **THEN** success, warning, destructive and all five series colors match the corresponding palette in the design without reloading or changing data

#### Scenario: A request fails

- **WHEN** a failed operation shows an error badge
- **THEN** its label communicates failure without relying on color and normal text has at least 4.5:1 contrast against its background in either theme

### Requirement: Shared content remains legible across locales

Shared text and avatar initials SHALL remain legible at 360, 768 and 1440 CSS pixels with English or Vietnamese content.

#### Scenario: Local fonts load

- **WHEN** a user reads Vietnamese board labels and avatar initials
- **THEN** text uses the local Manrope family, diacritics remain visible and normal-size initials have at least 4.5:1 contrast

#### Scenario: Font loading fails

- **WHEN** local font files are unavailable
- **THEN** system fallback text remains visible without clipping labels or introducing horizontal page scrolling outside the board columns

### Requirement: Page context survives dialog dismissal

The board MUST expose one primary heading and a visible keyboard focus indicator. Closing task details MUST return focus to a usable control.

#### Scenario: Keyboard dismissal

- **WHEN** a user opens a task with the keyboard and presses Escape without pending edits
- **THEN** the dialog closes and focus returns to its trigger

#### Scenario: Trigger disappears

- **WHEN** the original trigger is removed while the dialog is open and the user dismisses it
- **THEN** focus returns to a visible logical board control without falling to the document body

#### Scenario: Unsaved changes

- **WHEN** a user tries to dismiss a dialog containing unsaved changes
- **THEN** the existing discard safeguard remains available and cancellation preserves edits and keyboard access

### Requirement: English mode covers every screen
When the app language is English, the interface SHALL show no hard-coded Vietnamese text. User content keeps its own language.

#### Scenario: Reports page in English
- **WHEN** a member switches to English and opens the reports page
- **THEN** its headings, buttons, empty states and errors are English
