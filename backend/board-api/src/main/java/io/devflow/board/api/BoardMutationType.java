package io.devflow.board.api;

/** Board-scoped invalidation actions emitted after a committed Board mutation. */
public enum BoardMutationType {
    CARD_CREATED,
    CARD_UPDATED,
    CARD_DELETED,
    CARD_ARCHIVED,
    CARD_RESTORED,
    CARD_MOVED,
    CARD_REORDERED,
    COLUMN_CREATED,
    COLUMN_UPDATED,
    COLUMN_DELETED,
    COLUMN_REORDERED,
    BOARD_UPDATED,
    BOARD_DELETED,
    LABEL_CATALOG_CHANGED,
    CARD_LABELS_CHANGED,
    CARD_LINKS_CHANGED,
    CARD_CHECKLIST_CHANGED,
    CARD_ATTACHMENTS_CHANGED,
    BOARD_BULK_MUTATED
}
