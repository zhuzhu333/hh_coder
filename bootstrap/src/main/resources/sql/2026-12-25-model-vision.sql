-- Marks model configurations that accept image input (vision/multimodal models).
-- Existing configurations default to 0 so screenshots are not sent to text-only models.
ALTER TABLE t_model_config
    ADD COLUMN IF NOT EXISTS supports_vision smallint NOT NULL DEFAULT 0;
