-- Активные вопросы. После доставки удаляем текст, дедупликация остаётся в processed_update.
CREATE TABLE question_job (
    update_id bigint PRIMARY KEY,
    user_id bigint NOT NULL UNIQUE REFERENCES app_user(telegram_id) ON DELETE CASCADE,
    chat_id bigint NOT NULL,
    question text NOT NULL,
    accepted_at timestamptz NOT NULL DEFAULT now(),
    stage text NOT NULL DEFAULT 'process' CHECK (stage IN ('process','deliver')),
    available_at timestamptz NOT NULL DEFAULT now(),
    attempt integer NOT NULL DEFAULT 0
);
CREATE INDEX question_job_due ON question_job(stage, available_at, update_id);

CREATE TABLE answer_outbox (
    update_id bigint PRIMARY KEY REFERENCES question_job ON DELETE CASCADE,
    answer_text text NOT NULL,
    answer_id bigint REFERENCES answer_log ON DELETE SET NULL,
    next_part integer NOT NULL DEFAULT 0,
    prepared_at timestamptz NOT NULL DEFAULT now()
);
