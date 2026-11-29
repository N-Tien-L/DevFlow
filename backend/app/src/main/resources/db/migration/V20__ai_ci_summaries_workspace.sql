-- DevFlow T-035: scope stored CI failure summaries to their workspace (ai module, design D3/D7).
-- The MCP lookupCiFailure tool only serves rows recorded for the caller's workspace. Additive: existing rows keep
-- workspace_id = NULL and are never served over MCP; new summaries take it from CiFailureDetectedEvent.

ALTER TABLE ai_ci_summaries ADD COLUMN workspace_id UUID;

CREATE INDEX idx_ai_ci_summaries_workspace_pipeline ON ai_ci_summaries (workspace_id, pipeline_id);
