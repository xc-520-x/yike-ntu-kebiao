package cn.ntu.kebiao.life;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 扫一扫（设备码 / 二维码 / 条形码）。
 * 2.0.81：样式对齐原应用 —— 黑底预览、蓝色四角取景框、框下提示语、「轻点照亮」补光、
 * 右上「相册」从图片里识别，左上 ✕ 退出。
 */
@SuppressWarnings("deprecation")
public final class ScannerActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int BLUE = 0xFF1677FF;
    private static final int REQ_PICK = 2;

    private Camera camera;private TextureView preview;private TextView note;private TextView torchLabel;
    private boolean visible,ready,finished,torchOn;
    private final AtomicBoolean decoding=new AtomicBoolean(false);
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final MultiFormatReader reader=newReader();

    private static MultiFormatReader newReader(){
        MultiFormatReader r=new MultiFormatReader();
        EnumMap<DecodeHintType,Object> hints=new EnumMap<>(DecodeHintType.class);
        // 一个扫码入口兼容二维码和常见一维码：不同批次设备贴的码制可能不同
        hints.put(DecodeHintType.POSSIBLE_FORMATS,Arrays.asList(
            BarcodeFormat.QR_CODE, BarcodeFormat.CODE_128, BarcodeFormat.CODE_39,
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.ITF));
        hints.put(DecodeHintType.TRY_HARDER,Boolean.TRUE);
        r.setHints(hints);
        return r;
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().getDecorView().setSystemUiVisibility(0);

        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((view,insets)->{view.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets.consumeSystemWindowInsets();});
        preview=new TextureView(this);preview.setSurfaceTextureListener(this);
        root.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        root.addView(new Frame(this),new FrameLayout.LayoutParams(-1,-1));

        // 框下提示语（位置在 post 里按取景框算，保证永远贴在框下面）
        final TextView hint=new TextView(this);
        hint.setText("将二维码/条形码放入框内，即可自动扫描");
        hint.setTextColor(0xE6FFFFFF);hint.setTextSize(14);hint.setGravity(Gravity.CENTER);
        hint.setPadding(28,0,28,0);
        root.addView(hint,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));

        // 轻点照亮
        torchLabel=new TextView(this);
        torchLabel.setText("轻点照亮");
        torchLabel.setTextColor(0xCCFFFFFF);torchLabel.setTextSize(14);torchLabel.setGravity(Gravity.CENTER);
        torchLabel.setPadding(28,dp(10),28,dp(10));
        torchLabel.setOnClickListener(v->toggleTorch());
        root.addView(torchLabel,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));

        // 顶部：左 ✕ 关闭，右「相册」
        TextView close=new TextView(this);
        close.setText("✕");close.setTextColor(Color.WHITE);close.setTextSize(22);
        close.setGravity(Gravity.CENTER);close.setPadding(dp(18),dp(10),dp(18),dp(10));
        close.setOnClickListener(v->finish());
        root.addView(close,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));

        TextView album=new TextView(this);
        album.setText("相册");album.setTextColor(Color.WHITE);album.setTextSize(15);
        album.setGravity(Gravity.CENTER);album.setPadding(dp(18),dp(12),dp(18),dp(12));
        album.setOnClickListener(v->pickFromGallery());
        root.addView(album,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.RIGHT));

        // 底部：状态行 + 手动兜底
        note=new TextView(this);note.setText("");note.setTextColor(0xCCFFFFFF);note.setTextSize(13);
        note.setGravity(Gravity.CENTER);note.setPadding(dp(24),0,dp(24),dp(6));
        root.addView(note,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));

        TextView manual=new TextView(this);
        manual.setText("相机用不了？手动输入设备码");
        manual.setTextColor(0x99FFFFFF);manual.setTextSize(12);
        manual.setGravity(Gravity.CENTER);manual.setPadding(dp(24),dp(4),dp(24),dp(18));
        manual.setOnClickListener(v->manualInput());
        root.addView(manual,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));

        setContentView(root);

        root.post(()->{
            int w=root.getWidth(),h=root.getHeight();
            int size=Math.round(Math.min(w,h)*0.68f);
            int top=(h-size)/2;
            FrameLayout.LayoutParams hp=new FrameLayout.LayoutParams(-1,-2,Gravity.TOP);
            hp.topMargin=top+size+dp(22);root.updateViewLayout(hint,hp);
            FrameLayout.LayoutParams tp=new FrameLayout.LayoutParams(-1,-2,Gravity.TOP);
            tp.topMargin=top+size+dp(56);root.updateViewLayout(torchLabel,tp);
        });

        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA},1);
    }

    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}

    @Override protected void onResume(){super.onResume();visible=true;open();}
    @Override protected void onPause(){visible=false;release();super.onPause();}
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
    @Override public void onSurfaceTextureAvailable(SurfaceTexture st,int width,int height){ready=true;open();}
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st,int width,int height){applyAspect();}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st){ready=false;release();return true;}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture st){}

    @Override public void onRequestPermissionsResult(int code,String[] names,int[] result){
        super.onRequestPermissionsResult(code,names,result);
        if(code==1&&result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED)open();
        else note.setText("未获得相机权限，可用「相册」或手动输入");
    }

    private volatile boolean opening;
    private void open(){
        if(camera!=null||opening||!visible||!ready||finished
            ||checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return;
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
                    note.setText("nocam".equals(err)?"这台设备没有可用相机":"相机暂不可用，可用「相册」或手动输入");
                    return;
                }
                camera=opened;
                try{opened.setDisplayOrientation(90);opened.setPreviewTexture(preview.getSurfaceTexture());startPreview(opened);applyAspect();}
                catch(Exception e){release();note.setText("相机暂不可用，可用「相册」或手动输入");}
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
                    if(finished||!visible)return;
                    finishWith(text);
                });}
            });
        });
        cam.startPreview();
    }

    /**
     * TextureView 铺满全屏：按预览宽高比放大到刚好盖住屏幕，避免上下留黑边。
     * 预览帧是横向的，setDisplayOrientation(90) 之后占位是 size.height 宽、size.width 高。
     */
    private void applyAspect(){
        Camera cam=camera;TextureView view=preview;
        if(cam==null||view==null)return;
        Camera.Size size;
        try{size=cam.getParameters().getPreviewSize();}catch(Exception e){return;}
        int vw=view.getWidth(),vh=view.getHeight();
        if(size==null||vw==0||vh==0)return;
        float scale=Math.max((float)vw/size.height,(float)vh/size.width);
        Matrix m=new Matrix();
        m.setScale(scale,scale,vw/2f,vh/2f);
        view.setTransform(m);
    }

    private void release(){
        Camera current=camera;camera=null;torchOn=false;
        if(current!=null){
            try{current.setPreviewCallback(null);current.stopPreview();}catch(Exception ignored){}
            try{current.release();}catch(Exception ignored){}
        }
    }

    /** 「轻点照亮」：手电常亮，再点关闭。多数机型前摄没有闪光灯，失败就提示一句。 */
    private void toggleTorch(){
        Camera cam=camera;
        if(cam==null){note.setText("相机还没就绪，稍等一下再点");return;}
        try{
            Camera.Parameters p=cam.getParameters();
            if(p.getSupportedFlashModes()==null||!p.getSupportedFlashModes().contains(Camera.Parameters.FLASH_MODE_TORCH)){
                torchLabel.setText("这台设备不支持补光");
                return;
            }
            p.setFlashMode(torchOn?Camera.Parameters.FLASH_MODE_OFF:Camera.Parameters.FLASH_MODE_TORCH);
            cam.setParameters(p);
            torchOn=!torchOn;
            torchLabel.setText(torchOn?"已照亮 · 轻点关闭":"轻点照亮");
        }catch(Exception e){torchLabel.setText("补光没打开，这台设备不支持");}
    }

    /** 右上「相册」：从已有图片里识别二维码/条形码。 */
    private void pickFromGallery(){
        Intent intent=new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try{startActivityForResult(Intent.createChooser(intent,"选择二维码图片"),REQ_PICK);}
        catch(Exception e){note.setText("没有可用的相册应用");}
    }

    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=REQ_PICK||result!=RESULT_OK||data==null||data.getData()==null)return;
        decodeUri(data.getData());
    }

    private void decodeUri(final android.net.Uri uri){
        note.setText("正在识别图片…");
        new Thread(()->{
            String text=null;
            try{
                android.graphics.Bitmap bmp=android.provider.MediaStore.Images.Media
                    .getBitmap(getContentResolver(),uri);
                int w=bmp.getWidth(),h=bmp.getHeight();
                int[] pixels=new int[w*h];bmp.getPixels(pixels,0,w,0,0,w,h);bmp.recycle();
                RGBLuminanceSource src=new RGBLuminanceSource(w,h,pixels);
                MultiFormatReader local=newReader();
                try{text=local.decodeWithState(new BinaryBitmap(new HybridBinarizer(src))).getText();}
                catch(Exception e){
                    text=local.decodeWithState(new BinaryBitmap(new HybridBinarizer(src.invert()))).getText();
                }
                local.reset();
            }catch(Exception ignored){}
            final String t=text;
            runOnUiThread(()->{
                if(finished)return;
                if(t==null||t.trim().isEmpty()){note.setText("这张图里没认出码，换一张或直接扫");return;}
                finishWith(t.trim());
            });
        },"gallery-decode").start();
    }

    private void finishWith(String text){
        finished=true;release();
        setResult(RESULT_OK,new Intent().putExtra("payload",text));
        finish();
    }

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
                finishWith(text);
            }).show();
    }

    /** 取景框：四周压暗 + 四个蓝色 L 形角标 */
    private static final class Frame extends View{
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Frame(android.content.Context c){super(c);}
        @Override protected void onDraw(Canvas c){
            float size=Math.min(getWidth(),getHeight())*.68f;
            float l=(getWidth()-size)/2f,t=(getHeight()-size)/2f;
            p.setStyle(Paint.Style.FILL);p.setColor(0x99000000);
            c.drawRect(0,0,getWidth(),t,p);
            c.drawRect(0,t+size,getWidth(),getHeight(),p);
            c.drawRect(0,t,l,t+size,p);
            c.drawRect(l+size,t,getWidth(),t+size,p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(4));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(BLUE);
            float x=dp(26);
            c.drawLine(l,t,l+x,t,p);c.drawLine(l,t,l,t+x,p);
            c.drawLine(l+size-x,t,l+size,t,p);c.drawLine(l+size,t,l+size,t+x,p);
            c.drawLine(l,t+size-x,l,t+size,p);c.drawLine(l,t+size,l+x,t+size,p);
            c.drawLine(l+size-x,t+size,l+size,t+size,p);c.drawLine(l+size,t+size-x,l+size,t+size,p);
        }
        private float dp(float v){return v*getResources().getDisplayMetrics().density;}
    }
}
