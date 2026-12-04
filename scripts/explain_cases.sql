-- Run against the disposable benchmark database after reconciliation.
-- The index drop stays inside a single transaction and rolls back.
-- Usage: psql -v business_date=2026-12-08 -f scripts/explain_cases.sql
\set ON_ERROR_STOP on

BEGIN;
SET LOCAL lock_timeout = '2s';
\echo Without the review case queue index
DROP INDEX review_case_status;
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, business_date, run_id, status
FROM review_case
WHERE status = 'OPEN' AND business_date = :'business_date'::date
ORDER BY id LIMIT 50;
ROLLBACK;

\echo With the review case queue index
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, business_date, run_id, status
FROM review_case
WHERE status = 'OPEN' AND business_date = :'business_date'::date
ORDER BY id LIMIT 50;
