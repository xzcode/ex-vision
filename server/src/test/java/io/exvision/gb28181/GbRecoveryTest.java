package io.exvision.gb28181;

import io.exvision.camera.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GbRecoveryTest {
    @Test void restartClosesOnlyJournaledReceiverAndPreservesAnIndependentlyEditedCamera(){
        GbRepository repo=mock(GbRepository.class);GbMediaBridge bridge=mock(GbMediaBridge.class);CameraService cameras=mock(CameraService.class);GbSettings settings=GbProtocolTest.settings();
        String id="407fb88f-5826-4bd3-bdda-9da385800c96",cameraId="5143f845-d147-4280-aeb7-1f220a1dec81";
        var receiver=new GbMediaBridge.Receiver("exv_"+id.replace("-",""),30000,"rtsp://127.0.0.1:8555/rtp/exv_"+id.replace("-",""));
        var session=new GbService.Session(id,GbProtocolTest.DEVICE,GbProtocolTest.CHANNEL,"persisted-call","<sip:34020000002000000001@3402000000>;tag=local","<sip:34020000001320000002@3402000000>;tag=remote","sip:34020000001320000002@3402000000",42,receiver,cameraId,false,Long.MAX_VALUE,"127.0.0.1",39099);
        when(repo.storedSessions(settings.bridgeApi)).thenReturn(List.of(session));
        Camera edited=new Camera(cameraId,"Edited camera","Default","rtsp://127.0.0.1:8554/independent","","","",false,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",Instant.now(),Instant.now());when(cameras.get(cameraId)).thenReturn(edited);
        GbService service=new GbService(settings,repo,bridge,cameras);service.start();try{
            verify(bridge).close(receiver);verify(repo,never()).forgetSession(id);verify(cameras).retireOwnedSource(cameraId,receiver.rtsp(),false);verify(cameras,never()).update(anyString(),any());verify(cameras,never()).delete(anyString());assertThat(service.sessions()).isEmpty();
        }finally{service.close();}
    }
    @Test void rejectsAnSdpAnswerThatDeclinesTheOfferedVideoProfile(){
        assertThatThrownBy(()->GbService.validateAnswer("",123)).isInstanceOf(io.exvision.common.ApiException.class);
        assertThatThrownBy(()->GbService.validateAnswer("v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 PS/90000\r\n",123)).isInstanceOf(io.exvision.common.ApiException.class);
        assertThatThrownBy(()->GbService.validateAnswer("v=0\r\nm=video 30000 RTP/AVP 96\r\na=rtpmap:96 PS/90000\r\ny=0000000124\r\n",123)).isInstanceOf(io.exvision.common.ApiException.class);
        GbService.validateAnswer("v=0\r\nm=video 30000 RTP/AVP 96\r\na=rtpmap:96 PS/90000\r\na=sendonly\r\ny=0000000123\r\n",123);
    }
}
