package cn.ntu.kebiao.life;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;

/** completeTime is the estimated end; finishTime is the reported completion. */
final class LaundryTiming {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FORMAT=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    static long parse(String value){
        if(value==null||value.trim().isEmpty()||"null".equals(value))return -1;
        String text=value.trim();
        try{return LocalDateTime.parse(text,FORMAT).atZone(ZONE).toInstant().toEpochMilli();}
        catch(DateTimeParseException e){try{return Instant.parse(text).toEpochMilli();}catch(DateTimeParseException ignored){return -1;}}
    }
    static long remaining(long expectedEnd,long now){if(expectedEnd<0)return -1;return Math.max(0,expectedEnd-now);}
    static String duration(long millis){
        if(millis<0)return "待设备返回";
        long seconds=(millis+999)/1000;long hours=seconds/3600;long minutes=seconds%3600/60;long rest=seconds%60;
        return hours>0?String.format(Locale.ROOT,"%d:%02d:%02d",hours,minutes,rest):String.format(Locale.ROOT,"%02d:%02d",minutes,rest);
    }
    static boolean finished(String actualFinish,long now){long value=parse(actualFinish);return value>0&&value<=now;}
}
