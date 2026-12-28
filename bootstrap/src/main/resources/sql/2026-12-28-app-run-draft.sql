-- Failed-work draft snapshots are referenced by the run that restores them.
ALTER TABLE t_app_run ADD COLUMN IF NOT EXISTS draft_run_id varchar(64);
