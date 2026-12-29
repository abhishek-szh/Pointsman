-- Pointsman schema. PostgreSQL is the only source of truth for job state.

-- ---------------------------------------------------------------- identity
CREATE TABLE organizations (
    id         uuid PRIMARY KEY,
    name       varchar(120) NOT NULL,
    slug       varchar(80)  NOT NULL UNIQUE,
    created_at timestamptz  NOT NULL DEFAULT now()
);

CREATE TABLE users (
    id            uuid PRIMARY KEY,
    email         varchar(254) NOT NULL,
    display_name  varchar(120) NOT NULL,
    password_hash varchar(200) NOT NULL,
    super_admin   boolean      NOT NULL DEFAULT false,
    enabled       boolean      NOT NULL DEFAULT true,
    created_at    timestamptz  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_users_email ON users (lower(email));

CREATE TABLE organization_members (
    id              uuid PRIMARY KEY,
    organization_id uuid        NOT NULL REFERENCES organizations (id),
    user_id         uuid        NOT NULL REFERENCES users (id),
    role            varchar(30) NOT NULL CHECK (role IN ('ORGANIZATION_ADMIN', 'DEVELOPER', 'VIEWER')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (organization_id, user_id)
);
CREATE INDEX ix_members_user ON organization_members (user_id);

-- One row per issued refresh token; all rotations of one login share family_id.
CREATE TABLE refresh_tokens (
    id              uuid PRIMARY KEY,
    family_id       uuid        NOT NULL,
    user_id         uuid        NOT NULL REFERENCES users (id),
    organization_id uuid        NOT NULL REFERENCES organizations (id),
    token_hash      char(64)    NOT NULL UNIQUE,
    created_at      timestamptz NOT NULL DEFAULT now(),
    expires_at      timestamptz NOT NULL,
    used_at         timestamptz,
    revoked_at      timestamptz
);
CREATE INDEX ix_refresh_family ON refresh_tokens (family_id);
CREATE INDEX ix_refresh_user ON refresh_tokens (user_id, organization_id) WHERE revoked_at IS NULL;

-- ---------------------------------------------------------------- queues and retry policies
CREATE TABLE queues (
    id                    uuid PRIMARY KEY,
    organization_id       uuid             NOT NULL REFERENCES organizations (id),
    name                  varchar(80)      NOT NULL,
    max_depth             int              NOT NULL DEFAULT 100000 CHECK (max_depth > 0),
    max_concurrency       int CHECK (max_concurrency > 0),
    rate_limit_per_minute int CHECK (rate_limit_per_minute > 0),
    paused                boolean          NOT NULL DEFAULT false,
    -- token bucket, refilled lazily by the dispatcher while it holds the row lock
    rate_tokens           double precision NOT NULL DEFAULT 0,
    rate_refilled_at      timestamptz      NOT NULL DEFAULT now(),
    last_dispatched_at    timestamptz      NOT NULL DEFAULT 'epoch',
    created_at            timestamptz      NOT NULL DEFAULT now(),
    UNIQUE (organization_id, name),
    UNIQUE (organization_id, id)
);

CREATE TABLE retry_policies (
    id               uuid PRIMARY KEY,
    organization_id  uuid             NOT NULL REFERENCES organizations (id),
    name             varchar(80)      NOT NULL,
    max_attempts     int              NOT NULL CHECK (max_attempts BETWEEN 1 AND 50),
    initial_delay_ms bigint           NOT NULL CHECK (initial_delay_ms >= 0),
    multiplier       double precision NOT NULL CHECK (multiplier >= 1),
    max_delay_ms     bigint           NOT NULL CHECK (max_delay_ms >= initial_delay_ms),
    dead_letter      boolean          NOT NULL DEFAULT true,
    created_at       timestamptz      NOT NULL DEFAULT now(),
    UNIQUE (organization_id, name),
    UNIQUE (organization_id, id)
);

-- ---------------------------------------------------------------- workflow definitions
CREATE TABLE workflows (
    id                uuid PRIMARY KEY,
    organization_id   uuid         NOT NULL REFERENCES organizations (id),
    name              varchar(120) NOT NULL,
    description       varchar(1000),
    status            varchar(20)  NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'PAUSED', 'INACTIVE')),
    active_version_id uuid,
    created_by        uuid REFERENCES users (id),
    created_at        timestamptz  NOT NULL DEFAULT now(),
    updated_at        timestamptz  NOT NULL DEFAULT now(),
    lock_version      bigint       NOT NULL DEFAULT 0,
    UNIQUE (organization_id, name),
    UNIQUE (organization_id, id)
);

CREATE TABLE workflow_versions (
    id             uuid PRIMARY KEY,
    workflow_id    uuid        NOT NULL REFERENCES workflows (id),
    version_number int         NOT NULL,
    status         varchar(20) NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED')),
    created_at     timestamptz NOT NULL DEFAULT now(),
    published_at   timestamptz,
    UNIQUE (workflow_id, version_number)
);
ALTER TABLE workflows ADD CONSTRAINT fk_active_version FOREIGN KEY (active_version_id) REFERENCES workflow_versions (id);

CREATE TABLE workflow_nodes (
    id              uuid PRIMARY KEY,
    version_id      uuid             NOT NULL REFERENCES workflow_versions (id),
    node_key        varchar(60)      NOT NULL,
    name            varchar(120)     NOT NULL,
    type            varchar(20)      NOT NULL CHECK (type IN ('TASK', 'CONDITION', 'DELAY')),
    task_type       varchar(80),
    config          jsonb            NOT NULL DEFAULT '{}',
    priority        varchar(10)      NOT NULL DEFAULT 'NORMAL' CHECK (priority IN ('HIGH', 'NORMAL', 'LOW')),
    timeout_ms      bigint           NOT NULL DEFAULT 60000 CHECK (timeout_ms > 0),
    queue_id        uuid REFERENCES queues (id),
    retry_policy_id uuid REFERENCES retry_policies (id),
    position_x      double precision NOT NULL DEFAULT 0,
    position_y      double precision NOT NULL DEFAULT 0,
    UNIQUE (version_id, node_key),
    CHECK (type <> 'TASK' OR task_type IS NOT NULL)
);

CREATE TABLE workflow_edges (
    id         uuid PRIMARY KEY,
    version_id uuid        NOT NULL REFERENCES workflow_versions (id),
    source_key varchar(60) NOT NULL,
    target_key varchar(60) NOT NULL,
    branch     boolean, -- only for edges leaving a CONDITION node
    FOREIGN KEY (version_id, source_key) REFERENCES workflow_nodes (version_id, node_key),
    FOREIGN KEY (version_id, target_key) REFERENCES workflow_nodes (version_id, node_key),
    CHECK (source_key <> target_key),
    UNIQUE NULLS NOT DISTINCT (version_id, source_key, target_key, branch)
);

-- Published versions are immutable even for code that bypasses the service layer.
CREATE FUNCTION reject_published_version_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    vid uuid;
BEGIN
    IF TG_TABLE_NAME = 'workflow_versions' THEN
        IF OLD.status = 'PUBLISHED' THEN
            RAISE EXCEPTION 'workflow version % is published and immutable', OLD.id USING ERRCODE = 'restrict_violation';
        END IF;
    ELSE
        vid := CASE WHEN TG_OP = 'INSERT' THEN NEW.version_id ELSE OLD.version_id END;
        IF EXISTS (SELECT 1 FROM workflow_versions WHERE id = vid AND status = 'PUBLISHED') THEN
            RAISE EXCEPTION 'workflow version % is published and immutable', vid USING ERRCODE = 'restrict_violation';
        END IF;
    END IF;
    RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER trg_versions_immutable BEFORE UPDATE OR DELETE ON workflow_versions
    FOR EACH ROW EXECUTE FUNCTION reject_published_version_change();
CREATE TRIGGER trg_nodes_immutable BEFORE INSERT OR UPDATE OR DELETE ON workflow_nodes
    FOR EACH ROW EXECUTE FUNCTION reject_published_version_change();
CREATE TRIGGER trg_edges_immutable BEFORE INSERT OR UPDATE OR DELETE ON workflow_edges
    FOR EACH ROW EXECUTE FUNCTION reject_published_version_change();

-- ---------------------------------------------------------------- schedules
CREATE TABLE schedules (
    id              uuid PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organizations (id),
    name            varchar(120) NOT NULL,
    workflow_id     uuid,
    task_type       varchar(80),
    payload         jsonb        NOT NULL DEFAULT '{}',
    priority        varchar(10)  NOT NULL DEFAULT 'NORMAL' CHECK (priority IN ('HIGH', 'NORMAL', 'LOW')),
    cron            varchar(120), -- NULL means one-shot at next_fire_at
    timezone        varchar(60)  NOT NULL DEFAULT 'UTC',
    enabled         boolean      NOT NULL DEFAULT true,
    next_fire_at    timestamptz,
    last_fire_at    timestamptz,
    last_error      varchar(1000),
    created_at      timestamptz  NOT NULL DEFAULT now(),
    UNIQUE (organization_id, name),
    FOREIGN KEY (organization_id, workflow_id) REFERENCES workflows (organization_id, id),
    CHECK ((workflow_id IS NULL) <> (task_type IS NULL)),
    CHECK (NOT enabled OR next_fire_at IS NOT NULL)
);
CREATE INDEX ix_schedules_due ON schedules (next_fire_at) WHERE enabled;

-- ---------------------------------------------------------------- runtime
CREATE TABLE workflow_runs (
    id              uuid PRIMARY KEY,
    organization_id uuid        NOT NULL,
    workflow_id     uuid        NOT NULL,
    version_id      uuid        NOT NULL REFERENCES workflow_versions (id),
    status          varchar(20) NOT NULL CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    trigger_type    varchar(20) NOT NULL CHECK (trigger_type IN ('MANUAL', 'SCHEDULE')),
    input           jsonb       NOT NULL DEFAULT '{}',
    idempotency_key varchar(200),
    correlation_id  varchar(64) NOT NULL,
    trace_parent    varchar(60),
    started_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    finished_at     timestamptz,
    UNIQUE (organization_id, idempotency_key),
    FOREIGN KEY (organization_id, workflow_id) REFERENCES workflows (organization_id, id)
);
CREATE INDEX ix_runs_list ON workflow_runs (organization_id, started_at DESC);
CREATE INDEX ix_runs_workflow ON workflow_runs (workflow_id, started_at DESC);
CREATE INDEX ix_runs_active ON workflow_runs (updated_at) WHERE status = 'RUNNING';

CREATE TABLE workers (
    id                uuid PRIMARY KEY,
    name              varchar(120) NOT NULL,
    status            varchar(20)  NOT NULL CHECK (status IN ('ONLINE', 'DRAINING', 'OFFLINE')),
    task_types        text[]       NOT NULL,
    max_concurrency   int          NOT NULL CHECK (max_concurrency > 0),
    active_count      int          NOT NULL DEFAULT 0,
    -- Kafka partitions this worker currently consumes: {"topic": [0, 3]}. Used to route to a chosen worker.
    partitions        jsonb        NOT NULL DEFAULT '{}',
    registered_at     timestamptz  NOT NULL DEFAULT now(),
    last_heartbeat_at timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX ix_workers_live ON workers (last_heartbeat_at) WHERE status <> 'OFFLINE';

-- A job is one logical unit of work. It keeps its identity across attempts.
CREATE TABLE jobs (
    id                 uuid PRIMARY KEY,
    organization_id    uuid             NOT NULL REFERENCES organizations (id),
    run_id             uuid REFERENCES workflow_runs (id),
    node_key           varchar(60),
    kind               varchar(20)      NOT NULL DEFAULT 'TASK' CHECK (kind IN ('TASK', 'CONDITION', 'DELAY')),
    name               varchar(120)     NOT NULL,
    task_type          varchar(80),
    queue_id           uuid             NOT NULL,
    payload            jsonb            NOT NULL DEFAULT '{}',
    result             jsonb,
    status             varchar(20)      NOT NULL CHECK (status IN ('PENDING', 'QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED',
                                                                   'RETRYING', 'CANCELLED', 'TIMED_OUT', 'DEAD_LETTERED')),
    priority           varchar(10)      NOT NULL CHECK (priority IN ('HIGH', 'NORMAL', 'LOW')),
    attempt            int              NOT NULL DEFAULT 0,
    max_attempts       int              NOT NULL,
    retry_limit        int              NOT NULL, -- attempts granted per (re)play; max_attempts grows by this on replay
    initial_delay_ms   bigint           NOT NULL,
    multiplier         double precision NOT NULL,
    max_delay_ms       bigint           NOT NULL,
    dead_letter        boolean          NOT NULL,
    timeout_ms         bigint           NOT NULL CHECK (timeout_ms > 0),
    available_at       timestamptz      NOT NULL DEFAULT now(),
    dispatch_order     timestamptz      NOT NULL DEFAULT now(),
    dispatch_id        uuid,   -- identifies the latest hand-off; stale Kafka messages carry an older one
    assigned_worker_id uuid REFERENCES workers (id),
    idempotency_key    varchar(200),
    correlation_id     varchar(64)      NOT NULL,
    trace_parent       varchar(60),
    cancel_requested   boolean          NOT NULL DEFAULT false,
    error_code         varchar(60),
    error_message      varchar(2000),
    created_at         timestamptz      NOT NULL DEFAULT now(),
    queued_at          timestamptz,
    started_at         timestamptz,
    finished_at        timestamptz,
    UNIQUE (run_id, node_key),
    UNIQUE (organization_id, idempotency_key),
    FOREIGN KEY (organization_id, queue_id) REFERENCES queues (organization_id, id),
    CHECK (kind <> 'TASK' OR task_type IS NOT NULL)
);
CREATE INDEX ix_jobs_dispatch ON jobs (queue_id, dispatch_order) WHERE status IN ('PENDING', 'RETRYING') AND kind = 'TASK';
CREATE INDEX ix_jobs_delay_due ON jobs (available_at) WHERE status = 'PENDING' AND kind = 'DELAY';
CREATE INDEX ix_jobs_inflight ON jobs (queue_id) WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX ix_jobs_queued ON jobs (queued_at) WHERE status = 'QUEUED';
CREATE INDEX ix_jobs_list ON jobs (organization_id, created_at DESC);
CREATE INDEX ix_jobs_status ON jobs (organization_id, status, created_at DESC);
CREATE INDEX ix_jobs_finished ON jobs (organization_id, finished_at) WHERE finished_at IS NOT NULL;

-- Priority with aging: a higher priority is worth a head start, so LOW work is delayed but never starved.
CREATE FUNCTION set_dispatch_order() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.dispatch_order := NEW.available_at - CASE NEW.priority
        WHEN 'HIGH' THEN interval '60 minutes' WHEN 'NORMAL' THEN interval '30 minutes' ELSE interval '0' END;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_jobs_dispatch_order BEFORE INSERT OR UPDATE OF available_at, priority ON jobs
    FOR EACH ROW EXECUTE FUNCTION set_dispatch_order();

-- One attempt of a job by one worker, protected by a lease.
CREATE TABLE job_executions (
    id               uuid PRIMARY KEY,
    job_id           uuid        NOT NULL REFERENCES jobs (id),
    organization_id  uuid        NOT NULL REFERENCES organizations (id),
    attempt          int         NOT NULL,
    worker_id        uuid        NOT NULL REFERENCES workers (id),
    status           varchar(20) NOT NULL CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED')),
    lease_expires_at timestamptz NOT NULL,
    deadline_at      timestamptz NOT NULL,
    started_at       timestamptz NOT NULL DEFAULT now(),
    finished_at      timestamptz,
    error_code       varchar(60),
    error_message    varchar(2000),
    UNIQUE (job_id, attempt)
);
-- The database itself refuses a second concurrent owner.
CREATE UNIQUE INDEX uq_one_running_execution ON job_executions (job_id) WHERE status = 'RUNNING';
CREATE INDEX ix_exec_lease ON job_executions (lease_expires_at) WHERE status = 'RUNNING';
CREATE INDEX ix_exec_worker ON job_executions (worker_id) WHERE status = 'RUNNING';

CREATE TABLE execution_logs (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    organization_id uuid          NOT NULL REFERENCES organizations (id),
    job_id          uuid          NOT NULL REFERENCES jobs (id),
    attempt         int           NOT NULL,
    level           varchar(10)   NOT NULL CHECK (level IN ('INFO', 'WARN', 'ERROR')),
    message         varchar(4000) NOT NULL,
    created_at      timestamptz   NOT NULL DEFAULT now()
);
CREATE INDEX ix_logs_job ON execution_logs (job_id, id);

CREATE TABLE audit_events (
    id              uuid PRIMARY KEY,
    organization_id uuid REFERENCES organizations (id),
    user_id         uuid REFERENCES users (id), -- NULL for actions taken by the platform itself
    action          varchar(60) NOT NULL,
    resource_type   varchar(40) NOT NULL,
    resource_id     varchar(80),
    details         jsonb       NOT NULL DEFAULT '{}',
    created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_list ON audit_events (organization_id, created_at DESC);

-- Transactional outbox: rows are deleted once Kafka has acknowledged them.
CREATE TABLE outbox_events (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic          varchar(120) NOT NULL,
    partition_no   int,
    message_key    varchar(80)  NOT NULL,
    payload        text         NOT NULL,
    correlation_id varchar(64),
    trace_parent   varchar(60),
    created_at     timestamptz  NOT NULL DEFAULT now()
);

-- Business table written by the ledger.record task; its key makes retries effectively-once.
CREATE TABLE ledger_entries (
    idempotency_key varchar(80) PRIMARY KEY,
    organization_id uuid          NOT NULL REFERENCES organizations (id),
    account         varchar(80)   NOT NULL,
    amount          numeric(19, 4) NOT NULL,
    created_at      timestamptz   NOT NULL DEFAULT now()
);
