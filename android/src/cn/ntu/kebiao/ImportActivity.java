package cn.ntu.kebiao;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;

/** 学校页面负责认证，不接触密码明文。登录到教务后按所选学期读取接口；DOM只作后备。 */
public class ImportActivity extends Activity {
    public static final String EXTRA_JSON = "courses_json";
    private static final String JW_HOST = "tdjw.ntu.edu.cn";
    private static final String INDEX = "https://tdjw.ntu.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default";
    // 带 service 的完整入口：登录后直接换到教务会话
    private static final String START_URL = "https://authserver.ntu.edu.cn/authserver/login?service=https%3A%2F%2Ftdjw.ntu.edu.cn%2Fsso%2Fjziotlogin";
    // 不带 service 的短入口：某些网络/转发环境下完整链接会被拦或转义坏掉，用它兜底
    private static final String SHORT_URL = "https://authserver.ntu.edu.cn/authserver/login";
    private static final int MAX_HOPS = 6;
    private WebView web;
    private TextView status;
    private TextView address;
    private Button review;
    private ProgressBar bar;
    private String autoJs, observeJs, ntuJs;
    private final Handler handler = new Handler();
    private final Set<String> injected = new HashSet<String>();
    private final Set<String> triedLinks = new HashSet<String>();
    private final LinkedHashMap<String, JSONObject> collected = new LinkedHashMap<String, JSONObject>();
    private JSONObject latest = new JSONObject();
    private int generation, hops, year;
    private String termCode;
    private boolean closed, openedIndex, apiRunning, semesterResult, apiStatusShown, retriedShort;

    @SuppressLint("SetJavaScriptEnabled")
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        java.util.Calendar today = java.util.Calendar.getInstance();
        int month = today.get(java.util.Calendar.MONTH) + 1;
        year = today.get(java.util.Calendar.YEAR) - (month < 9 ? 1 : 0);
        termCode = month >= 9 || month == 1 ? "3" : "12";
        getWindow().setStatusBarColor(Color.rgb(247,249,252));
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(4), dp(8), dp(4));
        Button close = button("返回");
        close.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ finish(); }});
        row.addView(close);
        TextView title = new TextView(this);
        title.setText("南通大学 · 教务导入"); title.setTextSize(16); title.setTextColor(Color.rgb(26,37,53));
        row.addView(title, new LinearLayout.LayoutParams(0,-2,1));
        Button term = button("学期");
        term.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ chooseTerm(); }});
        row.addView(term); root.addView(row);
        status = new TextView(this);
        status.setPadding(dp(14),dp(8),dp(14),dp(8));
        status.setTextColor(Color.rgb(35,81,139)); status.setTextSize(13);
        status.setText(termLabel()+"\n在学校页面登录，随后读取完整学期课表。最后可逐门核对。");
        root.addView(status);
        address = new TextView(this); address.setTextSize(10); address.setPadding(dp(14),0,dp(14),dp(5));
        root.addView(address);
        bar = new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        root.addView(bar,new LinearLayout.LayoutParams(-1,dp(2)));
        web = new WebView(this);
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout actions = new LinearLayout(this); actions.setPadding(dp(8),dp(4),dp(8),dp(4));
        Button scan = button("重新读取");
        scan.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){
            semesterResult=false; apiRunning=false; samplePage(); startSchoolApi();
        }});
        actions.addView(scan,new LinearLayout.LayoutParams(0,-2,1));
        review = button("核对课程（0）"); review.setEnabled(false);
        review.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ deliverPreview(); }});
        actions.addView(review,new LinearLayout.LayoutParams(0,-2,1)); root.addView(actions);
        setContentView(root);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true); settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true); settings.setUseWideViewPort(true);
        settings.setSupportZoom(true); settings.setBuiltInZoomControls(true); settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,true);
        autoJs=readAsset("jw-auto.js"); observeJs=readAsset("jw-observe.js"); ntuJs=readAsset("jw-ntu.js");
        web.setWebViewClient(new WebViewClient(){
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){
                generation++; handler.removeCallbacksAndMessages(null); apiRunning=false; apiStatusShown=false;
                injectObserver(); showAddress(url);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest req){ return external(req.getUrl().toString()); }
            @Override @SuppressWarnings("deprecation") public boolean shouldOverrideUrlLoading(WebView view,String url){ return external(url); }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error){
                if(closed || request==null || !request.isForMainFrame()) return;
                String desc = error==null ? "" : String.valueOf(error.getDescription());
                int code = error==null ? 0 : error.getErrorCode();
                bar.setVisibility(View.GONE);
                status.setText(termLabel()+"\n学校页面没打开（错误 "+code+"："+desc+"）。可能是网络、DNS 或链接被改；点上方「学期」旁的返回，或按下面按钮换短链接重试。");
                // 网络类错误自动退到不带 service 的短链接重试一次，避免卡在错误页
                if(!retriedShort && (code==ERROR_HOST_LOOKUP || code==ERROR_CONNECT || code==ERROR_TIMEOUT || code==ERROR_BAD_URL)){
                    retriedShort = true;
                    cn.ntu.kebiao.life.WebViewUrls.load(web, SHORT_URL);
                }
            }
            @Override public void onPageFinished(WebView view,String url){
                if(closed || url==null) return;
                injectObserver(); showAddress(url); bar.setVisibility(View.GONE);
                String host=Uri.parse(url).getHost();
                if("authserver.ntu.edu.cn".equals(host)){
                    status.setText(termLabel()+"\n请在学校页面完成登录和验证码。"); return;
                }
                if(JW_HOST.equals(host) && !url.contains("/kbcx/") && !openedIndex){
                    openedIndex=true; cn.ntu.kebiao.life.WebViewUrls.load(web, INDEX); return;
                }
                injected.add(url);
                samplePage(); startSchoolApi();
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onProgressChanged(WebView v,int progress){
                bar.setProgress(progress); bar.setVisibility(progress==100?View.GONE:View.VISIBLE);
                if(progress>=10 && progress<100) injectObserver();
            }
            @Override public boolean onJsPrompt(WebView v,String url,String message,String def,JsPromptResult result){
                if(message==null || !message.startsWith("__KB_")) return false;
                result.confirm();
                try {
                    if(message.startsWith("__KB_RESULT__")) onCourses(message.substring(13));
                    else if(message.startsWith("__KB_LINK__")) onLinks(message.substring(11));
                    else if(message.startsWith("__KB_NTU_STATUS__")) {
                        JSONObject s=new JSONObject(message.substring(17)); apiRunning=false; apiStatusShown=true;
                        status.setText(termLabel()+"\n"+s.optString("message","学校接口未返回课表"));
                    } else if(message.startsWith("__KB_NONE__") && collected.isEmpty() && !apiRunning && !apiStatusShown){
                        status.setText(termLabel()+"\n等待课表加载。可打开课表菜单后点重新读取。");
                    }
                } catch(Exception e){ status.setText("读取返回内容失败："+e.getMessage()); }
                return true;
            }
        });
        cn.ntu.kebiao.life.WebViewUrls.load(web, START_URL);
    }
    private Button button(String text){ Button b=new Button(this); b.setText(text); b.setTextSize(12); b.setAllCaps(false); b.setMinWidth(0); b.setMinimumWidth(0); return b; }
    private String termLabel(){ return year+"–"+(year+1)+" 学年 · 第"+("3".equals(termCode)?"1":"2")+"学期"; }
    private void chooseTerm(){
        LinearLayout content=new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(dp(20),0,dp(20),0);
        final EditText y=new EditText(this); y.setInputType(2); y.setText(String.valueOf(year)); y.setHint("学年起始年份，例如2026"); content.addView(y);
        final android.widget.Spinner t=new android.widget.Spinner(this);
        t.setAdapter(new android.widget.ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"第一学期","第二学期"}));
        t.setSelection("3".equals(termCode)?0:1); content.addView(t);
        new AlertDialog.Builder(this).setTitle("选择要导入的学期").setView(content).setNegativeButton("取消",null)
            .setPositiveButton("读取该学期",new DialogInterface.OnClickListener(){ public void onClick(DialogInterface d,int w){
                try { int chosen=Integer.parseInt(y.getText().toString()); if(chosen<2000 || chosen>2100) return;
                    year=chosen; termCode=t.getSelectedItemPosition()==0?"3":"12";
                    collected.clear(); latest=new JSONObject(); semesterResult=false; apiRunning=false;
                    review.setText("核对课程（0）"); review.setEnabled(false);
                    if(web!=null) cn.ntu.kebiao.life.WebViewUrls.load(web, INDEX); // New document cancels the previous term's in-flight requests.
                }catch(Exception e){status.setText("请输入正确的学年年份");}
            }}).show();
    }
    private boolean external(String url){
        if(url==null) return true;
        String scheme=Uri.parse(url).getScheme();
        return !("https".equals(scheme)||"http".equals(scheme)||"about".equals(scheme));
    }
    private void injectObserver(){ if(!closed && web!=null && observeJs!=null) web.evaluateJavascript(observeJs,null); }
    private void startSchoolApi(){
        if(closed || web==null || apiRunning || ntuJs==null) return;
        String host=Uri.parse(web.getUrl()==null?"":web.getUrl()).getHost();
        if(!JW_HOST.equals(host)) return;
        apiRunning=true; apiStatusShown=false;
        status.setText(termLabel()+"\n正在读取学校完整学期接口和校历…");
        web.evaluateJavascript("window.__KB_NTU_TERM__={year:"+year+",term:'"+termCode+"'};"+ntuJs,null);
    }
    private void samplePage(){
        final int token=generation;
        handler.removeCallbacksAndMessages(null);
        for(int n=0;n<8;n++){
            handler.postDelayed(new Runnable(){ public void run(){
                if(closed || web==null || token!=generation || semesterResult) return;
                web.evaluateJavascript(autoJs,null);
            }},n*1200L);
        }
    }
    private void onCourses(String json) throws Exception {
        JSONObject packet=new JSONObject(json);
        JSONArray courses=packet.optJSONArray("courses"); if(courses==null) return;
        boolean school=packet.optBoolean("schoolApi",false);
        if(semesterResult && !school) return;
        if(school){ collected.clear(); semesterResult=true; apiRunning=false; }
        for(int i=0;i<courses.length();i++){
            JSONObject c=courses.optJSONObject(i); if(c==null) continue;
            String key=c.optString("name")+"|"+c.optString("teacher")+"|"+c.optString("room")+"|"+c.optInt("day")+"|"+c.optInt("start")+"|"+c.optInt("span")+"|"+String.valueOf(c.opt("weeks"));
            collected.put(key,c);
        }
        latest=packet;
        review.setText("核对课程（"+collected.size()+"）"); review.setEnabled(!collected.isEmpty());
        status.setText(termLabel()+"\n"+(school?"已读到整学期接口：":"页面已采集：")+collected.size()+" 条上课安排。点下方核对课程，确认后才保存。");
        // 不在首次抓到数据时finish，留出异步加载和完整性核对的机会。
    }
    private void deliverPreview(){
        if(collected.isEmpty()) return;
        try {
            JSONObject payload=new JSONObject(latest.toString());
            JSONArray courses=new JSONArray(); for(JSONObject c:collected.values()) courses.put(c);
            payload.put("courses",courses); payload.put("app","ntu-kebiao"); payload.put("version",2);
            JSONObject meta=payload.optJSONObject("meta"); if(meta==null) meta=new JSONObject();
            meta.put("school","南通大学"); meta.put("term",termLabel());
            String start=payload.optString("termStart","");
            if(semesterResult && start.matches("\\d{4}-\\d{2}-\\d{2}")) meta.put("termStart",start);
            payload.put("meta",meta);
            if(!semesterResult){payload.put("scope","当前已加载页面，完整学期未核对"); payload.remove("termStart");}
            Intent data=new Intent(); data.putExtra(EXTRA_JSON,payload.toString()); setResult(RESULT_OK,data); finish();
        }catch(Exception e){status.setText("生成核对列表失败："+e.getMessage());}
    }
    private void onLinks(String json) throws Exception {
        if(!collected.isEmpty()||apiRunning||hops>=MAX_HOPS) return;
        JSONArray arr=new JSONObject(json).optJSONArray("candidates"); if(arr==null) return;
        for(int i=0;i<arr.length();i++){
            String url=arr.getJSONObject(i).optString("url","");
            if(external(url)||triedLinks.contains(url)) continue;
            triedLinks.add(url); hops++; cn.ntu.kebiao.life.WebViewUrls.load(web, url); return;
        }
    }
    private void showAddress(String url){
        if(url==null) return;
        Uri u=Uri.parse(url);
        // 只显示主机和路径，不显示ticket等查询参数。
        address.setText((u.getHost()==null?"":u.getHost())+(u.getPath()==null?"":u.getPath()));
    }
    private String readAsset(String name){
        try(InputStream input=getAssets().open(name);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];int count;while((count=input.read(buf))!=-1) out.write(buf,0,count);
            return out.toString("UTF-8");
        }catch(Exception e){return null;}
    }
    private int dp(int value){return Math.round(getResources().getDisplayMetrics().density*value);}
    @Override public void onBackPressed(){if(web!=null && web.canGoBack()){web.goBack();}else super.onBackPressed();}
    @Override protected void onDestroy(){closed=true;generation++;handler.removeCallbacksAndMessages(null);if(web!=null){web.stopLoading();web.destroy();web=null;}super.onDestroy();}
}
