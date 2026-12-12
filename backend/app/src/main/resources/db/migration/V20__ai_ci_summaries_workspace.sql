-- DevFlow T-035: scope stored CI failure summaries to their workspace (ai module, design D3/D7).
-- The MCP lookupCiFailure tool only serves rows recorded for the caller's workspace. Additive: existing rows keep
-- workspace_id = NULL and are never served over MCP; new summaries take it from CiFailureDetectedEvent.
-- pipeline_id holds gitci's internal attempt id, which agents never see; provider_run_id / run_attempt let them look
-- a failure up by the CI provider's run id (e.g. the GitHub Actions run id).

ALTER TABLE ai_ci_summaries ADD COLUMN workspace_id UUID;
ALTER TABLE ai_ci_summaries ADD COLUMN provider_run_id VARCHAR(255);
ALTER TABLE ai_ci_summaries ADD COLUMN run_attempt INT;

-- Lookups by internal id use the existing UNIQUE(pipeline_id) index; this one serves the provider run id lookup
-- (latest attempt first).
CREATE INDEX idx_ai_ci_summaries_workspace_run
    ON ai_ci_summaries (workspace_id, provider_run_id, run_attempt DESC, created_at DESC);
