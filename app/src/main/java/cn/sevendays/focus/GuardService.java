package cn.sevendays.focus;
import android.accessibilityservice.AccessibilityService;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.*;
import android.telecom.TelecomManager;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
/** Policy mutation stays on the main looper; accessibility window events are coalesced. */
public final class GuardService extends AccessibilityService {
    private static final long CHECK_FRESH_MS=5000;
    private static volatile GuardService live;
    private static volatile long heartbeat;
    private static volatile String fault="";
    static boolean isBound(){GuardService service=live;return service!=null&&service.connected;}
    static boolean alive(){
        long verifiedAt=heartbeat;
        return isBound()&&fault.isEmpty()&&verifiedAt>0&&SystemClock.elapsedRealtime()-verifiedAt<CHECK_FRESH_MS;
    }
    static boolean hasFault(){return !fault.isEmpty();}
    static String status(Context c){return alive()?"已连接 · 计时与拦截正常":status(Diagnostics.authorization(c));}
    static String status(ProtectionRunState.Authorization authorization){
        if(alive())return "已连接 · 计时与拦截正常";
        if(!fault.isEmpty())return "保护异常 · 查看运行诊断";
        if(authorization!=ProtectionRunState.Authorization.DISABLED&&isBound())return "已连接 · 等待窗口检查";
        switch(authorization){
            case ENABLED:return "已授权 · 等待系统连接";
            case UNKNOWN:return "无障碍授权状态未确认";
            default:return "无障碍未开启";
        }
    }
    static void refresh(){if(live!=null)live.requestTick();}
    static void invalidateTheme(){if(live!=null)live.handler.post(()->{if(live!=null)live.clearCachedBarrier();});}
    static boolean autoReturnEnabled(Context c){return Store.get(c).prefs.getBoolean("auto_return_home",true);}
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Set<String> active=new HashSet<>();
    private final Set<String> safe=new HashSet<>(Arrays.asList("com.android.phone","com.android.server.telecom","com.android.incallui","com.android.settings"));
    private final Set<String> homePackages=new HashSet<>();
    private long last,policyTick;private volatile boolean connected;private boolean registered;private LinearLayout overlay;private WindowManager wm;
    private String lastPolicyKey,barrierKey="";
    private final List<Barrier> barriers=new ArrayList<>();
    private final List<Barrier> fadingBarriers=new ArrayList<>();
    private Barrier cachedFullBarrier;private int cachedThemeBg;
    private LinearLayout desktopNotice,fadingNotice;
    private final HomeTransition homeTransition=new HomeTransition();private HomeExitTrace homeExit;private String focusedPackage="",exitingPkg="",pendingAutoExitPkg="",shrinkingPkg="";
    private boolean changeQueued;private long lastEventTick,lastMaintenance,shrinkingSince;
    private static final long WINDOW_FRESH_MS=1500,SMALL_SETTLE_MS=400,AUTO_EXIT_HOLD_MS=220;
    private static final long CURTAIN_ENTER_MS=180,CONTENT_ENTER_MS=220,CURTAIN_EXIT_MS=160,NOTICE_SHOW_MS=2800;
    private static final long QUIET_FALLBACK_1_MS=340,QUIET_FALLBACK_2_MS=900;
    private WindowReadQueue<WindowReader.Snapshot> windowReads;private ExecutorService navigation;
    private volatile long sessionId;private long homeSequence;private boolean homeInFlight;private String windowFault="";
    private AudioManager audioManager;private AudioFocusRequest audioFocusRequest;private boolean holdingAudioFocus;
    private static final class Barrier {
        String pkg;final boolean small;final LinearLayout view,content;final TextView title,body,hint;final Button exit;WindowPolicy.Box box;boolean exiting,autoMode;
        Barrier(String p,boolean s,LinearLayout v,LinearLayout c,TextView t,TextView b,TextView h,Button e,WindowPolicy.Box box){pkg=p;small=s;view=v;content=c;title=t;body=b;hint=h;exit=e;this.box=box;}
    }
    private List<WindowPolicy.Window> lastWindows=Collections.emptyList();private long lastWindowsAt;
    private final Runnable pulse=new Runnable(){public void run(){if(!connected)return;safeTick();if(connected)handler.postDelayed(this,1000);}};
    private final Runnable changed=()->{changeQueued=false;lastEventTick=SystemClock.elapsedRealtime();safeTick();};
    private final Runnable homeTimeout=()->safeTick();
    private final Runnable quietFallback=()->{
        if(!connected)return;
        long now=SystemClock.elapsedRealtime();
        if(homeTransition.active(now)){if(homeExit!=null)homeExit.recordWindowRead();if(windowReads!=null)windowReads.request();}
    };
    private final Runnable autoExitTrigger=()->{
        String pkg=pendingAutoExitPkg;pendingAutoExitPkg="";
        if(!connected||pkg.isEmpty())return;
        returnHome(pkg,true);
    };
    private final Runnable dismissDesktopNotice=()->hideDesktopNotice(true);
    private final BroadcastReceiver screen=new BroadcastReceiver(){public void onReceive(Context c,Intent i){if(Intent.ACTION_SCREEN_OFF.equals(i.getAction())){cancelPendingAutoExit();finishHomeExit(HomeExitTrace.Result.INTERRUPTED,SystemClock.elapsedRealtime());homeTransition.clear();exitingPkg="";handler.removeCallbacks(homeTimeout);handler.removeCallbacks(quietFallback);invalidateWindows();hideOverlayImmediate();hideDesktopNotice(false);}safeTick();}};
    private void requestTick(){requestTick(60);}
    private void requestTick(long minDelay){
        if(!connected||changeQueued)return;
        changeQueued=true;
        long now=SystemClock.elapsedRealtime();
        handler.postDelayed(changed,Math.max(minDelay,150-(now-lastEventTick)));
    }
    @Override protected void onServiceConnected(){
        cancelPendingAutoExit();
        finishHomeExit(HomeExitTrace.Result.INTERRUPTED,SystemClock.elapsedRealtime());
        super.onServiceConnected();Ui.theme(this);handler.removeCallbacksAndMessages(null);if(windowReads!=null)windowReads.close();if(navigation!=null)navigation.shutdownNow();sessionId++;changeQueued=false;homeTransition.clear();exitingPkg="";shrinkingPkg="";shrinkingSince=0;lastWindows=Collections.emptyList();lastWindowsAt=0;homeInFlight=false;windowFault="";connected=true;live=this;heartbeat=0;fault="";last=0;active.clear();wm=(WindowManager)getSystemService(WINDOW_SERVICE);clearCachedBarrier();safe.add(getPackageName());
        lastPolicyKey=null;
        try{TelecomManager t=(TelecomManager)getSystemService(TELECOM_SERVICE);if(t!=null){String dialer=t.getDefaultDialerPackage();if(dialer!=null)safe.add(dialer);}}catch(RuntimeException e){Diagnostics.event(this,"通话应用识别不可用",e);}
        resolveHomePackages();
        WindowReader reader=new WindowReader(this,safe);
        windowReads=new WindowReadQueue<>(Executors.newSingleThreadExecutor(r->new Thread(r,"SevenDays-windows")),handler::post,reader::read,this::acceptWindows);
        // HOME must not queue behind a target app that is slow to answer an accessibility query.
        navigation=Executors.newSingleThreadExecutor(r->new Thread(r,"SevenDays-home"));
        if(!registered)try{IntentFilter f=new IntentFilter();f.addAction(Intent.ACTION_SCREEN_OFF);f.addAction(Intent.ACTION_SCREEN_ON);f.addAction(Intent.ACTION_USER_PRESENT);if(Build.VERSION.SDK_INT>=33)registerReceiver(screen,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(screen,f);registered=true;}catch(RuntimeException e){Diagnostics.event(this,"屏幕状态监听不可用，保留周期检查",e);}
        Diagnostics.connected(this);handler.post(pulse);PolicyOps.schedule(this);
    }
    private void resolveHomePackages(){
        homePackages.clear();
        Intent homeIntent=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        try{
            PackageManager pm=getPackageManager();
            ResolveInfo def=pm.resolveActivity(homeIntent,PackageManager.MATCH_DEFAULT_ONLY);
            if(def!=null&&def.activityInfo!=null&&def.activityInfo.packageName!=null&&!"android".equals(def.activityInfo.packageName)){
                homePackages.add(def.activityInfo.packageName);safe.add(def.activityInfo.packageName);
            }
            List<ResolveInfo> all=pm.queryIntentActivities(homeIntent,PackageManager.MATCH_DEFAULT_ONLY);
            if(all!=null)for(ResolveInfo info:all){
                if(info!=null&&info.activityInfo!=null&&info.activityInfo.packageName!=null&&!"android".equals(info.activityInfo.packageName)){
                    homePackages.add(info.activityInfo.packageName);safe.add(info.activityInfo.packageName);
                }
            }
        }catch(RuntimeException e){Diagnostics.event(this,"桌面识别不可用",e);}
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event){
        if(!connected||live!=this)return;
        int type=event.getEventType();
        CharSequence rawPkg=event.getPackageName();
        String pkg=rawPkg==null?"":rawPkg.toString();
        // The first desktop event completes a HOME exit or dismisses a curtain after a system gesture.
        // Later launcher events follow normal refresh coalescing without invalidating another read.
        if(type==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&homePackages.contains(pkg)
                &&(!homeTransition.source().isEmpty()||!barriers.isEmpty())){
            onDesktopReached(pkg,SystemClock.elapsedRealtime());
            return;
        }
        long now=SystemClock.elapsedRealtime();
        if(homeTransition.quiet(now)){
            // Suppress TYPE_WINDOWS_CHANGED bursts during the HOME animation so Launcher/WMS keep full frame budget.
            if(type==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&!pkg.isEmpty()&&!pkg.equals(homeTransition.source())&&!"com.android.systemui".equals(pkg)){
                if(homeExit!=null)homeExit.recordWindowRead();
                if(windowReads!=null)windowReads.request();
            }
            return;
        }
        requestTick();
    }
    private void onDesktopReached(String launcherPkg,long now){
        cancelPendingAutoExit();
        String finishedSource=homeTransition.source();
        boolean automaticExit=!finishedSource.isEmpty()&&homeExit!=null&&homeExit.automatic;
        if(!finishedSource.isEmpty())finishHomeExit(HomeExitTrace.Result.HOME,now);
        homeTransition.clear();exitingPkg="";
        handler.removeCallbacks(homeTimeout);handler.removeCallbacks(quietFallback);
        invalidateWindows();focusedPackage=launcherPkg;
        try{
            if(!barriers.isEmpty())fadeOutAllBarriers(now);
            if(automaticExit)showDesktopNotice(finishedSource);
        }catch(RuntimeException e){
            hideOverlayImmediate();
            hideDesktopNotice(false);
            Diagnostics.event(this,"桌面退场动画失败，继续检查保护状态",e);
        }finally{
            // Let the curtain fade before refreshing unless a check is already queued.
            requestTick(CURTAIN_EXIT_MS+40);
        }
    }
    private void invalidateWindows(){if(windowReads!=null)windowReads.invalidate();lastWindows=Collections.emptyList();lastWindowsAt=0;focusedPackage="";active.clear();last=0;}
    private void acceptWindows(WindowReader.Snapshot snapshot,RuntimeException error){
        if(!connected||live!=this)return;
        if(error!=null){windowFault="窗口识别失败";cancelPendingAutoExit();invalidateWindows();hideOverlayImmediate();Diagnostics.event(this,"后台窗口识别失败，下次周期重试",error);}
        else{windowFault="";Diagnostics.windowReadMillis=snapshot.duration;Diagnostics.maxWindowReadMillis=Math.max(Diagnostics.maxWindowReadMillis,snapshot.duration);lastWindows=snapshot.windows;lastWindowsAt=snapshot.capturedAt;focusedPackage=snapshot.focused;}
        safeTick(false);
    }
    private List<WindowPolicy.Window> visible(){return SystemClock.elapsedRealtime()-lastWindowsAt<=WINDOW_FRESH_MS?lastWindows:Collections.emptyList();}
    private void safeTick(){safeTick(true);}
    private void safeTick(boolean readWindows){
        if(!connected||live!=this)return;
        try{
            long now=SystemClock.elapsedRealtime();
            if(readWindows&&windowReads!=null&&!homeTransition.quiet(now)){
                if(homeTransition.active(now)&&homeExit!=null)homeExit.recordWindowRead();
                windowReads.request();
            }
            tick();
            String nextFault=windowFault.isEmpty()?Store.get(this).writeError:windowFault;
            if(!fault.isEmpty()&&nextFault.isEmpty())Diagnostics.event(this,"保护检查已恢复",null);
            fault=nextFault;
            if(!fault.isEmpty())heartbeat=0;
            else if(lastWindowsAt>heartbeat&&SystemClock.elapsedRealtime()-lastWindowsAt<CHECK_FRESH_MS){
                heartbeat=lastWindowsAt;
                Diagnostics.healthy(this);
            }
        }catch(RuntimeException e){
            fault="检查失败";heartbeat=0;active.clear();last=0;
            cancelPendingAutoExit();hideOverlayImmediate();
            Diagnostics.event(this,"保护检查失败，下次周期重试",e);
        }
    }
    private void tick(){
        long transitionNow=SystemClock.elapsedRealtime();
        // Every entry path handles expiry, including a pulse racing the timeout callback.
        if(homeTransition.expired(transitionNow)){
            String expiredSource=homeTransition.source();
            finishHomeExit(HomeExitTrace.Result.TIMEOUT,transitionNow);
            homeTransition.clear();exitingPkg="";handler.removeCallbacks(quietFallback);
            restoreBarriersAfterRejection(expiredSource);
            invalidateWindows();if(windowReads!=null)windowReads.request();
        }
        Store s=Store.get(this);if(s.corrupt)throw new IllegalStateException("规则数据损坏");long now=s.now();
        boolean charged=last>0&&now>last&&!active.isEmpty();
        Set<String> newlyExhausted=Collections.emptySet();
        if(charged){
            s.book.charge(active,last,now);
            for(String p:active)if(s.book.blocked(p)){if(newlyExhausted.isEmpty())newlyExhausted=new HashSet<>();newlyExhausted.add(p);}
        }
        last=now;
        Set<String> exhausted=new HashSet<>();for(String p:s.book.rules.keySet())if(s.book.blocked(p))exhausted.add(p);
        WindowPolicy.Result windows=WindowPolicy.evaluate(visible(),exhausted);
        boolean wasLeaving=!homeTransition.source().isEmpty();
        boolean leaving=homeTransition.waiting(transitionNow,focusedPackage);
        if(wasLeaving&&!leaving){
            String finishedSource=exitingPkg;
            boolean atHome=homePackages.contains(focusedPackage);
            boolean automaticExit=atHome&&homeExit!=null&&homeExit.automatic;
            finishHomeExit(atHome?HomeExitTrace.Result.HOME:HomeExitTrace.Result.OTHER_WINDOW,transitionNow);
            exitingPkg="";handler.removeCallbacks(homeTimeout);handler.removeCallbacks(quietFallback);
            if(atHome&&windows.blocked.isEmpty()){
                fadeOutAllBarriers(transitionNow);
                if(automaticExit&&!finishedSource.isEmpty())showDesktopNotice(finishedSource);
            }else if(!finishedSource.isEmpty()){
                fadeOutBarriersFor(finishedSource,transitionNow);
            }
        }
        if(leaving){String source=homeTransition.source();windows.blocked.removeIf(region->region.pkg.equals(source));}
        else{handler.removeCallbacks(homeTimeout);handler.removeCallbacks(quietFallback);}
        if(!pendingAutoExitPkg.isEmpty()){
            boolean stillBlocked=false;for(WindowPolicy.Region region:windows.blocked)if(region.pkg.equals(pendingAutoExitPkg)){stillBlocked=true;break;}
            if(!stillBlocked)cancelPendingAutoExit();
        }
        showRegions(windows.blocked,newlyExhausted);
        active=new HashSet<>();for(String p:windows.visible)if(s.book.rules.containsKey(p)&&!s.book.blocked(p))active.add(p);s.checkpointUsage(charged);if(leaving||homeInFlight)return;long maintenance=SystemClock.elapsedRealtime();if(maintenance-lastMaintenance>=1000){lastMaintenance=maintenance;QuotaWarnings.updateAsync(this,s.book);}
        StringBuilder key=new StringBuilder();for(RuleBook.Rule r:s.book.rules.values())key.append(r.pkg).append(s.book.blocked(r.pkg)).append(s.book.locked(r.pkg,now));long elapsed=SystemClock.elapsedRealtime();if(!key.toString().equals(lastPolicyKey)||elapsed-policyTick>30000){PolicyOps.syncAsync(this,s.writeError.isEmpty());lastPolicyKey=key.toString();policyTick=elapsed;}
    }
    private WindowManager.LayoutParams params(WindowPolicy.Box b,boolean touchable){
        int flags=WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if(!touchable)flags|=WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams lp=new WindowManager.LayoutParams(b.right-b.left,b.bottom-b.top,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,flags,PixelFormat.TRANSLUCENT);
        lp.gravity=Gravity.TOP|Gravity.LEFT;lp.x=b.left;lp.y=b.top;lp.windowAnimations=0;if(Build.VERSION.SDK_INT>=30)lp.setFitInsetsTypes(0);return lp;
    }
    private void showRegions(List<WindowPolicy.Region> regions){showRegions(regions,Collections.emptySet());}
    private void showRegions(List<WindowPolicy.Region> regions,Set<String> newlyExhausted){
        // Keep the exiting curtain intact while HOME transition is in flight so the blocked app never flashes back.
        if(!exitingPkg.isEmpty()&&regions.isEmpty())return;
        String key=regions.toString()+"|"+exitingPkg;
        if(key.equals(barrierKey))return;
        if(!regions.isEmpty()){hideDesktopNotice(false);clearFadingBarriersImmediate();}
        if(regions.isEmpty()&&exitingPkg.isEmpty()){
            shrinkingPkg="";shrinkingSince=0;
            fadeOutAllBarriers(SystemClock.elapsedRealtime());
            return;
        }
        long now=SystemClock.elapsedRealtime();
        boolean fullScreenActive=false,deferredShrink=false;
        String autoCandidate="";
        List<Barrier> preservedExiting=new ArrayList<>();
        try{
            if(!exitingPkg.isEmpty()){
                Iterator<Barrier> it=barriers.iterator();
                while(it.hasNext()){Barrier b=it.next();if(b.exiting&&b.pkg.equals(exitingPkg)){preservedExiting.add(b);it.remove();}}
            }
            for(int i=0;i<regions.size();i++){
                WindowPolicy.Region region=regions.get(i);WindowPolicy.Box b=region.box;
                boolean small=b.right-b.left<Ui.dp(this,260)||b.bottom-b.top<Ui.dp(this,300);
                Barrier current=i<barriers.size()?barriers.get(i):null;
                // Avoid tearing down and rebuilding a full-screen barrier mid-gesture while a user swipes up to go home.
                if(current!=null&&current.pkg.equals(region.pkg)&&!current.small&&small&&regions.size()==1){
                    if(!shrinkingPkg.equals(region.pkg)){shrinkingPkg=region.pkg;shrinkingSince=now;}
                    if(now-shrinkingSince<SMALL_SETTLE_MS){fullScreenActive=true;deferredShrink=true;continue;}
                }else if(shrinkingPkg.equals(region.pkg)){shrinkingPkg="";shrinkingSince=0;}
                boolean autoMode=!small&&regions.size()==1&&autoReturnEnabled(this)&&(newlyExhausted.contains(region.pkg)||region.pkg.equals(pendingAutoExitPkg));
                if(current!=null&&current.pkg.equals(region.pkg)&&current.small==small){
                    if(!current.box.toString().equals(b.toString())){wm.updateViewLayout(current.view,params(b,true));current.box=b;}
                    if(!small)fullScreenActive=true;
                    continue;
                }
                if(current!=null){removeBarrierImmediate(current,true);barriers.remove(i);}
                Barrier next=attachBarrier(obtainBarrier(region,small,autoMode),b);
                barriers.add(i,next);
                if(!small)fullScreenActive=true;
                if(autoMode&&newlyExhausted.contains(region.pkg))autoCandidate=region.pkg;
            }
            while(barriers.size()>regions.size())removeBarrierImmediate(barriers.remove(barriers.size()-1),true);
            barriers.addAll(preservedExiting);
            for(Barrier b:preservedExiting)if(!b.small)fullScreenActive=true;
            preservedExiting.clear();
            syncOverlayRef();barrierKey=deferredShrink?"":key;
            if(fullScreenActive)pauseMediaAudio();else releaseMediaAudio();
            if(!autoCandidate.isEmpty()&&pendingAutoExitPkg.isEmpty()&&!homeInFlight&&homeTransition.source().isEmpty()){
                pendingAutoExitPkg=autoCandidate;
                handler.removeCallbacks(autoExitTrigger);
                handler.postDelayed(autoExitTrigger,MotionUi.enabled(this)?AUTO_EXIT_HOLD_MS:40);
            }
        }catch(RuntimeException e){barriers.addAll(preservedExiting);cancelPendingAutoExit();hideOverlayImmediate();throw e;}
    }
    private Barrier obtainBarrier(WindowPolicy.Region region,boolean small,boolean autoMode){
        Ui.theme(this);
        if(!small&&cachedFullBarrier!=null&&cachedThemeBg==Ui.BG&&cachedFullBarrier.view.getParent()==null){
            Barrier reused=cachedFullBarrier;cachedFullBarrier=null;
            reused.box=region.box;bindBarrier(reused,region.pkg,autoMode);return reused;
        }
        if(cachedThemeBg!=Ui.BG)clearCachedBarrier();
        return createBarrier(region,small,autoMode);
    }
    private Barrier attachBarrier(Barrier next,WindowPolicy.Box b){
        Barrier attached=next;
        try{wm.addView(attached.view,params(b,true));}
        catch(IllegalStateException retry){
            // Fallback to a fresh view if a cached view was still detaching.
            attached.view.animate().cancel();attached.content.animate().cancel();
            attached=createBarrier(new WindowPolicy.Region(next.pkg,b),next.small,next.autoMode);
            wm.addView(attached.view,params(b,true));
        }
        try{animateBarrierEnter(attached);}
        catch(RuntimeException e){removeBarrierImmediate(attached,false);throw e;}
        return attached;
    }
    private Barrier createBarrier(WindowPolicy.Region region,boolean small,boolean autoMode){
        LinearLayout content=Ui.column(this);content.setGravity(Gravity.CENTER);Ui.pad(content,small?8:28,small?8:32);
        if(!small){
            Ui.Icon icon=new Ui.Icon(this,"hourglass",Ui.GREEN);
            content.addView(icon,new LinearLayout.LayoutParams(Ui.dp(this,34),Ui.dp(this,34)));
            Ui.space(content,18);
        }
        TextView title=Ui.bold(this,"",small?13:25);title.setGravity(Gravity.CENTER);content.addView(title);
        TextView body=null,hint=null;
        if(!small){
            Ui.space(content,14);
            body=Ui.text(this,"",15,Ui.MUTED);body.setGravity(Gravity.CENTER);content.addView(body);
            Ui.space(content,10);
            hint=Ui.text(this,"",13,Ui.AMBER);hint.setGravity(Gravity.CENTER);hint.setVisibility(View.GONE);content.addView(hint);
            Ui.space(content,24);
        }else Ui.space(content,6);
        Button home=Ui.button(this,small?"回桌面":"回到桌面",true,()->{});
        if(small){home.setTextSize(11);Ui.pad(home,6,4);}
        else{Ui.pad(home,26,12);}
        content.addView(home);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);scroll.addView(content);
        LinearLayout host=Ui.column(this);host.setBackgroundColor(Ui.BG);host.addView(scroll,new LinearLayout.LayoutParams(-1,-1));
        Barrier barrier=new Barrier(region.pkg,small,host,content,title,body,hint,home,region.box);
        bindBarrier(barrier,region.pkg,autoMode);
        return barrier;
    }
    private void bindBarrier(Barrier b,String pkg,boolean autoMode){
        b.pkg=pkg;b.autoMode=autoMode;b.exiting=false;
        RuleBook.Rule r=Store.get(this).book.rules.get(pkg);
        boolean allDay=r!=null&&r.minutes==0;
        b.title.setText(allDay?"全天禁用":"今日额度已用完");
        if(!b.small&&b.body!=null){
            String name=r==null?"":r.name;
            if(autoMode){
                b.body.setText((name.isEmpty()?"":name+"\n")+"正在温和回到桌面…");
                if(b.hint!=null)b.hint.setVisibility(View.GONE);
                b.exit.setVisibility(View.GONE);
            }else{
                b.body.setText((name.isEmpty()?"":name+"\n")+(allDay?"全天禁用规则生效中。":"每日 00:00 恢复额度。"));
                if(b.hint!=null)b.hint.setVisibility(View.GONE);
                b.exit.setVisibility(View.VISIBLE);
                b.exit.setEnabled(!homeInFlight);
                b.exit.setText(homeInFlight?"正在返回…":"回到桌面");
            }
        }else{
            b.exit.setVisibility(View.VISIBLE);
            b.exit.setEnabled(!homeInFlight);
            b.exit.setText(homeInFlight?"正在返回…":"回桌面");
        }
        b.exit.setOnClickListener(v->{MotionUi.tap(b.exit);returnHome(b.pkg,false);});
    }
    private void animateBarrierEnter(Barrier b){
        b.view.animate().cancel();b.content.animate().cancel();
        b.view.setVisibility(View.VISIBLE);b.view.setScaleX(1f);b.view.setScaleY(1f);
        if(!MotionUi.enabled(this)){b.view.setAlpha(1f);b.content.setAlpha(1f);b.content.setTranslationY(0f);return;}
        b.view.setAlpha(0f);b.content.setAlpha(0f);b.content.setTranslationY(Ui.dp(this,b.small?6:10));
        b.view.animate().alpha(1f).withLayer().setDuration(CURTAIN_ENTER_MS).setInterpolator(MotionUi.EASE).start();
        b.content.animate().alpha(1f).translationY(0f).setStartDelay(30).setDuration(CONTENT_ENTER_MS).setInterpolator(MotionUi.EASE).start();
    }
    private void returnHome(String pkg,boolean automatic){
        long pressedAt=SystemClock.elapsedRealtime();
        if(!connected||homeInFlight||!homeTransition.begin(pkg,pressedAt))return;
        cancelPendingAutoExit();
        homeInFlight=true;exitingPkg=pkg;long session=sessionId,sequence=++homeSequence;
        HomeExitTrace trace=new HomeExitTrace(pressedAt,System.currentTimeMillis(),automatic);
        homeExit=trace;Diagnostics.homeExit=trace;
        // Keep the solid curtain covering the blocked app while Launcher runs the HOME transition;
        // fade out only after desktop arrives to eliminate underlying app flash and WM transaction collision.
        for(Barrier b:barriers)if(b.pkg.equals(pkg)){
            b.exiting=true;b.exit.setEnabled(false);
            if(MotionUi.enabled(this)){b.content.animate().cancel();b.content.animate().alpha(0f).translationY(-Ui.dp(this,10)).setDuration(110).setInterpolator(MotionUi.EASE).start();}
            else b.content.setAlpha(0f);
        }
        invalidateWindows();
        handler.removeCallbacks(homeTimeout);handler.removeCallbacks(quietFallback);
        handler.postDelayed(quietFallback,QUIET_FALLBACK_1_MS);
        handler.postDelayed(quietFallback,QUIET_FALLBACK_2_MS);
        handler.postDelayed(homeTimeout,HomeTransition.MAX_MS);
        navigation.execute(()->{
            if(!connected||session!=sessionId)return;
            long at=SystemClock.elapsedRealtime();boolean accepted=false;RuntimeException failure=null;
            try{accepted=performGlobalAction(GLOBAL_ACTION_HOME);}catch(RuntimeException e){failure=e;}
            final boolean ok=accepted;final RuntimeException error=failure;final long duration=SystemClock.elapsedRealtime()-at;
            handler.post(()->{
                if(!connected||session!=sessionId||sequence!=homeSequence)return;
                homeInFlight=false;trace.requestFinished(at,duration,ok);
                if(!ok&&!homeTransition.source().isEmpty()){
                    homeTransition.clear();exitingPkg="";
                    handler.removeCallbacks(homeTimeout);handler.removeCallbacks(quietFallback);
                    restoreBarriersAfterRejection(pkg);
                    Diagnostics.event(this,"系统未接受返回桌面操作，恢复拦截",error);
                    Toast.makeText(this,"请使用系统主页手势返回桌面",Toast.LENGTH_SHORT).show();
                    requestTick();return;
                }
                if(!homeTransition.active(SystemClock.elapsedRealtime())){
                    for(Barrier b:barriers){b.exit.setEnabled(true);b.exit.setText(b.small?"回桌面":"回到桌面");}
                }
            });
        });
    }
    private void restoreBarriersAfterRejection(String pkg){
        for(Barrier b:barriers)if(pkg.isEmpty()||b.pkg.equals(pkg)){
            bindBarrier(b,b.pkg,false);
            if(b.hint!=null){b.hint.setText("请使用系统主页手势返回桌面");b.hint.setVisibility(View.VISIBLE);}
            b.content.animate().cancel();
            if(MotionUi.enabled(this))b.content.animate().alpha(1f).translationY(0f).setDuration(160).setInterpolator(MotionUi.EASE).start();
            else{b.content.setAlpha(1f);b.content.setTranslationY(0f);}
        }
    }
    private void fadeOutAllBarriers(long now){
        for(Iterator<Barrier> it=barriers.iterator();it.hasNext();){
            startBarrierFadeOut(it.next(),now);
            it.remove();
        }
        barrierKey="";
        syncOverlayRef();
        releaseMediaAudio();
    }
    private void fadeOutBarriersFor(String pkg,long now){
        Iterator<Barrier> it=barriers.iterator();boolean removedAny=false;
        while(it.hasNext()){Barrier b=it.next();if(b.pkg.equals(pkg)){startBarrierFadeOut(b,now);it.remove();removedAny=true;}}
        if(removedAny){barrierKey="";syncOverlayRef();if(barriers.isEmpty())releaseMediaAudio();}
    }
    private void startBarrierFadeOut(Barrier b,long now){
        final HomeExitTrace trace=homeExit;
        if(trace!=null)trace.curtainFadeStarted(now);
        if(!MotionUi.enabled(this)){
            boolean ok=removeBarrierImmediate(b,true);
            if(trace!=null)trace.overlayRemoved(SystemClock.elapsedRealtime(),ok);
            syncOverlayRef();return;
        }
        // Make the curtain pass touches straight through to desktop icons immediately before fading out.
        try{wm.updateViewLayout(b.view,params(b.box,false));}
        catch(RuntimeException e){
            boolean ok=removeBarrierImmediate(b,false);
            if(trace!=null)trace.overlayRemoved(SystemClock.elapsedRealtime(),ok);
            Diagnostics.event(this,"幕布淡出不可用，直接移除遮挡",e);
            return;
        }
        fadingBarriers.add(b);
        b.view.animate().cancel();b.content.animate().cancel();
        try{
            b.view.animate().alpha(0f).scaleX(1.02f).scaleY(1.02f).withLayer().setDuration(CURTAIN_EXIT_MS).setInterpolator(MotionUi.EASE).withEndAction(()->{
                if(!fadingBarriers.remove(b))return;
                boolean ok=removeBarrierImmediate(b,true);
                if(trace!=null)trace.overlayRemoved(SystemClock.elapsedRealtime(),ok);
                syncOverlayRef();
            }).start();
        }catch(RuntimeException e){
            fadingBarriers.remove(b);
            throw e;
        }
    }
    private void clearFadingBarriersImmediate(){
        if(fadingBarriers.isEmpty())return;
        List<Barrier> copy=new ArrayList<>(fadingBarriers);fadingBarriers.clear();
        for(Barrier b:copy)removeBarrierImmediate(b,false);
        syncOverlayRef();
    }
    private void showDesktopNotice(String pkg){
        hideDesktopNotice(false);
        if(!connected||wm==null)return;
        Ui.theme(this);
        RuleBook.Rule r=Store.get(this).book.rules.get(pkg);
        String name=r==null?"受限应用":r.name;
        boolean allDay=r!=null&&r.minutes==0;
        LinearLayout card=Ui.row(this);
        GradientDrawable bg=Ui.shape(Ui.SURFACE,Ui.dp(this,24));bg.setStroke(Ui.dp(this,1),Ui.LINE);
        card.setBackground(bg);card.setElevation(Ui.dp(this,8));Ui.pad(card,16,12);
        card.addView(new Ui.Icon(this,"hourglass",Ui.GREEN),new LinearLayout.LayoutParams(Ui.dp(this,20),Ui.dp(this,20)));
        Ui.gap(card,11);
        LinearLayout words=Ui.column(this);
        words.addView(Ui.bold(this,name+(allDay?" · 全天禁用":" · 今日额度已用完"),14));
        Ui.space(words,2);
        words.addView(Ui.text(this,allDay?"全天禁用规则生效中":"每日 00:00 恢复额度",12,Ui.MUTED));
        card.addView(words);
        card.setOnClickListener(v->hideDesktopNotice(true));
        WindowManager.LayoutParams lp=new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,PixelFormat.TRANSLUCENT);
        lp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;lp.y=Ui.dp(this,56);lp.windowAnimations=0;
        try{
            wm.addView(card,lp);desktopNotice=card;
            if(MotionUi.enabled(this)){
                card.setAlpha(0f);card.setTranslationY(-Ui.dp(this,12));
                card.animate().alpha(1f).translationY(0f).withLayer().setStartDelay(60).setDuration(220).setInterpolator(MotionUi.EASE).start();
            }
            handler.removeCallbacks(dismissDesktopNotice);
            handler.postDelayed(dismissDesktopNotice,NOTICE_SHOW_MS);
        }catch(RuntimeException e){desktopNotice=null;Diagnostics.event(this,"桌面提示显示失败",e);}
    }
    private void hideDesktopNotice(boolean animate){
        handler.removeCallbacks(dismissDesktopNotice);
        if(!animate&&fadingNotice!=null){
            LinearLayout stale=fadingNotice;fadingNotice=null;stale.animate().cancel();
            try{stale.setVisibility(View.GONE);wm.removeView(stale);}catch(RuntimeException ignored){}
        }
        LinearLayout view=desktopNotice;if(view==null)return;
        desktopNotice=null;
        view.animate().cancel();
        if(animate&&MotionUi.enabled(this)){
            fadingNotice=view;
            view.animate().alpha(0f).translationY(-Ui.dp(this,8)).withLayer().setDuration(160).setInterpolator(MotionUi.EASE).withEndAction(()->{
                if(fadingNotice==view)fadingNotice=null;
                try{view.setVisibility(View.GONE);wm.removeView(view);}catch(RuntimeException ignored){}
            }).start();
        }else{
            try{view.setVisibility(View.GONE);wm.removeView(view);}catch(RuntimeException ignored){}
        }
    }
    private void pauseMediaAudio(){
        if(holdingAudioFocus)return;
        try{
            if(audioManager==null)audioManager=(AudioManager)getSystemService(AUDIO_SERVICE);
            if(audioManager==null)return;
            if(audioFocusRequest==null){
                AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
                audioFocusRequest=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(change->{}).build();
            }
            holdingAudioFocus=audioManager.requestAudioFocus(audioFocusRequest)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }catch(RuntimeException ignored){}
    }
    private void releaseMediaAudio(){
        if(!holdingAudioFocus)return;
        holdingAudioFocus=false;
        try{if(audioManager!=null&&audioFocusRequest!=null)audioManager.abandonAudioFocusRequest(audioFocusRequest);}catch(RuntimeException ignored){}
    }
    private void cancelPendingAutoExit(){pendingAutoExitPkg="";handler.removeCallbacks(autoExitTrigger);}
    private void finishHomeExit(HomeExitTrace.Result result,long at){if(homeExit!=null)homeExit.finish(result,at);}
    private boolean removeBarrierImmediate(Barrier b,boolean allowCache){
        b.view.animate().cancel();b.content.animate().cancel();b.view.setLayerType(View.LAYER_TYPE_NONE,null);
        boolean ok;
        try{b.view.setVisibility(View.GONE);wm.removeView(b.view);ok=true;}
        catch(RuntimeException e){Diagnostics.event(this,"拦截窗口移除失败",e);ok=false;}
        if(ok&&allowCache&&!b.small&&cachedFullBarrier==null&&connected){
            b.exiting=false;b.autoMode=false;b.view.setAlpha(1f);b.view.setScaleX(1f);b.view.setScaleY(1f);b.content.setAlpha(1f);b.content.setTranslationY(0f);
            cachedFullBarrier=b;cachedThemeBg=Ui.BG;
        }
        return ok;
    }
    private void clearCachedBarrier(){cachedFullBarrier=null;cachedThemeBg=0;}
    private void syncOverlayRef(){overlay=!barriers.isEmpty()?barriers.get(0).view:(!fadingBarriers.isEmpty()?fadingBarriers.get(0).view:null);}
    private boolean hideOverlayImmediate(){
        boolean ok=true;
        for(Barrier b:barriers)ok=removeBarrierImmediate(b,false)&&ok;
        barriers.clear();
        for(Barrier b:fadingBarriers)ok=removeBarrierImmediate(b,false)&&ok;
        fadingBarriers.clear();
        overlay=null;barrierKey="";shrinkingPkg="";shrinkingSince=0;
        releaseMediaAudio();
        return ok;
    }
    @Override public void onTaskRemoved(Intent intent){Diagnostics.taskRemoved(this,"无障碍服务收到任务卡片移除");requestTick();super.onTaskRemoved(intent);}
    @Override public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);Ui.theme(this);clearCachedBarrier();cancelPendingAutoExit();invalidateWindows();hideOverlayImmediate();hideDesktopNotice(false);requestTick();}
    @Override public void onInterrupt(){Diagnostics.event(this,"系统请求中断无障碍反馈，继续检查保护状态",null);requestTick();}
    private void disconnect(String reason){
        cancelPendingAutoExit();
        finishHomeExit(HomeExitTrace.Result.INTERRUPTED,SystemClock.elapsedRealtime());
        if(!connected)return;connected=false;sessionId++;changeQueued=false;homeTransition.clear();exitingPkg="";handler.removeCallbacksAndMessages(null);if(windowReads!=null){windowReads.close();windowReads=null;}if(navigation!=null){navigation.shutdownNow();navigation=null;}hideOverlayImmediate();hideDesktopNotice(false);clearCachedBarrier();if(registered){try{unregisterReceiver(screen);}catch(RuntimeException e){Diagnostics.event(this,"屏幕监听清理失败",e);}registered=false;}
        try{Store s=Store.get(this);long now=s.now();if(last>0)s.book.charge(active,last,now);if(!s.corrupt)s.checkpointAsync();}catch(RuntimeException e){Diagnostics.event(this,"断开时保存失败",e);}
        active.clear();last=0;if(live==this){live=null;heartbeat=0;fault="";}Diagnostics.interrupted(this,reason);PolicyOps.sync(this,false);
    }
    @Override public boolean onUnbind(Intent intent){disconnect("系统已解绑无障碍服务");return super.onUnbind(intent);}
    @Override public void onDestroy(){disconnect("无障碍服务已销毁");super.onDestroy();}
}
