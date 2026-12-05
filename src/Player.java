package io.game4.pocket;

import android.app.*;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import android.util.Log;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class Player extends Activity implements SurfaceHolder.Callback {
    static {System.loadLibrary("game4");}
    static native String start(String library,String file,String system,String coreSaves,String slot,boolean online);
    static native void surface(Surface s);
    static native float frame(int first,int second);
    static native double rate();
    static native float aspect();
    static native String[][] listOptions();
    static native boolean selectOption(String key,String value);
    static native void mute(boolean muted);
    static native void inputMask(int mask);
    static native int takeInput();
    static native boolean state(boolean save,String file);
    static native void suspend(boolean pause);
    static native void stop();

    HandlerThread engine; Handler worker;
    JSONObject game; String platform,id,core;
    // Settings and Player share the :player process. The library never opens these preferences.
    static Player current;
    static SharedPreferences corePrefs;
    static String savedOption(String key){return current!=null&&(current.room!=null||current.onlineRequested)?null:corePrefs.getString(key,null);}
    FrameLayout layout; SurfaceView screen; Pad controls; TextView status;
    LinkRoom room;
    volatile OnlineRoom onlineRoom;
    boolean onlineRequested;
    final StringBuilder chatHistory=new StringBuilder();
    TextView chatOutput;
    File roomDirectory,arcadeDirectory;
    boolean peerPaused;
    volatile boolean ready,foreground,menu,hasSurface,closing;
    long next,period,measured; int frames; float coreRatio=4f/3; int ratioMode;
    boolean openingSettings,stateBusy;
    SaveSlots slots;
    int padMask,keyMask,stickMask; boolean paused=true,portrait;
    AlertDialog dialog;
    AlertDialog inviteDialog;
    TextView inviteStatus;
    Skin skin;
    int dp(float x){return Math.round(getResources().getDisplayMetrics().density*x);}
    public void onCreate(Bundle b){
        skin=Skin.fromIntent(getIntent());
        skin.applyTheme(this);
        super.onCreate(b);
        portrait=getSharedPreferences("controls",0).getBoolean("portrait",false);
        applyOrientation();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(5894);
        try{game=new JSONObject(getIntent().getStringExtra("game"));id=game.getString("id");platform=game.getString("platform");}catch(Exception e){finish();return;}
        core=Library.CORES[Library.position(platform)];
        String role=getIntent().getStringExtra("room");
        onlineRequested=getIntent().getBooleanExtra("online",false);
        if(LinkRoom.supports(platform)&&(LinkRoom.HOST.equals(role)||LinkRoom.JOIN.equals(role))){
            BluetoothAdapter adapter=null;
            if(!onlineRequested&&getIntent().getBooleanExtra("bluetooth",false)){
                BluetoothManager manager=getSystemService(BluetoothManager.class);
                adapter=manager==null?null:manager.getAdapter();
                if(adapter==null){Toast.makeText(this,"此设备不支持蓝牙",Toast.LENGTH_SHORT).show();finish();return;}
            }
            if(!onlineRequested)room=new LinkRoom(LinkRoom.HOST.equals(role),LinkRoom.ipv4(getIntent().getStringExtra("roomAddress")),
                adapter,getIntent().getStringExtra("roomDevice"),getIntent().getIntExtra("roomCode",0),
                getIntent().getStringExtra("roomKey"));
        }
        slots=new SaveSlots(this,new File(getFilesDir(),"saves"),id);
        corePrefs=getSharedPreferences("core_"+core,0);current=this;
        engine=new HandlerThread("Game4 emulation",android.os.Process.THREAD_PRIORITY_DISPLAY);engine.start();worker=new Handler(engine.getLooper());
        layout=new PlayLayout();layout.setBackgroundColor(0xff101318);setContentView(layout);
        screen=new SurfaceView(this);layout.addView(screen,new FrameLayout.LayoutParams(1,1,17));screen.getHolder().addCallback(this);
        controls=new Pad();applyPadOpacity();layout.addView(controls,-1,-1);
        status=new TextView(this);status.setTextColor(Color.WHITE);status.setShadowLayer(dp(2),0,dp(1),Color.BLACK);
        status.setTextSize(15);status.setGravity(17);status.setText("正在载入 "+game.optString("title"));layout.addView(status,-1,-1);status.setClickable(false);
        worker.post(()->{
            try{
                File file=Library.prepare(this,game);
                File library=new File(getApplicationInfo().nativeLibraryDir,"lib"+core+".so");
                if(room!=null||onlineRequested)roomDirectory=Files.createTempDirectory(getCacheDir().toPath(),"lan-").toFile();
                File coreSaves=roomDirectory!=null?roomDirectory:new File(getFilesDir(),"system");
                File sys=Library.coreSystemDirectory(this,core);
                if(!sys.mkdirs()&&!sys.isDirectory())throw new IOException("无法创建核心系统目录");
                File content=file;
                if(platform.equals("arcade")&&Library.arcadeArchive(file.getName())){
                    arcadeDirectory=Files.createTempDirectory(getCacheDir().toPath(),"arcade-").toFile();
                    content=Library.linkArcadeArchives(this,file,arcadeDirectory);
                }
                File saves=new File(getFilesDir(),"saves");saves.mkdirs();
                if(closing)return;
                String err=start(library.getAbsolutePath(),content.getAbsolutePath(),sys.getAbsolutePath(),coreSaves.getAbsolutePath(),new File(saves,id).getAbsolutePath(),room!=null||onlineRequested);
                if(err!=null)throw new Exception(err);
                if(room==null&&!onlineRequested)startFrames();
                else {
                    suspend(true);
                    openRoom(file,library);
                }
            }catch(Exception e){Log.e("Game4","Load failed",e);runOnUiThread(()->{if(!closing&&!isFinishing()) new AlertDialog.Builder(this).setTitle("无法启动游戏").setMessage(e.getMessage()).setCancelable(false).setPositiveButton("返回游戏库",(a,n)->leave()).show();});}
        });
    }
    void openRoom(File file,File library){
        boolean host=onlineRequested?LinkRoom.HOST.equals(getIntent().getStringExtra("room")):room.host;
        if(!host)showStatus("正在加入房间…");
        OnlineRoom serverRoom=onlineRequested
            ?new OnlineRoom(host,getIntent().getStringExtra("serverUrl"),
                getIntent().getIntExtra(OnlineRoom.INPUT_TIMEOUT_EXTRA,OnlineRoom.DEFAULT_INPUT_TIMEOUT_MS),
                message->appendChat("对方："+message),this::roomStatus):null;
        onlineRoom=serverRoom;
        if(closing){if(serverRoom!=null)serverRoom.close();return;}
        Runnable connection=()->{
            try {
                String driver=platform.equals("arcade")?file.getName().toLowerCase(Locale.ROOT):"";
                byte[] hash=LinkRoom.fingerprint(file);
                if(serverRoom!=null){
                    serverRoom.connect(getIntent().getStringExtra("matchId"),GameTransfer.hex(hash),
                        GameTransfer.hex(LinkRoom.fingerprint(library)),driver,
                        match->runOnUiThread(()->{if(!closing)showOnlineInvite(match);}));
                }else{
                    GameTransfer.Offer offer=room.host?GameTransfer.Offer.from(game,file,hash):null;
                    room.connect(this,hash,LinkRoom.fingerprint(library),driver,
                        (target,details)->runOnUiThread(()->showInvite(target,details)),this::roomStatus,offer,file);
                }
                worker.post(()->{if(!closing)startFrames();});
            } catch(SecurityException e) {
                roomFailed(new IOException("蓝牙联机需要「附近设备」权限",e),false);
            } catch(Exception e) {
                roomFailed(e instanceof IOException?(IOException)e:new IOException(e.getMessage(),e),false);
            }
        };
        if(room!=null)room.run(connection);
        else serverRoom.run(connection);
    }
    void roomStatus(String message){
        worker.post(()->{
            if(closing)return;
            if(ready){
                setPaused(true);
                next=System.nanoTime();
            }
            showStatus(message.isEmpty()&&peerPaused?"对方已暂停":message);
        });
    }
    void showStatus(String message){
        runOnUiThread(()->{
            if(closing)return;
            if(inviteDialog!=null&&!message.isEmpty()){
                if(!message.contentEquals(inviteStatus.getText()))inviteStatus.setText(message);
                return;
            }
            if(message.isEmpty()&&inviteDialog!=null){
                inviteDialog.dismiss();
                inviteDialog=null;
                inviteStatus=null;
            }
            status.setText(message);
            status.setVisibility(message.isEmpty()?View.GONE:View.VISIBLE);
        });
    }
    void showInvite(String target,String details){
        if(closing||isFinishing())return;
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(16),dp(6),dp(16),dp(6));
        try{
            String payload=onlineRoom!=null?RoomCode.onlineInvitation(onlineRoom.endpoint,target,game,onlineRoom.inputTimeoutMs)
                    :RoomCode.invitation(room,target,false);
            ImageView inviteImage=new ImageView(this);
            int size=Math.min(dp(256),Math.max(dp(132),getResources().getDisplayMetrics().heightPixels-dp(188)));
            inviteImage.setImageBitmap(RoomCode.qr(payload,size));
            inviteImage.setContentDescription("联机二维码");
            content.addView(inviteImage,new LinearLayout.LayoutParams(size,size));
        }catch(Exception e){
            details+="\n二维码不可用";
        }
        TextView inviteText=new TextView(this);
        inviteText.setText(details);
        inviteText.setTextColor(skin.text);
        inviteText.setTextSize(15);
        inviteText.setGravity(Gravity.CENTER);
        inviteText.setPadding(0,dp(8),0,0);
        content.addView(inviteText,new LinearLayout.LayoutParams(-1,-2));
        inviteStatus=new TextView(this);
        inviteStatus.setText("等待对方扫码…");
        inviteStatus.setTextColor(skin.muted);
        inviteStatus.setGravity(Gravity.CENTER);
        inviteStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(inviteStatus,new LinearLayout.LayoutParams(-1,-2));
        inviteDialog=new AlertDialog.Builder(this).setTitle("扫码加入 · "+game.optString("title"))
            .setView(content).setNegativeButton("取消房间",(d,i)->leave()).setCancelable(false).create();
        inviteDialog.show();
    }
    void showOnlineInvite(String match){
        showInvite(match,"服务器 "+onlineRoom.endpoint+"\n扫码加入后双方开始游戏");
    }
    void appendChat(String message){
        runOnUiThread(()->{
            if(chatHistory.length()>8000)chatHistory.delete(0,chatHistory.length()-6000);
            chatHistory.append(message).append('\n');
            if(chatOutput!=null)chatOutput.setText(chatHistory.toString());
        });
    }
    void openChat(){
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding=dp(16);
        content.setPadding(padding,dp(8),padding,dp(4));
        ScrollView history=new ScrollView(this);
        chatOutput=new TextView(this);
        chatOutput.setTextColor(skin.text);
        chatOutput.setTextSize(14);
        chatOutput.setText(chatHistory.toString());
        history.addView(chatOutput,new ScrollView.LayoutParams(-1,-2));
        content.addView(history,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout sendRow=new LinearLayout(this);
        sendRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText entry=new EditText(this);
        entry.setSingleLine(true);
        entry.setHint("输入消息");
        sendRow.addView(entry,new LinearLayout.LayoutParams(0,-2,1));
        Button send=new Button(this);
        send.setText("发送");
        sendRow.addView(send,new LinearLayout.LayoutParams(-2,-2));
        content.addView(sendRow);
        AlertDialog chatDialog=new AlertDialog.Builder(this).setTitle("房间聊天").setView(content)
            .setNegativeButton("关闭",null).create();
        send.setOnClickListener(v->{
            String message=entry.getText().toString().trim();
            if(message.isEmpty())return;
            try{
                onlineRoom.sendChat(message);
                appendChat("我："+message);
                entry.setText("");
            }catch(IOException e){Toast.makeText(this,e.getMessage(),Toast.LENGTH_SHORT).show();}
        });
        chatDialog.setOnDismissListener(d->{chatOutput=null;if(dialog==chatDialog){dialog=null;menu=false;worker.post(this::schedule);}});
        dialog=chatDialog;
        menu=true;
        chatDialog.show();
    }
    void startFrames(){
        double hz=rate();
        period=(long)(1e9/(hz>=10&&hz<=240?hz:60));
        float ratio=aspect();
        ready=true;
        Log.i("Game4","Loaded "+core+" / "+game.optString("file")+" target="+hz+(room==null?"":room.host?" LAN 1P":" LAN 2P"));
        runOnUiThread(()->{
            if(closing)return;
            if(ratio>0&&Float.isFinite(ratio))coreRatio=ratio;
            layout.requestLayout();controls.invalidate();
        });
        showStatus("");
        if(room==null&&onlineRoom==null)schedule();
        else {
            next=measured=System.nanoTime();
            worker.post(tick);
        }
    }
    void roomFailed(IOException error,boolean playing){
        if(room!=null)room.close();
        if(onlineRoom!=null)onlineRoom.close();
        worker.post(()->{
            if(closing)return;
            ready=false;
            setPaused(true);
            showStatus("");
            runOnUiThread(()->{
                if(closing||isFinishing())return;
                if(dialog!=null)dialog.dismiss();
                showMenu(new AlertDialog.Builder(this)
                    .setTitle(playing?"联机已结束":"无法连接房间")
                    .setMessage(LinkRoom.connectionError(error,playing))
                    .setCancelable(false).setPositiveButton("返回游戏库",(d,i)->leave()).create());
            });
        });
    }
    void applyOrientation(){
        setRequestedOrientation(portrait?ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }
    String opacityKey(){return portrait?"portraitOpacity":"opacity";}
    void applyPadOpacity(){
        controls.setAlpha(getSharedPreferences("controls",0).getInt(opacityKey(),portrait?100:58)/100f);
    }
    final class PlayLayout extends FrameLayout {
        PlayLayout(){super(Player.this);}
        protected void onMeasure(int widthSpec,int heightSpec){
            int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
            float ratio=ratioMode==1?4f/3:ratioMode==2?16f/9:coreRatio;
            // Reserve enough room for both thumbs, including on shorter screens.
            int displayHeight=portrait?Math.min(Math.round(h*.62f),
                    Math.max(Math.round(h*.46f),Math.round(w/ratio))):h;
            LayoutParams video=(LayoutParams)screen.getLayoutParams();
            video.width=Math.max(1,Math.min(w,Math.round(displayHeight*ratio)));
            video.height=Math.max(1,Math.min(displayHeight,Math.round(video.width/ratio)));
            video.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;
            video.topMargin=(displayHeight-video.height)/2;
            LayoutParams pad=(LayoutParams)controls.getLayoutParams();
            pad.height=portrait?h-displayHeight:h;
            pad.gravity=Gravity.BOTTOM;
            ((LayoutParams)status.getLayoutParams()).height=displayHeight;
            super.onMeasure(widthSpec,heightSpec);
        }
    }
    boolean active(){return ready&&foreground&&hasSurface&&!menu&&!closing;}
    final Runnable tick=new Runnable(){public void run(){
        if(room!=null||onlineRoom!=null){
            if(!ready||closing)return;
            int mask=takeInput();
            int local=active()?mask:LinkRoom.PAUSED;
            Runnable exchange=()->{
                try {
                    long inputs=room!=null?room.exchange(local):onlineRoom.exchange(local);
                    worker.post(()->{
                        if(!ready||closing)return;
                        if(inputs==RoomInputs.WARMING_UP)nextTick();
                        else roomFrame((int)(inputs>>>32),(int)inputs);
                    });
                } catch(IOException e) {
                    roomFailed(e,true);
                }
            };
            if(room!=null)room.run(exchange);else onlineRoom.run(exchange);
            return;
        }
        if(!active()){schedule();return;}
        drawFrame(0,0);
        nextTick();
    }};
    void roomFrame(int local,int remote){
        if(!ready||closing)return;
        boolean waitForPeer=(remote&LinkRoom.PAUSED)!=0;
        if(peerPaused!=waitForPeer){
            peerPaused=waitForPeer;
            showStatus(peerPaused?"对方已暂停":"");
        }
        setPaused(((local|remote)&LinkRoom.PAUSED)!=0);
        boolean host=onlineRoom!=null?onlineRoom.host:room.host;
        if(!paused)drawFrame(host?local:remote,host?remote:local);
        nextTick();
    }
    void drawFrame(int first,int second){
        float changed=frame(first,second);
        if(changed>0 && Float.isFinite(changed))runOnUiThread(()->{
            if(coreRatio!=changed){coreRatio=changed;layout.requestLayout();}
        });
        frames++;long now=System.nanoTime();
        if(now-measured>=5000000000L){Log.i("Game4","Frame rate "+Math.round(frames*1e11/(now-measured))/100.0+" fps");measured=now;frames=0;}
    }
    void nextTick(){
        long now=System.nanoTime();
        next+=period;if(next<now-period*2)next=now;
        worker.postDelayed(tick,Math.max(0,(next-now)/1000000));
    }
    void setPaused(boolean value){
        if(paused==value)return;
        suspend(value);paused=value;
        if(!paused){measured=System.nanoTime();frames=0;}
    }
    void schedule(){if(room!=null||onlineRoom!=null)return;worker.removeCallbacks(tick);if(!ready)return;
        setPaused(!active());
        if(!paused){measured=next=System.nanoTime();frames=0;worker.post(tick);}}
    public void surfaceCreated(SurfaceHolder h){Surface s=h.getSurface();worker.post(()->{surface(s);hasSurface=true;schedule();});}
    public void surfaceChanged(SurfaceHolder h,int fmt,int w,int ht){}
    public void surfaceDestroyed(SurfaceHolder h){hasSurface=false;if(closing)return;CountDownLatch done=new CountDownLatch(1);
        worker.post(()->{surface(null);schedule();done.countDown();});try{done.await(500,TimeUnit.MILLISECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
    protected void onResume(){super.onResume();if(worker==null)return;
        SharedPreferences prefs=getSharedPreferences("controls",0);
        portrait=prefs.getBoolean("portrait",false);ratioMode=prefs.getInt("ratio",0);
        applyOrientation();applyPadOpacity();layout.requestLayout();mute(prefs.getBoolean("mute",false));
        openingSettings=false;menu=stateBusy||(dialog!=null&&dialog.isShowing());
        foreground=true;worker.post(this::schedule);}
    protected void onPause(){foreground=false;clearInput();if(worker!=null)worker.post(this::schedule);super.onPause();}
    void clearInput(){padMask=keyMask=stickMask=0;inputMask(0);if(controls!=null){controls.touches.clear();controls.invalidate();}}
    void updateInput(){inputMask(padMask|keyMask|stickMask);controls.invalidate();}
    void leave(){if(closing)return;closing=true;clearInput();if(room!=null)room.close();if(onlineRoom!=null)onlineRoom.close();worker.post(()->{
        worker.removeCallbacks(tick);stop();
        if(roomDirectory!=null)deleteRoomDirectory(roomDirectory);
        if(arcadeDirectory!=null)deleteRoomDirectory(arcadeDirectory);
        runOnUiThread(this::finish);
    });}
    void deleteRoomDirectory(File directory){
        File[] files=directory.listFiles();
        if(files!=null)for(File file:files){
            if(file.isDirectory()&&!Files.isSymbolicLink(file.toPath()))deleteRoomDirectory(file);
            else file.delete();
        }
        directory.delete();
    }
    protected void onDestroy(){if(current==this)current=null;if(room!=null)room.close();if(onlineRoom!=null)onlineRoom.close();super.onDestroy();if(engine!=null){engine.quitSafely();android.os.Process.killProcess(android.os.Process.myPid());}}
    public void onBackPressed(){pauseMenu();}
    void pauseMenu(){if(menu||closing)return;menu=true;clearInput();worker.post(this::schedule);
        if(room!=null||onlineRoom!=null){
            boolean host=onlineRoom!=null?onlineRoom.host:room.host;
            String title=game.optString("title")+" · "+(host?"1P":"2P");
            String[] choices=onlineRoom!=null?new String[]{ready?"继续游戏":"继续等待","聊天","退出房间"}
                    :new String[]{ready?"继续游戏":"继续等待","退出房间"};
            showMenu(new AlertDialog.Builder(this).setTitle(title).setItems(choices,(d,i)->{
                if(onlineRoom!=null&&i==1)openChat();
                else if(i==choices.length-1)leave();
            }).create());
            return;
        }
        String[] choices=ready?new String[]{"继续游戏","模拟器设置","保存进度","读取进度","返回游戏库"}:new String[]{"继续载入","返回游戏库"};
        showMenu(new AlertDialog.Builder(this).setTitle(game.optString("title")).setItems(choices,(d,i)->{
            if(i==choices.length-1){leave();return;}
            if(i==1){
                openingSettings=true;
                startActivity(skin.applyTo(new Intent(this,EmulatorSettings.class).putExtra("game",id)));
                return;
            }
            if(i==2||i==3)slots.show(i==2);
        }).create());
    }
    void showMenu(AlertDialog nextDialog){
        dialog=nextDialog;menu=true;
        dialog.setOnDismissListener(d->{
            if(dialog!=d)return;
            dialog=null;menu=openingSettings||stateBusy;
            if(!closing)worker.post(this::schedule);
        });
        dialog.show();
    }
    int key(int k){switch(k){
        case KeyEvent.KEYCODE_DPAD_UP:return 4;case KeyEvent.KEYCODE_DPAD_DOWN:return 5;case KeyEvent.KEYCODE_DPAD_LEFT:return 6;case KeyEvent.KEYCODE_DPAD_RIGHT:return 7;
        case KeyEvent.KEYCODE_BUTTON_A:return 0;case KeyEvent.KEYCODE_BUTTON_B:return 8;case KeyEvent.KEYCODE_BUTTON_X:return 1;case KeyEvent.KEYCODE_BUTTON_Y:return 9;
        case KeyEvent.KEYCODE_BUTTON_L1:return 10;case KeyEvent.KEYCODE_BUTTON_R1:return 11;case KeyEvent.KEYCODE_BUTTON_L2:return 12;case KeyEvent.KEYCODE_BUTTON_R2:return 13;
        case KeyEvent.KEYCODE_BUTTON_START:case KeyEvent.KEYCODE_ENTER:return 3;case KeyEvent.KEYCODE_BUTTON_SELECT:return 2;
        case KeyEvent.KEYCODE_Z:return 0;case KeyEvent.KEYCODE_X:return 8;default:return -1;}}
    public boolean dispatchKeyEvent(KeyEvent e){int i=key(e.getKeyCode());if(i>=0&&!menu&&ready){if(e.getAction()==KeyEvent.ACTION_DOWN)keyMask|=1<<i;else if(e.getAction()==KeyEvent.ACTION_UP)keyMask&=~(1<<i);updateInput();return true;}return super.dispatchKeyEvent(e);}
    public boolean onGenericMotionEvent(MotionEvent e){if(ready&&!menu&&e.isFromSource(InputDevice.SOURCE_JOYSTICK)){
        float x=e.getAxisValue(MotionEvent.AXIS_HAT_X),y=e.getAxisValue(MotionEvent.AXIS_HAT_Y);if(x==0)x=e.getAxisValue(MotionEvent.AXIS_X);if(y==0)y=e.getAxisValue(MotionEvent.AXIS_Y);
        stickMask=(x<-.4?64:x>.4?128:0)|(y<-.4?16:y>.4?32:0);updateInput();return true;}return super.onGenericMotionEvent(e);}

    final class Pad extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF[] hit=new RectF[16]; final String[] labels=new String[16]; final RectF menuHit=new RectF(),direction=new RectF();
        final android.util.SparseIntArray touches=new android.util.SparseIntArray();
        final String[] arrows={"▲","▼","◀","▶"};
        static final int DPAD=16;
        float buttonRadius;
        Pad(){super(Player.this);setContentDescription("游戏手柄");setFocusable(true);}
        void button(int id,String s,float x,float y,float radius){hit[id]=new RectF(x-radius,y-radius,x+radius,y+radius);labels[id]=s;}
        protected void onSizeChanged(int w,int h,int ow,int oh){
            Arrays.fill(hit,null);
            float edge=Math.min(dp(14),w*.025f);
            buttonRadius=portrait?Math.min(dp(34),Math.min(h*.093f,w*.083f))
                    :Math.min(dp(30),Math.min(h*.087f,w*.046f));
            float r=buttonRadius, spread=r*1.56f;
            float dr=r*2.52f, x=edge+dr, rx=w-edge-r-spread;
            float y=h*(portrait?.51f:.60f);
            direction.set(x-dr,y-dr,x+dr,y+dr);
            boolean two=platform.matches("gb|gbc|nes|gba");
            if(two){button(0,"B",rx-r*1.05f,y+r*.52f,r*1.08f);button(8,"A",rx+r*1.12f,y-r*.36f,r*1.08f);}
            else{button(1,"Y",rx-spread,y,r);button(9,"X",rx,y-spread,r);button(0,"B",rx,y+spread,r);button(8,"A",rx+spread,y,r);}
            float top=h*(portrait?.14f:.22f), bh=Math.min(dp(48),h*.14f);
            float bw=portrait?Math.min(dp(76),w*.168f):Math.min(dp(82),r*2.75f);
            if(!portrait)bh=Math.min(dp(46),h*.13f);
            if(!platform.matches("gb|gbc|nes")){
                hit[10]=new RectF(edge,top-bh/2,edge+bw,top+bh/2);labels[10]="L";
                hit[11]=new RectF(w-edge-bw,top-bh/2,w-edge,top+bh/2);labels[11]="R";
            }
            if(platform.equals("psx")){
                hit[12]=new RectF(hit[10]);hit[12].offset(bw+dp(7),0);labels[12]="L2";
                hit[13]=new RectF(hit[11]);hit[13].offset(-bw-dp(7),0);labels[13]="R2";
            }
            if(platform.equals("psx")){labels[0]="×";labels[8]="○";labels[1]="□";labels[9]="△";}
            if(platform.equals("md")){labels[1]="A";labels[0]="B";labels[8]="C";labels[9]="Y";labels[10]="X";labels[11]="Z";}
            if(platform.equals("dos")){labels[0]="取消";labels[8]="确认";labels[1]="空格";labels[9]="菜单";labels[10]="Y";labels[11]="N";}
            float half=Math.min(dp(50),r*1.7f), bottom=portrait?h-Math.min(dp(24),h*.05f):h-dp(5);
            hit[2]=new RectF(x-half,bottom-bh,x+half,bottom);labels[2]=platform.equals("arcade")?"投币":"SELECT";
            hit[3]=new RectF(rx-half,bottom-bh,rx+half,bottom);labels[3]="START";
            menuHit.set(edge,dp(3),edge+dp(48),Math.min(dp(48),top-bh/2-dp(2)));
            if(portrait){
                float halfMenu=Math.min(dp(24),w*.069f);
                menuHit.set(w/2f-halfMenu,top-bh/2,w/2f+halfMenu,top+bh/2);
            }
        }
        void drawText(Canvas c,String s,float x,float y,float size,int color){paint.setColor(color);paint.setTextSize(size);paint.setTextAlign(Paint.Align.CENTER);paint.setTypeface(Typeface.DEFAULT_BOLD);c.drawText(s,x,y-(paint.ascent()+paint.descent())/2,paint);}
        protected void onDraw(Canvas c){
            int mask=padMask|keyMask|stickMask;
            if(portrait){
                c.drawColor(skin.surface);paint.setColor(skin.border);c.drawRect(0,0,getWidth(),dp(1),paint);
            }
            paint.setColor(skin.raised);c.drawRoundRect(menuHit,dp(8),dp(8),paint);
            drawText(c,"Ⅱ",menuHit.centerX(),menuHit.centerY(),dp(19),skin.text);
            for(int i=0;i<16;i++){RectF b=hit[i];if(b==null)continue;boolean active=(mask&(1<<i))!=0;
                boolean pill=i==2||i==3||i>=10;
                float corner=pill?dp(9):b.width()/2;
                paint.setColor(active?skin.secondary:(i==8?skin.accent:skin.raised));c.drawRoundRect(b,corner,corner,paint);
                paint.setColor(skin.border);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(1));c.drawRoundRect(b,corner,corner,paint);paint.setStyle(Paint.Style.FILL);
                drawText(c,labels[i],b.centerX(),b.centerY(),dp(pill?14:22),active||i==8?skin.onAccent:skin.text);}
            float x=direction.centerX(),y=direction.centerY(),r=direction.width()/2;
            paint.setColor(skin.background);c.drawCircle(x,y,r,paint);
            for(int i=0;i<4;i++){float px=x+(i==2?-r*.59f:i==3?r*.59f:0),py=y+(i==0?-r*.59f:i==1?r*.59f:0);boolean pressed=(mask&(1<<(4+i)))!=0;
                paint.setColor(pressed?skin.accent:skin.raised);c.drawRoundRect(px-r*.35f,py-r*.35f,px+r*.35f,py+r*.35f,dp(5),dp(5),paint);
                drawText(c,arrows[i],px,py,dp(15),pressed?skin.onAccent:skin.text);}
        }
        int findButton(float x,float y,int previous){
            int best=-1;float nearest=Float.MAX_VALUE,slop=dp(6);
            for(int i=0;i<hit.length;i++){
                RectF b=hit[i];if(b==null)continue;
                float dx=Math.abs(x-b.centerX()),dy=Math.abs(y-b.centerY());
                if(dx>b.width()/2+slop||dy>b.height()/2+slop)continue;
                float distance=(float)Math.hypot(dx,dy);
                if((i==0||i==1||i==8||i==9)&&distance>b.width()/2+slop)continue;
                if(i==previous)distance-=dp(3);
                if(distance<nearest){nearest=distance;best=i;}
            }
            return best;
        }
        int directionMask(float x,float y){
            float dx=x-direction.centerX(),dy=y-direction.centerY();
            float ax=Math.abs(dx),ay=Math.abs(dy);
            if(Math.hypot(dx,dy)<buttonRadius*.35f)return 0;
            int m=0;
            if(ax>ay*.42f)m|=dx<0?64:128;
            if(ay>ax*.42f)m|=dy<0?16:32;
            return m;
        }
        public boolean onTouchEvent(MotionEvent e){
            int action=e.getActionMasked(),changed=e.getActionIndex();
            if(action==MotionEvent.ACTION_DOWN){touches.clear();if(menuHit.contains(e.getX(),e.getY())){pauseMenu();return true;}}
            int m=0;
            if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_UP||menu)touches.clear();
            else for(int n=0;n<e.getPointerCount();n++){
                int id=e.getPointerId(n);
                if(action==MotionEvent.ACTION_POINTER_UP&&n==changed){touches.delete(id);continue;}
                float x=e.getX(n),y=e.getY(n);
                int previous=touches.get(id,-1);
                int key=previous==DPAD||direction.contains(x,y)?DPAD:findButton(x,y,previous);
                touches.put(id,key);
                if(key==DPAD)m|=directionMask(x,y);
                else if(key>=0)m|=1<<key;
                if(n==changed&&(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_POINTER_DOWN)&&key>=0)
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            }
            padMask=m;updateInput();return true;
        }
    }
}
