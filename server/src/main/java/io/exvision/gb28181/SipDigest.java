package io.exvision.gb28181;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class SipDigest {
    private record Challenge(String nonce,long expires,long count,String lastResponse){}
    private final Map<String,Challenge> challenges=new ConcurrentHashMap<>();
    private final SecureRandom random=new SecureRandom();
    synchronized String challenge(String device,String realm){
        challenges.entrySet().removeIf(e->e.getValue().expires<System.currentTimeMillis());
        byte[] bytes=new byte[24];random.nextBytes(bytes);String nonce=HexFormat.of().formatHex(bytes);
        challenges.put(device,new Challenge(nonce,System.currentTimeMillis()+60_000,0,""));
        return "Digest realm=\""+realm+"\", nonce=\""+nonce+"\", algorithm=MD5, qop=\"auth\"";
    }
    synchronized boolean verify(String device,String realm,String password,SipMessage request){
        Map<String,String> p=parameters(request.header("authorization"));Challenge c=challenges.get(device);
        if(c==null||c.expires<System.currentTimeMillis()||!c.nonce.equals(p.get("nonce"))||!device.equals(p.get("username"))||!realm.equals(p.get("realm"))||!request.uri().equals(p.get("uri"))||!"MD5".equalsIgnoreCase(p.getOrDefault("algorithm","MD5")))return false;
        String qop=p.getOrDefault("qop","");String nonceSuffix=c.nonce+":";long count=0;
        if(!qop.isEmpty()){
            if(!qop.equals("auth")||!p.getOrDefault("nc","").matches("[a-fA-F0-9]{8}")||!p.getOrDefault("cnonce","").matches("[a-zA-Z0-9._-]{1,128}"))return false;
            count=Long.parseUnsignedLong(p.get("nc"),16);if(count<=c.count)return false;nonceSuffix+=p.get("nc")+":"+p.get("cnonce")+":auth:";
        } else if(c.count>0)return false; // Old devices may omit qop; a nonce is accepted only once.
        String expected=md5(md5(device+":"+realm+":"+password)+":"+nonceSuffix+md5(request.method()+":"+request.uri()));
        if(!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),p.getOrDefault("response","").toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII)))return false;
        challenges.put(device,new Challenge(c.nonce,c.expires,Math.max(1,count),expected));return true;
    }
    static Map<String,String> parameters(String header){
        Map<String,String> values=new HashMap<>();if(!header.startsWith("Digest "))return values;
        var m=java.util.regex.Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))").matcher(header.substring(7));
        while(m.find())values.put(m.group(1).toLowerCase(Locale.ROOT),m.group(2)==null?m.group(3):m.group(2));return values;
    }
    static String md5(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
