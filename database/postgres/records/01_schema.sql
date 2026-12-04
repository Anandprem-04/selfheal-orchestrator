-- =====================================================================
-- Records database: everything the orchestrator remembers
-- =====================================================================
-- Used by: orchestrator only (store/PostgresRecordStore.java).
-- Runs in its own container (records-db) on the control network, apart
-- from the business database, so a problem in one never affects the
-- other.
--
-- This file runs once, when records-db starts with an empty volume.
-- Every statement uses IF NOT EXISTS, so it is also safe to run again
-- by hand:
--     docker compose exec -T records-db psql -U selfheal -d selfheal < database/postgres/records/01_schema.sql
--
-- Retention (old rows removed each night by store/RetentionJob.java):
--     decisions 90 days, action_journal 30 days, restarts 30 days,
--     alerts 90 days, minute_summary 14 days, deployments 90 days,
--     audit 365 days, captured_logs 14 days,
--     estimates and open preflight_results are kept.
-- All times are TIMESTAMPTZ and are written in UTC.
-- =====================================================================

-- ---------------------------------------------------------------------
-- decisions: one row per repair decision
-- ---------------------------------------------------------------------
-- An incident is one failure of one replica. If the first repair does
-- not work, the next attempt is a new row with the same incident_id and
-- attempt + 1. options holds every action that was considered, with
-- its feasibility and its cost parts, so each choice can be explained.
CREATE TABLE IF NOT EXISTS decisions (
    id             BIGSERIAL     PRIMARY KEY,
    incident_id    VARCHAR(40)   NOT NULL,
    attempt        SMALLINT      NOT NULL CHECK (attempt >= 1),
    service        VARCHAR(80)   NOT NULL,
    replica_slot   VARCHAR(120)  NOT NULL,     -- for example selfheal-payment-1
    container_id   VARCHAR(80),
    failure_type   VARCHAR(30)   NOT NULL,     -- CRASH, OUT_OF_MEMORY, NO_ANSWER, DEGRADED
    reason         TEXT          NOT NULL DEFAULT '',
    options        JSONB         NOT NULL DEFAULT '[]'::jsonb,
    chosen_action  VARCHAR(30),                -- REROUTE, RESTART, REPLACE, or NULL when none was possible
    chosen_cost    NUMERIC(12,3),
    outcome        VARCHAR(20)   NOT NULL DEFAULT 'PENDING'
                   CHECK (outcome IN ('PENDING', 'SUCCEEDED', 'FAILED', 'SKIPPED', 'ABANDONED')),
    outcome_note   TEXT          NOT NULL DEFAULT '',
    detected_at    TIMESTAMPTZ   NOT NULL,
    decided_at     TIMESTAMPTZ   NOT NULL,
    finished_at    TIMESTAMPTZ,
    recovery_ms    BIGINT                      -- detection to healthy again
);

CREATE INDEX IF NOT EXISTS idx_decisions_service_time ON decisions (service, decided_at DESC);
CREATE INDEX IF NOT EXISTS idx_decisions_incident     ON decisions (incident_id);
CREATE INDEX IF NOT EXISTS idx_decisions_time         ON decisions (decided_at DESC);

-- ---------------------------------------------------------------------
-- action_journal: every repair step, written before it runs
-- ---------------------------------------------------------------------
-- A step is inserted with status STARTED and updated to DONE or FAILED
-- afterwards. After a crash, recover/Reconciler.java reads the STARTED
-- rows and finishes or undoes them.
CREATE TABLE IF NOT EXISTS action_journal (
    id            BIGSERIAL     PRIMARY KEY,
    incident_id   VARCHAR(40)   NOT NULL,
    service       VARCHAR(80)   NOT NULL,
    replica_slot  VARCHAR(120)  NOT NULL,
    container_id  VARCHAR(80),
    step          VARCHAR(30)   NOT NULL,      -- ROUTE_REMOVE, DRAIN, RESTART, STOP_OLD, RENAME_OLD, CREATE_NEW, START_NEW, REMOVE_OLD, ROLLBACK
    status        VARCHAR(20)   NOT NULL
                  CHECK (status IN ('STARTED', 'DONE', 'FAILED', 'ABANDONED')),
    detail        JSONB         NOT NULL DEFAULT '{}'::jsonb,
    started_at    TIMESTAMPTZ   NOT NULL,
    finished_at   TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_journal_open     ON action_journal (started_at) WHERE status = 'STARTED';
CREATE INDEX IF NOT EXISTS idx_journal_incident ON action_journal (incident_id);

-- ---------------------------------------------------------------------
-- estimates: learned recovery time and success chance
-- ---------------------------------------------------------------------
-- One row per service and action. Updated after every repair:
--   expected_seconds  <- 0.7 x old + 0.3 x measured   (on success)
--   success_chance    <- old / 2                      (on failure)
--   success_chance    <- old + 0.1 x (0.99 - old)     (on success)
CREATE TABLE IF NOT EXISTS estimates (
    service           VARCHAR(80)   NOT NULL,
    action            VARCHAR(30)   NOT NULL,
    expected_seconds  NUMERIC(10,3) NOT NULL CHECK (expected_seconds >= 0),
    success_chance    NUMERIC(6,5)  NOT NULL CHECK (success_chance > 0 AND success_chance <= 1),
    samples           INTEGER       NOT NULL DEFAULT 0,
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (service, action)
);

-- ---------------------------------------------------------------------
-- restarts: every restart or replace done by the orchestrator
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS restarts (
    id            BIGSERIAL     PRIMARY KEY,
    service       VARCHAR(80)   NOT NULL,
    replica_slot  VARCHAR(120)  NOT NULL,
    container_id  VARCHAR(80),
    action        VARCHAR(30)   NOT NULL,      -- RESTART or REPLACE
    cause         VARCHAR(30)   NOT NULL,      -- the failure type
    restarted_at  TIMESTAMPTZ   NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_restarts_slot_time ON restarts (replica_slot, restarted_at DESC);

-- ---------------------------------------------------------------------
-- alerts: every alert, per channel
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS alerts (
    id            BIGSERIAL     PRIMARY KEY,
    level         VARCHAR(10)   NOT NULL CHECK (level IN ('INFO', 'WARNING', 'CRITICAL')),
    kind          VARCHAR(40)   NOT NULL,      -- REPLICA_FAILED, RECOVERED, NEEDS_ATTENTION, SHARED_FAILURE, ...
    service       VARCHAR(80),
    replica_slot  VARCHAR(120),
    title         VARCHAR(200)  NOT NULL,
    message       TEXT          NOT NULL,
    channel       VARCHAR(20)   NOT NULL,      -- DASHBOARD, EMAIL
    status        VARCHAR(20)   NOT NULL
                  CHECK (status IN ('SENT', 'QUEUED', 'FAILED', 'SUPPRESSED')),
    attempts      INTEGER       NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ   NOT NULL,
    sent_at       TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_alerts_time ON alerts (created_at DESC);

-- ---------------------------------------------------------------------
-- minute_summary: one row per replica per minute
-- ---------------------------------------------------------------------
-- Readings arrive every 2 seconds and stay in memory; only this summary
-- is written to disk. Used for charts and for the research data.
CREATE TABLE IF NOT EXISTS minute_summary (
    replica_slot     VARCHAR(120)  NOT NULL,
    minute           TIMESTAMPTZ   NOT NULL,
    service          VARCHAR(80)   NOT NULL,
    state            VARCHAR(30)   NOT NULL,   -- state at the end of the minute
    checks           INTEGER       NOT NULL DEFAULT 0,
    failed_checks    INTEGER       NOT NULL DEFAULT 0,
    avg_response_ms  NUMERIC(10,2),
    max_response_ms  INTEGER,
    requests         INTEGER       NOT NULL DEFAULT 0,   -- from the gateway
    errors           INTEGER       NOT NULL DEFAULT 0,
    cpu_pct          NUMERIC(6,2),
    memory_mb        NUMERIC(10,2),
    PRIMARY KEY (replica_slot, minute)
);

CREATE INDEX IF NOT EXISTS idx_minute_summary_service ON minute_summary (service, minute DESC);

-- ---------------------------------------------------------------------
-- preflight_results: configuration problems found in a service
-- ---------------------------------------------------------------------
-- One row per service and rule while the problem exists. When a later
-- check no longer finds it, fixed_at is set.
CREATE TABLE IF NOT EXISTS preflight_results (
    id          BIGSERIAL     PRIMARY KEY,
    service     VARCHAR(80)   NOT NULL,
    rule_id     VARCHAR(40)   NOT NULL,
    level       VARCHAR(10)   NOT NULL CHECK (level IN ('ERROR', 'WARNING')),
    message     TEXT          NOT NULL,
    first_seen  TIMESTAMPTZ   NOT NULL,
    last_seen   TIMESTAMPTZ   NOT NULL,
    fixed_at    TIMESTAMPTZ
);

-- Only one open finding per service and rule
CREATE UNIQUE INDEX IF NOT EXISTS uq_preflight_open
    ON preflight_results (service, rule_id) WHERE fixed_at IS NULL;

-- ---------------------------------------------------------------------
-- deployments: version changes noticed in Docker
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS deployments (
    id            BIGSERIAL     PRIMARY KEY,
    service       VARCHAR(80)   NOT NULL,
    old_image_id  VARCHAR(100),
    new_image_id  VARCHAR(100)  NOT NULL,
    old_version   VARCHAR(60),
    new_version   VARCHAR(60),
    outcome       VARCHAR(20)   NOT NULL DEFAULT 'IN_PROGRESS'
                  CHECK (outcome IN ('IN_PROGRESS', 'SUCCEEDED', 'FAILED')),
    started_at    TIMESTAMPTZ   NOT NULL,
    finished_at   TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_deployments_service ON deployments (service, started_at DESC);

-- ---------------------------------------------------------------------
-- audit: who did what on the dashboard or API
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS audit (
    id         BIGSERIAL     PRIMARY KEY,
    actor      VARCHAR(80)   NOT NULL,
    action     VARCHAR(60)   NOT NULL,         -- LOGIN, LOGIN_FAILED, CHAOS, BRAKE_RESUMED, ...
    target     VARCHAR(160)  NOT NULL DEFAULT '',
    detail     JSONB         NOT NULL DEFAULT '{}'::jsonb,
    source_ip  VARCHAR(64)   NOT NULL DEFAULT '',
    at         TIMESTAMPTZ   NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_time ON audit (at DESC);

-- ---------------------------------------------------------------------
-- captured_logs: masked log lines saved with a failure
-- ---------------------------------------------------------------------
-- Only for services with the label selfheal.logs.capture: "true".
-- Lines are masked before they are written (notify/LogMasker.java).
CREATE TABLE IF NOT EXISTS captured_logs (
    id            BIGSERIAL     PRIMARY KEY,
    incident_id   VARCHAR(40)   NOT NULL,
    service       VARCHAR(80)   NOT NULL,
    replica_slot  VARCHAR(120)  NOT NULL,
    lines         TEXT          NOT NULL,
    captured_at   TIMESTAMPTZ   NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_captured_logs_incident ON captured_logs (incident_id);
