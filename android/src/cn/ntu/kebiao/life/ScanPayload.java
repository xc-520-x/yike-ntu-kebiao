package cn.ntu.kebiao.life;

import java.net.URI;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.Map;

/** Parse known device identifiers; never navigate to arbitrary scanned URLs. */
final class ScanPayload {
    final String key,value;
    ScanPayload(String key,String value){this.key=key;this.value=value;}
    static ScanPayload parse(String raw) throws Exception {
        if(raw==null||raw.trim().isEmpty()||raw.length()>4096)throw new IllegalArgumentException("请扫描完整的设备二维码");
        String text=raw.trim();String query;
        if(text.contains("://"))query=new URI(text).getRawQuery();
        else query=text.startsWith("?")?text.substring(1):text;
        Map<String,String> values=new LinkedHashMap<>();
        if(query!=null)for(String part:query.split("&")){
            int i=part.indexOf('=');if(i<=0)continue;
            String k=URLDecoder.decode(part.substring(0,i),"UTF-8");
            String v=URLDecoder.decode(part.substring(i+1),"UTF-8");
            if(values.containsKey(k))throw new IllegalArgumentException("二维码包含重复设备参数");
            if(!v.isEmpty())values.put(k,v);
        }
        // 一个扫码入口：兼容不同批次设备二维码的字段名
        for(String name:new String[]{"NQT","IMEI","SN","imei","sn","nqt","deviceId","device_id","code","machineCode","eqId"}) {
            if(values.containsKey(name)) return new ScanPayload(name, values.get(name));
        }
        // 纯编号二维码（无 key=value）：直接作为 IMEI 交给服务端识别设备类型
        if(query!=null && !values.isEmpty() && values.size()==1) {
            String only=values.values().iterator().next();
            if(only.matches("[A-Za-z0-9_-]{4,64}")) return new ScanPayload("IMEI", only);
        }
        if(text.matches("[A-Za-z0-9_-]{4,64}")) return new ScanPayload("IMEI", text);
        throw new IllegalArgumentException("未识别到设备编号，请扫描洗衣机 / 烘干机 / 洗澡 / 饮水设备上的码");
    }
}
