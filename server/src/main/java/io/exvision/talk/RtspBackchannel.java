package io.exvision.talk;

import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import org.springframework.http.HttpStatus;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.*;

/** Narrow ONVIF audio backchannel: RTSP/1.0, TCP interleaving, mono G.711 at 8 kHz. */
final class RtspBackchannel implements AutoCloseable {
    static final String REQUIRE="www.onvif.org/ver20/backchannel";
    private static final int MAX_BODY=128*1024;
    private static final SecureRandom RANDOM=new SecureRandom();
    private final URI source;
    private final String user,password;
    private final Socket socket;
    private final InputStream input;
    private final OutputStream output;
    private final ReentrantLock writer=new ReentrantLock();
    private int cseq,sequence=RANDOM.nextInt(65536),timestamp=RANDOM.nextInt(),ssrc=RANDOM.nextInt();
    private int payload,channel,timeoutSeconds=60;
    private long packets,octets,lastReport=System.nanoTime(),nextPacket;
    private final byte[] cname=UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    private boolean alaw;
    private String session="",challenge="";
    private int nc;
    private URI aggregate;
    private volatile boolean closed;
    record Track(URI control,int payload,boolean alaw){}
    record Description(Track track,URI aggregate){}
    record Reply(int status,Map<String,String> headers,String body){}
    private RtspBackchannel(URI source,String user,String password,Socket socket)throws IOException{
        this.source=source;this.user=user;this.password=password;this.socket=socket;
        input=new BufferedInputStream(socket.getInputStream());output=new BufferedOutputStream(socket.getOutputStream());
    }

    static RtspBackchannel open(String url,String user,String password){
        URI source=NetworkTargets.validate(url,Set.of("rtsp","rtsps"),true);
        Socket raw=new Socket();RtspBackchannel client=null;
        Thread watchdog=Thread.startVirtualThread(()->{
            try{Thread.sleep(15_000);closeQuietly(raw);}catch(InterruptedException ignored){}
        });
        try{
            raw.connect(new InetSocketAddress(source.getHost(),port(source)),3500);
            raw.setSoTimeout(4000);raw.setTcpNoDelay(true);
            Socket transport=raw;
            if(source.getScheme().equalsIgnoreCase("rtsps")){
                SSLSocket tls=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(raw,source.getHost(),port(source),true);
                var parameters=tls.getSSLParameters();parameters.setEndpointIdentificationAlgorithm("HTTPS");tls.setSSLParameters(parameters);
                tls.setSoTimeout(4000);tls.startHandshake();transport=tls;
            }
            client=new RtspBackchannel(source,user,password,transport);
            client.negotiate();
            client.startDrain();
            return client;
        }catch(ApiException e){if(client!=null)client.close();else closeQuietly(raw);throw e;}
        catch(Exception e){if(client!=null)client.close();else closeQuietly(raw);throw failure("TALK_CONNECTION_FAILED","Unable to establish an RTSP audio backchannel.");}
        finally{watchdog.interrupt();}
    }
    String codec(){return alaw?"PCMA":"PCMU";}
    int maxSeconds(){return Math.max(1,Math.min(25,timeoutSeconds-3));}
    private void negotiate()throws Exception{
        Reply describe=request("DESCRIBE",source,Map.of("Accept","application/sdp"));
        if(describe.status==551)throw unsupported();
        requireOk(describe);
        URI base=source;
        String contentBase=describe.headers.get("content-base");
        if(contentBase!=null&&!contentBase.isBlank())base=control(source,contentBase);
        else if(describe.headers.containsKey("content-location"))base=control(source,describe.headers.get("content-location"));
        else if(source.getRawPath()!=null&&!source.getRawPath().endsWith("/"))
            base=URI.create(source.getScheme()+"://"+source.getRawAuthority()+source.getRawPath()+"/");
        Description description=parseSdp(source,base,describe.body);
        aggregate=description.aggregate;payload=description.track.payload;alaw=description.track.alaw;
        Reply setup=request("SETUP",description.track.control,Map.of("Transport","RTP/AVP/TCP;unicast;interleaved=0-1"));
        requireOk(setup);
        String sessionHeader=setup.headers.getOrDefault("session","");
        session=sessionHeader.split(";",2)[0].trim();
        if(session.isBlank()||session.length()>256||session.chars().anyMatch(c->c<=32||c>=127))throw new IOException("Invalid session");
        Matcher timeout=Pattern.compile("(?i)(?:^|;)\\s*timeout=(\\d+)").matcher(sessionHeader);
        if(timeout.find())timeoutSeconds=Integer.parseInt(timeout.group(1));
        if(timeoutSeconds<=4)throw unsupported();
        String transport=setup.headers.getOrDefault("transport","");
        Matcher interleaved=Pattern.compile("(?i)(?:^|;)\\s*interleaved=(\\d+)-(\\d+)(?:;|$)").matcher(transport);
        if(!transport.toUpperCase(Locale.ROOT).startsWith("RTP/AVP/TCP")||!interleaved.find())throw unsupported();
        channel=Integer.parseInt(interleaved.group(1));
        if(channel<0||channel>254||Integer.parseInt(interleaved.group(2))!=channel+1)throw unsupported();
        requireOk(request("PLAY",aggregate,Map.of()));
    }
    static Description parseSdp(URI source,URI base,String sdp){
        String sessionControl="*";
        List<String> media=new ArrayList<>();
        boolean inMedia=false;StringBuilder section=null;
        for(String raw:sdp.split("\\r?\\n")){
            String line=raw.trim();
            if(line.startsWith("m=")){if(section!=null)media.add(section.toString());section=new StringBuilder();inMedia=true;}
            if(inMedia)section.append(line).append('\n');
            else if(line.startsWith("a=control:"))sessionControl=line.substring(10).trim();
        }
        if(section!=null)media.add(section.toString());
        URI aggregate=sessionControl.equals("*")?source:control(base,sessionControl);
        for(String block:media){
            String[] lines=block.split("\\n");String[] m=lines[0].substring(2).split("\\s+");
            if(m.length<4||!m[0].equalsIgnoreCase("audio")||!m[2].equalsIgnoreCase("RTP/AVP"))continue;
            if(Arrays.stream(lines).noneMatch("a=sendonly"::equalsIgnoreCase))continue;
            String target="";Map<Integer,String> maps=new HashMap<>();
            for(String line:lines){
                if(line.startsWith("a=control:"))target=line.substring(10).trim();
                Matcher mapping=Pattern.compile("(?i)^a=rtpmap:(\\d+)\\s+(\\S+)$").matcher(line);
                if(mapping.matches())maps.put(Integer.parseInt(mapping.group(1)),mapping.group(2).toUpperCase(Locale.ROOT));
            }
            if(target.isBlank()||target.equals("*"))continue;
            for(int i=3;i<m.length;i++){
                int pt;
                try{pt=Integer.parseInt(m[i]);}catch(NumberFormatException e){continue;}
                if(pt<0||pt>127)continue;
                String encoding=maps.getOrDefault(pt,pt==0?"PCMU/8000":pt==8?"PCMA/8000":"");
                boolean a=encoding.equals("PCMA/8000")||encoding.equals("PCMA/8000/1");
                if(a||encoding.equals("PCMU/8000")||encoding.equals("PCMU/8000/1"))
                    return new Description(new Track(control(base,target),pt,a),aggregate);
            }
        }
        throw unsupported();
    }
    private static int port(URI uri){return uri.getPort()!=-1?uri.getPort():uri.getScheme().equalsIgnoreCase("rtsps")?322:554;}
    private static URI control(URI base,String value){
        try{
            URI supplied=URI.create(value);
            URI uri=supplied.isAbsolute()?supplied:base.resolve(supplied);
            NetworkTargets.validate(uri.toString(),Set.of("rtsp","rtsps"),true);
            if(!uri.getScheme().equalsIgnoreCase(base.getScheme())||!uri.getHost().equalsIgnoreCase(base.getHost())||port(uri)!=port(base))throw new IllegalArgumentException();
            return uri;
        }catch(RuntimeException e){throw failure("TALK_UNSAFE_CONTROL","The camera advertised an unsafe RTSP control endpoint.");}
    }
    private Reply request(String method,URI target,Map<String,String> headers)throws Exception{
        Reply result=sendRequest(method,target,headers);
        if(result.status==401&&!user.isBlank()){
            challenge=result.headers.getOrDefault("www-authenticate","");
            nc=0;
            if(!challenge.isBlank())result=sendRequest(method,target,headers);
        }
        return result;
    }
    private Reply sendRequest(String method,URI target,Map<String,String> headers)throws Exception{
        StringBuilder request=new StringBuilder(method+" "+target.toASCIIString()+" RTSP/1.0\r\nCSeq: "+(++cseq)+"\r\nUser-Agent: EX-Vision/1\r\nRequire: "+REQUIRE+"\r\n");
        if(!session.isBlank())request.append("Session: ").append(session).append("\r\n");
        if(!challenge.isBlank())request.append("Authorization: ").append(authorization(method,target)).append("\r\n");
        for(var entry:headers.entrySet())request.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
        output.write((request+"\r\n").getBytes(StandardCharsets.UTF_8));output.flush();
        Reply result=readReply();
        if(!String.valueOf(cseq).equals(result.headers.get("cseq")))throw new IOException("Invalid CSeq");
        return result;
    }
    private String authorization(String method,URI target)throws Exception{
        if(challenge.regionMatches(true,0,"Basic",0,5))return "Basic "+Base64.getEncoder().encodeToString((user+":"+password).getBytes(StandardCharsets.UTF_8));
        if(!challenge.regionMatches(true,0,"Digest",0,6))throw failure("TALK_AUTH_FAILED","Unsupported RTSP authentication.");
        Map<String,String> fields=new HashMap<>();
        Matcher m=Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*(?:\"((?:\\\\.|[^\"])*)\"|([^,\\s]+))").matcher(challenge.substring(6));
        while(m.find())fields.put(m.group(1).toLowerCase(Locale.ROOT),m.group(2)!=null?m.group(2):m.group(3));
        String realm=fields.getOrDefault("realm",""),nonce=fields.getOrDefault("nonce","");
        String algorithm=fields.getOrDefault("algorithm","MD5");
        String hashAlgorithm=algorithm.equalsIgnoreCase("MD5")?"MD5":algorithm.equalsIgnoreCase("SHA-256")?"SHA-256":"";
        if(nonce.isBlank()||hashAlgorithm.isBlank())throw failure("TALK_AUTH_FAILED","Unsupported RTSP authentication.");
        String qop=fields.getOrDefault("qop","");
        if(!qop.isBlank()&&Arrays.stream(qop.split(",")).noneMatch(v->v.trim().equals("auth")))throw failure("TALK_AUTH_FAILED","Unsupported RTSP authentication.");
        String uri=target.toASCIIString(),cnonce=Long.toHexString(RANDOM.nextLong()),count=String.format(Locale.ROOT,"%08x",++nc);
        String a1=hash(hashAlgorithm,user+":"+realm+":"+password),a2=hash(hashAlgorithm,method+":"+uri);
        String answer=hash(hashAlgorithm,a1+":"+nonce+":"+(qop.isBlank()?"":count+":"+cnonce+":auth:")+a2);
        return "Digest username=\""+quote(user)+"\", realm=\""+quote(realm)+"\", nonce=\""+quote(nonce)+"\", uri=\""+quote(uri)+"\", response=\""+answer+"\", algorithm="+algorithm
            +(qop.isBlank()?"":", qop=auth, nc="+count+", cnonce=\""+cnonce+"\"")
            +(fields.containsKey("opaque")?", opaque=\""+quote(fields.get("opaque"))+"\"":"");
    }
    private static String hash(String algorithm,String value)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(value.getBytes(StandardCharsets.UTF_8)));}
    private static String quote(String value){return value.replace("\\","\\\\").replace("\"","\\\"");}
    private Reply readReply()throws IOException{
        int first;
        // Some devices send interleaved RTCP before the PLAY response.
        while((first=input.read())=='$')skipFrame();
        if(first<0)throw new EOFException();
        String status=line(first);String[] parts=status.split(" ",3);
        if(parts.length<2||!parts[0].equals("RTSP/1.0"))throw new IOException("Invalid RTSP response");
        Map<String,String> headers=new HashMap<>();
        for(int i=0;i<64;i++){
            String header=line(input.read());if(header.isEmpty())break;
            int colon=header.indexOf(':');if(colon<=0)throw new IOException("Invalid RTSP header");
            headers.put(header.substring(0,colon).trim().toLowerCase(Locale.ROOT),header.substring(colon+1).trim());
            if(i==63)throw new IOException("Too many headers");
        }
        int len=Integer.parseInt(headers.getOrDefault("content-length","0"));
        if(len<0||len>MAX_BODY)throw new IOException("RTSP body limit");
        byte[] body=input.readNBytes(len);if(body.length!=len)throw new EOFException();
        return new Reply(Integer.parseInt(parts[1]),Map.copyOf(headers),new String(body,StandardCharsets.UTF_8));
    }
    private String line(int first)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();int c=first;
        while(c>=0&&c!='\n'){
            if(c!='\r')bytes.write(c);
            if(bytes.size()>8192)throw new IOException("RTSP line limit");
            c=input.read();
        }
        if(c<0)throw new EOFException();
        return bytes.toString(StandardCharsets.UTF_8);
    }
    private void skipFrame()throws IOException{
        int ch=input.read(),hi=input.read(),lo=input.read();
        if(ch<0||hi<0||lo<0)throw new EOFException();
        int length=(hi<<8)|lo;
        if(input.readNBytes(length).length!=length)throw new EOFException();
    }
    private static void requireOk(Reply reply){
        if(reply.status==401||reply.status==403)throw failure("TALK_AUTH_FAILED","The camera rejected RTSP authentication.");
        if(reply.status==551||reply.status==461||reply.status==455)throw unsupported();
        if(reply.status<200||reply.status>=300)throw failure("TALK_RTSP_REJECTED","The camera rejected audio backchannel setup (RTSP "+reply.status+").");
    }
    private void startDrain(){
        // Dedicated virtual reader drains RTCP and any camera media without exposing it.
        // A short hard lease is used instead of claiming an unimplemented keepalive protocol.
        Thread.startVirtualThread(()->{
            try{
                while(!closed){
                    int first;
                    try{first=input.read();}catch(SocketTimeoutException idle){continue;}
                    if(first<0)break;
                    if(first=='$')skipFrame();
                    else {
                        // Unexpected RTSP messages are consumed to avoid accumulating data.
                        line(first);
                        int len=0;
                        for(int i=0;i<64;i++){
                            String h=line(input.read());if(h.isEmpty())break;
                            if(h.toLowerCase(Locale.ROOT).startsWith("content-length:"))len=Integer.parseInt(h.substring(15).trim());
                            if(i==63)throw new IOException("RTSP header limit");
                        }
                        if(len<0||len>MAX_BODY||input.readNBytes(len).length!=len)throw new IOException("RTSP body limit");
                    }
                }
            }catch(Exception ignored){}finally{close();}
        });
    }
    void sendPcm(byte[] pcm){
        writer.lock();
        try{
            if(closed)throw new IOException("Closed");
            for(int offset=0;offset<pcm.length;offset+=320){
                long now=System.nanoTime();
                if(nextPacket<now-200_000_000L)nextPacket=now;
                long wait=nextPacket-now;
                if(wait>0)try{Thread.sleep(java.time.Duration.ofNanos(wait));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("Interrupted audio transmission");}
                if(closed)throw new IOException("Closed");
                ByteBuffer packet=ByteBuffer.allocate(172);
                packet.put((byte)0x80).put((byte)(payload|(packets==0?128:0))).putShort((short)sequence++).putInt(timestamp).putInt(ssrc);
                for(int i=offset;i<offset+320;i+=2){
                    short sample=(short)((pcm[i]&255)|(pcm[i+1]<<8));
                    packet.put(alaw?encodeAlaw(sample):encodeMulaw(sample));
                }
                frame(channel,packet.array());output.flush();nextPacket=System.nanoTime()+20_000_000L;timestamp+=160;packets++;octets+=160;
            }
            if(System.nanoTime()-lastReport>5_000_000_000L){senderReport();lastReport=System.nanoTime();}
            output.flush();
        }catch(IOException e){close();throw failure("TALK_DISCONNECTED","The camera audio connection was lost.");}
        finally{writer.unlock();}
    }
    private void frame(int ch,byte[] data)throws IOException{
        output.write('$');output.write(ch);output.write(data.length>>8);output.write(data.length&255);output.write(data);
    }
    private void senderReport()throws IOException{
        var now=java.time.Instant.now();
        long ntp=now.getEpochSecond()+2208988800L;
        int fractional=(int)(long)((now.getNano()/1_000_000_000.0)*4294967296.0);
        int sdesBytes=((8+2+cname.length+1+3)/4)*4;
        ByteBuffer packet=ByteBuffer.allocate(28+sdesBytes).put((byte)0x80).put((byte)200).putShort((short)6).putInt(ssrc)
            .putInt((int)ntp).putInt(fractional).putInt(timestamp).putInt((int)packets).putInt((int)octets);
        packet.put((byte)0x81).put((byte)202).putShort((short)(sdesBytes/4-1)).putInt(ssrc).put((byte)1).put((byte)cname.length).put(cname).put((byte)0);
        frame(channel+1,packet.array());
    }
    static byte encodeMulaw(short input){
        int sample=input,sign=sample<0?0x80:0;sample=Math.min(32635,Math.abs(sample))+132;
        int exponent=7;for(int mask=0x4000;(sample&mask)==0&&exponent>0;mask>>=1)exponent--;
        return (byte)~(sign|(exponent<<4)|((sample>>(exponent+3))&15));
    }
    static byte encodeAlaw(short input){
        int sample=input,mask=sample>=0?0xd5:0x55;
        if(sample<0)sample=-sample-1;
        sample=Math.min(32767,sample);
        int segment=0;for(int limit=255;sample>limit&&segment<7;limit=(limit<<1)|1)segment++;
        int mantissa=segment==0?(sample>>4)&15:(sample>>(segment+3))&15;
        return (byte)((segment<<4|mantissa)^mask);
    }
    void teardown(){
        if(writer.tryLock()){
            Thread watchdog=Thread.startVirtualThread(()->{try{Thread.sleep(500);close();}catch(InterruptedException ignored){}});
            try{
                if(!closed&&!session.isBlank()){
                    // The drain thread owns reads; no competing response parser.
                    String request="TEARDOWN "+aggregate.toASCIIString()+" RTSP/1.0\r\nCSeq: "+(++cseq)+"\r\nSession: "+session+"\r\nRequire: "+REQUIRE+"\r\n"
                        +(challenge.isBlank()?"":"Authorization: "+authorization("TEARDOWN",aggregate)+"\r\n")+"\r\n";
                    output.write(request.getBytes(StandardCharsets.UTF_8));output.flush();
                }
            }catch(Exception ignored){}finally{close();watchdog.interrupt();writer.unlock();}
        }else close();
    }
    @Override public void close(){closed=true;closeQuietly(socket);}
    boolean isClosed(){return closed;}
    private static void closeQuietly(Socket socket){try{socket.close();}catch(IOException ignored){}}
    private static ApiException unsupported(){return new ApiException(HttpStatus.CONFLICT,"TALK_UNSUPPORTED","This camera did not negotiate an ONVIF G.711 TCP audio backchannel.");}
    private static ApiException failure(String code,String message){return new ApiException(HttpStatus.BAD_GATEWAY,code,message);}
}
