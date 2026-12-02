package io.exvision.media;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

public final class RecordingSchedule {
    private RecordingSchedule() {}
    /** Overnight periods belong to their starting weekday. Equal times mean the full chosen day. */
    public static boolean active(String mode, List<Integer> days, String start, String end, String timezone, Instant now) {
        if ("CONTINUOUS".equals(mode)) return true;
        if (!"SCHEDULED".equals(mode)) return false;
        ZonedDateTime local = now.atZone(ZoneId.of(timezone));
        LocalTime from = LocalTime.parse(start), to = LocalTime.parse(end), time = local.toLocalTime();
        int today = local.getDayOfWeek().getValue(), yesterday = local.minusDays(1).getDayOfWeek().getValue();
        if (from.equals(to)) return days.contains(today);
        if (from.isBefore(to)) return days.contains(today) && !time.isBefore(from) && time.isBefore(to);
        return (!time.isBefore(from) && days.contains(today)) || (time.isBefore(to) && days.contains(yesterday));
    }
}
