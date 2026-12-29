-- DevFlow T-076: Per-board typed custom fields and task custom field values.
-- Table ownership: Board module owns board_custom_fields and task_custom_field_values.
-- Cross-module user references (board_custom_fields.created_by) remain soft UUIDs without FK to auth tables.

CREATE TABLE board_custom_fields (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    board_id UUID NOT NULL,
    name VARCHAR(80) NOT NULL,
    field_type VARCHAR(16) NOT NULL,
    options_json TEXT NULL,
    required BOOLEAN NOT NULL DEFAULT FALSE,
    position INTEGER NOT NULL DEFAULT 0,
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_board_custom_fields_board
        FOREIGN KEY (board_id) REFERENCES boards(id) ON DELETE CASCADE,
    CONSTRAINT ck_board_custom_fields_name_nonblank
        CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_board_custom_fields_type
        CHECK (field_type IN ('TEXT', 'NUMBER', 'SELECT', 'DATE')),
    CONSTRAINT ck_board_custom_fields_position_nonneg
        CHECK (position >= 0),
    CONSTRAINT ck_board_custom_fields_select_options
        CHECK ((field_type = 'SELECT' AND options_json IS NOT NULL)
            OR (field_type <> 'SELECT' AND options_json IS NULL))
);

CREATE UNIQUE INDEX uq_board_custom_fields_board_name
    ON board_custom_fields (board_id, lower(name));

CREATE INDEX idx_board_custom_fields_board_position
    ON board_custom_fields (board_id, position ASC, id ASC);

CREATE INDEX idx_board_custom_fields_created_by
    ON board_custom_fields (created_by);

CREATE TABLE task_custom_field_values (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    task_id UUID NOT NULL,
    field_id UUID NOT NULL,
    text_value VARCHAR(500) NULL,
    number_value NUMERIC(18, 4) NULL,
    select_value VARCHAR(100) NULL,
    date_value DATE NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_task_custom_field_values_task
        FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE CASCADE,
    CONSTRAINT fk_task_custom_field_values_field
        FOREIGN KEY (field_id) REFERENCES board_custom_fields(id) ON DELETE CASCADE,
    CONSTRAINT uq_task_custom_field_value
        UNIQUE (task_id, field_id),
    CONSTRAINT ck_task_custom_field_values_single_typed_column
        CHECK (
            (CASE WHEN text_value IS NOT NULL THEN 1 ELSE 0 END)
          + (CASE WHEN number_value IS NOT NULL THEN 1 ELSE 0 END)
          + (CASE WHEN select_value IS NOT NULL THEN 1 ELSE 0 END)
          + (CASE WHEN date_value IS NOT NULL THEN 1 ELSE 0 END) = 1
        )
);

CREATE INDEX idx_task_custom_field_values_task
    ON task_custom_field_values (task_id);

CREATE INDEX idx_task_custom_field_values_field
    ON task_custom_field_values (field_id);
