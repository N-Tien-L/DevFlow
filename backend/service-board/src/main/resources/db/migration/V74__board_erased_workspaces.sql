-- T-085 W6.5: workspaces that Auth deleted for good. A late event of one of them has no effect.
CREATE TABLE split_erased_workspaces (
    workspace_id UUID        PRIMARY KEY,
    erased_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
