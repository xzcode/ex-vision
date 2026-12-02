package io.exvision.media;

import java.util.List;
import java.util.Map;

/** Replaceable control-plane adapter. Video packets never pass through this interface. */
public interface MediaEngine {
    List<Map<String, Object>> paths();
    List<String> configuredPaths();
    void putPath(String path, Map<String, Object> configuration, boolean exists);
    void deletePath(String path);
}
