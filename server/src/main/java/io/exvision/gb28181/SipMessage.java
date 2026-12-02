package io.exvision.gb28181;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Datagram framing deliberately rejects ambiguous headers and truncated XML. */
record SipMessage(String first,Map<String,String> headers,String body) {
    String header(String name){return headers.getOrDefault(name.toLowerCase(Locale.ROOT),"");}
    String method(){return first.startsWith("SIP/")?"":first.split(" ",3)[0];}
    String uri(){return first.split(" ",3)[1];}
    int status(){return first.startsWith("SIP/2.0 ")?Integer.parseInt(first.substring(8,11)):0;}
    String key(){return header("call-id")+":"+header("cseq");}
    static SipMessage parse(byte[] data,int length){
        if(length<20||length>65507)throw new IllegalArgumentException("SIP size");
        int end=-1;for(int i=0;i<length-3;i++)if(data[i]==13&&data[i+1]==10&&data[i+2]==13&&data[i+3]==10){end=i;break;}
        if(end<0||end>16384)throw new IllegalArgumentException("SIP headers");
        String[] lines=new String(data,0,end,StandardCharsets.US_ASCII).split("\r\n");
        if(lines.length>64||!lines[0].matches("(?:[A-Z]+ sip:[^ ]+ SIP/2\\.0|SIP/2\\.0 [1-6][0-9]{2} [^\\r\\n]+)"))throw new IllegalArgumentException("SIP start line");
        Map<String,String> headers=new LinkedHashMap<>();
        for(int i=1;i<lines.length;i++){
            int colon=lines[i].indexOf(':');if(colon<1||lines[i].length()>4096)throw new IllegalArgumentException("SIP header");
            String k=lines[i].substring(0,colon).toLowerCase(Locale.ROOT);k=switch(k){case "v"->"via";case "f"->"from";case "t"->"to";case "i"->"call-id";case "l"->"content-length";case "c"->"content-type";case "m"->"contact";default->k;};
            if(headers.putIfAbsent(k,lines[i].substring(colon+1).trim())!=null)throw new IllegalArgumentException("Duplicate SIP header");
        }
        for(String k:List.of("via","from","to","call-id","cseq"))if(!headers.containsKey(k))throw new IllegalArgumentException("Missing SIP header");
        if(headers.get("call-id").length()>160||!headers.get("cseq").matches("[0-9]{1,10} [A-Z]+"))throw new IllegalArgumentException("SIP transaction");
        int n=Integer.parseInt(headers.getOrDefault("content-length","0"));if(n!=length-end-4)throw new IllegalArgumentException("SIP length");
        String ascii=new String(data,end+4,Math.min(n,160),StandardCharsets.US_ASCII).toUpperCase(Locale.ROOT);
        Charset charset=ascii.contains("GB2312")||ascii.contains("GBK")||headers.getOrDefault("content-type","").toUpperCase(Locale.ROOT).contains("GB2312")?Charset.forName("GB18030"):StandardCharsets.UTF_8;
        return new SipMessage(lines[0],Map.copyOf(headers),new String(data,end+4,n,charset));
    }
    static byte[] wire(String first,Map<String,String> headers,String body){
        byte[] content=body.getBytes(StandardCharsets.UTF_8);StringBuilder s=new StringBuilder(first).append("\r\n");
        headers.forEach((k,v)->{if(k.indexOf('\n')>=0||v.indexOf('\r')>=0||v.indexOf('\n')>=0)throw new IllegalArgumentException("SIP injection");s.append(k).append(": ").append(v).append("\r\n");});
        s.append("Content-Length: ").append(content.length).append("\r\n\r\n");byte[] head=s.toString().getBytes(StandardCharsets.UTF_8);byte[] wire=Arrays.copyOf(head,head.length+content.length);System.arraycopy(content,0,wire,head.length,content.length);if(wire.length>65507)throw new IllegalArgumentException("SIP datagram too large");return wire;
    }
    static String user(String value){var m=java.util.regex.Pattern.compile("(?:<|^|\\s)sips?:([0-9]{20})@").matcher(value);return m.find()?m.group(1):"";}
}
