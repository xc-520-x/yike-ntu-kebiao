package cn.ntu.kebiao.life;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** A fixed-host compatibility transport. No credentials are logged. */
final class ApiClient {
    interface Callback { void done(JSONObject response,String error); }
    private final Context app;
    private final SessionStore session;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final JSONObject profile;
    private volatile long serverEpochAtReceipt,elapsedAtReceipt;
    ApiClient(Context context,SessionStore session)throws Exception{
        app=context.getApplicationContext();this.session=session;
        try(InputStream in=app.getAssets().open("compat-profile.json")){profile=new JSONObject(read(in,65536));}
    }
    static LinkedHashMap<String,String> form(String... pairs){
        if(pairs.length%2!=0)throw new IllegalArgumentException("Invalid form");
        LinkedHashMap<String,String> result=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2)result.put(pairs[i],pairs[i+1]==null?"":pairs[i+1]);
        return result;
    }
    String profileText(String key,String fallback){return profile.optString(key,fallback);}
    long nowMillis(){long stamp=serverEpochAtReceipt;return stamp>0?stamp+Math.max(0,SystemClock.elapsedRealtime()-elapsedAtReceipt):System.currentTimeMillis();}
    void post(String path,Map<String,String> params,Callback callback){
        post(path,params,new LinkedHashMap<>(),callback);
    }
    void post(String path,Map<String,String> params,Map<String,String> extraHeaders,Callback callback){
        worker.execute(()->{
            JSONObject result=null;String error=null;HttpsURLConnection con=null;
            try{
                if(!path.matches("[A-Za-z0-9_/-]+")||path.contains(".."))throw new IllegalArgumentException("接口路径无效");
                String encodedPath="/"+(path.startsWith("/")?path.substring(1):path);
                URL url=new URL("https://userapi.qiekj.com"+encodedPath);
                con=(HttpsURLConnection)url.openConnection();
                con.setConnectTimeout(15000);con.setReadTimeout(20000);con.setInstanceFollowRedirects(false);
                con.setRequestMethod("POST");con.setDoOutput(true);
                con.setRequestProperty("Content-Type","application/x-www-form-urlencoded;charset=UTF-8");
                con.setRequestProperty("Accept","application/json");
                String token=session.token();String timestamp=Long.toString(System.currentTimeMillis());
                String version=profile.getString("version");String secret=profile.getString("appSecret");
                if(secret.isEmpty())throw new IllegalStateException("兼容配置尚未准备完成");
                String sign=RequestSigning.normal(secret,timestamp,token,version,encodedPath);
                con.setRequestProperty("Authorization",token);
                con.setRequestProperty("Version",version);con.setRequestProperty("channel","android_app");
                con.setRequestProperty("phoneBrand",ClientRequestProfile.headerSafe(Build.BRAND));
                // The reference field is OAID, whose cache defaults to empty. Android ID is a different identifier.
                con.setRequestProperty("deviceId","");
                con.setRequestProperty("timestamp",timestamp);con.setRequestProperty("sign",sign);
                con.setRequestProperty("User-Agent",ClientRequestProfile.referenceUserAgent(version,profile.getString("sourcePackage"),profile.getInt("sourceVersionCode"),Build.VERSION.RELEASE));
                // Declare the actual client separately; the APK package and signing identity remain LifeLite's.
                con.setRequestProperty("X-LifeLite-Client",ClientRequestProfile.actualClient(app.getPackageName()));
                if("/trade/create".equals(encodedPath)||"/goods/shower/unlock".equals(encodedPath)||"/goods/water/unlock".equals(encodedPath)){
                    String[] required={"imei","categoryCode","lat","lng"};
                    for(String name:required){
                        String value=extraHeaders.get(name);
                        if(value==null||value.isEmpty()||value.contains("\n")||value.contains("\r"))throw new IllegalStateException("缺少设备或定位信息，请重新扫码");
                        con.setRequestProperty(name,value);
                    }
                    String risk=RequestSigning.orderRisk(profile.getString("orderRiskSecret"),extraHeaders.get("categoryCode"),extraHeaders.get("imei"),extraHeaders.get("lat"),extraHeaders.get("lng"),timestamp,token,version,encodedPath);
                    con.setRequestProperty("orderRiskSign",risk);con.setRequestProperty("orderRiskTimestamp",timestamp);
                }else if(!extraHeaders.isEmpty())throw new IllegalArgumentException("当前接口不接受额外请求头");
                LinkedHashMap<String,String> body=new LinkedHashMap<>(params);
                if(!token.isEmpty())body.put("token",token);
                byte[] bytes=RequestSigning.encode(body).getBytes(StandardCharsets.UTF_8);con.setFixedLengthStreamingMode(bytes.length);
                try(java.io.OutputStream out=con.getOutputStream()){out.write(bytes);}
                int status=con.getResponseCode();
                long serverDate=con.getDate();
                if(serverDate>0){elapsedAtReceipt=SystemClock.elapsedRealtime();serverEpochAtReceipt=serverDate;}
                if(status>=300&&status<400)throw new IllegalStateException("服务地址发生跳转（HTTP "+status+"），未跟随跳转。请复制诊断反馈。");
                InputStream response=status>=400?con.getErrorStream():con.getInputStream();
                String text="";if(response!=null)try(InputStream in=response){text=read(in,2*1024*1024);}
                if(status<200||status>=300){
                    String contentType=con.getContentType(),note="";
                    boolean html=(contentType!=null&&contentType.toLowerCase(java.util.Locale.ROOT).contains("text/html"))||text.trim().startsWith("<");
                    if(!html)try{JSONObject failure=new JSONObject(text);note=failure.optString("msg",failure.optString("message",""));}catch(org.json.JSONException ignored){}
                    throw new IllegalStateException(ApiErrors.http(status,path,html,note,con.getHeaderField("Server"),con.getHeaderField("Allow")));
                }
                if(text.isEmpty())throw new IllegalStateException("服务器没有返回内容（HTTP "+status+"）");
                result=new JSONObject(text);
                if(!result.has("code"))throw new IllegalStateException("服务器响应格式暂不兼容");
                if(result.optInt("code",Integer.MIN_VALUE)!=0){
                    error="步骤："+ApiErrors.operation(path)+"\n业务码："+result.optInt("code",Integer.MIN_VALUE)+"\n"+ApiErrors.safeMessage(result.optString("msg","请求未完成"));
                }
            }catch(java.net.SocketTimeoutException e){error="连接超时，请检查网络后重试";}
            catch(java.net.UnknownHostException e){error="无法解析服务地址，请检查手机网络或 DNS 设置。";}
            catch(java.net.ConnectException e){error="无法连接服务，请检查手机网络后重试。";}
            catch(javax.net.ssl.SSLException e){error="无法建立安全连接，请检查设备时间和网络";}
            catch(org.json.JSONException e){error="服务返回的内容不是兼容的业务 JSON，请复制诊断反馈。";}
            catch(Exception e){error=e instanceof IllegalStateException?e.getMessage():"无法完成请求，请检查网络或稍后重试";}
            finally{if(con!=null)con.disconnect();}
            if(error!=null&&("common/sms/sendCode".equals(path)||"user/reg".equals(path)))
                error+="\nAndroid："+ApiErrors.safeMessage(Build.VERSION.RELEASE)+"\n接口版本："+ApiErrors.safeMessage(profile.optString("version","未知"))+"\n请求配置：参考协议请求头；无 OAID 时为空";
            final JSONObject value=result;final String message=error;
            main.post(()->callback.done(value,message));
        });
    }
    static String read(InputStream in,int limit)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
        while((n=in.read(buf))!=-1){if(out.size()+n>limit)throw new IllegalStateException("响应内容过大，请稍后重试");out.write(buf,0,n);}
        return out.toString("UTF-8");
    }
    void close(){worker.shutdownNow();}
}
