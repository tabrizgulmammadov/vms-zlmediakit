-- ===== roles & users (per agreed schema: roles separate, FK on users) =====
CREATE TABLE roles (
    id          BIGSERIAL PRIMARY KEY,
    name        TEXT NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at  TIMESTAMPTZ
);

CREATE TABLE users (
    id          BIGSERIAL PRIMARY KEY,
    username    TEXT NOT NULL UNIQUE,
    password    TEXT NOT NULL,
    role_id     BIGINT NOT NULL REFERENCES roles(id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at  TIMESTAMPTZ
);

-- ===== cameras: rtsp_url unique, no stream_key =====
CREATE TABLE cameras (
    id              BIGSERIAL PRIMARY KEY,
    name            TEXT NOT NULL,
    rtsp_url        TEXT NOT NULL UNIQUE,
    rtsp_substream_url TEXT,
    enabled         BOOLEAN NOT NULL DEFAULT TRUE,
    recording       BOOLEAN NOT NULL DEFAULT TRUE,
    region          TEXT NOT NULL DEFAULT 'default',
    -- runtime/orchestration state (denormalized for fast reads; Redis is source of live truth)
    assigned_node   TEXT,                 -- zlm-origin pod name, e.g. zlm-origin-3
    stream_state    TEXT NOT NULL DEFAULT 'OFFLINE',  -- OFFLINE | ASSIGNED | PUBLISHING | ERROR
    last_error      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at      TIMESTAMPTZ
);
CREATE INDEX idx_cameras_assigned_node ON cameras(assigned_node) WHERE deleted_at IS NULL;
CREATE INDEX idx_cameras_state ON cameras(stream_state) WHERE deleted_at IS NULL;

CREATE TABLE user_cameras (
    user_id     BIGINT NOT NULL REFERENCES users(id),
    camera_id   BIGINT NOT NULL REFERENCES cameras(id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, camera_id)
);

-- ===== media nodes (registered ZLM origin pods) =====
CREATE TABLE media_nodes (
    id              TEXT PRIMARY KEY,      -- pod name
    host            TEXT NOT NULL,         -- pod DNS / IP
    api_port        INT  NOT NULL,
    alive           BOOLEAN NOT NULL DEFAULT TRUE,
    last_keepalive  TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at      TIMESTAMPTZ
);

-- ===== recording chunks: partitioned by day, BRIN on start_time =====
CREATE TABLE camera_records (
    id           BIGINT GENERATED ALWAYS AS IDENTITY,
    camera_id    BIGINT NOT NULL,
    start_time   TIMESTAMPTZ NOT NULL,
    duration_ms  BIGINT NOT NULL,
    file_path    TEXT NOT NULL,            -- single field; replaced in place after H.265 transcode
    codec        TEXT NOT NULL DEFAULT 'h264',
    size_bytes   BIGINT,
    node_id      TEXT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at   TIMESTAMPTZ,
    PRIMARY KEY (camera_id, start_time),   -- dedupe safety net + partition key compatible
    UNIQUE (camera_id, start_time)
) PARTITION BY RANGE (start_time);

CREATE INDEX idx_camera_records_brin ON camera_records USING BRIN (start_time);

-- today's + tomorrow's partitions; a scheduled job (PartitionMaintenance) creates future ones
DO $$
DECLARE d DATE := CURRENT_DATE;
BEGIN
  FOR i IN 0..7 LOOP
    EXECUTE format(
      'CREATE TABLE IF NOT EXISTS camera_records_%s PARTITION OF camera_records FOR VALUES FROM (%L) TO (%L)',
      to_char(d + i, 'YYYYMMDD'), d + i, d + i + 1);
  END LOOP;
END $$;

INSERT INTO roles(name) VALUES ('ADMIN'), ('OPERATOR'), ('VIEWER');
