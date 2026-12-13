package cn.ntu.kebiao.life;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;

/** The normal request protocol recovered from the shipped client. */
final class RequestSigning {
    static String normal(String secret,String timestamp,String token,String version,String encodedPath)throws Exception{
        return sha256("appSecret="+secret+"&channel=android_app&timestamp="+timestamp+"&token="+token+"&version="+version+"&"+encodedPath);
    }
    static String orderRisk(String secret,String category,String imei,String lat,String lng,String timestamp,String token,String version,String encodedPath)throws Exception{
        return sha256("appSecret="+secret+"&categoryCode="+category+"&channel=android_app&imei="+imei+"&lat="+lat+"&lng="+lng+"&timestamp="+timestamp+"&token="+token+"&version="+version+"&"+encodedPath);
    }
    static String encode(Map<String,String> map)throws Exception{
        StringBuilder out=new StringBuilder();
        for(Map.Entry<String,String> e:map.entrySet()){
            if(out.length()>0)out.append('&');
            out.append(URLEncoder.encode(e.getKey(),"UTF-8")).append('=').append(URLEncoder.encode(e.getValue(),"UTF-8"));
        }return out.toString();
    }
    private static String sha256(String value)throws Exception{
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder out=new StringBuilder();for(byte b:hash)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
}
