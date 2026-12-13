package cn.ntu.kebiao.life;

/** Small, copyable diagnostics without request bodies, credentials or HTML. */
final class ApiErrors {
    static String operation(String path){
        if("common/sms/sendCode".equals(path))return "获取验证码";
        if("user/reg".equals(path))return "账号登录";
        return "服务请求";
    }
    static String safeMessage(String value){
        if(value==null)return "";
        String text=value.replaceAll("[\\r\\n\\t]+"," ").trim();
        text=text.replaceAll("(?i)(token|authorization|verify|phone|sign)\\s*[:=]\\s*[^\\s,;]+","$1=[已隐藏]");
        text=text.replaceAll("[A-Za-z0-9_./+=-]{24,}|[0-9]{4,}","[已隐藏]");
        return text.length()>180?text.substring(0,180)+"…":text;
    }
    static String http(int status,String path,boolean html,String message,String server,String allow){
        StringBuilder out=new StringBuilder("步骤：").append(operation(path)).append("\nHTTP ").append(status).append(" · POST");
        out.append("\n响应：").append(html?"网页，非正常业务 JSON":"未成功的接口响应");
        if(server!=null&&server.matches("[A-Za-z0-9._/-]{1,64}"))out.append("\n服务标识：").append(server);
        if(allow!=null&&allow.matches("[A-Z, ]{1,64}"))out.append("\n服务器允许的方法：").append(allow);
        if(status==405)out.append("\n服务入口未接受此版本的请求，尚未确认短信发送或登录成功。请复制诊断反馈；在问题解决前请保留原应用使用。");
        String note=safeMessage(message);if(!note.isEmpty()&&!html)out.append("\n服务说明：").append(note);
        return out.toString();
    }
}
