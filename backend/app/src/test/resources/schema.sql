-- Embedded H2 tests use Hibernate schema creation with Flyway disabled. These JDBC-only
-- tables participate in synchronous account cleanup even when GitHub App onboarding is off.
-- PostgreSQL integration tests apply the complete Flyway schema and verify cascades.
CREATE TABLE IF NOT EXISTS github_app_flows (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    task_id UUID
);
CREATE TABLE IF NOT EXISTS github_draft_operations (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    task_id UUID
);
