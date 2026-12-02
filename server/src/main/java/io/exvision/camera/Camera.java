package io.exvision.camera;

import java.time.Instant;
import java.util.List;

public record Camera(String id, String name, String groupName, String rtspUrl, String subStreamUrl,
        String onvifUrl, String username, boolean hasPassword, boolean enabled, String recordingMode,
        int retentionDays, String timezone, String scheduleStart, String scheduleEnd,
        List<Integer> scheduleDays, String status, Instant createdAt, Instant updatedAt) { }
