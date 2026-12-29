-- T-055 workspace search indexes. pg_trgm is a trusted extension in PostgreSQL 13+, so the database owner
-- can install it. Flyway may migrate an isolated schema whose search_path does not include the schema where
-- pg_trgm was installed, so resolve the tasks schema and qualify both the table and the operator class.
DO $$
DECLARE
    tasks_schema text;
    trgm_schema text;
BEGIN
    SELECT n.nspname INTO tasks_schema
      FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
     WHERE c.relname = 'tasks' AND c.relkind = 'r'
       AND n.nspname = ANY (current_schemas(false))
     ORDER BY array_position(current_schemas(false), n.nspname)
     LIMIT 1;
    IF tasks_schema IS NULL THEN
        tasks_schema := current_schema();
    END IF;

    SELECT n.nspname INTO trgm_schema
      FROM pg_extension e
      JOIN pg_namespace n ON n.oid = e.extnamespace
     WHERE e.extname = 'pg_trgm';
    IF trgm_schema IS NULL THEN
        EXECUTE format('CREATE EXTENSION pg_trgm WITH SCHEMA %I', tasks_schema);
        trgm_schema := tasks_schema;
    END IF;

    EXECUTE format(
        'CREATE INDEX idx_tasks_title_trgm_active ON %I.tasks USING gin (lower(title) %I.gin_trgm_ops) '
        'WHERE is_archived = false', tasks_schema, trgm_schema);
    EXECUTE format(
        'CREATE INDEX idx_tasks_description_trgm_active ON %I.tasks USING gin (lower(description) %I.gin_trgm_ops) '
        'WHERE is_archived = false', tasks_schema, trgm_schema);

    -- My Tasks filters by the caller's assignee id and often orders by due date; this partial index keeps the
    -- scan limited to active assignments.
    EXECUTE format(
        'CREATE INDEX idx_tasks_active_assignee_due ON %I.tasks (assignee_id, due_date, id) '
        'WHERE is_archived = false AND assignee_id IS NOT NULL', tasks_schema);

    EXECUTE format('ANALYZE %I.tasks', tasks_schema);
END $$;
