package io.exvision.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Operator-controlled local inference configuration. No model is downloaded by the server. */
@Component
public class AiSettings {
    public final boolean enabled;
    public final String model, modelSha256, labels, format, ffmpeg, rtspBase;
    public final int size, threads, inferenceSeconds, frameSeconds, retentionDays;

    public AiSettings(@Value("${VISION_AI_ENABLED:false}") boolean enabled,
                      @Value("${VISION_AI_MODEL:}") String model,
                      @Value("${VISION_AI_MODEL_SHA256:}") String modelSha256,
                      @Value("${VISION_AI_LABELS:}") String labels,
                      @Value("${VISION_AI_FORMAT:YOLO_RAW}") String format,
                      @Value("${VISION_AI_SIZE:640}") int size,
                      @Value("${VISION_AI_THREADS:2}") int threads,
                      @Value("${VISION_AI_INFERENCE_SECONDS:5}") int inferenceSeconds,
                      @Value("${VISION_AI_FRAME_SECONDS:10}") int frameSeconds,
                      @Value("${VISION_AI_RETENTION_DAYS:30}") int retentionDays,
                      @Value("${VISION_FFMPEG:ffmpeg}") String ffmpeg,
                      @Value("${VISION_AI_RTSP_BASE:rtsp://127.0.0.1:8554}") String rtspBase) {
        if (size < 32 || size > 1280 || size % 32 != 0 || threads < 1 || threads > 8
            || inferenceSeconds < 1 || inferenceSeconds > 30 || frameSeconds < 2 || frameSeconds > 30
            || retentionDays < 1 || retentionDays > 3650) throw new IllegalArgumentException("Invalid AI resource configuration");
        if (!java.util.Set.of("YOLO_RAW", "XYXY_NMS").contains(format)) throw new IllegalArgumentException("AI format must be YOLO_RAW or XYXY_NMS");
        this.enabled=enabled;this.model=model;this.modelSha256=modelSha256;this.labels=labels;this.format=format;
        this.size=size;this.threads=threads;this.inferenceSeconds=inferenceSeconds;this.frameSeconds=frameSeconds;
        this.retentionDays=retentionDays;this.ffmpeg=ffmpeg;this.rtspBase=rtspBase.replaceAll("/+$", "");
    }
}
