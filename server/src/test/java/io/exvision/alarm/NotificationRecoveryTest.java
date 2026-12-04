package io.exvision.alarm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.exvision.camera.*;
import io.exvision.common.SecretStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationRecoveryTest {
    @TempDir Path temp;
    Camera camera(){return new Camera(UUID.randomUUID().toString(),"Gate","Default","rtsp://127.0.0.1/main","","","",false,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",Instant.now(),Instant.now());}
    @Test void signedDeliveryRetriesAfterRestartWithStableEventIdAndNoSecretInViews()throws Exception {
        var db=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).addScript("schema.sql").build();
        var receiver=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var bodies=new CopyOnWriteArrayList<String>();var ids=new CopyOnWriteArrayList<String>();var signatures=new CopyOnWriteArrayList<String>();
        String secret="fixture-signing-secret-with-at-least-32-characters";
        receiver.createContext("/event/private-path",exchange->{
            String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);bodies.add(body);ids.add(exchange.getRequestHeaders().getFirst("X-EX-Vision-Id"));
            try{signatures.add(NotificationService.signature(secret,exchange.getRequestHeaders().getFirst("X-EX-Vision-Timestamp"),body));}catch(Exception e){throw new java.io.IOException(e);}
            assertThat(exchange.getRequestHeaders().getFirst("X-EX-Vision-Signature")).isEqualTo("sha256="+signatures.getLast());
            exchange.sendResponseHeaders(bodies.size()==1?503:204,-1);exchange.close();
        });receiver.start();
        NotificationService first=null,recovered=null;
        try {
            var jdbc=new JdbcTemplate(db);var cameras=mock(CameraService.class);var c=camera();when(cameras.get(c.id())).thenReturn(c);
            var actions=new AlarmActions(jdbc,cameras,true);var alarms=new AlarmService(jdbc,cameras,actions);var secrets=new SecretStore(temp.toString());
            first=new NotificationService(jdbc,secrets,new ObjectMapper());
            String url="http://127.0.0.1:"+receiver.getAddress().getPort()+"/event/private-path";
            var config=first.configure(new NotificationService.Input(true,url,secret));
            assertThat(config.origin()).doesNotContain("private-path");assertThat(config.hasSecret()).isTrue();
            assertThat(jdbc.queryForObject("SELECT secret_cipher FROM vision_webhook",String.class)).startsWith("v1.").doesNotContain(secret);
            actions.save(c.id(),new AlarmActions.Settings(c.id(),true,3,5,true));
            var alarm=alarms.recordAi(c,"rule","Person at gate",Instant.now());
            first.deliver(alarm.id());assertThat(first.history().getFirst().status()).isEqualTo("QUEUED");
            first.close();first=null;
            jdbc.update("UPDATE vision_delivery SET status='SENDING',next_attempt=0 WHERE alarm_id=?",alarm.id());
            recovered=new NotificationService(jdbc,new SecretStore(temp.toString()),new ObjectMapper());
            recovered.deliver(alarm.id());
            assertThat(recovered.history().getFirst().status()).isEqualTo("DELIVERED");assertThat(recovered.history().getFirst().attempts()).isEqualTo(2);
            assertThat(ids).containsExactly(alarm.id(),alarm.id());assertThat(bodies.get(0)).isEqualTo(bodies.get(1)).doesNotContain(secret,url,"rtsp://");
            assertThat(actions.window(alarm.id())).isPresent();
            assertThatThrownBy(()->NotificationService.validate("http://169.254.169.254/latest/meta-data")).hasMessageContaining("Invalid");
            assertThatThrownBy(()->NotificationService.validate("https://user:password@example.com/event")).hasMessageContaining("Invalid");
        }finally{if(first!=null)first.close();if(recovered!=null)recovered.close();receiver.stop(0);db.shutdown();}
    }
    @Test void alarmCaptureAndNotificationIntentShareTheDatabaseTransaction()throws Exception {
        var db=new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).addScript("schema.sql").build();
        try {
            var jdbc=new JdbcTemplate(db);var cameras=mock(CameraService.class);var c=camera();when(cameras.get(c.id())).thenReturn(c);
            var actions=new AlarmActions(jdbc,cameras,true);var alarms=new AlarmService(jdbc,cameras,actions);
            actions.save(c.id(),new AlarmActions.Settings(c.id(),true,5,10,true));
            jdbc.update("INSERT INTO vision_webhook VALUES(1,TRUE,'cipher','cipher','revision')");
            var tx=new TransactionTemplate(new DataSourceTransactionManager(db));
            assertThatThrownBy(()->tx.execute(status->{alarms.recordAi(c,"rule","Detection",Instant.now());throw new IllegalStateException("simulate rollback");})).isInstanceOf(IllegalStateException.class);
            for(String table:List.of("vision_alarm","vision_alarm_capture","vision_delivery"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class)).isZero();
            tx.execute(status->alarms.recordAi(c,"rule","Detection",Instant.now()));
            for(String table:List.of("vision_alarm","vision_alarm_capture","vision_delivery"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class)).isEqualTo(1);
        }finally{db.shutdown();}
    }
}
