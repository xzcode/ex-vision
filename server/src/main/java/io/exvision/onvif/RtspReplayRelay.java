package io.exvision.onvif;

import io.exvision.common.NetworkTargets;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** One local FFmpeg client, one validated camera connection; credentials never enter a process argument. */
final class RtspReplayRelay implements AutoCloseable {
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.SSS'Z'").withZone(ZoneOffset.UTC);
    private final ServerSocket listener;private final URI source;private final String user,password,clockRange;
    private final String token=UUID.randomUUID().toString().replace("-","");
    private final Map<String,URI> targets=new ConcurrentHashMap<>();
    private final Map<String,CompletableFuture<Message>> pending=new ConcurrentHashMap<>();
    private volatile Socket local,remote;private volatile boolean closed;
    private String challenge="";private int nonceCount;private int cseq;
    private record Message(String first,Map<String,String> headers,byte[] body,CountDownLatch delivered){Message(String first,Map<String,String> headers,byte[] body){this(first,headers,body,new CountDownLatch(1));}}
    RtspReplayRelay(URI source,String user,String password,Instant from,Instant to)throws IOException{
        this.source=NetworkTargets.validate(source.toString(),Set.of("rtsp","rtsps"),true);this.user=user;this.password=password;
        this.clockRange="clock="+CLOCK.format(from)+"-"+CLOCK.format(to);
        listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));listener.setSoTimeout(15000);
        targets.put("/"+token+"/entry",source);targets.put("/"+token+"/",source);
        Thread.ofVirtual().name("onvif-replay-relay").start(this::run);
    }
    String localUrl(){return "rtsp://127.0.0.1:"+listener.getLocalPort()+"/"+token+"/entry";}
    private void run(){try{
        Socket accepted=listener.accept();synchronized(this){if(closed){accepted.close();return;}local=accepted;}listener.close();local.setSoTimeout(15000);local.setTcpNoDelay(true);
        Socket upstream=new Socket();synchronized(this){if(closed){upstream.close();return;}remote=upstream;}remote.connect(new InetSocketAddress(source.getHost(),source.getPort()<0?(source.getScheme().equals("rtsps")?322:554):source.getPort()),4000);remote.setSoTimeout(10000);
        if(source.getScheme().equals("rtsps")){SSLSocket tls=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(remote,source.getHost(),source.getPort()<0?322:source.getPort(),true);SSLParameters parameters=tls.getSSLParameters();parameters.setEndpointIdentificationAlgorithm("HTTPS");tls.setSSLParameters(parameters);synchronized(this){if(closed){tls.close();return;}remote=tls;}tls.startHandshake();}
        Thread.ofVirtual().name("onvif-replay-media").start(this::upstream);
        InputStream in=local.getInputStream();
        while(!closed){int first=in.read();if(first<0)break;if(first=='$'){byte[] frame=interleaved(in);synchronized(remote){remote.getOutputStream().write('$');remote.getOutputStream().write(frame);remote.getOutputStream().flush();}continue;}
            Message request=read(in,first);String[] parts=request.first.split(" ",3);if(parts.length!=3||!parts[2].equals("RTSP/1.0"))throw new IOException();
            String method=parts[0];if(!Set.of("OPTIONS","DESCRIBE","SETUP","PLAY","PAUSE","GET_PARAMETER","TEARDOWN").contains(method))throw new IOException();
            URI wanted=URI.create(parts[1]);URI target=targets.get(wanted.getRawPath());if(target==null)throw new IOException("Unknown relay track");
            Map<String,String> headers=new LinkedHashMap<>(request.headers);String localSeq=headers.get("cseq");headers.remove("authorization");headers.remove("host");headers.remove("content-length");
            if(method.equals("SETUP")){if(!headers.getOrDefault("transport","").contains("RTP/AVP/TCP"))throw new IOException("Replay requires interleaved TCP");headers.put("require","onvif-replay");}
            if(method.equals("PLAY")){headers.put("require","onvif-replay");headers.put("range",clockRange);headers.put("rate-control","no");headers.put("scale","1.0");}
            Message response=exchange(method,target,headers,request.body);
            if(response.first.startsWith("RTSP/1.0 401")&&!user.isBlank()){
                response.delivered.countDown();challenge=response.headers.getOrDefault("www-authenticate","");nonceCount=0;response=exchange(method,target,headers,request.body);
            }
            if(response.first.startsWith("RTSP/1.0 3"))throw new IOException("Replay redirect denied");
            Map<String,String> out=new LinkedHashMap<>(response.headers);out.put("cseq",localSeq);out.remove("www-authenticate");out.remove("content-length");byte[] body=response.body;
            if(method.equals("DESCRIBE")&&response.first.startsWith("RTSP/1.0 200")){
                URI base=source;String advertised=out.getOrDefault("content-base",out.getOrDefault("content-location",""));if(!advertised.isBlank())base=sameHost(source.resolve(advertised));
                else if(!base.getPath().endsWith("/"))base=URI.create(base+"/");
                String sdp=new String(body,StandardCharsets.UTF_8);StringBuilder rewritten=new StringBuilder();int track=0;
                for(String line:sdp.split("\r?\n")){if(line.startsWith("a=control:")&&!line.equals("a=control:*")){String control=line.substring(10);URI u=sameHost(base.resolve(control));String name="track"+(track++);targets.put("/"+token+"/"+name,u);line="a=control:"+name;}rewritten.append(line).append("\r\n");}
                body=rewritten.toString().getBytes(StandardCharsets.UTF_8);out.put("content-base","rtsp://127.0.0.1:"+local.getLocalPort()+"/"+token+"/");out.remove("content-location");
            }
            synchronized(local){write(local.getOutputStream(),response.first,out,body);}response.delivered.countDown();
            if(method.equals("PLAY"))local.setSoTimeout(90000);
            if(method.equals("TEARDOWN"))break;
        }
    }catch(Exception ignored){}finally{close();}}
    private URI sameHost(URI uri)throws IOException{
        if(!Objects.equals(uri.getScheme(),source.getScheme())||!Objects.equals(uri.getHost(),source.getHost())||effectivePort(uri)!=effectivePort(source)||uri.getUserInfo()!=null)throw new IOException("Replay endpoint changed origin");return uri;
    }
    private static int effectivePort(URI uri){return uri.getPort()<0?(uri.getScheme().equals("rtsps")?322:554):uri.getPort();}
    private Message exchange(String method,URI target,Map<String,String> original,byte[] body)throws Exception{
        String seq=String.valueOf(++cseq);Map<String,String> headers=new LinkedHashMap<>(original);headers.put("cseq",seq);
        if(!challenge.isBlank())headers.put("authorization",authorization(method,target.toString(),challenge));
        CompletableFuture<Message> result=new CompletableFuture<>();pending.put(seq,result);
        try{synchronized(remote){write(remote.getOutputStream(),method+" "+target+" RTSP/1.0",headers,body);}return result.get(10,TimeUnit.SECONDS);}finally{pending.remove(seq);}
    }
    private void upstream(){try{InputStream in=remote.getInputStream();while(!closed){int first;try{first=in.read();}catch(SocketTimeoutException e){continue;}if(first<0)break;if(first=='$'){byte[] frame=interleaved(in);synchronized(local){local.getOutputStream().write('$');local.getOutputStream().write(frame);local.getOutputStream().flush();}}else{Message response=read(in,first);CompletableFuture<Message> result=pending.get(response.headers.get("cseq"));if(result!=null){result.complete(response);if(!response.delivered.await(10,TimeUnit.SECONDS))throw new IOException("Replay control stalled");}}}}catch(Exception ignored){}finally{close();}}
    private String authorization(String method,String uri,String challenge)throws Exception{
        if(challenge.regionMatches(true,0,"Basic",0,5))return "Basic "+Base64.getEncoder().encodeToString((user+":"+password).getBytes(StandardCharsets.UTF_8));
        if(!challenge.startsWith("Digest "))throw new IOException();Map<String,String> p=new HashMap<>();var m=java.util.regex.Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))").matcher(challenge.substring(7));while(m.find())p.put(m.group(1).toLowerCase(Locale.ROOT),m.group(2)==null?m.group(3):m.group(2));
        String algorithm=p.getOrDefault("algorithm","MD5"),realm=p.getOrDefault("realm",""),nonce=p.getOrDefault("nonce","");if(!Set.of("MD5","SHA-256").contains(algorithm)||nonce.isBlank())throw new IOException();
        String qop=p.getOrDefault("qop",""),cnonce=UUID.randomUUID().toString().replace("-",""),nc=String.format(Locale.ROOT,"%08x",++nonceCount);
        if(!qop.isBlank()&&Arrays.stream(qop.split(",")).noneMatch(v->v.trim().equals("auth")))throw new IOException();
        String response=hash(algorithm,hash(algorithm,user+":"+realm+":"+password)+":"+nonce+":"+(qop.isBlank()?"":nc+":"+cnonce+":auth:")+hash(algorithm,method+":"+uri));
        return "Digest username=\""+quote(user)+"\", realm=\""+quote(realm)+"\", nonce=\""+quote(nonce)+"\", uri=\""+quote(uri)+"\", response=\""+response+"\", algorithm="+algorithm+(qop.isBlank()?"":", qop=auth, nc="+nc+", cnonce=\""+cnonce+"\"")+(p.containsKey("opaque")?", opaque=\""+quote(p.get("opaque"))+"\"":"");
    }
    private static String quote(String s){return s.replace("\\","\\\\").replace("\"","\\\"");}
    private static String hash(String type,String s)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance(type).digest(s.getBytes(StandardCharsets.UTF_8)));}
    private static byte[] interleaved(InputStream in)throws IOException{byte[] head=in.readNBytes(3);if(head.length!=3)throw new EOFException();int n=(head[1]&255)*256+(head[2]&255);byte[] frame=in.readNBytes(n);if(frame.length!=n)throw new EOFException();byte[] out=Arrays.copyOf(head,n+3);System.arraycopy(frame,0,out,3,n);return out;}
    private static Message read(InputStream in,int first)throws IOException{String line=line(in,first);Map<String,String> headers=new LinkedHashMap<>();for(int i=0;i<64;i++){String h=line(in,in.read());if(h.isEmpty()){int n=Integer.parseInt(headers.getOrDefault("content-length","0"));if(n<0||n>131072)throw new IOException();byte[] body=in.readNBytes(n);if(body.length!=n)throw new EOFException();return new Message(line,headers,body);}int colon=h.indexOf(':');if(colon<1)throw new IOException();String key=h.substring(0,colon).toLowerCase(Locale.ROOT),value=h.substring(colon+1).trim();String prior=headers.putIfAbsent(key,value);if(prior!=null){if(!key.equals("www-authenticate"))throw new IOException();if(value.startsWith("Digest ")&&(value.contains("algorithm=MD5")||value.contains("algorithm=SHA-256")||!value.contains("algorithm=")))headers.put(key,value);}}throw new IOException();}
    private static String line(InputStream in,int first)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();int c=first;if(c<0)throw new EOFException();while(c!='\n'){if(c!='\r')out.write(c);if(out.size()>8192)throw new IOException();c=in.read();if(c<0)throw new EOFException();}return out.toString(StandardCharsets.US_ASCII);}
    private static void write(OutputStream out,String first,Map<String,String> headers,byte[] body)throws IOException{StringBuilder s=new StringBuilder(first).append("\r\n");for(var e:headers.entrySet()){if(e.getValue()==null||e.getValue().contains("\r")||e.getValue().contains("\n"))throw new IOException();s.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");}s.append("Content-Length: ").append(body.length).append("\r\n\r\n");out.write(s.toString().getBytes(StandardCharsets.UTF_8));out.write(body);out.flush();}
    public synchronized void close(){closed=true;try{listener.close();}catch(Exception ignored){}try{if(local!=null)local.close();}catch(Exception ignored){}try{if(remote!=null)remote.close();}catch(Exception ignored){}pending.values().forEach(f->f.completeExceptionally(new IOException("Relay closed")));}
}
