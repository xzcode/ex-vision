package io.exvision.camera;

import java.util.List;

public record CameraRequest(String name, String groupName, String rtspUrl, String subStreamUrl,
        String onvifUrl, String username, String password, Boolean enabled, String recordingMode,
        Integer retentionDays, String timezone, String scheduleStart, String scheduleEnd,
        List<Integer> scheduleDays) { }
