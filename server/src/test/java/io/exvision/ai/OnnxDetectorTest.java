package io.exvision.ai;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class OnnxDetectorTest {
    @TempDir Path temporary;
    @Test void performsNativeInferenceOnAnInputDependentGraphAndRejectsWrongChecksum() throws Exception {
        byte[] model=Base64.getMimeDecoder().decode(getClass().getResourceAsStream("/ai/luminance.onnx.base64").readAllBytes());
        Path file=temporary.resolve("fixture.onnx"),labels=temporary.resolve("labels.txt");Files.write(file,model);Files.writeString(labels,"person\n");
        String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(model));
        try(var detector=new OnnxDetector(settings(file,labels,digest))){
            assertThat(detector.status().ready()).isTrue();
            BufferedImage white=new BufferedImage(32,32,BufferedImage.TYPE_INT_RGB);var g=white.createGraphics();g.setColor(Color.WHITE);g.fillRect(0,0,32,32);g.dispose();
            List<Detection> detections=detector.detect(white);
            assertThat(detections).hasSize(1);assertThat(detections.getFirst().confidence()).isCloseTo(0.9,within(0.00001));
            assertThat(detections.getFirst().x1()).isEqualTo(0.25);assertThat(detections.getFirst().y2()).isEqualTo(0.75);
            assertThat(detector.detect(new BufferedImage(32,32,BufferedImage.TYPE_INT_RGB))).isEmpty();
        }
        try(var detector=new OnnxDetector(settings(file,labels,"0".repeat(64)))){
            assertThat(detector.status().ready()).isFalse();assertThat(detector.status().state()).isEqualTo("MODEL_UNAVAILABLE");
            assertThatThrownBy(()->detector.detect(new BufferedImage(32,32,BufferedImage.TYPE_INT_RGB))).hasMessage("Local AI model is unavailable");
        }
    }
    @Test void normalizesLetterboxCoordinatesAndSuppressesOnlySameClassOverlaps() throws Exception {
        var image=new BufferedImage(320,160,BufferedImage.TYPE_INT_RGB);var frame=OnnxDetector.prepare(image,640);
        // Three raw YOLO candidates: two overlapping people and one car at the same position.
        float[][] raw={{320,322,320},{320,320,320},{320,320,320},{160,160,160},{.9f,.8f,.1f},{.1f,.1f,.85f}};
        List<Detection> result=OnnxDetector.decode(raw,frame,List.of("person","car"),"YOLO_RAW");
        assertThat(result).hasSize(2);assertThat(result.getFirst().x1()).isEqualTo(.25);
        assertThat(result.getFirst().y1()).isEqualTo(.25);assertThat(result.getFirst().y2()).isEqualTo(.75);
        assertThat(result).extracting(Detection::label).containsExactly("person","car");
        assertThatThrownBy(()->OnnxDetector.decode(new float[][]{{1},{2,3}},frame,List.of("person"),"YOLO_RAW")).hasMessage("Invalid raw detections");
    }
    static AiSettings settings(Path model,Path labels,String sha){return new AiSettings(true,model.toString(),sha,labels.toString(),"XYXY_NMS",32,1,5,10,30,"ffmpeg","rtsp://127.0.0.1:8554");}
}
