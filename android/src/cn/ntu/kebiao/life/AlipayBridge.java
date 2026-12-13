package cn.ntu.kebiao.life;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Optional official SDK; only user-initiated payment initializes it. */
final class AlipayBridge {
    interface Callback{void returned(String status,String error);}
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    static boolean available(Activity activity){
        try{Class.forName("com.alipay.sdk.app.PayTask",false,activity.getClassLoader());return true;}
        catch(ClassNotFoundException e){return false;}
    }
    void pay(Activity activity,String signedOrder,Callback callback){
        if(signedOrder==null||signedOrder.trim().isEmpty()||signedOrder.length()>131072){callback.returned("","支付参数暂不兼容，请先核对订单。");return;}
        worker.execute(()->{
            String status="",error=null;
            try{
                Class<?> type=Class.forName("com.alipay.sdk.app.PayTask");
                Object task=type.getConstructor(Activity.class).newInstance(activity);
                Object result=type.getMethod("payV2",String.class,boolean.class).invoke(task,signedOrder,true);
                if(result instanceof Map){Object value=((Map<?,?>)result).get("resultStatus");if(value!=null)status=value.toString();}
                else error="未收到支付宝返回结果，请先核对订单。";
            }catch(Exception e){error="暂时无法调用支付宝，请先核对已有订单。";}
            final String s=status,message=error;main.post(()->callback.returned(s,message));
        });
    }
    void close(){worker.shutdown();}
}
