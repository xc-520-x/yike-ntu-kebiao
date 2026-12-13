package cn.ntu.kebiao.life;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.location.Location;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.math.BigDecimal;

public final class LifeActivity extends Activity {
    private static final int INK=0xff19382f,MUTED=0xff788a82,TEAL=0xff117f71,BG=0xfff5f8f6;
    private LinearLayout root,body,nav;private TextView status;
    private SessionStore session;private ApiClient api;private int page,screen;private boolean busy;
    private CountDownTimer smsTimer;
    private String pendingScan="",currentGoods="";private JSONObject currentDevice;
    private LocationProvider locations;private Runnable afterLocationPermission;
    private final Handler polling=new Handler(Looper.getMainLooper());
    private final Handler progressTicker=new Handler(Looper.getMainLooper());
    private Runnable progressTask;private boolean foreground;
    private JSONArray selectedItems;private String selectedName="",quote="",tradeNo="",orderId="";
    private boolean paymentSent;private int payChecks;
    private String selectedPayType="13";private final AlipayBridge alipay=new AlipayBridge();
    private JSONArray paymentRoutes=new JSONArray();private boolean combinedTrade;private JSONObject selectedRoute;
    interface Success{void accept(JSONObject response)throws Exception;}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);session=new SessionStore(this);locations=new LocationProvider(this);
        try{
            api=new ApiClient(this,session);
            // 直接从首页 Tab 进来就跳过 showHome 那次整页重建（省一次全量布局）
            String tab=getIntent()!=null?getIntent().getStringExtra("tab"):null;
            openTab(tab);
            // 首页「扫一扫」直接拉起相机，不再先进这个页面让用户再点一次
            final String scanned=getIntent()!=null?getIntent().getStringExtra("payload"):null;
            if(scanned!=null&&!scanned.isEmpty()){
                getWindow().getDecorView().post(()->requireLogin(()->scan(scanned)));
            }            if(getIntent()!=null&&getIntent().getBooleanExtra("scanNow",false)){
                getWindow().getDecorView().post(()->requireLogin(()->startActivityForResult(new Intent(this,ScannerActivity.class),10)));
            }
        }
        catch(Exception e){new AlertDialog.Builder(this).setTitle("无法启动").setMessage("应用配置不完整，请使用重新构建后的安装包。").setPositiveButton("关闭",(d,w)->finish()).setCancelable(false).show();}
    }
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private boolean logged(){return !session.token().isEmpty();}
    private GradientDrawable box(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private TextView text(String value,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setLineSpacing(dp(3),1);
        if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    private void start(String title,String subtitle,int selected){
        screen++;busy=false;page=selected;polling.removeCallbacksAndMessages(null);progressTicker.removeCallbacksAndMessages(null);progressTask=null;locations.cancel();if(smsTimer!=null){smsTimer.cancel();smsTimer=null;}
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((view,insets)->{view.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets.consumeSystemWindowInsets();});
        LinearLayout head=new LinearLayout(this);head.setOrientation(LinearLayout.VERTICAL);head.setPadding(dp(24),dp(20),dp(24),dp(16));
        TextView eyebrow=text("LIFE / LITE",11,TEAL,true);eyebrow.setLetterSpacing(.2f);head.addView(eyebrow);
        TextView h=text(title,30,INK,true);LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.topMargin=dp(10);head.addView(h,hp);
        if(!subtitle.isEmpty()){TextView sub=text(subtitle,13,MUTED,false);LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2);sp.topMargin=dp(6);head.addView(sub,sp);}root.addView(head);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(20),dp(4),dp(20),dp(24));scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        status=text("",12,MUTED,false);status.setPadding(dp(24),dp(4),dp(24),dp(4));status.setVisibility(View.GONE);root.addView(status);
        nav=new LinearLayout(this);nav.setBackgroundColor(Color.WHITE);nav.setPadding(dp(12),dp(8),dp(12),dp(8));
        String[] labels={"扫一扫","订单","我的"};
        for(int i=0;i<3;i++){final int tab=i;TextView n=text(labels[i],14,i==selected?TEAL:MUTED,i==selected);n.setGravity(Gravity.CENTER);n.setPadding(0,dp(12),0,dp(12));if(i==selected)n.setBackground(box(0xffe9f5f0,14));n.setOnClickListener(v->{if(tab==0)showHome();else if(tab==1)showOrders(1);else showAccount();});nav.addView(n,new LinearLayout.LayoutParams(0,dp(48),1));}
        root.addView(nav);setContentView(root);
    }
    private LinearLayout card(){
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(20),dp(20),dp(20),dp(20));c.setBackground(box(Color.WHITE,22));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(14);body.addView(c,p);return c;
    }
    private void gap(LinearLayout c,int height){View space=new View(this);c.addView(space,new LinearLayout.LayoutParams(1,dp(height)));}
    private Button button(LinearLayout c,String label,boolean primary,View.OnClickListener listener){
        Button b=new Button(this);b.setAllCaps(false);b.setText(label);b.setTextSize(15);b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setTextColor(primary?Color.WHITE:TEAL);b.setBackground(box(primary?TEAL:0xffe9f5f0,14));b.setOnClickListener(listener);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(50));p.topMargin=dp(10);c.addView(b,p);return b;
    }
    private EditText input(LinearLayout c,String hint,int type){
        EditText e=new EditText(this);e.setHint(hint);e.setTextSize(16);e.setTextColor(INK);e.setSingleLine(true);e.setInputType(type);
        e.setPadding(dp(14),dp(12),dp(14),dp(12));e.setBackground(box(BG,12));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(52));p.topMargin=dp(12);c.addView(e,p);return e;
    }
    private void pair(LinearLayout c,String label,String value){
        if(value==null||value.isEmpty()||"null".equals(value))return;
        LinearLayout row=new LinearLayout(this);row.setPadding(0,dp(8),0,dp(8));TextView l=text(label,13,MUTED,false);row.addView(l,new LinearLayout.LayoutParams(dp(92),-2));TextView v=text(value,14,INK,false);v.setTextIsSelectable(true);row.addView(v,new LinearLayout.LayoutParams(0,-2,1));c.addView(row);
    }
    private void alert(String title,String message){if(!isFinishing()&&!isDestroyed())new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("知道了",null).show();}
    private void loginError(String path,String message){
        if(isFinishing()||isDestroyed())return;
        String report="生活轻享 "+ClientRequestProfile.VERSION+"\n"+message;
        new AlertDialog.Builder(this).setTitle(ApiErrors.operation(path)+"未完成").setMessage(report)
            .setNegativeButton("关闭",null).setPositiveButton("复制诊断",(d,w)->{
                android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                if(clipboard!=null)clipboard.setPrimaryClip(android.content.ClipData.newPlainText("生活轻享登录诊断",report));
            }).show();
    }
    private void call(String path,Map<String,String> form,Success success){call(path,form,new LinkedHashMap<>(),success);}
    private void call(String path,Map<String,String> form,Map<String,String> headers,Success success){
        if(busy)return;busy=true;final int origin=screen;status.setText("正在连接服务…");status.setVisibility(View.VISIBLE);
        api.post(path,form,headers,(response,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;busy=false;status.setVisibility(View.GONE);
            if(error!=null){if("common/sms/sendCode".equals(path)||"user/reg".equals(path))loginError(path,error);else alert("未能完成",error);return;}
            try{success.accept(response);}catch(Exception e){alert("暂不兼容","服务返回了尚未适配的数据。这次操作未被标记为成功，请查看原应用确认状态。");}
        });
    }
    /** 按 tab 直接落到对应页；""/"login" = 入口页（没登录先登录，登录完就是扫一扫）。 */
    private void openTab(String tab){
        if("orders".equals(tab)){showOrders(1);return;}
        if("account".equals(tab)){showAccount();return;}
        // 2.0.75：首页「校园生活」进来先过登录 —— 没登录落登录页，登录完直接到扫一扫
        if(logged())showHome();else showLogin();
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);setIntent(intent);
        // 热启动：只发一次 List 请求 + 局部重建，比重新 create 整个 Activity 快得多
        if(intent!=null)openTab(intent.getStringExtra("tab"));
    }
    private void requireLogin(Runnable action){
        if(logged())action.run();else new AlertDialog.Builder(this).setTitle("先登录，再使用设备").setMessage("使用你现有的胖乖生活账号登录。").setNegativeButton("稍后",null).setPositiveButton("去登录",(d,w)->showLogin()).show();
    }
    private void showHome(){
        start("扫一扫","",0);
        LinearLayout hero=card();hero.setBackground(box(TEAL,24));hero.setGravity(Gravity.CENTER_HORIZONTAL);
        ScanIcon icon=new ScanIcon(this);hero.addView(icon,new LinearLayout.LayoutParams(dp(116),dp(116)));
        TextView hint=text("对准机身上的设备二维码",13,0xffd0eee3,false);hint.setGravity(Gravity.CENTER);hero.addView(hint);gap(hero,12);
        Button scan=button(hero,"打开相机",false,v->requireLogin(()->startActivityForResult(new Intent(this,ScannerActivity.class),10)));
        scan.setBackground(box(Color.WHITE,14));
        // 2.0.75：菜鸟身份码从校园生活页撤掉（底部「快递」Tab 才是它的入口，
        // 这里再放一张卡就是重复入口，老板要求去掉）。
    }
    private void showLogin(){
        start("欢迎回来","登录后就能扫设备码。",0);LinearLayout c=card();c.addView(text("手机号登录",21,INK,true));
        EditText phone=input(c,"手机号",InputType.TYPE_CLASS_PHONE);EditText code=input(c,"短信验证码",InputType.TYPE_CLASS_NUMBER);
        CheckBox agreement=new CheckBox(this);agreement.setText("我同意将手机号和验证码提交至胖乖生活服务，用于登录现有账号。");agreement.setTextSize(12);agreement.setTextColor(MUTED);c.addView(agreement);
        Button send=button(c,"获取验证码",false,null);
        send.setOnClickListener(v->{
            String number=phone.getText().toString().trim();
            if(!number.matches("1[0-9]{10}")){alert("检查手机号","请输入11位手机号。");return;}
            if(!agreement.isChecked()){alert("登录说明","请先勾选手机号与验证码的使用说明。");return;}
            call("common/sms/sendCode",ApiClient.form("phone",number,"template","reg"),response->{
                send.setEnabled(false);smsTimer=new CountDownTimer(60000,1000){public void onTick(long ms){send.setText((ms/1000)+" 秒后可重发");}public void onFinish(){send.setEnabled(true);send.setText("重新获取验证码");}}.start();
                alert("验证码已请求","请查看短信。若原服务要求额外验证，请先在原应用完成验证后重试。");
            });
        });
        button(c,"登录",true,v->{
            String number=phone.getText().toString().trim(),verify=code.getText().toString().trim();
            if(!number.matches("1[0-9]{10}")||!verify.matches("[0-9]{4,8}")){alert("检查登录信息","请输入手机号和短信验证码。");return;}
            if(!agreement.isChecked()){alert("登录说明","请先勾选手机号与验证码的使用说明。");return;}
            call("user/reg",ApiClient.form("channel","android_app","phone",number,"verify",verify),response->{
                JSONObject data=response.optJSONObject("data");if(data==null)throw new IllegalStateException();
                session.save(data.getString("token"));showHome();
            });
        });
        LinearLayout note=card();note.addView(text("独立精简客户端",14,INK,true));gap(note,5);note.addView(text("本应用不是官方出品。账号请求直接连接原服务；登录状态加密保存在本机。原服务仍可能要求验证码或其他验证。",12,MUTED,false));
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==10&&result==RESULT_OK&&data!=null)scan(data.getStringExtra("payload"));}
    private void scan(String raw){
        try{ScanPayload p=ScanPayload.parse(raw);pendingScan=raw;call("goods/scan/v2",ApiClient.form(p.key,p.value),response->{
            JSONObject data=response.optJSONObject("data");if(data==null)throw new IllegalStateException();
            String id=data.optString("id","");if(id.isEmpty())throw new IllegalStateException();
            String category=data.optString("categoryCode","");
            if(!"00".equals(category)&&!"02".equals(category)&&!"04".equals(category)&&!"08".equals(category)){alert("暂不支持此类设备","当前版本支持洗衣机、烘干机、洗澡和饮水设备。");return;}
            if(data.optBoolean("jumpToAlipayFlag",false)||data.optBoolean("jumpToAlipayFlag2",false)){alert("需要原应用授权","该设备要求额外授权，请先通过原应用完成授权和使用。");return;}
            loadDevice(id);
        });}catch(Exception e){alert("无法识别",e.getMessage()==null?"请重新扫描设备二维码。":e.getMessage());}
    }
    private void loadDevice(String id){
        start("设备","正在读取设备信息",0);currentGoods=id;
        call("goods/normal/details",ApiClient.form("goodsId",id),response->{
            JSONObject device=response.optJSONObject("data");if(device==null)throw new IllegalStateException();
            String category=device.optString("categoryCode","");
            if(!"00".equals(category)&&!"02".equals(category)&&!"04".equals(category)&&!"08".equals(category)){alert("暂不支持此类设备","当前版本支持洗衣机、烘干机、洗澡和饮水设备。");return;}
            currentDevice=device;showDevice(device);
        });
    }
    private void showDevice(JSONObject device){
        String category=device.optString("categoryCode","");
        boolean shower="08".equals(category),water="04".equals(category);
        String typeName=shower?"洗澡设备":water?"饮水设备":"洗护设备";
        start(shower||water?typeName:"准备洗护",shower||water?"点击启动后提交解锁请求，结果以设备实际响应为准。":"请选择设备服务，价格以原服务返回为准。",0);
        LinearLayout c=card();c.addView(text(device.optString("name",typeName),22,INK,true));gap(c,8);
        pair(c,"设备类型",typeName);
        pair(c,"设备编号",device.optString("imei",currentGoods));
        pair(c,"位置",device.optString("positionName",device.optString("shopName","")));
        String deviceError=device.optString("deviceErrorMsg","");if(!deviceError.isEmpty())pair(c,"设备提示",deviceError);
        if(shower||water)button(c,"启动设备（"+(shower?"洗澡":"饮水")+"）",true,v->unlockWithLocation());
        else button(c,"选择洗护服务",true,v->loadSkus());
        button(c,"重新扫码",false,v->startActivityForResult(new Intent(this,ScannerActivity.class),10));
        button(c,"查看订单与洗护进度",false,v->showOrders(1));
    }
    private void unlockWithLocation(){
        if(!locations.hasPermission()){
            afterLocationPermission=()->unlockWithLocation();
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},23);return;
        }
        if(busy)return;busy=true;final int origin=screen;
        status.setText("正在获取设备位置…");status.setVisibility(View.VISIBLE);
        locations.locate((location,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;busy=false;status.setVisibility(View.GONE);
            if(error!=null){alert("需要定位",error);return;}
            unlockShowerOrWater(currentDevice,location);
        });
    }
    private void unlockShowerOrWater(JSONObject device,Location location){
        if(device==null||location==null){alert("设备信息不完整","未读取到设备或定位信息，请重新扫码后再试。");return;}
        String category=device.optString("categoryCode","");
        String path;
        if("08".equals(category))path="goods/shower/unlock";
        else if("04".equals(category))path="goods/water/unlock";
        else {alert("设备信息不完整","仅洗澡或饮水设备支持直接启动。");return;}
        // 沿用 showDevice 的兜底：imei 缺失时用扫码得到的 goodsId，与既有显示逻辑一致。
        String imei=device.optString("imei",currentGoods);
        String skuId=device.optString("skuId","");
        String iotBOrderNo=device.optString("iotBOrderNo","");
        if(imei.isEmpty()||skuId.isEmpty()||iotBOrderNo.isEmpty()){
            alert("设备信息不完整","设备缺少启动所需的编号或订单信息，请重新扫码或通过原应用查看。");return;
        }
        LinkedHashMap<String,String> form=ApiClient.form("skuId",skuId,"iotBOrderNo",iotBOrderNo);
        LinkedHashMap<String,String> headers=ApiClient.form("imei",imei,"categoryCode",category,"lat",Double.toString(location.getLatitude()),"lng",Double.toString(location.getLongitude()));
        if(busy)return;busy=true;final int origin=screen;
        status.setText("正在提交解锁请求…");status.setVisibility(View.VISIBLE);
        api.post(path,form,headers,(response,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;busy=false;status.setVisibility(View.GONE);
            if(error!=null){alert("解锁未完成",error);return;}
            alert("解锁请求已提交","解锁请求已提交，请留意设备。若设备没有响应，请查看订单或通过原应用确认。");
        });
    }
    // 2.0.76：附加洗剂（洗衣液 1001 / 除菌液 1002 / 柔顺剂 1003），照原应用「goods/attachList」取候选，
    // 选完套餐再弹一次勾选，勾中的项按原应用的方式并进同一张订单。
    private JSONArray attachItems;private final LinkedHashMap<String,JSONObject> attachPicked=new LinkedHashMap<>();
    private void loadSkus(){
        if(busy)return;busy=true;attachPicked.clear();final int origin=screen;
        status.setText("正在读取套餐与附加用品…");status.setVisibility(View.VISIBLE);
        api.post("goods/normal/skus",ApiClient.form("goodsId",deviceGoods()),new LinkedHashMap<>(),(skus,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;
            if(error!=null){busy=false;status.setVisibility(View.GONE);alert("未能完成",error);return;}
            api.post("goods/attachList/v3",ApiClient.form("goodsId",deviceGoods()),new LinkedHashMap<>(),(extra,extraError)->{
                if(extraError!=null){
                    // 服务端对附加清单的版本号随门店灰度：v3 不通就退回 v2，两者入参完全一致。
                    api.post("goods/attachList/v2",ApiClient.form("goodsId",deviceGoods()),new LinkedHashMap<>(),(older,olderError)->finishSkus(skus,olderError==null?older:null,olderError,origin));
                    return;
                }
                finishSkus(skus,extra,null,origin);
            });
        });
    }
    private void finishSkus(JSONObject skus,JSONObject extra,String extraError,int origin){
        if(isFinishing()||isDestroyed()||screen!=origin)return;
        busy=false;status.setVisibility(View.GONE);
        // 附加用品拿不到不影响主流程：原应用里它也只是可选项。
        attachItems=extraError==null?extractAttach(extra):null;
        try{showSkus(skus);}catch(Exception e){alert("暂不兼容","服务返回了尚未适配的数据。这次操作未被标记为成功，请查看原应用确认状态。");}
    }
    private String deviceGoods(){String g=currentDevice==null?"":currentDevice.optString("goodsId","");return g.isEmpty()?currentGoods:g;}
    private JSONArray extractAttach(JSONObject response){
        Object data=response.opt("data");JSONArray list=null;
        if(data instanceof JSONArray)list=(JSONArray)data;
        else if(data instanceof JSONObject){JSONObject box=(JSONObject)data;for(String key:new String[]{"items","list","records","attachList"})if(box.optJSONArray(key)!=null){list=box.optJSONArray(key);break;}}
        if(list==null)return null;
        JSONArray usable=new JSONArray();JSONArray unknown=new JSONArray();
        for(int i=0;i<list.length();i++){
            JSONObject item=list.optJSONObject(i);if(item==null)continue;
            if(item.optString("skuId").isEmpty()||item.optString("goodsId").isEmpty())continue;
            String code=item.optString("categoryCode");
            if("1001".equals(code)||"1002".equals(code)||"1003".equals(code))usable.put(item);
            else if(code.isEmpty())unknown.put(item);
        }
        // 门店若没下发分类码，就把这些项归到「附加用品」一组，别把功能整个吞掉。
        if(usable.length()==0)return unknown.length()==0?null:unknown;
        return usable;
    }
    private JSONArray attachGroup(String code){
        if(attachItems==null)return null;JSONArray group=new JSONArray();
        for(int i=0;i<attachItems.length();i++){JSONObject item=attachItems.optJSONObject(i);if(item!=null&&code.equals(item.optString("categoryCode")))group.put(item);}
        return group.length()==0?null:group;
    }
    /** 选套餐后弹附加洗剂：每组单选，「不加」是合法答案，默认项照原服务的 isDefault / extValue。 */
    private void showAttachPicker(JSONObject base,String baseName){
        final LinearLayout sheet=new LinearLayout(this);sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(22),dp(6),dp(22),dp(6));
        final LinkedHashMap<String,RadioGroup> groups=new LinkedHashMap<>();
        for(String code:new String[]{"1001","1002","1003",""}){
            JSONArray group=attachGroup(code);if(group==null)continue;
            String title=group.optJSONObject(0).optString("categoryName","");
            if(title.isEmpty())title="1001".equals(code)?"洗衣液":"1003".equals(code)?"柔顺剂":code.isEmpty()?"附加用品":"除菌液";
            TextView head=text(title,17,INK,true);LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.topMargin=dp(14);sheet.addView(head,hp);
            RadioGroup rg=new RadioGroup(this);rg.setOrientation(RadioGroup.VERTICAL);rg.setTag(code);
            RadioButton none=new RadioButton(this);none.setId(View.generateViewId());none.setText("不加");none.setTextSize(14);none.setTextColor(MUTED);none.setTag(null);rg.addView(none);
            RadioButton picked=none;
            for(int i=0;i<group.length();i++){
                JSONObject item=group.optJSONObject(i);if(item==null)continue;
                String price=item.optString("price","");String label=item.optString("name","附加用品");
                if(validMoney(price)&&new BigDecimal(price).signum()>0)label=label+"  ¥ "+price;
                int copies=item.optInt("copies",1);if(copies>1)label=label+" × "+copies;
                RadioButton option=new RadioButton(this);option.setId(View.generateViewId());option.setText(label);option.setTextSize(14);option.setTextColor(INK);option.setTag(item);rg.addView(option);
                boolean byDefault=item.optBoolean("isDefault",false)||item.optInt("extValue",0)==1;
                if(byDefault&&picked==none)picked=option;
            }
            rg.check(picked.getId());groups.put(code,rg);sheet.addView(rg);
        }
        ScrollView scroll=new ScrollView(this);scroll.addView(sheet);
        new AlertDialog.Builder(this).setTitle(attachTitle())
            .setView(scroll)
            .setNegativeButton("不加，直接下单",(d,w)->{attachPicked.clear();previewOrder(base,baseName);})
            .setPositiveButton("确认",(d,w)->{
                attachPicked.clear();
                for(Map.Entry<String,RadioGroup> entry:groups.entrySet()){
                    int id=entry.getValue().getCheckedRadioButtonId();if(id==-1)continue;
                    View view=entry.getValue().findViewById(id);
                    Object tag=view==null?null:view.getTag();
                    if(tag instanceof JSONObject)attachPicked.put(entry.getKey(),(JSONObject)tag);
                }
                previewOrder(base,baseName);
            }).show();
    }
    private String attachTitle(){
        boolean soap=attachGroup("1001")!=null,soft=attachGroup("1003")!=null;
        if(!soap&&!soft&&attachGroup("")!=null)return "要加附加用品吗？";
        if(soap&&soft)return "要加洗衣液或柔顺剂吗？";
        if(soap)return "要加洗衣液吗？";
        if(soft)return "要加柔顺剂吗？";
        return "要加除菌液吗？";
    }
    private JSONArray attachOrderItems()throws Exception{
        JSONArray items=new JSONArray();
        for(JSONObject item:attachPicked.values()){
            JSONObject extra=new JSONObject();
            extra.put("goodsId",item.optString("goodsId"));extra.put("skuId",item.optString("skuId"));
            // 原应用对附加项只填 goodsId / skuId / amount(=份数)，其余走服务端默认。
            extra.put("amount",Integer.toString(Math.max(1,item.optInt("copies",1))));
            extra.put("soldType","1");extra.put("num","1");extra.put("price","");
            items.put(extra);
        }
        return items;
    }
    private String attachLabel(){
        StringBuilder sb=new StringBuilder();
        for(JSONObject item:attachPicked.values()){
            String name=item.optString("name","");if(name.isEmpty())continue;
            if(sb.length()>0)sb.append("、");sb.append(name);
        }
        return sb.toString();
    }
    private void chooseSku(JSONObject item,String name,JSONObject sku){
        // 原应用 WashSkuAct.toOrder() 只在 sku.attach==1 时才拼附加项；字段缺省按「可加」处理。
        boolean canAttach=attachItems!=null&&(sku==null||!sku.has("attach")||sku.optInt("attach",1)==1);
        if(canAttach){showAttachPicker(item,name);return;}
        previewOrder(item,name);
    }
    private void showSkus(JSONObject response)throws Exception{
        JSONArray skus=response.optJSONArray("data");if(skus==null)throw new IllegalStateException();
        boolean dryer="02".equals(currentDevice.optString("categoryCode"));
        start(dryer?"选一个烘干时长":"今天怎么洗？","套餐与价格来自当前设备。",0);
        int available=0;
        for(int i=0;i<skus.length();i++){
            JSONObject sku=skus.optJSONObject(i);if(sku==null||sku.optString("skuId").isEmpty())continue;
            // Explicit unavailable flags are respected; absent flags are not invented.
            if(sku.has("scanAvailable")&&!sku.optBoolean("scanAvailable",false))continue;
            if(dryer){
                String extra=sku.optString("extAttr","");if(extra.isEmpty())continue;
                JSONArray prices=new JSONObject(extra).optJSONArray("perPrice");if(prices==null)continue;
                for(int j=0;j<prices.length();j++){
                    JSONObject fixed=prices.optJSONObject(j);if(fixed==null||!fixed.optBoolean("status",false)||fixed.optBoolean("ad",false))continue;
                    String duration=fixed.optString("time","");if(!duration.matches("[0-9]+")||new BigDecimal(duration).signum()<=0)continue;
                    String price=fixed.optString("price","");if(!validMoney(price))continue;
                    final JSONObject item=orderItem(sku,duration,duration);final String name=sku.optString("name","烘干")+" · 时长 "+duration+sku.optString("unit","");
                    LinearLayout c=card();c.addView(text(name,19,INK,true));gap(c,5);c.addView(text("¥ "+price,24,TEAL,true));
                    String desc=fixed.optString("desc","");if(!desc.isEmpty())pair(c,"说明",desc);
                    button(c,"选择这个时长",true,v->chooseSku(item,name,sku));available++;
                }
            }else{
                String price=sku.optString("price","");if(!validMoney(price))continue;
                final JSONObject item=orderItem(sku,"1","1");final String name=sku.optString("name","洗衣服务");
                LinearLayout c=card();c.addView(text(name,19,INK,true));gap(c,5);c.addView(text("¥ "+price,24,TEAL,true));
                pair(c,"服务说明",sku.optString("feature",""));button(c,"选择这个服务",true,v->chooseSku(item,name,sku));available++;
            }
        }
        if(available==0){LinearLayout c=card();c.addView(text("暂无可选服务",19,INK,true));gap(c,8);c.addView(text("当前设备没有返回可用的普通洗护套餐，请稍后重试。",13,MUTED,false));}
        button(card(),"返回设备",false,v->showDevice(currentDevice));
    }
    private boolean validMoney(String value){try{return value!=null&&value.matches("[0-9]+(\\.[0-9]{1,2})?")&&new BigDecimal(value).signum()>=0;}catch(Exception e){return false;}}
    private JSONObject orderItem(JSONObject sku,String amount,String num)throws Exception{
        JSONObject item=new JSONObject();item.put("goodsId",currentDevice.optString("goodsId",currentGoods));item.put("skuId",sku.getString("skuId"));
        item.put("amount",amount);item.put("soldType","1");item.put("num",num);item.put("price","");return item;
    }
    private void previewOrder(JSONObject item,String name){
        if(busy)return;
        JSONArray items=new JSONArray();items.put(item);
        // 附加洗剂并进同一张订单：原应用 WashSkuAct.toOrder() 就是把主项 + 勾选的 AttachItem 拼成一个数组。
        try{JSONArray extras=attachOrderItems();for(int i=0;i<extras.length();i++)items.put(extras.get(i));}catch(Exception ignored){}
        String extra=attachLabel();
        selectedItems=items;selectedName=extra.isEmpty()?name:name+" + "+extra;
        call("trade/preview/v4",ApiClient.form("items",items.toString(),"promotions","[]","isAutoSelectPromotion","0"),response->{
            JSONObject data=response.optJSONObject("data");if(data==null)throw new IllegalStateException();
            String amount=data.optString("realPrice","");if(!validMoney(amount))throw new IllegalStateException();quote=amount;combinedTrade=data.optInt("tradeType",-1)==2;
            loadPaymentRoutes(false,"",()->showCheckout());
        });
    }
    private void loadPaymentRoutes(boolean confirm,String method,Runnable next){
        String org=currentDevice.optString("orgId","");
        if(org.isEmpty()){alert("设备信息不完整","原服务未返回支付所需机构信息，请通过原应用查看该设备。");return;}
        LinkedHashMap<String,String> params=ApiClient.form("imei",currentDevice.optString("imei",""),"goodsId",currentDevice.optString("goodsId",currentGoods),"payPrice",quote,"shopId",org,"hitAd","0","useTicket","0","combineOrderStatus",Boolean.toString(combinedTrade),"confirmSelectedStatus",Boolean.toString(confirm));
        if(confirm&&!method.isEmpty())params.put("payType",method);
        call("payChannelRoute/prePay",params,response->{JSONArray routes=response.optJSONArray("data");if(routes==null)throw new IllegalStateException();paymentRoutes=routes;next.run();});
    }
    private JSONObject findPayRoute(int method){
        JSONObject first=null;
        for(int i=0;i<paymentRoutes.length();i++){
            JSONObject route=paymentRoutes.optJSONObject(i);if(route==null||method!=13)continue;
            if(!AlipayRoutePolicy.supports(route.optInt("method",13),route.optBoolean("canChecked",true),routeText(route,"thirdChannel"),route.optInt("thirdMethod",0)))continue;
            if(first==null)first=route;if(route.optBoolean("defaultFlag",false))return route;
        }return first;
    }
    private String routeText(JSONObject route,String key){return route.isNull(key)?"":route.optString(key,"");}
    private boolean alipayReady(){return AlipayBridge.available(this)&&findPayRoute(13)!=null;}
    private String alipayUnavailableReason(){
        if(!AlipayBridge.available(this))return "支付宝付款组件暂不可用，请安装最新版本后重试。";
        return "当前设备的后台尚未提供可用的支付宝付款通道。可刷新付款方式，或通过原应用完成这次订单。";
    }
    private void showCheckout(){
        start("支付宝付款","核对设备和金额后，点击付款。",0);LinearLayout c=card();
        c.addView(text(selectedName,22,INK,true));pair(c,"设备",currentDevice.optString("name",currentGoods));pair(c,"设备编号",currentDevice.optString("imei",""));
        gap(c,10);c.addView(text("应付 ¥ "+quote,28,TEAL,true));gap(c,10);
        pair(c,"付款方式","支付宝");
        c.addView(text("点击付款后将创建订单并打开支付宝收银台，实际扣款由你在支付宝确认。",13,MUTED,false));
        if(!alipayReady()){
            c.addView(text(alipayUnavailableReason(),13,MUTED,false));
            Button unavailable=button(c,"支付宝付款暂不可用",true,null);unavailable.setEnabled(false);unavailable.setAlpha(.5f);
            button(c,"刷新付款方式",false,v->loadPaymentRoutes(false,"",()->showCheckout()));
            button(c,"重新选择",false,v->loadSkus());return;
        }
        button(c,"支付宝支付",true,v->withLocation());
        button(c,"重新选择",false,v->loadSkus());
    }
    private void withLocation(){
        if(!locations.hasPermission()){
            afterLocationPermission=()->withLocation();requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},22);return;
        }
        if(busy)return;busy=true;final int origin=screen;status.setText("正在获取设备位置…");status.setVisibility(View.VISIBLE);
        locations.locate((location,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;busy=false;status.setVisibility(View.GONE);
            if(error!=null){alert("需要定位",error);return;}createOrder(location);
        });
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(request,permissions,grants);
        if(request==22){Runnable next=afterLocationPermission;afterLocationPermission=null;if(locations.hasPermission()&&next!=null)next.run();else alert("暂未提交订单","下单需要原服务的位置校验。允许定位后可再试。");}
        else if(request==23){Runnable next=afterLocationPermission;afterLocationPermission=null;if(locations.hasPermission()&&next!=null)next.run();else alert("暂未启动设备","启动设备需要原服务的位置校验。允许定位后可再试。");}
    }
    private void createOrder(Location location){
        if(busy)return;
        LinkedHashMap<String,String> headers=ApiClient.form("imei",currentDevice.optString("imei",""),"categoryCode",currentDevice.optString("categoryCode",""),"lat",Double.toString(location.getLatitude()),"lng",Double.toString(location.getLongitude()));
        busy=true;final int origin=screen;status.setText("正在提交订单…");status.setVisibility(View.VISIBLE);
        api.post("trade/create",ApiClient.form("items",selectedItems.toString(),"promotions","[]"),headers,(response,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;busy=false;status.setVisibility(View.GONE);
            if(error==null)try{
                JSONObject data=response.optJSONObject("data");if(data==null)throw new IllegalStateException();
                String nextTrade=data.getString("tradeNo"),nextOrder=data.getString("orderId");
                if(nextTrade.isEmpty()||nextOrder.isEmpty())throw new IllegalStateException();
                tradeNo=nextTrade;orderId=nextOrder;paymentSent=false;showPayment();payAlipay();return;
            }catch(Exception ignored){}
            start("请先核对订单","下单结果尚未确认，先查看已有记录。",1);LinearLayout c=card();
            c.addView(text("本次没有发起付款",20,INK,true));gap(c,8);
            c.addView(text(error==null?"订单响应暂不兼容，请在订单页或原应用确认结果。":error,13,MUTED,false));
            button(c,"查看订单记录",true,v->showOrders(1));
        });
    }
    private void showPayment(){
        start("支付宝付款","当前订单的设备和金额。",1);LinearLayout c=card();c.addView(text(selectedName,22,INK,true));
        pair(c,"设备编号",currentDevice.optString("imei",""));pair(c,"订单号",tradeNo);gap(c,12);c.addView(text("¥ "+quote,32,TEAL,true));
        if(paymentSent)button(c,"查询付款状态",true,v->{payChecks=0;pollPayment();});
        else {
        pair(c,"付款方式","支付宝");

        Button pay=button(c,"支付宝支付",true,v->payAlipay());
        pay.setEnabled(alipayReady());if(!alipayReady()){
            pay.setAlpha(.5f);c.addView(text(alipayUnavailableReason(),13,MUTED,false));
            button(c,"刷新付款方式",false,v->loadPaymentRoutes(false,"",()->showPayment()));
        }
        }
        button(c,"返回订单列表",false,v->showOrders(1));
    }
    private void payAlipay(){
        if(busy||paymentSent||findPayRoute(13)==null||!AlipayBridge.available(this))return;
        selectedPayType="13";
        selectedRoute=findPayRoute(13);
        if(selectedRoute.optBoolean("confirmSelectedStatus",false)){loadPaymentRoutes(true,"13",()->{selectedRoute=findPayRoute(13);startAlipayPrePay();});}
        else startAlipayPrePay();
    }
    private void startAlipayPrePay(){
        if(selectedRoute==null){alert("支付通道不可用","后台暂未允许该订单使用支付宝，请在原应用核对。");return;}
        LinkedHashMap<String,String> form=ApiClient.form("orderNo",tradeNo,"payType",selectedPayType,"againFlag","0");
        for(String key:new String[]{"outVoucherId","thirdChannel"}){String value=routeText(selectedRoute,key);if(!value.isEmpty())form.put(key,value);}
        call("pay/unify/prePay",form,response->{
            JSONObject data=response.optJSONObject("data");if(data==null)throw new IllegalStateException();
            if(data.isNull("prepayParam")){alert("支付宝暂不可用","后台未返回本订单的支付宝付款参数，请先核对订单。");return;}
            String parameters=data.getString("prepayParam");if(parameters.trim().isEmpty()||"null".equals(parameters.trim())){alert("支付宝暂不可用","后台未返回有效的支付宝付款参数，请先核对订单。");return;}
            paymentSent=true;busy=true;final int origin=screen;status.setText("正在打开支付宝收银台…");status.setVisibility(View.VISIBLE);
            alipay.pay(this,parameters,(sdkStatus,error)->{
                if(isFinishing()||isDestroyed()||screen!=origin)return;busy=false;status.setVisibility(View.GONE);
                if(error!=null){showPayment();alert("请核对支付状态",error);return;}
                // SDK results, including 9000, never replace backend confirmation.
                payChecks=0;pollPayment();
            });
        });
    }
    private void pollPayment(){
        start("核对付款状态","以后台返回的支付结果为准。",1);LinearLayout c=card();c.addView(text("正在确认…",22,INK,true));pair(c,"订单号",tradeNo);
        button(c,"查看订单详情",false,v->loadOrder(orderId));final int origin=screen;
        api.post("order/pay_status",ApiClient.form("orderNo",tradeNo,"payType",selectedPayType),(response,error)->{
            if(isFinishing()||isDestroyed()||screen!=origin)return;
            if(error==null&&response.opt("data") instanceof Boolean&&response.optBoolean("data",false)){showPaid();return;}
            if(error!=null||++payChecks>=10){start("付款状态待确认","请先确认已有订单，避免重复支付。",1);LinearLayout pending=card();pending.addView(text("暂未收到付款成功确认",20,INK,true));if(error!=null)pair(pending,"服务提示",error);button(pending,"重新查询",true,v->{payChecks=0;pollPayment();});button(pending,"查看订单",false,v->loadOrder(orderId));return;}
            polling.postDelayed(()->{if(screen==origin)pollPayment();},2500);
        });
    }
    private void showPaid(){
        start("付款已确认","设备启动情况请继续查看订单状态。",1);LinearLayout c=card();c.addView(text("支付成功",26,TEAL,true));pair(c,"订单号",tradeNo);
        button(c,"查询设备启动状态",true,v->checkDeviceStarted());
        button(c,"查看订单详情",false,v->loadOrder(orderId));
        call("order/sync",ApiClient.form("orderNo",tradeNo,"payType",selectedPayType),response->{
            JSONObject data=response.optJSONObject("data");if(data!=null){String message=data.optString("msg",data.optString("message",""));if(!message.isEmpty())pair(c,"设备提示",message);}
        });
    }
    private void checkDeviceStarted(){
        call("order/detail",ApiClient.form("orderId",orderId),response->{
            JSONObject order=response.optJSONObject("data");if(order==null)throw new IllegalStateException();
            String deviceOrderNo=order.optString("orderNo","");if(deviceOrderNo.isEmpty())throw new IllegalStateException();
            call("machine/device_is_start",ApiClient.form("orderNo",deviceOrderNo),result->{
                Object data=result.opt("data");if(!(data instanceof Boolean))throw new IllegalStateException();
                alert((Boolean)data?"设备已启动":"设备尚未确认启动",(Boolean)data?"原服务已返回设备启动确认，请留意现场设备运行情况。":"暂未收到设备启动确认，请稍后查询或到原应用查看该订单。");
            });
        });
    }
    private void showOrders(int index){
        if(!logged()){start("我的订单","登录后查看洗衣和烘干记录。",1);button(card(),"登录查看订单",true,v->showLogin());return;}
        start("我的订单","查看服务进度，保留每一次洗护记录。",1);
        call("order/list",ApiClient.form("page",Integer.toString(index),"pageSize","20","displayTag","0"),response->{
            Object data=response.opt("data");JSONArray list=null;
            if(data instanceof JSONArray)list=(JSONArray)data;
            else if(data instanceof JSONObject){JSONObject obj=(JSONObject)data;for(String key:new String[]{"items","records","list"})if(obj.optJSONArray(key)!=null){list=obj.optJSONArray(key);break;}}
            if(list==null)throw new IllegalStateException();
            if(list.length()==0){LinearLayout c=card();c.addView(text("这一页还没有订单",19,INK,true));gap(c,8);c.addView(text("完成一次洗衣或烘干后，再来这里看看。",13,MUTED,false));}
            for(int i=0;i<list.length();i++){JSONObject order=list.optJSONObject(i);if(order==null)continue;LinearLayout c=card();
                c.addView(text(order.optString("machineName",order.optString("goodsName",order.optString("name","洗护订单"))),18,INK,true));
                pair(c,"订单号",order.optString("orderNo",order.optString("id","")));pair(c,"状态",order.optString("orderStatusName",order.optString("statusName","")));pair(c,"创建时间",order.optString("createTime",""));
                pair(c,"服务",order.optString("machineFunctionName",""));pair(c,"支付金额",order.optString("payPrice",""));
                String id=order.optString("id",order.optString("orderId",""));if(!id.isEmpty())button(c,"查看详情",false,v->loadOrder(id));
            }
            LinearLayout pager=card();if(index>1)button(pager,"上一页",false,v->showOrders(index-1));
            if(list.length()>=20)button(pager,"下一页",false,v->showOrders(index+1));button(pager,"刷新",false,v->showOrders(index));
        });
    }
    private void loadOrder(String id){
        start("订单详情","订单和设备状态来自原服务。",1);
        call("order/detail",ApiClient.form("orderId",id),response->{
            JSONObject d=response.optJSONObject("data");if(d==null)throw new IllegalStateException();showLaundryProgress(d);LinearLayout c=card();
            c.addView(text(d.optString("machineName",d.optString("goodsName",d.optString("name","洗护订单"))),21,INK,true));
            pair(c,"订单号",d.optString("orderNo",""));pair(c,"状态",d.optString("orderStatusName",d.optString("statusName","")));
            pair(c,"设备编号",d.optString("imei",""));pair(c,"创建时间",d.optString("createTime",""));pair(c,"服务内容",d.optString("machineFunctionName",d.optString("skuName","")));
            pair(c,"门店",d.optString("shopName",""));pair(c,"支付金额",d.optString("payPrice",""));pair(c,"支付方式",d.optString("payTypeName",""));pair(c,"付款时间",d.optString("payTime",""));
            if(d.optInt("orderType",-1)==3)pair(c,"解锁时间",d.optString("beginTime",""));
            pair(c,"退款时间",d.optString("refundTime",""));
            button(c,"刷新状态",true,v->loadOrder(id));button(c,"返回订单",false,v->showOrders(1));
        });
    }
    private void showLaundryProgress(JSONObject order){
        LinearLayout c=card();c.setBackground(box(0xffe9f5f0,22));
        String expected=order.optString("completeTime","");String actual=order.optString("finishTime","");
        if(LaundryTiming.finished(actual,api.nowMillis())){
            c.addView(text("后台已返回完成记录",22,TEAL,true));pair(c,"实际完成",actual);
            if(LaundryTiming.parse(expected)>0)pair(c,"原预计洗完",expected);
            return;
        }
        c.addView(text("预计剩余",15,TEAL,true));TextView countdown=text("待设备返回",36,INK,true);gap(c,8);c.addView(countdown);
        TextView hint=text("",12,MUTED,false);gap(c,8);c.addView(hint);
        long end=LaundryTiming.parse(expected);
        if(end>0)pair(c,"预计洗完",expected);
        final int origin=screen;
        progressTask=new Runnable(){public void run(){
            if(isFinishing()||isDestroyed()||screen!=origin)return;
            long remain=LaundryTiming.remaining(end,api.nowMillis());countdown.setText(LaundryTiming.duration(remain));
            hint.setText(end<=0?"原服务尚未返回预计结束时间，可点击刷新状态。":remain==0?"预计时间已到，仍需以设备和后台完成状态为准。":"洗衣时间会受水压、衣物重量影响，此倒计时仅供参考。时间按北京时间显示。");
            if(foreground&&remain>0)progressTicker.postDelayed(this,1000);
        }};
        progressTask.run();
    }
    private void showAccount(){
        start("我的","功能少一点，使用轻一点。",2);LinearLayout c=card();c.addView(text(logged()?"已登录":"还未登录",23,INK,true));gap(c,8);
        c.addView(text(logged()?"已连接你的原服务账号。":"登录后使用设备并查看真实订单。",13,MUTED,false));
        if(!logged())button(c,"手机号登录",true,v->showLogin());
        else {
            button(c,"退出登录",false,v->new AlertDialog.Builder(this).setTitle("退出当前账号？").setMessage("本机会清除登录状态，已有订单不受影响。").setNegativeButton("取消",null).setPositiveButton("退出",(d,w)->{session.clear();showAccount();}).show());
        }
        LinearLayout payment=card();payment.addView(text("付款方式",18,INK,true));
        button(payment,"支付宝 · 默认付款方式",true,v->showPaymentMethods());
        LinearLayout about=card();about.addView(text("生活轻享",18,INK,true));pair(about,"版本",ClientRequestProfile.VERSION+" · 测试版");pair(about,"核心功能","扫码 / 洗衣 / 烘干 / 订单");
        button(about,"数据与隐私",false,v->alert("数据与隐私","手机号、验证码和业务请求直接提交至胖乖生活服务。本应用不接入广告或自有后台。支付宝付款会调用官方SDK，并依其服务及隐私规则处理支付所需信息。登录状态使用Android Keystore加密保存；退出登录会删除本机会话。相机仅在扫码页使用，不保存图像；仅在提交订单时读取定位并交由原服务校验。"));
    }
    private void showPaymentMethods(){
        start("付款方式","下单时选择支付宝完成付款。",2);LinearLayout c=card();
        c.addView(text("支付宝",24,TEAL,true));pair(c,"设置","默认付款方式");gap(c,8);
        c.addView(text("扫描设备并选择服务后，直接进入支付宝付款页。点击“支付宝支付”会创建订单并打开支付宝收银台，由你在支付宝确认付款。",14,INK,false));
        gap(c,8);c.addView(text("是否可用以这台设备当前订单返回的付款通道为准。",12,MUTED,false));
        button(c,"返回我的",false,v->showAccount());
    }
    @Override public void onBackPressed(){if(page!=0||!currentGoods.isEmpty()){currentGoods="";currentDevice=null;showHome();}else super.onBackPressed();}
    @Override protected void onStart(){super.onStart();foreground=true;if(progressTask!=null){progressTicker.removeCallbacksAndMessages(null);progressTask.run();}}
    @Override protected void onStop(){foreground=false;progressTicker.removeCallbacksAndMessages(null);super.onStop();}
    @Override protected void onDestroy(){if(api!=null)api.close();alipay.close();if(smsTimer!=null)smsTimer.cancel();if(locations!=null)locations.cancel();polling.removeCallbacksAndMessages(null);progressTicker.removeCallbacksAndMessages(null);super.onDestroy();}
    private static final class ScanIcon extends View{
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);ScanIcon(android.content.Context c){super(c);}
        @Override protected void onDraw(Canvas canvas){float s=getWidth()/100f;canvas.save();canvas.scale(s,s);paint.setColor(Color.WHITE);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(4);
            canvas.drawLine(20,35,20,20,paint);canvas.drawLine(20,20,35,20,paint);canvas.drawLine(65,20,80,20,paint);canvas.drawLine(80,20,80,35,paint);canvas.drawLine(20,65,20,80,paint);canvas.drawLine(20,80,35,80,paint);canvas.drawLine(65,80,80,80,paint);canvas.drawLine(80,65,80,80,paint);
            canvas.drawRect(32,32,43,43,paint);canvas.drawRect(57,32,68,43,paint);canvas.drawRect(32,57,43,68,paint);canvas.drawLine(57,57,68,57,paint);canvas.drawLine(57,65,68,65,paint);canvas.restore();}
    }
}
