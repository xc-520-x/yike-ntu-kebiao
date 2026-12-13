package cn.ntu.kebiao.life;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class ScannerActivity extends Activity implements SurfaceHolder.Callback {
    private Camera camera;private SurfaceView preview;private TextView note;
    private boolean visible,ready,finished;
    private final AtomicBoolean decoding=new AtomicBoolean(false);
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final MultiFormatReader reader=new MultiFormatReader();
    @Override public void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(Color.BLACK);getWindow().getDecorView().setSystemUiVisibility(0);
        EnumMap<DecodeHintType,Object> hints=new EnumMap<>(DecodeHintType.class);
        // 一个扫码入口兼容二维码和常见一维码：不同批次设备贴的码制可能不同
        hints.put(DecodeHintType.POSSIBLE_FORMATS,Arrays.asList(
            BarcodeFormat.QR_CODE, BarcodeFormat.CODE_128, BarcodeFormat.CODE_39,
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.ITF));
        hints.put(DecodeHintType.TRY_HARDER,Boolean.TRUE);reader.setHints(hints);
        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((view,insets)->{view.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets.consumeSystemWindowInsets();});
        preview=new SurfaceView(this);preview.getHolder().addCallback(this);root.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        root.addView(new Frame(this),new FrameLayout.LayoutParams(-1,-1));
        note=new TextView(this);note.setText("");note.setTextColor(Color.WHITE);note.setTextSize(16);note.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams np=new FrameLayout.LayoutParams(-1,150,Gravity.BOTTOM);np.bottomMargin=70;root.addView(note,np);
        TextView back=new TextView(this);back.setText("‹  返回");back.setTextColor(Color.WHITE);back.setTextSize(18);back.setPadding(28,24,28,24);back.setOnClickListener(v->finish());
        root.addView(back,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
        // 相机不可用时的兜底：手动粘贴设备码内容
        TextView manual=new TextView(this);manual.setText("相机用不了？手动粘贴设备码");manual.setTextColor(0xFF7BE2BE);manual.setTextSize(14);
        manual.setGravity(Gravity.CENTER);manual.setPadding(28,20,28,28);
        manual.setOnClickListener(v->manualInput());
        FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);mp.bottomMargin=8;
        root.addView(manual,mp);
        setContentView(root);
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.CAMERA},1);
    }
    @Override protected void onResume(){super.onResume();visible=true;open();}
    @Override protected void onPause(){visible=false;release();super.onPause();}
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
    @Override public void surfaceCreated(SurfaceHolder holder){ready=true;open();}
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int width,int height){}
    @Override public void surfaceDestroyed(SurfaceHolder holder){ready=false;release();}
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] result){
        super.onRequestPermissionsResult(code,names,result);
        if(code==1&&result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)open();
        else note.setText("未获得相机权限\n可返回后粘贴设备二维码内容");
    }
    private volatile boolean opening;
    private void open(){
        if(camera!=null||opening||!visible||!ready||finished||checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return;
        opening=true;
        // Camera.open() 会阻塞几百毫秒，放后台线程，避免点开扫码要卡一下
        new Thread(()->{
            Camera cam=null;String error=null;
            try{
                if(Camera.getNumberOfCameras()<=0){error="nocam";}
                else{
                    cam=Camera.open();Camera.Parameters p=cam.getParameters();
                    if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                    Camera.Size best=null;
                    for(Camera.Size s:p.getSupportedPreviewSizes())if(s.width<=1280&&(best==null||Math.abs(s.width*3-s.height*4)<Math.abs(best.width*3-best.height*4)))best=s;
                    if(best!=null)p.setPreviewSize(best.width,best.height);
                    cam.setParameters(p);
                }
            }catch(Exception e){error=e.getClass().getSimpleName();if(cam!=null){try{cam.release();}catch(Exception ignored){}cam=null;}}
            final Camera opened=cam;final String err=error;
            runOnUiThread(()->{
                opening=false;
                if(finished||!visible){if(opened!=null){try{opened.release();}catch(Exception ignored){} }return;}
                if(opened==null){
                    note.setText("nocam".equals(err)?"这台设备没有可用相机\n可点下方手动粘贴设备码":"相机暂不可用\n请返回，或检查系统相机权限");
                    return;
                }
                camera=opened;
                try{opened.setDisplayOrientation(90);opened.setPreviewDisplay(preview.getHolder());startPreview(opened);}
                catch(Exception e){release();note.setText("相机暂不可用\n请返回，或检查系统相机权限");}
            });
        },"camera-open").start();
    }
    private void startPreview(Camera cam){
        cam.setPreviewCallback((frame,device)->{
            if(!visible||finished||!decoding.compareAndSet(false,true))return;
            Camera.Size size=device.getParameters().getPreviewSize();byte[] copy=Arrays.copyOf(frame,frame.length);
            worker.execute(()->{
                String result=null;
                try{
                    PlanarYUVLuminanceSource source=new PlanarYUVLuminanceSource(copy,size.width,size.height,0,0,size.width,size.height,false);
                    BinaryBitmap bitmap=new BinaryBitmap(new HybridBinarizer(source));
                    try{result=reader.decodeWithState(bitmap).getText();}
                    catch(com.google.zxing.NotFoundException e){result=reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(source.invert()))).getText();}
                }catch(Exception ignored){}finally{reader.reset();decoding.set(false);}
                if(result!=null){final String text=result;runOnUiThread(()->{
                    if(finished||!visible)return;finished=true;release();
                    setResult(RESULT_OK,new Intent().putExtra("payload",text));finish();
                });}
            });
        });
        cam.startPreview();
    }
    private void release(){Camera current=camera;camera=null;if(current!=null){try{current.setPreviewCallback(null);current.stopPreview();}catch(Exception ignored){}try{current.release();}catch(Exception ignored){}}}

    /** 相机不可用时的手动兜底：粘贴二维码里的内容或设备编号 */
    private void manualInput(){
        final android.widget.EditText input=new android.widget.EditText(this);
        input.setHint("粘贴设备二维码内容或设备编号");
        input.setTextSize(16);
        new android.app.AlertDialog.Builder(this)
            .setTitle("手动输入设备码")
            .setView(input)
            .setNegativeButton("取消",null)
            .setPositiveButton("确定",(d,w)->{
                String text=input.getText().toString().trim();
                if(text.isEmpty())return;
                finished=true;release();
                setResult(RESULT_OK,new Intent().putExtra("payload",text));finish();
            }).show();
    }
    private static final class Frame extends View{
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Frame(android.content.Context c){super(c);}
        @Override protected void onDraw(Canvas c){
            float size=Math.min(getWidth(),getHeight())*.72f,l=(getWidth()-size)/2,t=(getHeight()-size)/2;
            p.setColor(0x66000000);p.setStyle(Paint.Style.FILL);c.drawRect(0,0,getWidth(),t,p);c.drawRect(0,t+size,getWidth(),getHeight(),p);c.drawRect(0,t,l,t+size,p);c.drawRect(l+size,t,getWidth(),t+size,p);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(7);p.setColor(0xff7be2be);float x=35;
            c.drawLine(l,t,l+x,t,p);c.drawLine(l,t,l,t+x,p);c.drawLine(l+size-x,t,l+size,t,p);c.drawLine(l+size,t,l+size,t+x,p);
            c.drawLine(l,t+size-x,l,t+size,p);c.drawLine(l,t+size,l+x,t+size,p);c.drawLine(l+size-x,t+size,l+size,t+size,p);c.drawLine(l+size,t+size-x,l+size,t+size,p);
        }
    }
}
