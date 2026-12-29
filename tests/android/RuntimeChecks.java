package cn.sevendays.focus;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;
/** Disposable emulator only. This instrumentation is not packaged in the user APK. */
public class RuntimeChecks extends Instrumentation {
    private Bundle args;private final ArrayList<String> passed=new ArrayList<>(),skipped=new ArrayList<>();
    @Override public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
    private void check(boolean ok,String message){if(!ok)throw new AssertionError(message);passed.add(message);}
    @Override public void onStart(){Bundle result=new Bundle();try{if("seed_sqlite".equals(args.getString("mode")))seedSqlite();else if("seed".equals(args.getString("mode")))seed();else if("service".equals(args.getString("mode")))service();else if("task_home".equals(args.getString("mode")))taskHome();else if("background".equals(args.getString("mode")))background();else if("barrier".equals(args.getString("mode")))barrier();else if("layout".equals(args.getString("mode")))layout();else if("storage".equals(args.getString("mode")))storage();else if("dynamic".equals(args.getString("mode")))dynamic();else if("warnings".equals(args.getString("mode")))warnings();else ui();result.putString("stream","PASS "+passed.size()+" runtime checks\n"+String.join("\n",passed)+"\n"+String.join("\n",skipped)+"\n");finish(Activity.RESULT_OK,result);}catch(Throwable e){result.putString("stream",android.util.Log.getStackTraceString(e));finish(Activity.RESULT_CANCELED,result);}}
    private void seedSqlite()throws Exception{mainChecked(()->{Store s=Store.get(getTargetContext());long now=s.now();s.mutate(b->{b.rules.clear();b.usage.clear();b.zone="Asia/Shanghai";b.day=b.dayOf(now);b.put("tv.danmaku.bili","哔哩哔哩",70,now);b.put("com.ss.android.ugc.aweme","抖音",30,now);b.put("cn.sevendays.probe","验证应用",0,now);b.usage.put("tv.danmaku.bili",1921000L);});s.prefs.edit().putLong("test_original_until",now+RuleBook.WEEK).commit();if("true".equals(args.getString("notice")))s.prefs.edit().putBoolean("persistent_notice",true).commit();check(s.book.rules.size()==3,"SQLite baseline fixture saved");check(s.database.read().contains("tv.danmaku.bili"),"baseline fixture persisted in current database format");});}
    private void seed() throws Exception {
        Context c=getTargetContext();long now=System.currentTimeMillis();JSONObject book=new JSONObject();book.put("zone","Asia/Shanghai");book.put("day",java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toEpochDay());JSONArray rules=new JSONArray();String[] packages={"tv.danmaku.bili","com.ss.android.ugc.aweme","cn.sevendays.probe"};String[] names={"哔哩哔哩","抖音","验证应用"};int[] minutes={70,30,0};
        for(int i=0;i<3;i++){JSONObject r=new JSONObject();r.put("pkg",packages[i]);r.put("name",names[i]);r.put("minutes",minutes[i]);r.put("until",now+604800000L);rules.put(r);}book.put("rules",rules);book.put("usage",new JSONObject().put(packages[0],1921000L));
        check(c.getSharedPreferences("policy_v1",0).edit().putString("book",book.toString()).putLong("logical",now).putLong("elapsed",SystemClock.elapsedRealtime()).putLong("wall",now).putInt("boot",Settings.Global.getInt(c.getContentResolver(),Settings.Global.BOOT_COUNT,-1)).putLong("test_original_until",now+604800000L).commit(),"old version fixture persisted");
    }
    private TextView find(View v,String text){if(v instanceof TextView&&text.contentEquals(((TextView)v).getText()))return (TextView)v;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){TextView t=find(g.getChildAt(i),text);if(t!=null)return t;}}return null;}
    private void ui() throws Exception {
        Context c=getTargetContext();Activity activity=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();final Throwable[] failure={null};runOnMainSync(()->{try{
            Store s=Store.get(c);check(s.book.rules.size()==3,"upgrade retains rules");check(s.book.used("tv.danmaku.bili")==1921000L,"upgrade retains usage");check(s.book.rules.get("tv.danmaku.bili").lockedUntil==s.prefs.getLong("test_original_until",-1),"upgrade retains exact lock deadline");
            try{s.book.put("tv.danmaku.bili","哔哩哔哩",100,s.now());throw new AssertionError("locked edit accepted");}catch(IllegalStateException expected){passed.add("locked edit rejected");}
            View decor=activity.getWindow().getDecorView();TextView today=find(decor,"今日");check(today!=null,"navigation label exists");check((today.getGravity()&Gravity.HORIZONTAL_GRAVITY_MASK)==Gravity.CENTER_HORIZONTAL,"navigation label centered");ViewGroup nav=(ViewGroup)today.getParent();View icon=nav.getChildAt(0);check(Math.abs(icon.getLeft()+icon.getWidth()/2f-today.getLeft()-today.getWidth()/2f)<2,"icon and label share center");
            TextView remaining=find(decor,"37:59");check(remaining!=null&&remaining.getWidth()>0&&remaining.getHeight()>0,"remaining quota has visible bounds");check(remaining.getRight()<=((View)remaining.getParent()).getWidth(),"quota fits parent");
            String date=java.time.Instant.ofEpochMilli(s.book.rules.get("tv.danmaku.bili").lockedUntil).atZone(java.time.ZoneId.of(s.book.zone)).format(java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm"));check(find(decor,"锁定至 "+date)!=null,"lock deadline shown");
            TextView title=find(decor,"七日 · 专注");check(title!=null&&title.getLineCount()==1,"header remains one line");TextView add=find(decor,c.getResources().getConfiguration().fontScale>=1.6f?"添加":c.getResources().getConfiguration().fontScale>1.2f?"＋ 添加":"＋  添加应用");check(add!=null&&add.getLayout().getHeight()<=add.getHeight()-add.getCompoundPaddingTop()-add.getCompoundPaddingBottom(),"add button text is not clipped");
            check(add.getLineCount()==1,"add button remains one line");TextView protect=find(decor,"保护未开启");if(protect!=null)check(protect.getLineCount()==1,"protection status remains one line");
            Bitmap bitmap=Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);decor.draw(new Canvas(bitmap));try(FileOutputStream out=c.openFileOutput("runtime-ui.png",0)){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);}bitmap.recycle();
        }catch(Throwable e){failure[0]=e;}});if(failure[0]!=null)throw new RuntimeException(failure[0]);runOnMainSync(activity::finish);waitForIdleSync();
    }
    private void shell(String command) throws Exception {try(ParcelFileDescriptor p=getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).executeShellCommand(command);InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(p)){byte[] bytes=new byte[1024];while(in.read(bytes)!=-1){}}}
    private void waitState(java.util.concurrent.Callable<Boolean> state,String message) throws Exception {long end=SystemClock.elapsedRealtime()+30000;while(SystemClock.elapsedRealtime()<end){final boolean[] ok={false};runOnMainSync(()->{try{ok[0]=state.call();}catch(Exception e){throw new RuntimeException(e);}});if(ok[0]){passed.add(message);return;}SystemClock.sleep(100);}throw new AssertionError(message);}
    private void service() throws Exception {
        Context c=getTargetContext();Activity activity=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
        // Instrumentation force-stops its target. Clear that test-induced stale binding.
        shell("settings delete secure enabled_accessibility_services");SystemClock.sleep(700);shell("settings put secure enabled_accessibility_services cn.sevendays.focus/cn.sevendays.focus.GuardService");shell("settings put secure accessibility_enabled 1");waitState(GuardService::alive,"service connects and completes monitoring");
        for(int i=0;i<3;i++){shell("settings delete secure enabled_accessibility_services");waitState(()->!GuardService.alive(),"system unbind clears health "+i);shell("settings put secure enabled_accessibility_services cn.sevendays.focus/cn.sevendays.focus.GuardService");waitState(GuardService::alive,"system rebind restores health "+i);}
        runOnMainSync(()->{Store.get(c).corrupt=true;GuardService.refresh();});waitState(()->!GuardService.alive(),"failed check is never healthy");runOnMainSync(()->{Store.get(c).corrupt=false;GuardService.refresh();});waitState(GuardService::alive,"check failure recovers without crashing");
        runOnMainSync(()->{Store.get(c).prefs.edit().putBoolean("persistent_notice",true).apply();ProtectionService.startFromActivity(activity);});waitState(()->ProtectionService.running,"visible activity starts foreground service");waitState(()->c.getSystemService(NotificationManager.class).getActiveNotifications().length>0,"notification posted");check(ProtectionService.notificationVisible(c),"notification visibility is truthful");check(Diagnostics.report(c,new DeviceInfo()).contains("最近运行事件"),"diagnostic report renders");check(Diagnostics.timeline(c).contains("最近成功检查"),"diagnostic timeline renders");check(Diagnostics.advice(c).contains("已连接"),"diagnostic advice follows live state");
        runOnMainSync(()->c.getSharedPreferences("diagnostics_v1",0).edit().putString("healthy","broken type").commit());SystemClock.sleep(1500);waitState(GuardService::alive,"optional diagnostic corruption does not stop guard");check(Diagnostics.timeline(c).contains("暂时不可用"),"corrupt diagnostic fallback");runOnMainSync(()->c.getSharedPreferences("diagnostics_v1",0).edit().remove("healthy").commit());
        runOnMainSync(()->{Store s=Store.get(c);s.prefs.edit().putBoolean("auto_return_home",false).commit();s.book.rules.get("cn.sevendays.probe").minutes=1;s.book.usage.put("cn.sevendays.probe",59900L);s.save();c.startActivity(new Intent().setClassName("cn.sevendays.probe","cn.sevendays.probe.Probe").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));});
        java.lang.reflect.Field live=GuardService.class.getDeclaredField("live"),overlay=GuardService.class.getDeclaredField("overlay");live.setAccessible(true);overlay.setAccessible(true);
        waitState(()->Store.get(c).book.used("cn.sevendays.probe")>=60000&&overlay.get(live.get(null))!=null,"foreground timer reaches quota and blocks");SystemClock.sleep(1500);waitState(()->GuardService.alive()&&overlay.get(live.get(null))!=null,"overlay remains stable");
        // Capture the actual blocking surface; do not suppress accessibility services.
        Bitmap blocked=getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot();if(blocked!=null)try(FileOutputStream out=c.openFileOutput("runtime-blocked.png",0)){blocked.compress(Bitmap.CompressFormat.PNG,100,out);blocked.recycle();}
        runOnMainSync(()->c.startActivity(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP)));waitState(()->GuardService.alive()&&overlay.get(live.get(null))==null,"return to own app removes overlay");if(c.getPackageManager().hasSystemFeature("android.software.picture_in_picture")){
            runOnMainSync(()->c.startActivity(new Intent().setClassName("cn.sevendays.probe","cn.sevendays.probe.Probe").putExtra("pip",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP)));
            waitState(()->{Object service=live.get(null);View v=service==null?null:(View)overlay.get(service);return v!=null&&v.getWidth()>0&&v.getWidth()<Ui.dp(c,280);},"PiP barrier uses compact target bounds");
            Bitmap pip=getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot();if(pip!=null)try(FileOutputStream out=c.openFileOutput("runtime-pip.png",0)){pip.compress(Bitmap.CompressFormat.PNG,100,out);pip.recycle();}
            shell("am force-stop cn.sevendays.probe");waitState(()->overlay.get(live.get(null))==null,"closed PiP removes barrier");
        }else skipped.add("SKIP PiP runtime: system feature unavailable");
        runOnMainSync(()->c.stopService(new Intent(c,ProtectionService.class)));waitState(()->!ProtectionService.running&&GuardService.alive(),"stopping notification leaves guard connected");runOnMainSync(()->check(Store.get(c).book.rules.get("tv.danmaku.bili").lockedUntil==Store.get(c).prefs.getLong("test_original_until",-1),"recovery preserves lock deadline"));
    }
    private void mainChecked(Runnable action)throws Exception{final Throwable[] error={null};runOnMainSync(()->{try{action.run();}catch(Throwable e){error[0]=e;}});if(error[0]!=null)throw new RuntimeException(error[0]);}
    private void storage()throws Exception{Context c=getTargetContext();mainChecked(()->{
        Store s=Store.get(c);long deadline=s.book.rules.get("tv.danmaku.bili").lockedUntil;check(!s.corrupt,"migrated SQLite opens");String before=s.database.read();check(before!=null&&before.contains("\"schema\":2"),"versioned snapshot saved");
        s.database.getWritableDatabase().execSQL("CREATE TRIGGER reject_write BEFORE INSERT ON snapshot BEGIN SELECT RAISE(ABORT,'injected write failure'); END");
        try{s.mutate(b->b.put("test.transaction","Test",20,s.now()));throw new AssertionError("write should fail");}catch(IllegalStateException expected){passed.add("SQLite transaction failure reported");}
        check(!s.book.rules.containsKey("test.transaction"),"failed edit not published in memory");check(before.equals(s.database.read()),"failed transaction leaves disk snapshot intact");
        s.database.getWritableDatabase().execSQL("DROP TRIGGER reject_write");s.mutate(b->b.put("test.transaction","Test",20,s.now()));check(s.book.rules.containsKey("test.transaction"),"successful edit published after commit");check(s.writeError.isEmpty(),"successful save clears error");
        try{s.mutate(b->b.remove("test.transaction",s.now()));throw new AssertionError("locked delete accepted");}catch(IllegalStateException expected){passed.add("transactional locked delete rejected");}
        Store reload=new Store(c);check(!reload.corrupt&&reload.book.rules.containsKey("test.transaction"),"new Store reads committed model");check(reload.book.rules.get("tv.danmaku.bili").lockedUntil==deadline,"migration retains exact deadline");reload.close();
        String valid=s.database.read();s.database.getWritableDatabase().execSQL("UPDATE snapshot SET digest='damaged' WHERE id=1");Store damaged=new Store(c);check(damaged.corrupt,"checksum corruption detected");damaged.close();
        try{s.database.read();throw new AssertionError("damaged data overwritten");}catch(android.database.sqlite.SQLiteException expected){passed.add("damaged data retained without silent reset");}s.database.write(valid);
        s.book.rules.remove("test.transaction");s.save();
    });}
    private void dynamic()throws Exception{Context c=getTargetContext();Activity a=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();mainChecked(()->{try{java.lang.reflect.Method open=MainActivity.class.getDeclaredMethod("ruleOptions",String.class);open.setAccessible(true);open.invoke(a,"tv.danmaku.bili");}catch(Exception e){throw new RuntimeException(e);}});waitForIdleSync();final long[] original=new long[2];mainChecked(()->{Store s=Store.get(c);original[0]=s.book.used("tv.danmaku.bili");original[1]=s.book.rules.get("tv.danmaku.bili").lockedUntil;s.book.usage.put("tv.danmaku.bili",original[0]+1000);});SystemClock.sleep(1300);mainChecked(()->{try{
        java.lang.reflect.Field f=MainActivity.class.getDeclaredField("detailRemaining");f.setAccessible(true);check(((TextView)f.get(a)).getText().toString().equals("37:58"),"open detail remaining refreshes");java.lang.reflect.Field reset=MainActivity.class.getDeclaredField("detailReset");reset.setAccessible(true);check(((TextView)reset.get(a)).getText().toString().contains("额度恢复"),"reset time distinguished from lock deadline");Store.get(c).book.rules.get("tv.danmaku.bili").lockedUntil=0;
    }catch(Exception e){throw new RuntimeException(e);}});SystemClock.sleep(1300);mainChecked(()->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("detailActions");f.setAccessible(true);check(find((View)f.get(a),"修改额度")!=null,"expired lock reveals actions without reopening");}catch(Exception e){throw new RuntimeException(e);}Store s=Store.get(c);s.book.rules.get("tv.danmaku.bili").lockedUntil=original[1];s.book.usage.put("tv.danmaku.bili",original[0]);s.save();});
        mainChecked(()->{Store s=Store.get(c);RuleBook saved=s.book.copy();long clock=0;try{java.lang.reflect.Field f=Store.class.getDeclaredField("logical");f.setAccessible(true);clock=f.getLong(s);f.setLong(s,s.book.nextMidnight(s.now())+1000);java.lang.reflect.Method update=MainActivity.class.getDeclaredMethod("updateValues");update.setAccessible(true);update.invoke(a);check(s.book.used("tv.danmaku.bili")==0,"midnight clears daily usage");java.lang.reflect.Field chip=MainActivity.class.getDeclaredField("dateChip");chip.setAccessible(true);String day=java.time.Instant.ofEpochMilli(s.now()).atZone(java.time.ZoneId.of(s.book.zone)).format(java.time.format.DateTimeFormatter.ofPattern("M月d日 E",java.util.Locale.CHINA));check(((TextView)chip.get(a)).getText().toString().equals(day),"date chip refreshes across midnight");f.setLong(s,clock);s.book.replaceFrom(saved);s.save();}catch(Exception e){throw new RuntimeException(e);}});runOnMainSync(a::finish);}
    private void warnings()throws Exception{Context c=getTargetContext();final RuleBook[] saved={null};mainChecked(()->{Store s=Store.get(c);saved[0]=s.book.copy();s.prefs.edit().putBoolean("quota_warning",true).commit();s.book.rules.get("tv.danmaku.bili").minutes=10;s.book.usage.put("tv.danmaku.bili",300000L);QuotaWarnings.update(c,s.book);});
        waitState(()->warningThreshold(c)==5,"five minute notification posted");mainChecked(()->{QuotaWarnings.update(c,Store.get(c).book);check(c.getSharedPreferences("quota_warnings_v1",0).getStringSet("seen",Collections.emptySet()).size()==1,"five minute reminder deduplicated");Store.get(c).book.usage.put("tv.danmaku.bili",540000L);QuotaWarnings.update(c,Store.get(c).book);});waitState(()->warningThreshold(c)==1,"one minute notification posted");mainChecked(()->{Store.get(c).book.usage.put("tv.danmaku.bili",600000L);QuotaWarnings.update(c,Store.get(c).book);});waitState(()->warningThreshold(c)==0,"exhaustion cancels stale reminder");
        mainChecked(()->{Store s=Store.get(c);s.book.day++;s.book.usage.put("tv.danmaku.bili",300000L);QuotaWarnings.update(c,s.book);});waitState(()->warningThreshold(c)==5,"new day reminder resets");mainChecked(()->{Store s=Store.get(c);s.prefs.edit().putBoolean("quota_warning",false).commit();QuotaWarnings.update(c,s.book);s.book.replaceFrom(saved[0]);s.save();});waitState(()->warningThreshold(c)==0,"opt out removes reminders");
    }
    private int warningThreshold(Context c){for(android.service.notification.StatusBarNotification n:c.getSystemService(NotificationManager.class).getActiveNotifications())if("quota:tv.danmaku.bili".equals(n.getTag()))return n.getNotification().extras.getInt("quota_threshold");return 0;}

    private void layout()throws Exception{Context c=getTargetContext();final RuleBook[] original={null};mainChecked(()->{Store s=Store.get(c);original[0]=s.book.copy();s.book.rules.get("tv.danmaku.bili").minutes=1440;s.book.usage.put("tv.danmaku.bili",0L);});Activity a=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();mainChecked(()->{TextView number=find(a.getWindow().getDecorView(),"24:00:00");check(number!=null&&number.getLineCount()==1,"24 hour remaining fits one line");check(number.getPaint().measureText(number.getText().toString())<=number.getWidth()-number.getCompoundPaddingLeft()-number.getCompoundPaddingRight()+1,"24 hour value not horizontally clipped");try{java.lang.reflect.Method edit=MainActivity.class.getDeclaredMethod("edit",String.class,String.class,int.class,boolean.class);edit.setAccessible(true);edit.invoke(a,"test.layout","大字号测试应用",1440,false);}catch(Exception e){throw new RuntimeException(e);}});waitForIdleSync();mainChecked(()->{try{
        java.lang.reflect.Field f=MainActivity.class.getDeclaredField("editor");f.setAccessible(true);Dialog d=(Dialog)f.get(a);View decor=d.getWindow().getDecorView();TextView input=find(decor,"1440");check(input!=null&&input.getLayout().getHeight()<=input.getHeight()-input.getCompoundPaddingTop()-input.getCompoundPaddingBottom(),"large quota input not vertically clipped");check(input.getPaint().measureText(input.getText().toString())<=input.getWidth()-input.getCompoundPaddingLeft()-input.getCompoundPaddingRight()+1,"four digit quota not horizontally clipped");check(find(decor,"设置每日额度").getLineCount()==1,"large sheet title remains one line");TextView preset=find(decor,"15 分");check(preset!=null&&preset.getLayout().getHeight()<=preset.getHeight()-preset.getCompoundPaddingTop()-preset.getCompoundPaddingBottom(),"large preset label not vertically clipped");
        Bitmap bitmap=Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);decor.draw(new Canvas(bitmap));try(FileOutputStream out=c.openFileOutput("runtime-editor.png",0)){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);}bitmap.recycle();d.dismiss();Store s=Store.get(c);s.book.replaceFrom(original[0]);s.save();
    }catch(Exception e){throw new RuntimeException(e);}});runOnMainSync(a::finish);}

    private void barrier()throws Exception{Context c=getTargetContext();Activity a=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();shell("settings delete secure enabled_accessibility_services");SystemClock.sleep(700);shell("settings put secure enabled_accessibility_services cn.sevendays.focus/cn.sevendays.focus.GuardService");shell("settings put secure accessibility_enabled 1");waitState(GuardService::alive,"guard connected for overlay visual check");runOnMainSync(()->c.startActivity(new Intent().setClassName("cn.sevendays.probe","cn.sevendays.probe.Probe").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));java.lang.reflect.Field live=GuardService.class.getDeclaredField("live"),overlay=GuardService.class.getDeclaredField("overlay");live.setAccessible(true);overlay.setAccessible(true);
        waitState(()->{Object service=live.get(null);View v=service==null?null:(View)overlay.get(service);return v!=null&&v.getWidth()>0&&v.getHeight()>0;},"overlay laid out with positive dimensions");
        mainChecked(()->{try{View v=(View)overlay.get(live.get(null));check((find(v,"全天禁用")!=null||find(v,"今日额度已用完")!=null)&&find(v,"回到桌面")!=null,"overlay contains message and exit action");Bitmap bitmap=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);v.draw(new Canvas(bitmap));try(FileOutputStream out=c.openFileOutput("runtime-blocked-view.png",0)){bitmap.compress(Bitmap.CompressFormat.PNG,100,out);}bitmap.recycle();}catch(Exception e){throw new RuntimeException(e);}});
        runOnMainSync(()->c.startActivity(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP)));waitState(()->overlay.get(live.get(null))==null,"own app removes inspected overlay");runOnMainSync(a::finish);
    }

    private void taskHome()throws Exception{
        String launcherPackage="cn.sevendays.testhome";
        Context c=getTargetContext();final Activity a=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();final int taskId=a.getTaskId();final long[] deadline={0};
        mainChecked(()->{Store s=Store.get(c);deadline[0]=s.book.rules.get("tv.danmaku.bili").lockedUntil;check(TaskPresentation.excluded(c),"default excludes settings card from recents");check(taskExcluded(c,taskId),"actual task carries exclude flag");s.prefs.edit().putBoolean("exclude_task_card",false).commit();check(TaskPresentation.apply(a),"task option applied");check(!taskExcluded(c,taskId),"opt out restores recent task card");s.prefs.edit().putBoolean("persistent_notice",true).commit();ProtectionService.startFromActivity(a);});
        shell("settings delete secure enabled_accessibility_services");SystemClock.sleep(700);shell("settings put secure enabled_accessibility_services cn.sevendays.focus/cn.sevendays.focus.GuardService");shell("settings put secure accessibility_enabled 1");waitState(GuardService::alive,"accessibility connected before task removal");waitState(()->ProtectionService.running,"persistent protection started");
        shell("input keyevent 3");SystemClock.sleep(400);mainChecked(()->{for(ActivityManager.AppTask task:c.getSystemService(ActivityManager.class).getAppTasks())if(task.getTaskInfo().taskId==taskId)task.finishAndRemoveTask();});
        waitState(()->{for(ActivityManager.AppTask task:c.getSystemService(ActivityManager.class).getAppTasks())if(task.getTaskInfo().taskId==taskId)return false;return true;},"settings task actually removed");SystemClock.sleep(1200);waitState(()->GuardService.alive()&&ProtectionService.running,"guard remains alive after actual task removal");
        java.lang.reflect.Field live=GuardService.class.getDeclaredField("live"),overlay=GuardService.class.getDeclaredField("overlay"),focused=GuardService.class.getDeclaredField("focusedPackage"),cache=GuardService.class.getDeclaredField("lastWindows");for(java.lang.reflect.Field f:new java.lang.reflect.Field[]{live,overlay,focused,cache})f.setAccessible(true);
        for(int cycle=0;cycle<3;cycle++){
            runOnMainSync(()->c.startActivity(new Intent().setClassName("cn.sevendays.probe","cn.sevendays.probe.Probe").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
            waitState(()->{Object service=live.get(null);return service!=null&&overlay.get(service)!=null;},"exhausted app still blocked after removal / return "+cycle);
            if(cycle==0)mainChecked(()->{try{GuardService guard=(GuardService)live.get(null);View old=(View)overlay.get(guard);android.view.WindowManager.LayoutParams lp=(android.view.WindowManager.LayoutParams)old.getLayoutParams();java.lang.reflect.Method show=GuardService.class.getDeclaredMethod("showRegions",java.util.List.class);show.setAccessible(true);show.invoke(guard,java.util.Collections.singletonList(new WindowPolicy.Region("cn.sevendays.probe",new WindowPolicy.Box(lp.x,lp.y,lp.x+lp.width-1,lp.y+lp.height))));check(overlay.get(guard)==old,"window resize reuses overlay View");GuardService.refresh();}catch(Exception e){throw new RuntimeException(e);}});
            mainChecked(()->{try{Object guard=live.get(null);TextView button=find((View)overlay.get(guard),"回到桌面");check(button!=null,"real HOME button found");long begin=SystemClock.elapsedRealtime();button.performClick();button.performClick();long elapsed=SystemClock.elapsedRealtime()-begin;check(overlay.get(guard)!=null,"HOME press keeps curtain masking target until desktop arrives");check(((java.util.List<?>)cache.get(guard)).isEmpty(),"HOME press discards stale target windows");android.util.Log.i("SevenDaysTest","HOME callback milliseconds="+elapsed);}catch(Exception e){throw new RuntimeException(e);}});
            waitState(()->launcherPackage.equals(focused.get(live.get(null)))&&overlay.get(live.get(null))==null,"actual HOME reaches unobstructed test desktop "+cycle);
            SystemClock.sleep(900);mainChecked(()->{try{check(GuardService.alive()&&overlay.get(live.get(null))==null,"desktop mask does not reappear after transition");}catch(Exception e){throw new RuntimeException(e);}});
        }
        java.lang.reflect.Field homePackages=GuardService.class.getDeclaredField("homePackages");
        homePackages.setAccessible(true);
        waitState(()->{
            GuardService guard=(GuardService)live.get(null);
            return guard!=null&&GuardService.alive()&&overlay.get(guard)==null&&launcherPackage.equals(focused.get(guard))
                &&!((List<?>)cache.get(guard)).isEmpty();
        },"settled desktop has a current snapshot");
        mainChecked(()->{try{
            GuardService guard=(GuardService)live.get(null);
            List<?> snapshot=(List<?>)cache.get(guard);
            check(!snapshot.isEmpty(),"desktop snapshot remains current before event burst");
            check(((Set<?>)homePackages.get(guard)).contains(launcherPackage),"test desktop is recognized as a launcher");
            for(int i=0;i<8;i++){
                AccessibilityEvent event=AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
                try{
                    event.setPackageName(launcherPackage);
                    guard.onAccessibilityEvent(event);
                }finally{event.recycle();}
            }
            check(cache.get(guard)==snapshot,"redundant launcher events preserve the current window snapshot");
        }catch(IllegalAccessException e){throw new RuntimeException(e);}});
        mainChecked(()->{Store s=Store.get(c);check(s.book.blocked("cn.sevendays.probe"),"HOME never refills exhausted quota");check(s.book.rules.get("tv.danmaku.bili").lockedUntil==deadline[0],"task cleanup preserves seven day deadline");s.prefs.edit().putBoolean("exclude_task_card",true).commit();});
        Activity reopened=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();final Activity restored=reopened;mainChecked(()->check(taskExcluded(c,restored.getTaskId()),"launcher reopens settings with chosen task preference"));runOnMainSync(reopened::finish);
    }
    private void background()throws Exception{
        Context c=getTargetContext();
        Activity a=startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        mainChecked(()->{
            Store s=Store.get(c);
            check(s.book.rules.size()==3,"over-install preserves rule count");
            check(s.book.used("tv.danmaku.bili")==1921000L,"over-install preserves daily usage");
            check(s.book.rules.get("tv.danmaku.bili").lockedUntil==s.prefs.getLong("test_original_until",-1),"over-install preserves precise seven-day lock");
            check(DeviceInfo.appTitle(c).equals("SevenDays 0.6.9"),"diagnostic title uses installed version");
            check(ProtectionService.requested(c),"over-install preserves foreground notice opt-in");
            ProtectionService.startFromActivity(a);
        });
        shell("settings delete secure enabled_accessibility_services");SystemClock.sleep(700);
        shell("settings put secure enabled_accessibility_services cn.sevendays.focus/cn.sevendays.focus.GuardService");
        shell("settings put secure accessibility_enabled 1");
        waitState(()->GuardService.alive()&&ProtectionService.running,"actual guard and notice both connected");
        java.lang.reflect.Field orbit=MainActivity.class.getDeclaredField("orbitHome"),started=MainActivity.class.getDeclaredField("uiStarted"),plain=MainActivity.class.getDeclaredField("plainHome");
        orbit.setAccessible(true);started.setAccessible(true);plain.setAccessible(true);
        java.lang.reflect.Field ready=OrbitHome.class.getDeclaredField("ready"),web=OrbitHome.class.getDeclaredField("web");
        ready.setAccessible(true);web.setAccessible(true);
        waitState(()->plain.getBoolean(a)||(orbit.get(a)!=null&&ready.getBoolean(orbit.get(a))),"real home ready or native fallback active");
        final OrbitHome[] old={null};mainChecked(()->{try{old[0]=(OrbitHome)orbit.get(a);}catch(Exception e){throw new RuntimeException(e);}});
        shell("input keyevent 3");
        waitState(()->!started.getBoolean(a)&&orbit.get(a)==null,"stopped activity releases orbit view");
        waitState(()->GuardService.alive()&&ProtectionService.running,"protection stays connected after UI leaves");
        if(old[0]!=null){
            waitState(()->old[0].getParent()==null&&web.get(old[0])==null,"actual WebView detached and destroyed");
        }
        if(old[0]!=null&&!plain.getBoolean(a)&&!a.isDestroyed()){
            shell("am start -n cn.sevendays.focus/.MainActivity --activity-reorder-to-front");
            waitState(()->started.getBoolean(a)&&(plain.getBoolean(a)||(orbit.get(a)!=null&&orbit.get(a)!=old[0])),
                "return to same activity restores the orbit or native fallback");
        }else skipped.add("SKIP orbit recreation in the same activity: native fallback or activity destroyed");
        shell("settings delete secure enabled_accessibility_services");
        waitState(()->!GuardService.alive(),"real system unbind recognized");
        SystemClock.sleep(5500);
        waitState(()->ProtectionService.running,"foreground notice remains through transient loss of authorization");
        shell("settings put secure enabled_accessibility_services cn.sevendays.focus/cn.sevendays.focus.GuardService");
        waitState(()->GuardService.alive()&&ProtectionService.running,"system rebind restores guard without restarting the UI");
        mainChecked(()->check(Store.get(c).book.rules.get("tv.danmaku.bili").lockedUntil==Store.get(c).prefs.getLong("test_original_until",-1),"rebind preserves lock"));
        runOnMainSync(a::finish);
    }
    private boolean taskExcluded(Context c,int id){for(ActivityManager.AppTask task:c.getSystemService(ActivityManager.class).getAppTasks())if(task.getTaskInfo().taskId==id)return (task.getTaskInfo().baseIntent.getFlags()&Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)!=0;return false;}

}
