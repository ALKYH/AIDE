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
    private Activity resumed;
    private boolean guardedDispatch;
    private boolean floatOnStart;
    private java.lang.ref.WeakReference<EditText> tappedEditor;

    // Picture-in-picture may not grant window focus. Only retain a direct tap
    // on a visible, editable field in the current debug window.
    private static View hit(View view, int x, int y) {
        android.graphics.Rect rect=new android.graphics.Rect();
        if(!view.isShown() || view.getAlpha()==0 || !view.getGlobalVisibleRect(rect) || !rect.contains(x,y))return null;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=group.getChildCount()-1;i>=0;i--){
                View found=hit(group.getChildAt(i),x,y);
                if(found!=null)return found;
            }
        }
        return view instanceof EditText || view.isClickable() ? view : null;
    }

    private Messenger host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HandlerThread guardThread = new HandlerThread("aide-sandbox-watchdog");
    private Handler guard;
    private Messenger endpoint;
    private boolean external;
    private String ticket;
    private long capturedAt;
    private View capturedRoot;
    private byte[] capturedImage;
    private String capturedTree;
    private final Runnable terminate = () -> {
        if (external) handler.post(this::stopSession);
        else android.os.Process.killProcess(android.os.Process.myPid());
    };
    private void renewLease(){guard.removeCallbacks(terminate);guard.postDelayed(terminate,12000);}
    private final Handler ui = new Handler(Looper.getMainLooper(), message -> {
        try {
            Bundle args = message.getData();
            if (message.what == 1) {
                stopSession();
                host = message.replyTo;
                floatOnStart=true;
                if (external) {
                    Activity running = resumed;
                    if (running != null) onActivityResumed(running);
                }
                reply(-1,"启动",false);
                return true;
            }
            if (active == null) throw new IllegalStateException("应用页面尚未就绪");
            View root = active.getWindow().getDecorView();
            if (message.what!=6 && (active.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0)
                throw new IllegalStateException("页面已禁止调试观察和输入");
            if (message.what!=6 && !root.isShown())throw new IllegalStateException("调试页面当前不可见");
            renewLease();
            if (message.what == 10 || message.what == 11) {
                guardedFrame(root, message.arg1, message.what == 11 ? args : null);
                return true;
            }
            if (external && message.what != 6 && !guardedDispatch)
                throw new IllegalStateException("此目标只允许 phone-use 单步操作");
            if (message.what == 2) {
                StringBuilder tree = new StringBuilder();
                describe(root,root,tree,new int[]{0});
                reply(message.arg1,tree.toString(),false);
            } else if (message.what == 3) {
                float x=args.getFloat("x"), y=args.getFloat("y");
                if (!(x>=0 && x<=1 && y>=0 && y<=1)) throw new IllegalArgumentException("坐标超出页面");
                tappedEditor=null;
                View touched=external ? null : hit(root,Math.round(x*(root.getWidth()-1)),Math.round(y*(root.getHeight()-1)));
                long now=SystemClock.uptimeMillis();
                for(int action : new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
                    MotionEvent ev=MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,x*(root.getWidth()-1),y*(root.getHeight()-1),0);
                    try {root.dispatchTouchEvent(ev);} finally {ev.recycle();}
                }
                if(touched instanceof EditText && touched.isEnabled() && touched.isAttachedToWindow()
                        && touched.getRootView()==root && touched.onCheckIsTextEditor()){
                    touched.requestFocusFromTouch();
                    tappedEditor=new java.lang.ref.WeakReference<>((EditText)touched);
                }
                reply(message.arg1,"已点击",false);
            } else if (message.what == 4) {
                View focused=active.getCurrentFocus();
                if(!external && tappedEditor!=null){
                    EditText field=tappedEditor.get();
                    if(field==null || field.getRootView()!=root || !field.isAttachedToWindow() || !field.isEnabled()
                            || !field.isShown() || !field.getGlobalVisibleRect(new android.graphics.Rect())
                            || !field.onCheckIsTextEditor() || (focused!=null && focused!=field && focused.onCheckIsTextEditor()))
                        throw new IllegalStateException("输入框已变化，请重新选择");
                    focused=field;
                }
                String text=args.getString("text","");
                if(text.length()>512)throw new IllegalArgumentException("单次输入最多 512 字符");
                android.view.inputmethod.InputConnection input=focused==null ? null :
                    focused.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                if(input==null)throw new IllegalStateException("请先选择文本输入框");
                if(!input.commitText(text,1))throw new IllegalStateException("输入框未接受文字");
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
                tappedEditor=null;
                final int id=message.arg1;
                float x=args.getFloat("x"),y=args.getFloat("y"),endX=args.getFloat("endX"),endY=args.getFloat("endY");
                if(!(x>=0 && x<=1 && y>=0 && y<=1 && endX>=0 && endX<=1 && endY>=0 && endY<=1))
                    throw new IllegalArgumentException("滑动超出页面");
                long down=SystemClock.uptimeMillis();
                for(int i=0;i<=8;i++){
                    final int step=i;
                    handler.postAtTime(()->{
                        if(host==null || active==null || active.getWindow().getDecorView()!=root ||
                                !root.isShown() || (active.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0)return;
                        float t=step/8f;
                        int action=step==0?MotionEvent.ACTION_DOWN:step==8?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE;
                        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,
                            (x+(endX-x)*t)*(root.getWidth()-1),(y+(endY-y)*t)*(root.getHeight()-1),0);
                        try{root.dispatchTouchEvent(event);}finally{event.recycle();}
                        if(step==8)reply(id,"已滑动",false);
                    },down+i*32L);
                }
            } else if(message.what==9){
                tappedEditor=null;
                active.onBackPressed();reply(message.arg1,"已返回",false);
            }
        } catch(Exception e){reply(message.arg1,String.valueOf(e.getMessage()),true);}
        return true;
    });
    private void clearFrame() {
        ticket=null;
        capturedImage=null;
        capturedTree=null;
        capturedRoot=null;
    }

    private void inspectable(View v, int[] count) {
        if (!v.isShown()) return;
        if (++count[0]>4096) throw new IllegalStateException("页面过于复杂");
        if (v instanceof TextView) {
            TextView field=(TextView)v;
            int type=field.getInputType();
            int variation=type & android.text.InputType.TYPE_MASK_VARIATION;
            int kind=type & android.text.InputType.TYPE_MASK_CLASS;
            if (field.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod ||
                    (kind==1 && (variation==128 || variation==144 || variation==224)) ||
                    (kind==2 && variation==16))
                throw new IllegalStateException("包含密码控件，已停止");
        }
        if (v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++) inspectable(group.getChildAt(i),count);
        }
    }

    private String treeOf(View root) {
        if (active==null || active.getWindow().getDecorView()!=root || !root.isShown() ||
            root.getWindowVisibility()!=View.VISIBLE || root.getWidth()<1 || root.getHeight()<1 ||
            (active.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0)
            throw new IllegalStateException("页面不可见或禁止观察");
        inspectable(root,new int[]{0});
        StringBuilder tree=new StringBuilder();
        describe(root,root,tree,new int[]{0});
        return tree.toString();
    }

    // Compare a fresh PixelCopy in the target process, immediately before dispatching one action.
    private void guardedFrame(View root, int id, Bundle args) throws Exception {
        boolean act=args!=null;
        String prior=ticket;
        ticket=null;
        if (act && (prior==null || !prior.equals(args.getString("frame")) || root!=capturedRoot ||
                SystemClock.elapsedRealtime()-capturedAt>60000))
            throw new IllegalStateException("画面编号失效，请重新观察");
        String before=treeOf(root);
        Messenger owner=host;
        Bitmap image=Bitmap.createBitmap(480,800,Bitmap.Config.ARGB_8888);
        PixelCopy.request(active.getWindow(),image,result->{
            try {
                if (host!=owner) return;
                if (result!=PixelCopy.SUCCESS) throw new IllegalStateException("读取应用画面失败 "+result);
                String tree=treeOf(root);
                if(!before.equals(tree))throw new IllegalStateException("页面更新中，请重新观察");
                java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
                if(!image.compress(Bitmap.CompressFormat.JPEG,65,out) || out.size()>230000)
                    throw new IllegalStateException("画面超出传输上限");
                byte[] jpeg=out.toByteArray();
                if(act){
                    if(root!=capturedRoot || !tree.equals(capturedTree) || !java.util.Arrays.equals(capturedImage,jpeg))
                        throw new IllegalStateException("画面已变化，未操作，请重新观察");
                    clearFrame();
                    int op=args.getInt("op");
                    if(op!=3 && op!=4 && op!=8 && op!=9)throw new IllegalArgumentException("未知操作");
                    Message action=Message.obtain(null,op,id,0);
                    action.setData(args);
                    guardedDispatch=true;
                    try {ui.dispatchMessage(action);} finally {guardedDispatch=false;action.recycle();}
                } else {
                    ticket=java.util.UUID.randomUUID().toString();
                    capturedRoot=root;
                    capturedAt=SystemClock.elapsedRealtime();
                    capturedImage=jpeg;
                    capturedTree=tree;
                    reply(id,new org.json.JSONObject().put("frame",ticket).put("controls",tree)
                        .put("jpeg",android.util.Base64.encodeToString(jpeg,android.util.Base64.NO_WRAP)).toString(),false);
                }
            }catch(Exception e){clearFrame();reply(id,String.valueOf(e.getMessage()),true);}
            finally{image.recycle();}
        },handler);
    }

    private void describe(View root,View view,StringBuilder out,int[] count){
        if(count[0]++>=256 || out.length()>=10000 || !view.isShown())return;
        String label=view instanceof TextView ? ((TextView)view).getText().toString() : "";
        if(label.isEmpty() && view.getContentDescription()!=null)label=view.getContentDescription().toString();
        if(view instanceof EditText)label="输入框";
        android.graphics.Rect visible=new android.graphics.Rect();
        if(!view.getGlobalVisibleRect(visible))return;
        if(view.isClickable() || !label.isEmpty()){
            int w=root.getWidth(),h=root.getHeight();
            if(!visible.intersect(0,0,w,h))return;
            // Inclusive bounds in the same 480x800 domain as tap and swipe.
            int left=visible.left*480/w,top=visible.top*800/h;
            int right=(visible.right*480-1)/w,bottom=(visible.bottom*800-1)/h;
            out.append(view.getClass().getSimpleName()).append(" [").append(left).append(',').append(top)
                .append(',').append(right).append(',').append(bottom).append("] ")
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
        tappedEditor=null;
        host=null;
        clearFrame();
        if(active!=null && !external)active.finishAndRemoveTask();
        active=null;
    }
    public void onCreate(){
        super.onCreate();
        try {
            android.content.pm.ServiceInfo info=getPackageManager().getServiceInfo(
                new ComponentName(this,DebugGuest.class),PackageManager.GET_META_DATA);
            external=info.metaData!=null && info.metaData.getInt("dev.aide.skydive.VERSION")==1;
        } catch(PackageManager.NameNotFoundException e){throw new IllegalStateException(e);}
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
    public IBinder onBind(Intent intent){
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0) return null;
        return endpoint.getBinder();
    }
    public boolean onUnbind(Intent intent){stopSession();return false;}
    public void onDestroy(){stopSession();guardThread.quitSafely();getApplication().unregisterActivityLifecycleCallbacks(this);super.onDestroy();}
    private void awaitPipLayout(Activity a, Messenger owner, int initialWidth, int initialHeight) {
        View root=a.getWindow().getDecorView();
        handler.postDelayed(new Runnable(){
            int lastW, lastH, stable, attempts;
            @Override public void run() {
                if(host!=owner || active!=a || a.isDestroyed())return;
                int w=root.getWidth(),h=root.getHeight();
                stable=(w==lastW && h==lastH && !root.isLayoutRequested()) ? stable+1 : 0;
                lastW=w;lastH=h;
                if((a.isInPictureInPictureMode() && (w!=initialWidth || h!=initialHeight) && stable>=2) || ++attempts>=24){
                    reply(0,"已连接",false);
                }else handler.postDelayed(this,50);
            }
        },50);
    }
    public void onActivityResumed(Activity a){
        tappedEditor=null;
        resumed=a;
        if(host!=null){
            active=a;
            handler.postDelayed(()->{
                if(active!=a)return;
                if(floatOnStart && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)){
                    floatOnStart=false;
                    try {
                        View root=a.getWindow().getDecorView();
                        int width=root.getWidth(),height=root.getHeight();
                        boolean entered=a.enterPictureInPictureMode(new PictureInPictureParams.Builder()
                            .setAspectRatio(new android.util.Rational(3,5)).build());
                        if(entered && !external){
                            awaitPipLayout(a,host,width,height);
                            return;
                        }
                    }catch(IllegalStateException ignored){}
                }
                reply(0,"已连接",false);
            },450);
        }
    }
    public void onActivityDestroyed(Activity a){
        if(active==a){tappedEditor=null;active=null;clearFrame();}
        if(resumed==a)resumed=null;
    }
    public void onActivityPaused(Activity a){}
    public void onActivityCreated(Activity a,Bundle b){}
    public void onActivityStarted(Activity a){}
    public void onActivityStopped(Activity a){}
    public void onActivitySaveInstanceState(Activity a,Bundle b){}
}
