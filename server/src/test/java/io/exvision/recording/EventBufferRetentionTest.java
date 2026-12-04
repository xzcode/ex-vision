package io.exvision.recording;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.exvision.alarm.*;
import io.exvision.camera.*;
import io.exvision.media.MediaService;
import io.exvision.storage.StorageService;
import java.nio.file.*;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EventBufferRetentionTest {
    @TempDir Path temp;
    @Test void rollingBufferKeepsAlarmWindowsAndLeasesWithoutDeletingOrdinaryArchives()throws Exception {
        var database=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).addScript("schema.sql").build();
        try {
            var db=new JdbcTemplate(database);var json=new ObjectMapper();var storage=new StorageService(db,json,temp.resolve("recordings").toString(),"");
            String id=UUID.randomUUID().toString();Instant now=Instant.now();
            var c=new Camera(id,"Gate","Default","rtsp://127.0.0.1/main","","","",false,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",now,now);
            var cameras=mock(CameraService.class);when(cameras.get(id)).thenReturn(c);when(cameras.list()).thenReturn(List.of(c));
            var actions=new AlarmActions(db,cameras,true);actions.save(id,new AlarmActions.Settings(id,true,10,5,false));
            var media=mock(MediaService.class);when(media.online()).thenReturn(true);
            var recordings=new RecordingService(db,storage,cameras,media,json,"ffprobe",actions);
            var captured=add(db,id,true,now.minusSeconds(92),4);var expired=add(db,id,true,now.minusSeconds(60),4);var recent=add(db,id,true,now.minusSeconds(15),4);var archive=add(db,id,false,now.minusSeconds(86400),4);var leased=add(db,id,true,now.minusSeconds(50),4);
            var event=new AlarmService.Alarm(UUID.randomUUID().toString(),id,"Gate","AI_DETECTION","Person",now.minusSeconds(90),now.minusSeconds(90),null);
            actions.enqueue(event,c);recordings.lease(List.of(recordings.get(leased)));
            recordings.scan();
            assertThat(count(db,captured)).isEqualTo(1);assertThat(count(db,expired)).isZero();assertThat(count(db,recent)).isEqualTo(1);assertThat(count(db,archive)).isEqualTo(1);assertThat(count(db,leased)).isEqualTo(1);
            // A reconstructed service uses the same durable capture intent, rather than relying on in-memory pins.
            var restartedActions=new AlarmActions(db,cameras,true);var restarted=new RecordingService(db,storage,cameras,media,json,"ffprobe",restartedActions);
            restarted.scan();assertThat(count(db,captured)).isEqualTo(1);assertThat(count(db,leased)).isZero();assertThat(count(db,archive)).isEqualTo(1);
            assertThat(RecordingService.cameraIdFromDirectory("buf_cam_"+id.replace("-",""))).isEqualTo(id);
            assertThat(RecordingService.cameraIdFromDirectory("buf_"+id.replace("-",""))).isEqualTo(id);
        }finally{database.shutdown();}
    }
    String add(JdbcTemplate db,String camera,boolean buffer,Instant start,int seconds)throws Exception {
        String directory=(buffer?"buf_cam_":"cam_")+camera.replace("-","");String name=DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSSSSS").withZone(ZoneOffset.UTC).format(start)+".mp4";
        Path target=temp.resolve("recordings").resolve(directory).resolve(name);Files.createDirectories(target.getParent());Files.write(target,new byte[64]);
        String id=UUID.randomUUID().toString();db.update("INSERT INTO vision_segment(id,camera_id,pool_id,relative_path,start_ms,end_ms,duration,file_bytes,buffer_only) VALUES(?,?,?,?,?,?,?,?,?)",id,camera,"default",directory+"/"+name,start.toEpochMilli(),start.plusSeconds(seconds).toEpochMilli(),seconds,64,buffer);return id;
    }
    int count(JdbcTemplate db,String id){return db.queryForObject("SELECT COUNT(*) FROM vision_segment WHERE id=?",Integer.class,id);}
}
