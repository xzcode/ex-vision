CREATE TABLE IF NOT EXISTS vision_admin (
    singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
    username VARCHAR(64) NOT NULL UNIQUE,
    password_hash VARCHAR(512) NOT NULL,
    created_at VARCHAR(40) NOT NULL
);
CREATE TABLE IF NOT EXISTS vision_session (
    token_hash VARCHAR(64) PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    expires_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS vision_session_expiry ON vision_session(expires_at);
CREATE TABLE IF NOT EXISTS vision_camera (
    id VARCHAR(36) PRIMARY KEY,
    name VARCHAR(160) NOT NULL,
    group_name VARCHAR(160) NOT NULL,
    rtsp_url VARCHAR(4096) NOT NULL,
    sub_stream_url VARCHAR(4096) NOT NULL,
    onvif_url VARCHAR(4096) NOT NULL,
    username VARCHAR(256) NOT NULL,
    password_cipher VARCHAR(4096) NOT NULL,
    enabled BOOLEAN NOT NULL,
    recording_mode VARCHAR(16) NOT NULL,
    retention_days INTEGER NOT NULL,
    timezone VARCHAR(100) NOT NULL,
    schedule_start VARCHAR(5) NOT NULL,
    schedule_end VARCHAR(5) NOT NULL,
    schedule_days VARCHAR(30) NOT NULL,
    created_at VARCHAR(40) NOT NULL,
    updated_at VARCHAR(40) NOT NULL
);
