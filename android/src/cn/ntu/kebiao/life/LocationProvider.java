package cn.ntu.kebiao.life;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Get actual device location only for the user-requested order operation. */
final class LocationProvider implements LocationListener {
    interface Callback{void done(Location location,String error);}
    private final Activity activity;private final LocationManager manager;
    private final Handler handler=new Handler(Looper.getMainLooper());private Callback pending;
    private final Runnable timeout=()->finish(null,"暂时无法取得定位，请打开系统定位后重试。");
    LocationProvider(Activity activity){this.activity=activity;manager=(LocationManager)activity.getSystemService(Activity.LOCATION_SERVICE);}
    boolean hasPermission(){return activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED||activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    @SuppressWarnings("MissingPermission") void locate(Callback callback){
        cancel();pending=callback;if(!hasPermission()){finish(null,"请先允许定位权限。");return;}
        try{
            boolean enabled=false;Location cached=null;
            for(String provider:new String[]{LocationManager.NETWORK_PROVIDER,LocationManager.GPS_PROVIDER}){
                if(!manager.isProviderEnabled(provider))continue;enabled=true;
                Location last=manager.getLastKnownLocation(provider);
                if(last!=null&&valid(last)&&System.currentTimeMillis()-last.getTime()<120000&&(cached==null||last.getTime()>cached.getTime()))cached=last;
                manager.requestSingleUpdate(provider,this,Looper.getMainLooper());
            }
            if(cached!=null){finish(cached,null);return;}
            if(!enabled){finish(null,"请先打开手机的系统定位。");return;}
            handler.postDelayed(timeout,20000);
        }catch(Exception e){finish(null,"无法读取定位，请检查权限和系统定位设置。");}
    }
    private boolean valid(Location location){return !Double.isNaN(location.getLatitude())&&!Double.isNaN(location.getLongitude())&&Math.abs(location.getLatitude())<=90&&Math.abs(location.getLongitude())<=180;}
    private void finish(Location location,String error){Callback callback=pending;cancel();if(callback!=null)callback.done(location,error);}
    void cancel(){handler.removeCallbacks(timeout);pending=null;try{manager.removeUpdates(this);}catch(Exception ignored){}}
    @Override public void onLocationChanged(Location location){if(valid(location))finish(location,null);}
    @Override public void onProviderEnabled(String provider){}
    @Override public void onProviderDisabled(String provider){}
    @Override public void onStatusChanged(String provider,int status,Bundle extras){}
}
