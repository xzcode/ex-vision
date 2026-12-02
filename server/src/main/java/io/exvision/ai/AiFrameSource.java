package io.exvision.ai;

import io.exvision.camera.Camera;
import io.exvision.common.NetworkTargets;
import io.exvision.media.MediaTokenService;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Component;

/** Samples the existing shared media path. Long-term camera credentials never enter this process. */
@Component
public class AiFrameSource {
    private final AiSettings settings;
    private final MediaTokenService tokens;
    public AiFrameSource(AiSettings settings,MediaTokenService tokens){this.settings=settings;this.tokens=tokens;}
    public BufferedImage capture(Camera camera) throws IOException,InterruptedException {
        URI base=NetworkTargets.validate(settings.rtspBase,Set.of("rtsp","rtsps"),true);
        if(base.getRawQuery()!=null || (base.getPath()!=null&&!base.getPath().isEmpty()))throw new IOException("Invalid internal media endpoint");
        String id=UUID.fromString(camera.id()).toString();
        String path="cam_"+id.replace("-","")+(camera.subStreamUrl().isBlank()?"":"_sub");
        String source=base.toASCIIString()+"/"+path+"?token="+tokens.issue(path).token();
        List<String> command=List.of(settings.ffmpeg,"-hide_banner","-loglevel","error","-nostdin","-rtsp_transport","tcp",
            "-timeout",String.valueOf(settings.frameSeconds*1000000L),"-i",source,"-an","-frames:v","1",
            "-vf","scale="+settings.size+":"+settings.size+":force_original_aspect_ratio=decrease",
            "-c:v","png","-threads","1","-f","image2pipe","pipe:1");
        Process process=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        CompletableFuture<byte[]> output=new CompletableFuture<>();
        Thread reader=Thread.ofVirtual().name("vision-ai-frame").start(()->{
            try(var in=process.getInputStream();var bytes=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];int n;
                while((n=in.read(buffer))!=-1){if(bytes.size()+n>4*1024*1024)throw new IOException("Frame too large");bytes.write(buffer,0,n);}
                output.complete(bytes.toByteArray());
            }catch(IOException e){output.completeExceptionally(new IOException("Cannot capture frame"));process.destroyForcibly();}
        });
        try{
            if(!process.waitFor(settings.frameSeconds,TimeUnit.SECONDS))throw new IOException("Frame capture timed out");
            if(process.exitValue()!=0)throw new IOException("Media frame unavailable");
            byte[] encoded=output.get(2,TimeUnit.SECONDS);
            if(encoded.length<24)throw new IOException("Empty media frame");
            // PNG IHDR dimensions are checked before ImageIO allocates a decoded raster.
            if(encoded[0]!=(byte)137||encoded[1]!='P'||encoded[2]!='N'||encoded[3]!='G')throw new IOException("Invalid frame format");
            var dimensions=java.nio.ByteBuffer.wrap(encoded,16,8);int width=dimensions.getInt(),height=dimensions.getInt();
            if(width<1||height<1||width>settings.size||height>settings.size)throw new IOException("Invalid frame size");
            BufferedImage image=ImageIO.read(new ByteArrayInputStream(encoded));
            if(image==null)throw new IOException("Cannot decode frame");
            return image;
        }catch(ExecutionException|TimeoutException e){throw new IOException("Cannot read media frame");}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw e;}
        finally{
            process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();
            try{process.getInputStream().close();}catch(IOException ignored){}reader.interrupt();
        }
    }
}
