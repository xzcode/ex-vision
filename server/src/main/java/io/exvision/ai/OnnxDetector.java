package io.exvision.ai;

import ai.onnxruntime.*;
import jakarta.annotation.PreDestroy;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;

/** A deliberately narrow, inspectable object-detection contract; no arbitrary model execution API. */
@Component
public class OnnxDetector implements AutoCloseable {
    public record Status(boolean enabled, boolean ready, String state, String modelSha256, String format,
                         int inputSize, List<String> labels) {}
    record Prepared(FloatBuffer pixels, double scale, int offsetX, int offsetY, int width, int height) {}
    private final AiSettings settings;
    private final ScheduledExecutorService timeout = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon(true).name("vision-ai-timeout").factory());
    private OrtEnvironment environment;
    private OrtSession session;
    private String inputName, outputName, digest="", state;
    private List<String> labels=List.of();

    public OnnxDetector(AiSettings settings) {
        this.settings=settings;this.state=settings.enabled?"MODEL_NOT_CONFIGURED":"DISABLED";
        if (!settings.enabled || settings.model.isBlank() || settings.labels.isBlank()) return;
        try { initialize();state="READY"; }
        catch (Exception | LinkageError e) { closeSession();state="MODEL_UNAVAILABLE"; }
    }
    private void initialize() throws Exception {
        Path model=Path.of(settings.model).toRealPath(), labelPath=Path.of(settings.labels).toRealPath();
        if (!Files.isRegularFile(model) || Files.size(model)>512L*1024*1024 || Files.size(model)<32
            || !Files.isRegularFile(labelPath) || Files.size(labelPath)>65536) throw new IOException("Invalid local model files");
        if (!settings.modelSha256.matches("[a-fA-F0-9]{64}")) throw new IOException("Model checksum is required");
        byte[] modelBytes=Files.readAllBytes(model);
        digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(modelBytes));
        if (!MessageDigest.isEqual(digest.getBytes(java.nio.charset.StandardCharsets.US_ASCII),settings.modelSha256.toLowerCase(Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.US_ASCII)))throw new IOException("Model checksum mismatch");
        labels=Files.readAllLines(labelPath).stream().map(String::trim).filter(s->!s.isEmpty()).toList();
        if(labels.isEmpty()||labels.size()>1000||new HashSet<>(labels).size()!=labels.size()
            ||labels.stream().anyMatch(s->s.length()>80||s.chars().anyMatch(c->c<32)))throw new IOException("Invalid labels");
        environment=OrtEnvironment.getEnvironment();
        try(var options=new OrtSession.SessionOptions()) {
            options.setInterOpNumThreads(1);options.setIntraOpNumThreads(settings.threads);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            // Loading the verified bytes also rejects unresolved external weight files.
            session=environment.createSession(modelBytes,options);
        }
        if(session.getNumInputs()!=1||session.getNumOutputs()!=1)throw new IOException("Expected one input and one output");
        inputName=session.getInputNames().iterator().next();outputName=session.getOutputNames().iterator().next();
        if(!(session.getInputInfo().get(inputName).getInfo() instanceof TensorInfo input)
            || input.type!=OnnxJavaType.FLOAT || !Arrays.equals(input.getShape(),new long[]{1,3,settings.size,settings.size}))throw new IOException("Invalid input contract");
        if(!(session.getOutputInfo().get(outputName).getInfo() instanceof TensorInfo output)||output.type!=OnnxJavaType.FLOAT)throw new IOException("Invalid output type");
        long[] shape=output.getShape();
        if(shape.length!=3||shape[0]!=1)throw new IOException("Invalid output rank");
        if(settings.format.equals("YOLO_RAW") && (shape[1]!=labels.size()+4 || shape[2]<1 || shape[2]>50000))throw new IOException("Invalid raw output contract");
        if(settings.format.equals("XYXY_NMS") && (shape[2]!=6 || shape[1]<1 || shape[1]>1000))throw new IOException("Invalid processed output contract");
    }
    public Status status(){return new Status(settings.enabled,session!=null,state,digest,settings.format,settings.size,labels);}

    /** One inference at a time bounds native memory and CPU independently of configured camera/rule count. */
    public synchronized List<Detection> detect(BufferedImage image) throws IOException {
        if(session==null)throw new IOException("Local AI model is unavailable");
        Prepared frame=prepare(image,settings.size);
        try(var input=OnnxTensor.createTensor(environment,frame.pixels,new long[]{1,3,settings.size,settings.size});
            var run=new OrtSession.RunOptions()) {
            var done=new java.util.concurrent.atomic.AtomicBoolean();
            ScheduledFuture<?> cancellation=timeout.schedule(()->{synchronized(run){if(!done.get())try{run.setTerminate(true);}catch(OrtException ignored){}}},settings.inferenceSeconds,TimeUnit.SECONDS);
            try(var result=session.run(Map.of(inputName,input),Set.of(outputName),run)) {
                Object value=result.get(outputName).orElseThrow().getValue();
                if(!(value instanceof float[][][] tensor)||tensor.length!=1)throw new IOException("Invalid inference output");
                return decode(tensor[0],frame,labels,settings.format);
            } finally { synchronized(run){done.set(true);cancellation.cancel(false);} }
        } catch(OrtException | RuntimeException e) { throw new IOException("Local inference failed"); }
    }
    static Prepared prepare(BufferedImage image,int size) {
        if(image==null||image.getWidth()<1||image.getHeight()<1||image.getWidth()>4096||image.getHeight()>4096)throw new IllegalArgumentException("Invalid frame dimensions");
        double scale=Math.min((double)size/image.getWidth(),(double)size/image.getHeight());
        int width=(int)Math.round(image.getWidth()*scale),height=(int)Math.round(image.getHeight()*scale);
        int offsetX=(size-width)/2,offsetY=(size-height)/2;
        BufferedImage resized=new BufferedImage(size,size,BufferedImage.TYPE_INT_RGB);Graphics2D g=resized.createGraphics();
        try {g.setColor(new Color(114,114,114));g.fillRect(0,0,size,size);g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(image,offsetX,offsetY,width,height,null);}finally{g.dispose();}
        int[] rgb=resized.getRGB(0,0,size,size,null,0,size);float[] data=new float[size*size*3];int plane=size*size;
        for(int i=0;i<plane;i++){data[i]=((rgb[i]>>16)&255)/255f;data[plane+i]=((rgb[i]>>8)&255)/255f;data[plane*2+i]=(rgb[i]&255)/255f;}
        return new Prepared(FloatBuffer.wrap(data),scale,offsetX,offsetY,image.getWidth(),image.getHeight());
    }
    static List<Detection> decode(float[][] values,Prepared frame,List<String> labels,String format) throws IOException {
        List<Detection> candidates=new ArrayList<>();
        if(format.equals("YOLO_RAW")) {
            if(values.length!=labels.size()+4||values[0].length>50000)throw new IOException("Invalid raw detections");
            int count=values[0].length;
            for(float[] row:values)if(row.length!=count)throw new IOException("Ragged raw detections");
            for(int n=0;n<count;n++){
                int label=0;float score=values[4][n];for(int c=1;c<labels.size();c++)if(values[4+c][n]>score){score=values[4+c][n];label=c;}
                if(score<0.05||!Float.isFinite(score)||score>1)continue;
                double w=values[2][n],h=values[3][n];
                add(candidates,labels.get(label),score,values[0][n]-w/2,values[1][n]-h/2,values[0][n]+w/2,values[1][n]+h/2,frame);
            }
            candidates.sort(Comparator.comparingDouble(Detection::confidence).reversed());
            if(candidates.size()>3000)candidates=new ArrayList<>(candidates.subList(0,3000));
            List<Detection> kept=new ArrayList<>();
            for(Detection next:candidates){if(kept.stream().noneMatch(d->d.label().equals(next.label())&&iou(d,next)>0.45))kept.add(next);if(kept.size()==300)break;}
            return List.copyOf(kept);
        }
        if(values.length>1000)throw new IOException("Too many processed detections");
        for(float[] row:values) {
            if(row.length!=6)throw new IOException("Invalid processed detections");
            int label=(int)row[5];
            if(row[5]!=label||label<0||label>=labels.size()||row[4]<0.05||row[4]>1||!Float.isFinite(row[4]))continue;
            add(candidates,labels.get(label),row[4],row[0],row[1],row[2],row[3],frame);
        }
        candidates.sort(Comparator.comparingDouble(Detection::confidence).reversed());
        return List.copyOf(candidates.subList(0,Math.min(300,candidates.size())));
    }
    private static void add(List<Detection> out,String label,double score,double x1,double y1,double x2,double y2,Prepared f){
        double left=Math.max(0,(x1-f.offsetX)/f.scale/f.width),top=Math.max(0,(y1-f.offsetY)/f.scale/f.height);
        double right=Math.min(1,(x2-f.offsetX)/f.scale/f.width),bottom=Math.min(1,(y2-f.offsetY)/f.scale/f.height);
        if(Double.isFinite(left)&&Double.isFinite(top)&&Double.isFinite(right)&&Double.isFinite(bottom)&&left<right&&top<bottom)out.add(new Detection(label,score,left,top,right,bottom));
    }
    static double iou(Detection a,Detection b){
        double area=Math.max(0,Math.min(a.x2(),b.x2())-Math.max(a.x1(),b.x1()))*Math.max(0,Math.min(a.y2(),b.y2())-Math.max(a.y1(),b.y1()));
        return area/((a.x2()-a.x1())*(a.y2()-a.y1())+(b.x2()-b.x1())*(b.y2()-b.y1())-area);
    }
    private void closeSession(){if(session!=null){try{session.close();}catch(OrtException ignored){}session=null;}}
    @PreDestroy @Override public synchronized void close(){timeout.shutdownNow();closeSession();}
}
