#!/bin/sh
set -eu

psql --quiet --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv runtime_user DMS_DB_USER
\getenv runtime_password DMS_DB_PASSWORD
\getenv migration_user POSTGRES_USER
CREATE ROLE :"runtime_user" LOGIN PASSWORD :'runtime_password';
CREATE SCHEMA dms AUTHORIZATION :"migration_user";
CREATE SCHEMA dms_migrations AUTHORIZATION :"migration_user";
GRANT USAGE ON SCHEMA dms TO :"runtime_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"migration_user" IN SCHEMA dms
    GRANT SELECT, INSERT, UPDATE ON TABLES TO :"runtime_user";
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SQL
