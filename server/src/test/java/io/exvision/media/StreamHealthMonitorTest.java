package io.exvision.media;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StreamHealthMonitorTest {
    @Test void distinguishesStartupIdleEngineOutageAndDebouncedStreamTransitions(){
        Instant rev=Instant.parse("2026-12-01T00:00:00Z");
        var first=StreamHealthMonitor.advance(null,rev,false,0,15000);
        assertThat(first.alarm()).isNull();
        var lost=StreamHealthMonitor.advance(first.state(),rev,false,15000,15000);
        assertThat(lost.alarm()).isEqualTo("STREAM_LOST");
        var repeat=StreamHealthMonitor.advance(lost.state(),rev,false,30000,15000);
        assertThat(repeat.alarm()).isNull();
        var outage=StreamHealthMonitor.advance(repeat.state(),rev,null,40000,15000);
        assertThat(outage.alarm()).isNull();
        var ready=StreamHealthMonitor.advance(outage.state(),rev,true,100000,15000);
        assertThat(ready.alarm()).isNull();
        assertThat(StreamHealthMonitor.advance(ready.state(),rev,true,115000,15000).alarm()).isEqualTo("STREAM_RECOVERED");
        var changed=StreamHealthMonitor.advance(ready.state(),rev.plusSeconds(1),true,115000,15000);
        assertThat(changed.alarm()).isNull();
        assertThat(StreamHealthMonitor.advance(changed.state(),rev.plusSeconds(1),true,130000,15000).alarm()).isNull();
    }
}
