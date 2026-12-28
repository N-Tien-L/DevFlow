-- A Git event no longer moves a card into a column that has reached devflow.board.tasks.max-per-column.
ALTER TABLE board_git_event_receipts DROP CONSTRAINT board_git_event_receipts_outcome_check;
ALTER TABLE board_git_event_receipts ADD CONSTRAINT board_git_event_receipts_outcome_check CHECK (outcome IN (
    'APPLIED', 'NOOP', 'STALE_MANUAL', 'ARCHIVED', 'SKIPPED_TARGET_MISSING', 'SKIPPED_TARGET_AMBIGUOUS',
    'SKIPPED_TARGET_FULL'));
