package io.exvision.ai;

import io.exvision.alarm.AlarmService;
import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiPersistenceTest {
    @Test void persistsCooldownAcrossServiceRestartRejectsStaleRulesAndRollsBackFailedAlarm(){
        var db=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).addScript("schema.sql").addScript("schema-m8.sql").build();
        var cameras=mock(CameraService.class);var alarms=mock(AlarmService.class);var detector=mock(OnnxDetector.class);var frames=mock(AiFrameSource.class);
        var settings=new AiSettings(false,"","","","YOLO_RAW",640,1,5,10,30,"ffmpeg","rtsp://127.0.0.1:8554");
        Instant start=Instant.parse("2026-12-01T00:00:00Z");
        Camera camera=new Camera("c","Gate","Default","rtsp://127.0.0.1/main","","","",false,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",start,start);
        when(cameras.get("c")).thenReturn(camera);
        when(detector.status()).thenReturn(new OnnxDetector.Status(false,false,"DISABLED","","YOLO_RAW",640,List.of()));
        when(alarms.recordAi(eq(camera),anyString(),anyString(),any())).thenAnswer(call->new AlarmService.Alarm(java.util.UUID.randomUUID().toString(),"c","Gate","AI_DETECTION","ai",call.getArgument(3),Instant.now(),null));
        var jdbc=new JdbcTemplate(db);var tx=new DataSourceTransactionManager(db);
        AiService service=new AiService(jdbc,cameras,alarms,detector,frames,settings,tx),reopened=null;
        try{
            var input=new AiService.Rule(null,"c","Gate occupancy",true,"person",.7,0,0,1,1,1,0,30,2,null,null);
            var rule=service.save(null,input);var objects=List.of(new Detection("person",.9,.2,.2,.4,.4));
            service.evaluate(camera,List.of(rule),objects,start,0);
            assertThat(service.detections(null,50,0)).hasSize(1);
            reopened=new AiService(jdbc,cameras,alarms,detector,frames,settings,tx);
            reopened.evaluate(camera,List.of(rule),objects,start.plusSeconds(20),20000);
            assertThat(reopened.detections(null,50,0)).hasSize(1);
            reopened.evaluate(camera,List.of(rule),objects,start.plusSeconds(31),31000);
            assertThat(reopened.detections(null,50,0)).hasSize(2);
            var updated=reopened.save(rule.id(),input);
            reopened.evaluate(camera,List.of(rule),objects,start.plusSeconds(70),70000);
            assertThat(reopened.detections(null,50,0)).hasSize(2);
            when(alarms.recordAi(eq(camera),anyString(),anyString(),any())).thenThrow(new IllegalStateException("Database unavailable"));
            AiService current=reopened;
            assertThatThrownBy(()->current.evaluate(camera,List.of(updated),objects,start.plusSeconds(70),70000)).hasMessage("Database unavailable");
            assertThat(jdbc.queryForObject("SELECT last_fired_at FROM vision_ai_rule WHERE id=?",Long.class,rule.id())).isEqualTo(start.plusSeconds(31).toEpochMilli());
            reopened.delete(rule.id());assertThat(reopened.detections(null,50,0)).hasSize(2);
            verify(alarms,times(3)).recordAi(eq(camera),anyString(),anyString(),any());
        }finally{service.close();if(reopened!=null)reopened.close();db.shutdown();}
    }
}
