package io.exvision.alarm;

import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AlarmPersistenceTest {
    @Test void disabledServerRecordingDoesNotCreateAlarmCaptureWindows(){
        var db=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).addScript("schema.sql").build();
        try{
            var jdbc=new JdbcTemplate(db);
            var cameras=mock(CameraService.class);
            var camera=new Camera("c","Gate","Default","rtsp://127.0.0.1/main","","","",false,true,"CONTINUOUS",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",Instant.now(),Instant.now());
            when(cameras.get("c")).thenReturn(camera);
            var actions=new AlarmActions(jdbc,cameras,false);
            actions.save("c",new AlarmActions.Settings("c",true,10,20,false));
            assertThat(actions.get("c").recording()).isTrue();
            assertThat(actions.bufferedCameras()).isEmpty();
            var now=Instant.now();
            actions.enqueue(new AlarmService.Alarm("test-alarm","c","Gate","MOTION","motion",now,now,null),camera);
            assertThat(actions.window("test-alarm")).isEmpty();
        }finally{db.shutdown();}
    }
    @Test void ruleDedupAcknowledgmentAndHistoryArePersistent(){
        var db=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).addScript("schema.sql").build();
        try{
            var jdbc=new JdbcTemplate(db);
            var cameras=mock(CameraService.class);
            var camera=new Camera("c","Gate","Default","rtsp://127.0.0.1/main","","http://127.0.0.1/device","",false,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",Instant.now(),Instant.now());
            when(cameras.get("c")).thenReturn(camera);
            var alarms=new AlarmService(jdbc,cameras,new AlarmActions(jdbc,cameras,true));
            assertThat(alarms.getRule("c").enabled()).isFalse();
            alarms.record(camera,"MOTION","motion",Instant.now());
            assertThat(alarms.list(null,false,50,0)).isEmpty();
            alarms.saveRule("c",new AlarmService.Rule("c",true,true,false,true,30));
            alarms.record(camera,"MOTION","motion",Instant.now());
            alarms.record(camera,"MOTION","motion",Instant.now());
            alarms.record(camera,"TAMPER","tamper",Instant.now());
            assertThat(alarms.list("c",true,50,0)).hasSize(1);
            var event=alarms.list("c",true,50,0).getFirst();
            var ack=alarms.acknowledge(event.id());
            assertThat(ack.acknowledgedAt()).isNotNull();
            assertThat(alarms.acknowledge(event.id()).acknowledgedAt()).isEqualTo(ack.acknowledgedAt());
            var reopened=new AlarmService(jdbc,cameras,new AlarmActions(jdbc,cameras,true));
            assertThat(reopened.list(null,true,50,0)).isEmpty();
            assertThat(reopened.list("c",false,50,0)).hasSize(1);
        }finally{db.shutdown();}
    }
}
