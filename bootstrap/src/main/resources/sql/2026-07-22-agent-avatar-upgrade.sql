ALTER TABLE t_agent
    ADD COLUMN IF NOT EXISTS avatar_url varchar(512) DEFAULT NULL;

COMMENT ON COLUMN t_agent.avatar_url IS 'Agent avatar URL';
