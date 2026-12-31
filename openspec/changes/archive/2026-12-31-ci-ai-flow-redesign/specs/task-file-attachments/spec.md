# Spec Delta

## ADDED Requirements

### Requirement: Files belong to comments
A member SHALL be able to add files to a new comment by pasting, dropping or choosing them. Images SHALL be shown in the comment and other files as a line with name and size. The existing checks of type, size, quota and access SHALL apply. A comment SHALL hold at most ten files and MAY have no text when it has a file.

#### Scenario: Paste a screenshot
- **WHEN** a member pastes an image and sends the comment
- **THEN** the image is uploaded, belongs to the comment and is shown in it

#### Scenario: File is refused
- **WHEN** a file has a type or size that is not allowed, or the workspace has no space left
- **THEN** the member sees the reason, the text of the comment stays and other files are kept

#### Scenario: File of another task or person
- **WHEN** a comment names a file of another task, of another uploader, of another comment or one that is not uploaded
- **THEN** the answer is 400 `COMMENT_ATTACHMENT_INVALID` and no comment is created

#### Scenario: Delete the comment
- **WHEN** a comment with files is deleted
- **THEN** its files are deleted and their space is free again

### Requirement: Earlier files stay reachable
Files that were uploaded before this change, or that belong to no comment, SHALL be shown among the comments with uploader and time, and SHALL keep the rights to download and delete.

#### Scenario: Task with old files
- **WHEN** a member opens the comments of a task with files from before
- **THEN** each is shown at its time as an entry that somebody attached it

#### Scenario: Files cannot be listed
- **WHEN** the files cannot be read
- **THEN** the comments stay visible and the tab offers a retry for the files
