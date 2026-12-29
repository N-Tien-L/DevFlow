-- T-053: board-scoped label invariants on the existing Board-owned tables.
--
-- The catalog already lives in task_tags and task_tag_mappings (V2). This migration is
-- append-only and adds constraints only; it never rewrites or drops legacy rows.
--
-- If existing data violates an invariant the migration fails before changing anything so the
-- operator can reconcile the rows and retry instead of silently losing labels.

DO $$
DECLARE
    duplicate_names INTEGER;
    malformed_names INTEGER;
    malformed_colors INTEGER;
    cross_board_links INTEGER;
    over_cap_boards INTEGER;
    over_cap_tasks INTEGER;
BEGIN
    SELECT count(*) INTO duplicate_names FROM (
        SELECT board_id, lower(name)
        FROM task_tags
        GROUP BY board_id, lower(name)
        HAVING count(*) > 1
    ) duplicates;

    SELECT count(*) INTO malformed_names
    FROM task_tags
    WHERE name IS NULL OR btrim(name) = '' OR name <> btrim(name);

    SELECT count(*) INTO malformed_colors
    FROM task_tags
    WHERE color IS NULL OR color !~ '^#[0-9A-Fa-f]{6}$';

    SELECT count(*) INTO cross_board_links
    FROM task_tag_mappings mapping
    JOIN task_tags label ON label.id = mapping.tag_id
    JOIN tasks task ON task.id = mapping.task_id
    JOIN columns column_row ON column_row.id = task.column_id
    WHERE column_row.board_id <> label.board_id;

    SELECT count(*) INTO over_cap_boards FROM (
        SELECT board_id
        FROM task_tags
        GROUP BY board_id
        HAVING count(*) > 50
    ) boards;

    SELECT count(*) INTO over_cap_tasks FROM (
        SELECT task_id
        FROM task_tag_mappings
        GROUP BY task_id
        HAVING count(*) > 10
    ) tasks;

    IF duplicate_names > 0 THEN
        RAISE EXCEPTION
            'T-053 preflight failed: % board label name(s) are duplicated case-insensitively. Reconcile task_tags before retrying.',
            duplicate_names;
    END IF;
    IF malformed_names > 0 THEN
        RAISE EXCEPTION
            'T-053 preflight failed: % board label name(s) are blank or not trimmed. Reconcile task_tags before retrying.',
            malformed_names;
    END IF;
    IF malformed_colors > 0 THEN
        RAISE EXCEPTION
            'T-053 preflight failed: % board label color(s) are not six-digit hex values. Reconcile task_tags before retrying.',
            malformed_colors;
    END IF;
    IF cross_board_links > 0 THEN
        RAISE EXCEPTION
            'T-053 preflight failed: % task label mapping(s) point at a label from another board. Reconcile task_tag_mappings before retrying.',
            cross_board_links;
    END IF;
    IF over_cap_boards > 0 THEN
        RAISE EXCEPTION
            'T-053 preflight failed: % board(s) hold more than 50 labels. Reconcile task_tags before retrying.',
            over_cap_boards;
    END IF;
    IF over_cap_tasks > 0 THEN
        RAISE EXCEPTION
            'T-053 preflight failed: % task(s) hold more than 10 labels. Reconcile task_tag_mappings before retrying.',
            over_cap_tasks;
    END IF;
END $$;

CREATE UNIQUE INDEX uq_task_tags_board_lower_name ON task_tags (board_id, lower(name));

ALTER TABLE task_tags
    ADD CONSTRAINT ck_task_tags_name_trimmed
    CHECK (name = btrim(name) AND btrim(name) <> '');

ALTER TABLE task_tags
    ADD CONSTRAINT ck_task_tags_color_hex
    CHECK (color ~ '^#[0-9A-Fa-f]{6}$');