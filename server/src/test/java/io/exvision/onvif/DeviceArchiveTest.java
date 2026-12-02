package io.exvision.onvif;

import com.sun.net.httpserver.HttpServer;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceArchiveTest {
    @Test void profileGSearchEndsLeaseAndReplayIsOwnedWithoutReturningDeviceUri()throws Exception{
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);int port=server.getAddress().getPort();List<String> requests=new CopyOnWriteArrayList<>();
        server.createContext("/device",e->{String body=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);String result=body.contains("GetSystemDateAndTime")?"<GetSystemDateAndTimeResponse/>":"<GetServicesResponse>"+service(OnvifService.MEDIA1,port,"media")+service(DeviceArchiveService.SEARCH,port,"search")+service(DeviceArchiveService.REPLAY,port,"replay")+"</GetServicesResponse>";respond(e,result);});
        String info="<RecordingInformation><RecordingToken>rec&amp;1</RecordingToken><Source><Name>SD card</Name></Source><EarliestRecording>2026-12-01T00:00:00Z</EarliestRecording><LatestRecording>2026-12-02T23:00:00Z</LatestRecording><RecordingStatus>Recording</RecordingStatus></RecordingInformation>";
        server.createContext("/search",e->{String body=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);requests.add(body);respond(e,body.contains("FindRecordings")?"<FindRecordingsResponse><SearchToken>search&amp;1</SearchToken></FindRecordingsResponse>":body.contains("GetRecordingSearchResults")?"<GetRecordingSearchResultsResponse><ResultList><SearchState>Completed</SearchState>"+info+"</ResultList></GetRecordingSearchResultsResponse>":body.contains("GetRecordingInformation")?"<GetRecordingInformationResponse>"+info+"</GetRecordingInformationResponse>":"<EndSearchResponse/>");});
        server.createContext("/replay",e->{requests.add(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));respond(e,"<GetReplayUriResponse><Uri>rtsp://127.0.0.1:8554/private-recording</Uri></GetReplayUriResponse>");});server.start();
        try{CameraService cameras=mock(CameraService.class);when(cameras.get("fixture")).thenReturn(M6ProtocolTest.camera(port));when(cameras.onvifPassword("fixture")).thenReturn("camera-fixture-secret");DeviceArchiveService archives=new DeviceArchiveService(new DeviceControlService(cameras),cameras,"ffmpeg");
            var catalog=archives.recordings("fixture");assertThat(catalog.complete()).isTrue();assertThat(catalog.recordings()).hasSize(1);assertThat(catalog.recordings().getFirst().token()).isEqualTo("rec&1");assertThat(requests).anyMatch(x->x.contains("EndSearch")&&x.contains("search&amp;1"));
            var ticket=archives.prepare("fixture",new DeviceArchiveService.ReplayRequest("rec&1",Instant.parse("2026-12-02T00:00:00Z"),Instant.parse("2026-12-02T00:01:00Z")),"a".repeat(64));assertThat(ticket.url()).startsWith("/api/cameras/fixture/archive/replay/").doesNotContain("private-recording","camera-fixture-secret");
            assertThatThrownBy(()->archives.claim("fixture",ticket.id(),"b".repeat(64))).isInstanceOf(ApiException.class);var replay=archives.claim("fixture",ticket.id(),"a".repeat(64));assertThatThrownBy(()->archives.claim("fixture",ticket.id(),"a".repeat(64))).isInstanceOf(ApiException.class);replay.close();archives.close();
            assertThat(requests).anyMatch(x->x.contains("GetReplayUri")&&x.contains("rec&amp;1")&&x.contains("<tt:Protocol>RTSP</tt:Protocol>"));
        }finally{server.stop(0);}
    }
    @Test void cancelledReplayCannotAttachProcessesAfterCapacityWasReleased()throws Exception{
        var releases=new java.util.concurrent.atomic.AtomicInteger();var replay=new DeviceArchiveService.Replay("ticket","camera","owner","revision",URI.create("rtsp://127.0.0.1:8554/replay"),"user","password",Instant.now(),Instant.now().plusSeconds(30),releases::incrementAndGet);
        replay.claimed=true;replay.close();replay.close();DeviceArchiveService archives=new DeviceArchiveService(mock(DeviceControlService.class),mock(CameraService.class),"must-not-run-ffmpeg");
        assertThatThrownBy(()->archives.stream(replay)).isInstanceOf(java.io.IOException.class).hasMessageContaining("stopped");assertThat(releases).hasValue(1);assertThat(replay.process).isNull();assertThat(replay.relay).isNull();
    }
    private static String service(String ns,int port,String path){return "<Service><Namespace>"+ns+"</Namespace><XAddr>http://127.0.0.1:"+port+"/"+path+"</XAddr></Service>";}
    private static void respond(com.sun.net.httpserver.HttpExchange e,String body)throws java.io.IOException{byte[] bytes=("<s:Envelope xmlns:s='http://www.w3.org/2003/05/soap-envelope'><s:Body>"+body+"</s:Body></s:Envelope>").getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);e.close();}
}
