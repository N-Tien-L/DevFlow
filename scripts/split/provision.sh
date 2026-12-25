#!/bin/sh
# Offline, repeatable initialization of the private cluster. Never invoked by service processes.
set -eu
export PGHOST="${PGHOST:-postgres}" PGUSER=postgres PGDATABASE=postgres
PGPASSWORD=$(cat /run/secrets/admin)
export PGPASSWORD
sql() {
    psql -Xq -v ON_ERROR_STOP=1 "$@"
}
sql <<'SQL'
REVOKE ALL ON DATABASE postgres, template1 FROM PUBLIC;
SQL
for owner in auth board gitci ai notification; do
    db=devflow_$owner
    run=${owner}_runtime
    migration=${owner}_migration
    run_password=$(cat /run/secrets/"$run")
    migration_password=$(cat /run/secrets/"$migration")
    export run_password migration_password
    sql -v db="$db" -v run="$run" -v migration="$migration" <<'SQL'
\getenv run_password run_password
\getenv migration_password migration_password
SET log_statement = 'none';
SET log_min_error_statement = 'panic';
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', name, secret)
FROM (VALUES (:'run', :'run_password'), (:'migration', :'migration_password')) AS roles(name, secret)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname=name)
\gexec
-- Reuse existing credentials. Refuse to adopt privileged or inherited identities.
SELECT count(*)=2 AS safe FROM pg_roles r
WHERE rolname IN (:'run', :'migration') AND rolcanlogin
    AND NOT (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)
    AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member=r.oid)
\gset
\if :safe
\else
    SELECT 1/0 AS unsafe_existing_role;
\endif
SELECT format('CREATE DATABASE %I ALLOW_CONNECTIONS false', :'db')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname=:'db')
\gexec
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"db" TO :"run", :"migration";
ALTER DATABASE :"db" ALLOW_CONNECTIONS true;
SQL
    sql -d "$db" -v run="$run" -v migration="$migration" <<'SQL'
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE EXTENSION IF NOT EXISTS pgcrypto;
GRANT USAGE ON SCHEMA public TO :"run", :"migration";
GRANT CREATE ON SCHEMA public TO :"migration";
CREATE SCHEMA IF NOT EXISTS history AUTHORIZATION :"migration";
ALTER SCHEMA history OWNER TO :"migration";
GRANT USAGE ON SCHEMA history TO :"run";
ALTER DEFAULT PRIVILEGES FOR ROLE :"migration" IN SCHEMA history GRANT SELECT ON TABLES TO :"run";
ALTER DEFAULT PRIVILEGES FOR ROLE :"migration" IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"run";
ALTER DEFAULT PRIVILEGES FOR ROLE :"migration" IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO :"run";
SQL
    case "$owner" in
        board) sql -d "$db" -c 'CREATE EXTENSION IF NOT EXISTS pg_trgm' ;;
        gitci) sql -d "$db" <<'SQL'
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_available_extensions WHERE name='vector') THEN
        CREATE EXTENSION IF NOT EXISTS vector;
    END IF;
END $$;
SQL
        ;;
    esac
done
