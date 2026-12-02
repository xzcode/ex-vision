package io.exvision.ai;

/** Coordinates are normalized to the original scene, before model letterboxing. */
public record Detection(String label, double confidence, double x1, double y1, double x2, double y2) {
    public Detection {
        if (label == null || label.isBlank() || !Double.isFinite(confidence) || confidence < 0 || confidence > 1
            || !Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(x2) || !Double.isFinite(y2)
            || x1 < 0 || y1 < 0 || x2 > 1 || y2 > 1 || x1 >= x2 || y1 >= y2)
            throw new IllegalArgumentException("Invalid detection");
    }
}
