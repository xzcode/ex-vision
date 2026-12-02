package io.exvision.gb28181;

import io.exvision.camera.CameraRequest;
import io.exvision.camera.CameraService;
import io.exvision.common.SecretStore;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.*;

class CameraOwnershipTest {
    @TempDir Path data;
    @Test void cleanupComparesSourceInItsMutationAndCannotRetireAReassignedCamera()throws Exception{
        var ds=new DriverManagerDataSource("jdbc:h2:mem:camera-ownership-"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        var service=new CameraService(new JdbcTemplate(ds),new SecretStore(data.toString()));
        String source="rtsp://127.0.0.1:8555/rtp/exv_fixture";var camera=service.create(request("Imported",source));
        // A cleanup operation holds a stale ownership snapshot while an administrator edits the source.
        var stale=service.get(camera.id());service.update(camera.id(),request("Independent camera","rtsp://127.0.0.1:8554/independent"));
        assertThat(service.retireOwnedSource(stale.id(),stale.rtspUrl(),false)).isFalse();assertThat(service.retireOwnedSource(stale.id(),stale.rtspUrl(),true)).isFalse();
        var edited=service.get(camera.id());assertThat(edited.enabled()).isTrue();assertThat(edited.name()).isEqualTo("Independent camera");
        var owned=service.create(request("Owned",source));assertThat(service.retireOwnedSource(owned.id(),source,false)).isTrue();assertThat(service.get(owned.id()).enabled()).isFalse();assertThat(service.retireOwnedSource(owned.id(),source,true)).isTrue();
        assertThat(service.list()).extracting(c->c.id()).containsExactly(camera.id());
    }
    private static CameraRequest request(String name,String source){return new CameraRequest(name,"Default",source,"","","","",true,"OFF",30,"UTC","00:00","23:59",List.of(1,2,3,4,5,6,7));}
}
