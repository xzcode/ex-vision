CREATE TABLE IF NOT EXISTS vision_ai_rule (
    id VARCHAR(36) PRIMARY KEY,
    camera_id VARCHAR(36) NOT NULL,
    name VARCHAR(160) NOT NULL,
    enabled BOOLEAN NOT NULL,
    label VARCHAR(80) NOT NULL,
    confidence DOUBLE PRECISION NOT NULL,
    region_x1 DOUBLE PRECISION NOT NULL,
    region_y1 DOUBLE PRECISION NOT NULL,
    region_x2 DOUBLE PRECISION NOT NULL,
    region_y2 DOUBLE PRECISION NOT NULL,
    minimum_objects INTEGER NOT NULL,
    dwell_seconds INTEGER NOT NULL,
    cooldown_seconds INTEGER NOT NULL,
    sample_seconds INTEGER NOT NULL,
    last_fired_at BIGINT,
    updated_at VARCHAR(40) NOT NULL
);
CREATE INDEX IF NOT EXISTS vision_ai_rule_camera ON vision_ai_rule(camera_id,enabled);
CREATE TABLE IF NOT EXISTS vision_ai_detection (
    id VARCHAR(36) PRIMARY KEY,
    rule_id VARCHAR(36) NOT NULL,
    rule_name VARCHAR(160) NOT NULL,
    camera_id VARCHAR(36) NOT NULL,
    camera_name VARCHAR(160) NOT NULL,
    label VARCHAR(80) NOT NULL,
    confidence DOUBLE PRECISION NOT NULL,
    box_x1 DOUBLE PRECISION NOT NULL,
    box_y1 DOUBLE PRECISION NOT NULL,
    box_x2 DOUBLE PRECISION NOT NULL,
    box_y2 DOUBLE PRECISION NOT NULL,
    object_count INTEGER NOT NULL,
    detected_at BIGINT NOT NULL,
    alarm_id VARCHAR(36) NOT NULL
);
CREATE INDEX IF NOT EXISTS vision_ai_detection_time ON vision_ai_detection(detected_at);
CREATE INDEX IF NOT EXISTS vision_ai_detection_camera ON vision_ai_detection(camera_id,detected_at);
