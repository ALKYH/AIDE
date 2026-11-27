package dev.aide.sandbox;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.content.pm.PackageManager;
import android.os.*;
import android.view.*;
import android.widget.*;

/** Debug-build-only bridge. All actions are directed to this process's own activity. */
public final class DebugGuest extends Service implements Application.ActivityLifecycleCallbacks {
    private Activity active;
    private boolean floatOnStart;
    private Messenger host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HandlerThread guardThread = new HandlerThread("aide-sandbox-watchdog");
    private Handler guard;
    private Messenger endpoint;
    private final Runnable terminate = () -> android.os.Process.killProcess(android.os.Process.myPid());
    private void renewLease(){guard.removeCallbacks(terminate);guard.postDelayed(terminate,12000);}
    private final Handler ui = new Handler(Looper.getMainLooper(), message -> {
        try {
            Bundle args = message.getData();
            if (message.what == 1) {
                stopSession();
                host = message.replyTo;
                floatOnStart=true;
                reply(-1,"启动",false);
                return true;
            }
            if (active == null) throw new IllegalStateException("应用页面尚未就绪");
            View root = active.getWindow().getDecorView();
            if (message.what!=6 && (active.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0)
                throw new IllegalStateException("页面已禁止调试观察和输入");
            if (message.what!=6 && !root.isShown())throw new IllegalStateException("调试页面当前不可见");
            renewLease();
            if (message.what == 2) {
                StringBuilder tree = new StringBuilder();
                describe(root,root,tree,new int[]{0});
                reply(message.arg1,tree.toString(),false);
            } else if (message.what == 3) {
                float x=args.getFloat("x"), y=args.getFloat("y");
                if (!(x>=0 && x<=1 && y>=0 && y<=1)) throw new IllegalArgumentException("坐标超出页面");
                long now=SystemClock.uptimeMillis();
                for(int action : new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
                    MotionEvent ev=MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,x*(root.getWidth()-1),y*(root.getHeight()-1),0);
                    try {root.dispatchTouchEvent(ev);} finally {ev.recycle();}
                }
                reply(message.arg1,"已点击",false);
            } else if (message.what == 4) {
                View focused=active.getCurrentFocus();
                String text=args.getString("text","");
                if(text.length()>512)throw new IllegalArgumentException("单次输入最多 512 字符");
                android.view.inputmethod.InputConnection input=focused==null ? null :
                    focused.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                if(input==null || !input.commitText(text,1))throw new IllegalStateException("请先选择文本输入框");
                reply(message.arg1,"已输入",false);
            } else if (message.what == 6) {
                reply(message.arg1,"响应正常",false);
            } else if (message.what == 7) {
                final int id=message.arg1;
                Bitmap image=Bitmap.createBitmap(480,800,Bitmap.Config.ARGB_8888);
                PixelCopy.request(active.getWindow(),image,result->{
                    try {
                        if(result!=PixelCopy.SUCCESS)throw new IllegalStateException("读取应用画面失败 "+result);
                        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
                        image.compress(Bitmap.CompressFormat.JPEG,65,bytes);
                        if(bytes.size()>230000)throw new IllegalStateException("画面超出传输上限");
                        reply(id,android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP),false);
                    }catch(Exception e){reply(id,e.getMessage(),true);}finally{image.recycle();}
                },handler);
            } else if(message.what==8){
                final int id=message.arg1;
                float x=args.getFloat("x"),y=args.getFloat("y"),endX=args.getFloat("endX"),endY=args.getFloat("endY");
                if(!(x>=0 && x<=1 && y>=0 && y<=1 && endX>=0 && endX<=1 && endY>=0 && endY<=1))
                    throw new IllegalArgumentException("滑动超出页面");
                long down=SystemClock.uptimeMillis();
                for(int i=0;i<=8;i++){
                    final int step=i;
                    handler.postAtTime(()->{
                        if(active==null || active.getWindow().getDecorView()!=root)return;
                        float t=step/8f;
                        int action=step==0?MotionEvent.ACTION_DOWN:step==8?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE;
                        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,
                            (x+(endX-x)*t)*(root.getWidth()-1),(y+(endY-y)*t)*(root.getHeight()-1),0);
                        try{root.dispatchTouchEvent(event);}finally{event.recycle();}
                        if(step==8)reply(id,"已滑动",false);
                    },down+i*32L);
                }
            } else if(message.what==9){
                active.onBackPressed();reply(message.arg1,"已返回",false);
            }
        } catch(Exception e){reply(message.arg1,String.valueOf(e.getMessage()),true);}
        return true;
    });
    private void describe(View root,View view,StringBuilder out,int[] count){
        if(count[0]++>=256 || out.length()>=10000 || !view.isShown())return;
        String label=view instanceof TextView ? ((TextView)view).getText().toString() : "";
        if(label.isEmpty() && view.getContentDescription()!=null)label=view.getContentDescription().toString();
        if(view instanceof EditText)label="输入框";
        if(view.isClickable() || !label.isEmpty()){
            int[] xy=new int[2], origin=new int[2];view.getLocationOnScreen(xy);root.getLocationOnScreen(origin);
            int x=xy[0]-origin[0],y=xy[1]-origin[1];
            out.append(view.getClass().getSimpleName()).append(" [").append(x*480/root.getWidth()).append(',').append(y*800/root.getHeight())
                .append(',').append((x+view.getWidth())*480/root.getWidth()).append(',').append((y+view.getHeight())*800/root.getHeight()).append("] ")
                .append(label.substring(0,Math.min(label.length(),140))).append('\n');
        }
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount() && count[0]<256;i++)describe(root,group.getChildAt(i),out,count);
        }
    }
    private void reply(int id,String text,boolean error){
        if(host==null)return;
        Message m=Message.obtain(null,error ? 1 : 0,id,0);
        Bundle b=new Bundle();b.putString("result",text);m.setData(b);
        try{host.send(m);}catch(RemoteException ignored){stopSession();}
    }
    private void stopSession(){
        host=null;
        if(active!=null){active.finishAndRemoveTask();active=null;}
    }
    public void onCreate(){
        super.onCreate();
        getApplication().registerActivityLifecycleCallbacks(this);
        guardThread.start();
        guard=new Handler(guardThread.getLooper());
        endpoint=new Messenger(new Handler(guardThread.getLooper(),message->{
            if(!"com.alky.aide".equals(getPackageManager().getNameForUid(message.sendingUid)))return true;
            if(message.what==5){terminate.run();return true;}
            if(message.what==1){
                renewLease();
                try{message.replyTo.getBinder().linkToDeath(terminate::run,0);}
                catch(RemoteException e){terminate.run();return true;}
            }
            ui.sendMessage(Message.obtain(message));return true;
        }));
    }
    public IBinder onBind(Intent intent){return endpoint.getBinder();}
    public boolean onUnbind(Intent intent){stopSession();return false;}
    public void onDestroy(){stopSession();guardThread.quitSafely();getApplication().unregisterActivityLifecycleCallbacks(this);super.onDestroy();}
    public void onActivityResumed(Activity a){
        if(host!=null){
            active=a;
            handler.postDelayed(()->{
                if(active!=a)return;
                if(floatOnStart && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)){
                    floatOnStart=false;
                    try{a.enterPictureInPictureMode(new PictureInPictureParams.Builder().build());}catch(IllegalStateException ignored){}
                }
                reply(0,"已连接",false);
            },450);
        }
    }
    public void onActivityDestroyed(Activity a){if(active==a)active=null;}
    public void onActivityPaused(Activity a){}
    public void onActivityCreated(Activity a,Bundle b){}
    public void onActivityStarted(Activity a){}
    public void onActivityStopped(Activity a){}
    public void onActivitySaveInstanceState(Activity a,Bundle b){}
}
