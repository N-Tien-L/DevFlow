-- How a person says a CI failure was solved. One text per failure, waiting until an owner or admin approves it.
-- Group, repository, workspace and task are read through the failure, so they are not copied here.
CREATE TABLE ci_failure_resolutions (
    failure_id UUID PRIMARY KEY REFERENCES ci_failures(id) ON DELETE CASCADE,
    summary VARCHAR(1000) NOT NULL CONSTRAINT ck_ci_failure_resolutions_summary CHECK (btrim(summary) <> ''),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CONSTRAINT ck_ci_failure_resolutions_status CHECK (status IN ('PENDING', 'APPROVED')),
    -- Both become null when the account is deleted. The text belongs to the workspace and stays.
    confirmed_by UUID,
    confirmed_at TIMESTAMPTZ NOT NULL,
    approved_by UUID,
    approved_at TIMESTAMPTZ,
    -- Every write takes the next number of one sequence. So a number that somebody has read never names another text of the
    -- same failure, also after the text was deleted and written again.
    version SERIAL,
    CONSTRAINT ck_ci_failure_resolutions_approval CHECK ((status = 'APPROVED') = (approved_at IS NOT NULL))
);
