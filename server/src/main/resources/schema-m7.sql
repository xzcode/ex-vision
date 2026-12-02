CREATE TABLE IF NOT EXISTS vision_gb_device (
  device_id VARCHAR(20) PRIMARY KEY,
  name VARCHAR(160) NOT NULL,
  password_cipher VARCHAR(2048) NOT NULL,
  enabled BOOLEAN NOT NULL,
  timezone VARCHAR(80) NOT NULL,
  updated_at VARCHAR(40) NOT NULL
);
CREATE TABLE IF NOT EXISTS vision_gb_channel (
  device_id VARCHAR(20) NOT NULL,
  channel_id VARCHAR(20) NOT NULL,
  name VARCHAR(160) NOT NULL,
  online BOOLEAN NOT NULL,
  manufacturer VARCHAR(160) NOT NULL,
  camera_id VARCHAR(36),
  updated_at VARCHAR(40) NOT NULL,
  PRIMARY KEY(device_id, channel_id)
);
CREATE TABLE IF NOT EXISTS vision_gb_session (
  session_id VARCHAR(36) PRIMARY KEY,
  bridge_api VARCHAR(4096) NOT NULL,
  payload TEXT NOT NULL
);
