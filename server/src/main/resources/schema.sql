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

CREATE TABLE IF NOT EXISTS vision_alarm_rule (
    camera_id VARCHAR(36) PRIMARY KEY,
    enabled BOOLEAN NOT NULL,
    motion BOOLEAN NOT NULL,
    tamper BOOLEAN NOT NULL,
    connection BOOLEAN NOT NULL,
    cooldown_seconds INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS vision_alarm (
    id VARCHAR(36) PRIMARY KEY,
    camera_id VARCHAR(36) NOT NULL,
    camera_name VARCHAR(160) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    topic VARCHAR(512) NOT NULL,
    event_at BIGINT NOT NULL,
    received_at BIGINT NOT NULL,
    acknowledged_at BIGINT
);
CREATE INDEX IF NOT EXISTS vision_alarm_received ON vision_alarm(received_at);
CREATE INDEX IF NOT EXISTS vision_alarm_camera_kind ON vision_alarm(camera_id,kind,received_at);

CREATE TABLE IF NOT EXISTS vision_alarm_action (
    camera_id VARCHAR(36) PRIMARY KEY,
    recording BOOLEAN NOT NULL,
    pre_seconds INTEGER NOT NULL,
    post_seconds INTEGER NOT NULL,
    notify_webhook BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS vision_alarm_capture (
    alarm_id VARCHAR(36) PRIMARY KEY,
    camera_id VARCHAR(36) NOT NULL,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL,
    expires_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS vision_capture_camera_time ON vision_alarm_capture(camera_id,start_ms,end_ms);
CREATE TABLE IF NOT EXISTS vision_webhook (
    singleton_id INTEGER PRIMARY KEY CHECK (singleton_id=1),
    enabled BOOLEAN NOT NULL,
    url_cipher VARCHAR(8192) NOT NULL,
    secret_cipher VARCHAR(4096) NOT NULL,
    revision VARCHAR(36) NOT NULL
);
CREATE TABLE IF NOT EXISTS vision_delivery (
    alarm_id VARCHAR(36) PRIMARY KEY,
    revision VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INTEGER NOT NULL,
    next_attempt BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    message VARCHAR(512) NOT NULL
);
CREATE INDEX IF NOT EXISTS vision_delivery_due ON vision_delivery(status,next_attempt);
