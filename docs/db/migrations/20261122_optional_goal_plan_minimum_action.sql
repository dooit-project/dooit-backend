-- DRAFT: review backup, schema and coordinated client/server rollout before manual application.
-- MySQL DDL may auto-commit. No data backfill or historical/PersonalSystem changes.
ALTER TABLE GOAL_PLAN_VERSION MODIFY COLUMN MINIMUM_ACTION_TEXT VARCHAR(500) NULL;
ALTER TABLE GOAL_PLAN_OCCURRENCE MODIFY COLUMN SNAPSHOT_MINIMUM_ACTION_TEXT VARCHAR(500) NULL;
-- Rollback to NOT NULL requires an explicit policy for any newly stored NULL rows;
-- do not invent minimum text or overwrite existing data for rollback.
