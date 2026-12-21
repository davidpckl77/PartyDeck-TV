package app.partydeck;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import static app.partydeck.Board.*;
import static app.partydeck.MusicApi.value;
import static app.partydeck.Visuals.*;

public final class MainActivity extends Activity {
    enum Page { LOGIN, SERVERS, WAIT, PARTY, QR, SETTINGS, TV_TOKEN, ERROR, QUEUE, PLAYLISTS, CONFIRM,
        ARCHIVE, MIX, MIX_CONFIRM, PILOT, HISTORY, PILOT_CONFIRM, MEMORY, RECAP, MEMORY_CONFIRM, FRESH,
        TV_AUDIO, AUDIO_LIMIT, DISPLAY }
    private boolean rackMode, displayFromSettings;
    private int displayChoice;
    private OverlayWatch overlayWatch;
    private boolean overlayVisible;
    private final SpinView spin = new SpinView(this);
    private Page page;
    private Board board;
    private FrameLayout stage;
    private PlaybackBoard playbackBoard;
    private QueueView queueView;
    private InviteView inviteView;
    private final Runnable warmPages=this::preparePages;
    private TextView archiveLabel;
    private PilotView pilotView;
    private Runnable memoryBack;
    private float scale;
    private Session session;
    private MusicApi api;
    private MusicApi.Snapshot data;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService covers = Executors.newFixedThreadPool(2);
    private final ExecutorService qrWorker = Executors.newSingleThreadExecutor();
    // Reading a slow page must not block Play/Pause, guest protection or the next page.
    private final ExecutorService queueReader = Executors.newFixedThreadPool(2);
    private Future<?> qrJob;
    private String boardLink="";
    private Bitmap boardQr;
    private Bitmap rackQr;
    private Bitmap defaultCover;
    private final ExecutorService catalog = Executors.newSingleThreadExecutor();
    private Future<?> preview;
    private final LruCache<String,Bitmap> images = new LruCache<String,Bitmap>(8192) {
        @Override protected int sizeOf(String key, Bitmap value) { return Math.max(1,value.getByteCount()/1024); }
    };
    private boolean resumed, polling, signing, sending;
    private PendingPlayback pendingPlayback;
    // Each press has its own identity, even when the board still shows an
    // earlier snapshot. Only the UI thread advances or clears this state.
    private static final class PendingPlayback {
        final MusicApi.Snapshot shown;
        long deadline;
        int reads;
        PendingPlayback(MusicApi.Snapshot shown) { this.shown=shown; }
        boolean waiting(MusicApi.Snapshot status) {
            return shown.sameTrack(status) && status.available && shown.playing==status.playing;
        }
    }
    private volatile int watchGeneration;
    private int playlistPage;
    private ServerDiscovery discovery;
    private boolean tokenMode;
    private String manualAddress;
    private final Runnable poll = ()->refresh(false);
    private final Choreographer frames = Choreographer.getInstance();
    private final Choreographer.FrameCallback ticker = ignored -> tick();

    private void tick() {
        if (!resumed || !(board instanceof PlaybackBoard)) return;
        long delay=((PlaybackBoard)board).tick();
        // Join the first display frame after the next visible second.
        // No callback is scheduled during the intervening frames.
        if (delay>0) frames.postFrameCallbackDelayed(ticker,delay);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // The same large record sleeve is used on every track. Draw its
        // texture once, away from the UI thread, while connecting.
        covers.execute(()->{
            Bitmap sleeve=Visuals.sleeve(0,true);
            ui.post(()->{
                if (isDestroyed()) return;
                defaultCover=sleeve;
                if (playbackBoard!=null) playbackBoard.defaultCoverReady(sleeve);
            });
        });
        DisplayMetrics size = getResources().getDisplayMetrics();
        scale = Math.min(size.widthPixels/1280f,size.heightPixels/720f);
        FrameLayout root=new FrameLayout(this);
        if(size.widthPixels!=Math.round(1280*scale) || size.heightPixels!=Math.round(720*scale))
            root.setBackgroundColor(INK);
        stage=new FrameLayout(this);
        stage.addView(new Backdrop(this));
        root.addView(stage,new FrameLayout.LayoutParams(Math.round(1280*scale),Math.round(720*scale),Gravity.CENTER));
        setContentView(root);
        android.content.SharedPreferences prefs=getSharedPreferences("display",MODE_PRIVATE);
        displayChoice=prefs.getInt("mode",prefs.getBoolean("finalRack",false)
                ?RackDisplay.COMPACT:RackDisplay.AUTO);
        overlayWatch=new OverlayWatch(this,this::overlayChanged);
        rackMode=compact();
        session = new Session(this);
        api = session.restore();
        if(api==null) login(false,session.address(),"");
        else loading();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed=true;
        if(displayChoice==RackDisplay.AUTO) overlayWatch.start();
        tick();
        if(page==Page.SERVERS && discovery==null) search();
        if(api!=null) {
            SpinSettings.connect(this);
            spin.resume();
            refresh(true);
        }
    }
    @Override protected void onPause() {
        resumed=false;
        overlayWatch.stop();
        if(queueView!=null) queueView.cancel();
        spin.pause();
        stopWatching();
        stopDiscovery();
        ui.removeCallbacks(poll);
        frames.removeFrameCallback(ticker);
        super.onPause();
    }

    private void stopWatching() {
        clearPlayback();
        watchGeneration++;
        MusicApi connection = api;
        if (connection != null) worker.execute(connection::stopWatching);
    }
    @Override protected void onDestroy() {
        overlayWatch.close();
        worker.shutdownNow();
        covers.shutdownNow();
        qrWorker.shutdownNow();
        queueReader.shutdownNow();
        catalog.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private static boolean partyPage(Page p) {
        return p==Page.PARTY || p==Page.QUEUE || p==Page.QR;
    }

    private void forgetInvite() {
        if(qrJob!=null) { qrJob.cancel(true); qrJob=null; }
        if(inviteView!=null) stage.removeView(inviteView);
        inviteView=null;
    }

    private void preparePages() {
        if(isDestroyed() || !partyPage(page) || data==null || !resumed) return;
        if(queueView==null) queueView=new QueueView(this,scale,rackMode,queueReader,ui);
        if(!data.join.isEmpty()) prepareInvite();
    }

    private void prepareInvite() {
        if(inviteView!=null && inviteView.matches(data)) return;
        forgetInvite();
        InviteView target=new InviteView(this,scale,rackMode,data);
        inviteView=target;
        int pixels=target.pixels();
        qrJob=qrWorker.submit(()->{
            Bitmap code=qrBitmap(target.link,pixels);
            if(code!=null) code.prepareToDraw();
            ui.post(()->{
                if(isDestroyed() || inviteView!=target) return;
                qrJob=null;
                if(code!=null) target.ready(code);
                else {
                    forgetInvite();
                    if(board==target) { home(); notice("Unable to display the guest link."); }
                }
            });
        });
    }

    private void show(Page next) {
        if(!partyPage(page) && next!=Page.DISPLAY) rackMode=compact();
        spin.pause();
        frames.removeFrameCallback(ticker);
        ui.removeCallbacks(warmPages);
        if(page==Page.QUEUE && queueView!=null) queueView.cancel();
        if (page==Page.FRESH && next!=Page.FRESH && api!=null) api.pilot.review(false);
        spin.detach();
        archiveLabel=null;
        pilotView=null;
        memoryBack=null;
        if(preview!=null) { preview.cancel(true); preview=null; }
        stopDiscovery();
        // Keep the backdrop attached. Only the three party pages share a lifetime.
        // INVISIBLE removes hidden controls from focus search without a new layout.
        if(partyPage(page)!=partyPage(next)) {
            if(partyPage(next)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        if(partyPage(page) && partyPage(next)) {
            board.setVisibility(View.INVISIBLE);
        } else {
            forgetInvite();
            queueView=null;
            playbackBoard=null;
            stage.removeViews(1,stage.getChildCount()-1);
        }
        page=next;
        if(next==Page.PARTY) {
            if(playbackBoard==null) playbackBoard=rackMode?new RackView(this,scale):new PartyView(this,scale);
            board=playbackBoard;
        } else if(next==Page.QUEUE) {
            if(queueView==null) queueView=new QueueView(this,scale,rackMode,queueReader,ui);
            board=queueView;
        } else if(next==Page.QR) {
            prepareInvite();
            board=inviteView;
        } else {
            board=new Board(this,scale);
            if(next==Page.DISPLAY || (rackMode && (next==Page.PLAYLISTS || next==Page.CONFIRM ||
                    next==Page.SETTINGS || next==Page.ERROR))) RackDisplay.panel(board);
        }
        if(board.getParent()==null) stage.addView(board);
        board.setVisibility(View.VISIBLE);
        if(next==Page.PARTY) playbackBoard.focusHome();
        if(next==Page.QR) inviteView.focusBack();
        // Menus keep the existing poll deadline, even during rapid navigation.
        if (api==null) ui.removeCallbacks(poll);
    }
    void notice(String text) {
        Toast toast=Toast.makeText(this,text,Toast.LENGTH_LONG);
        if(rackMode) toast.setGravity(Gravity.CENTER,0,Math.round(75*scale));
        toast.show();
    }

    private EditText login(boolean token,String address,String message) {
        show(Page.LOGIN);
        Board b=board;
        b.brand("Music Assistant");
        b.glyph("mark",66,185,69,MINT);
        b.title("Party mode",63,277,530,74,59);
        b.title("on your TV",63,346,530,74,59);
        b.copy("Choose your player in the Party plugin. Your guests can scan the TV to add songs from their phones.",66,448,440,153,23,MUTED);
        b.panel(586,99,627,564,26,0xb01b1f2d,0x34ffffff);
        b.title(token?"Connect with a token":"Sign in to Music Assistant",626,125,550,53,32);
        b.text("Use HTTP only on a trusted local network.",627,180,546,29,17,MUTED,false);
        EditText url=b.input("Server IP or URL",627,232,348,
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI,EditorInfo.IME_ACTION_NEXT);
        url.setText(address);
        url.setHint("Local IP address or https://…");
        url.setHintTextColor(MUTED);
        url.setSelectAllOnFocus(true);
        TextView find=b.button("Find servers",990,263,181,55,()->{
            if(signing) return;
            tokenMode=token;
            manualAddress=url.getText().toString();
            search();
        });
        row(url,find);
        EditText user=token ? null : b.input("Music Assistant username",627,332,544,
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,EditorInfo.IME_ACTION_NEXT);
        EditText secret=b.input(token?"Music Assistant access token":"Password",627,token?332:432,544,
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD,EditorInfo.IME_ACTION_DONE);
        if(token) b.copy("Create a token in your Music Assistant profile. Use your phone’s TV keyboard to paste it here.",629,447,532,75,19,MUTED);
        TextView status=b.copy(message,627,529,544,54,16,PEACH);
        Runnable submit=()->{
            if(signing) return;
            String name=token?"":user.getText().toString();
            String pass=secret.getText().toString();
            String server=url.getText().toString();
            InputMethodManager keyboard=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            keyboard.hideSoftInputFromWindow(secret.getWindowToken(),0);
            status.setText("Connecting…");
            signing=true;
            worker.execute(()->{
                try {
                    MusicApi connected=MusicApi.connect(server,name,pass,token);
                    ui.post(()->{
                        signing=false;
                        if(isDestroyed()||board!=b) return;
                        api=connected;
                        secret.getText().clear();
                        if(!session.save(connected)) notice("This TV will keep you signed in for this session only.");
                        loading();
                        refresh(true);
                    });
                } catch(Exception e) {
                    ui.post(()->{
                        signing=false;
                        if(board!=b) return;
                        String reason=e instanceof MusicApi.Problem && ((MusicApi.Problem)e).status==401 ?
                                (token?"Token rejected. Use a Music Assistant access token.":"Check your Music Assistant username and password.") : describe(e);
                        status.setText(reason);
                    });
                }
            });
        };
        TextView sign=b.button("Connect",627,584,201,53,submit);
        TextView mode=b.button(token?"Use username & password":"Use access token",850,584,321,53,()->{
            if(!signing) login(!token,url.getText().toString(),"");
        });
        if(token) column(url,secret,sign);
        else column(url,user,secret,sign);
        row(sign,mode);
        find.setNextFocusDownId((token?secret:user).getId());
        mode.setNextFocusUpId(secret.getId());
        secret.setOnEditorActionListener((v,id,event)->{
            if(id!=EditorInfo.IME_ACTION_DONE) return false;
            sign.requestFocus();
            submit.run();
            return true;
        });
        (address.trim().isEmpty()?find:token?secret:user).requestFocus();
        return url;
    }

    private void stopDiscovery() {
        if(discovery!=null) discovery.stop();
        discovery=null;
    }

    private void manual() {
        login(tokenMode,manualAddress,"").requestFocus();
    }

    private void search() {
        show(Page.SERVERS);
        Board b=board;
        b.brand("Music Assistant");
        b.title("Find servers",65,112,1100,73,49);
        TextView status=b.text("Looking for Music Assistant on this network…",67,190,1145,40,21,MUTED,false);
        TextView enter=b.button("Enter IP or URL",67,603,236,58,this::manual);
        TextView retry=b.button("Search again",326,603,210,58,this::search);
        row(enter,retry);
        enter.requestFocus();
        ArrayList<String> urls=new ArrayList<>();
        ArrayList<String> names=new ArrayList<>();
        final int pageSize=4;
        View[] choices=new View[pageSize];
        TextView[] labels=new TextView[pageSize], addresses=new TextView[pageSize];
        int[] offset={0};
        TextView more=b.button("More servers",997,603,216,58,()->{});
        more.setVisibility(View.GONE);
        row(retry,more);
        for(int i=0;i<pageSize;i++){
            int y=252+79*i, slot=i;
            labels[i]=b.text("",88,y,518,68,22,WHITE,true);
            addresses[i]=b.text("",642,y,536,68,20,MINT,false);
            choices[i]=b.target("Select server",66,y,1147,68,14,()->{
                String chosen=urls.get(offset[0]+slot);
                login(tokenMode,chosen,"");
            });
            choices[i].setVisibility(View.GONE);
        }
        Runnable render=()->{
            int count=Math.min(pageSize,urls.size()-offset[0]);
            for(int i=0;i<pageSize;i++){
                int index=offset[0]+i;
                choices[i].setVisibility(i<count?View.VISIBLE:View.GONE);
                labels[i].setText(i<count?names.get(index):"");
                addresses[i].setText(i<count?urls.get(index):"");
                if(i<count){
                    choices[i].setContentDescription(names.get(index)+" "+urls.get(index));
                    if(i>0) column(choices[i-1],choices[i]);
                }
            }
            if(count>0) {
                column(choices[count-1],enter);
                retry.setNextFocusUpId(choices[count-1].getId());
                more.setNextFocusUpId(choices[count-1].getId());
            }
            more.setVisibility(urls.size()>pageSize?View.VISIBLE:View.GONE);
        };
        more.setOnClickListener(v->{
            offset[0]=offset[0]+pageSize>=urls.size()?0:offset[0]+pageSize;
            render.run();
            choices[0].requestFocus();
        });
        discovery=new ServerDiscovery(this,new ServerDiscovery.Listener(){
            @Override public void found(String name,String origin){
                names.add(name);
                urls.add(origin);
                render.run();
                status.setText("Choose a server you recognize. Check its address before signing in.");
                if(urls.size()==1 && enter.hasFocus()) choices[0].requestFocus();
            }
            @Override public void finished(boolean failed){
                if(!urls.isEmpty()) return;
                status.setText(failed?"Discovery is unavailable. Enter the server IP or URL.":
                        "No servers found. Check the TV network or enter the server IP or URL.");
            }
        });
        discovery.start();
    }

    private void loading() {
        show(Page.WAIT);
        board.glyph("mark",600,248,80,MINT);
        board.center("Connecting to Music Assistant…",160,366,960,75,34,WHITE,true);
    }

    private boolean isLive() {
        return api!=null && (page==Page.PARTY || page==Page.WAIT || page==Page.QR || page==Page.ERROR);
    }

    private void schedule(int delay) {
        ui.removeCallbacks(poll);
        if(resumed && api!=null) ui.postDelayed(poll,delay);
    }

    private void updateParty() {
        ((PlaybackBoard)board).update(data);
        if(queueView==null || (inviteView==null && !data.join.isEmpty())) {
            ui.removeCallbacks(warmPages);
            ui.postDelayed(warmPages,250);
        }
        frames.removeFrameCallback(ticker);
        tick();
    }

    private void clearPlayback() {
        if(pendingPlayback==null) return;
        pendingPlayback=null;
        if(board instanceof PlaybackBoard) ((PlaybackBoard)board).updateStatus();
    }

    private int nextPoll() {
        if(pendingPlayback==null || pendingPlayback.deadline==0) return 4000;
        return (int)Math.max(0,Math.min(4000,pendingPlayback.deadline-SystemClock.elapsedRealtime()));
    }

    private void playbackStatus(MusicApi connection,int generation,PendingPlayback press,MusicApi.Snapshot status) {
        polling=false;
        if(isDestroyed()) return;
        if(api!=connection || generation!=watchGeneration || pendingPlayback!=press) {
            schedule(0);
            return;
        }
        if(press.waiting(status)) {
            // Cap the burst at seven reads, then use the regular guest poll
            // while a slow player starts. Never replay the write.
            if(++press.reads<7 && nextPoll()>0) {
                schedule(Math.min(150*press.reads,nextPoll()));
                return;
            }
        } else {
            pendingPlayback=null;
            if(status!=null && board instanceof PlaybackBoard) {
                data=status;
                updateParty();
            } else if(board instanceof PlaybackBoard) ((PlaybackBoard)board).updateStatus();
        }
        schedule(0);
    }

    private void refresh(boolean renew) {
        if(api==null || !resumed || polling || signing) return;
        if(pendingPlayback!=null && pendingPlayback.deadline==0) return; // Write callback schedules the read.
        MusicApi connection=api;
        final int generation = watchGeneration;
        PendingPlayback pending=pendingPlayback;
        boolean quick=pending!=null && !renew && pending.reads<7 && nextPoll()>0;
        String previousLink=boardLink;
        Bitmap previousCode=boardQr;
        Bitmap previousRack=rackQr;
        int pixels=Math.round(PartyView.INVITE_SIZE*scale);
        int rackPixels=Math.round(RackView.CODE*scale);
        polling=true;
        worker.execute(()->{
            try {
                if(quick) {
                    MusicApi.Snapshot status=connection.transportStatus(pending.shown);
                    ui.post(()->playbackStatus(connection,generation,pending,status));
                    return;
                }
                MusicApi.Snapshot fresh=connection.snapshot(renew, () -> generation == watchGeneration);
                // Prepare a changed invite alongside the snapshot. The board
                // paints it in the same frame, with no encoding on the UI thread.
                Bitmap code=fresh.join.equals(previousLink) ? previousCode : qrBitmap(fresh.join,pixels);
                // Render at integer module sizes for each layout. Do not scale a live invite bitmap.
                Bitmap compact=fresh.join.equals(previousLink) ? previousRack : qrBitmap(fresh.join,rackPixels);
                if (generation==watchGeneration)
                    connection.pilot.poll(connection,fresh,()->generation==watchGeneration,catalog);
                ui.post(()->{
                    polling=false;
                    if(isDestroyed() || connection!=api || generation!=watchGeneration) {
                        if(!isDestroyed()) schedule(0);
                        return;
                    }
                    if(inviteView!=null && !inviteView.matches(fresh)) forgetInvite();
                    boardLink=fresh.join;
                    boardQr=code;
                    rackQr=compact;
                    if(pending!=null && pendingPlayback==pending) {
                        if(!pending.waiting(fresh)) pendingPlayback=null;
                        else if(nextPoll()==0) {
                            pendingPlayback=null;
                            notice("Playback hasn’t changed. Check the player before trying again.");
                        }
                    }
                    if(!isLive()) {
                        // A queue follows the server without stealing focus. Playlist
                        // confirmations keep the target that was originally shown.
                        if(page==Page.QUEUE) {
                            data=fresh;
                            if(resumed) queueView.refresh(connection,fresh);
                        }
                        if(page==Page.TV_AUDIO) {
                            data=fresh;
                            spin.room(fresh.room);
                        }
                        if(page==Page.DISPLAY) data=fresh;
                        if(page==Page.SETTINGS) {
                            data=fresh;
                            String label=connection.archive.enabled()?"Saving requests":"Save requests";
                            setTextIfChanged(archiveLabel,label);
                            describeIfChanged(archiveLabel,label);
                        }
                        if (page==Page.PILOT) {
                            data=fresh;
                            pilotView.refresh(fresh);
                        }
                        if(!fresh.notice.isEmpty()) notice(fresh.notice);
                        schedule(nextPoll());
                        return;
                    }
                    boolean sameInvite=data!=null && fresh.join.equals(data.join)
                            && fresh.requests==data.requests && fresh.boosts==data.boosts;
                    data=fresh;
                    if(page==Page.QR && !fresh.join.isEmpty()) {
                        if(!sameInvite) enlarge();
                        if (!fresh.notice.isEmpty() && resumed && generation == watchGeneration)
                            notice(fresh.notice);
                    } else {
                        if(page!=Page.PARTY) show(Page.PARTY);
                        updateParty();
                    }
                    schedule(nextPoll());
                });
            } catch(Exception e) {
                if(!quick) connection.pilot.pause();
                ui.post(()->{
                    polling=false;
                    if(isDestroyed() || connection!=api || generation!=watchGeneration) {
                        if(!isDestroyed()) schedule(0);
                        return;
                    }
                    if(quick && !(e instanceof MusicApi.Problem && ((MusicApi.Problem)e).status==401)) {
                        // A failed status probe is not a reason to resend or leave the board.
                        pending.reads=7;
                        schedule(0);
                        return;
                    }
                    if(pendingPlayback==pending) clearPlayback();
                    if(e instanceof MusicApi.Problem && ((MusicApi.Problem)e).status==401) {
                        clearPlayback();
                        connection.pilot.detach();
                        session.clear();
                        boardLink="";
                        boardQr=null;
                        rackQr=null;
                        api=null;
                        data=null;
                        login(!connection.loginSession,connection.server,"Session expired. Please sign in again.");
                    } else if (!isLive()) {
                        if(page==Page.QUEUE) queueView.offline(describe(e));
                        schedule(10000);
                    } else {
                        data=null;
                        if(page!=Page.ERROR) problem(describe(e));
                        schedule(10000);
                    }
                });
            }
        });
    }

    String describe(Exception e) {
        if(e instanceof MusicApi.Problem) return e.getMessage();
        if(e instanceof javax.net.ssl.SSLException) return "Check the HTTPS address and certificate.";
        if(e instanceof java.io.IOException) return "Can’t reach Music Assistant. Check the server address and TV network.";
        return "Couldn’t read the server response. Check your Music Assistant version and address.";
    }

    private void problem(String reason) {
        show(Page.ERROR);
        if(rackMode) {
            board.title("Waiting for the party",126,311,1010,56,38);
            board.copy(reason,128,385,1000,75,21,WHITE);
            TextView retry=board.button("Try again",128,495,205,52,()->{loading();refresh(true);});
            TextView options=board.button("Settings",352,495,186,52,this::settings);
            row(retry,options);
            retry.requestFocus();
            return;
        }
        board.brand("Music Assistant");
        board.title("Waiting for the party",65,205,1140,85,53);
        board.copy(reason,67,315,976,95,25,WHITE);
        board.copy("Retrying automatically  ·  "+api.server,67,436,1100,48,20,MUTED);
        TextView retry=board.button("Try again",67,516,205,56,()->{loading();refresh(true);});
        TextView options=board.button("Settings",292,516,186,56,this::settings);
        row(retry,options);
        retry.requestFocus();
    }

    void home() {
        if(data==null) loading();
        else {
            show(Page.PARTY);
            updateParty();
        }
        refresh(true);
    }

    void display() {
        displayFromSettings=page==Page.SETTINGS;
        show(Page.DISPLAY);
        RackDisplay.choose(this,board,displayChoice);
    }

    private boolean compact() {
        return displayChoice==RackDisplay.COMPACT || (displayChoice==RackDisplay.AUTO && overlayVisible);
    }

    private void overlayChanged(boolean active) {
        overlayVisible=active;
        if(!resumed || displayChoice!=RackDisplay.AUTO || rackMode==compact()) return;
        // Menus and in-progress edits stay intact. Apply the new size on return.
        if(!partyPage(page) || data==null) return;
        QueueView.Position saved=page==Page.QUEUE?queueView.position(data):null;
        boolean onInvite=board instanceof RackView && ((RackView)board).inviteFocused();
        rackMode=compact();
        if(queueView!=null) queueView.cancel();
        queueView=null;
        playbackBoard=null;
        forgetInvite();
        stage.removeViews(1,stage.getChildCount()-1);
        show(page);
        if(page==Page.PARTY) {
            updateParty();
            if(onInvite && !rackMode) ((PartyView)board).focusInvite();
        } else if(page==Page.QUEUE) queueView.restore(api,data,saved);
    }

    void setDisplay(int mode) {
        displayChoice=mode;
        getSharedPreferences("display",MODE_PRIVATE).edit().putInt("mode",mode).remove("finalRack").apply();
        if(mode==RackDisplay.AUTO) overlayWatch.start();
        else {
            overlayWatch.stop();
            overlayVisible=false;
        }
        rackMode=compact();
        home();
    }

    void settings() {
        show(Page.SETTINGS);
        if(rackMode) {
            board.title("Settings",118,300,255,52,32);
            board.text(api.server,385,308,770,34,18,MUTED,false);
            board.text("Guest request protection is always on",120,350,990,33,18,MINT,true);
        } else {
            board.brand("Settings");
            board.title("Music Assistant",64,108,1100,76,52);
            board.text(api.server,67,189,1120,44,23,MINT,false);
            board.text("Guest request protection is always on",67,264,1130,45,25,MINT,true);
            board.copy("While PartyDeck is open, boosts come first, then requests in the order they arrived. Music already buffered plays through. Use one PartyDeck TV per player.",
                    67,318,1100,86,21,WHITE);
        }
        int x=rackMode?119:67, y=rackMode?395:422, bottom=rackMode?508:564;
        int h=rackMode?48:54, gap=rackMode?12:20;
        TextView mix=board.button("Smart Mix",x,y,153,h,()->previewMix(new ArrayList<>()));
        int start=x+153+gap;
        TextView archive=board.button(api.archive.enabled()?"Saving requests":"Save requests",start,y,208,h,this::archiveOptions);
        archiveLabel=archive;
        start+=208+gap;
        TextView pilot=board.button("AutoPilot",start,y,151,h,this::pilotOptions);
        start+=151+gap;
        TextView memory=board.button("Party memory",start,y,189,h,()->memories(0));
        start+=189+gap;
        TextView audio=board.button("TV audio",start,y,141,h,this::tvAudio);
        start+=141+gap;
        TextView display=board.button("Display",start,y,(rackMode?1161:1212)-start,h,this::display);
        row(mix,archive,pilot,memory,audio,display);
        board.text(pilotLabel(),x,y+h+1,1040,42,18,MUTED,false);
        board.panel(x,y+h+45,rackMode?1042:1145,1,0,0x36ffffff,0);
        TextView back=board.button("Back to party",x,bottom,220,h,this::home);
        display.setNextFocusDownId(back.getId());
        pilot.setNextFocusDownId(back.getId());
        memory.setNextFocusDownId(back.getId());
        audio.setNextFocusDownId(back.getId());
        boolean offer=api.loginSession && android.os.Build.VERSION.SDK_INT >= 23;
        TextView off=board.button("Sign out",x+(offer?511:238),bottom,168,h,this::signOut);
        if(offer) {
            TextView token=board.button("Use 365-day token",x+238,bottom,255,h,this::tokenOptions);
            row(back,token,off);
            token.setNextFocusUpId(archive.getId());
        }
        else row(back,off);
        column(mix,back);
        off.setNextFocusUpId(archive.getId());
        archive.setNextFocusDownId(back.getId());
        if(!api.tvExpiry.isEmpty())
            board.text("TV token expires "+api.tvExpiry+" UTC",x+423,bottom,607,h,20,MINT,true);
        back.requestFocus();
    }

    void tvAudio() {
        show(Page.TV_AUDIO);
        spin.attach(board,data==null?"":data.room);
    }

    void audioLimit() {
        show(Page.AUDIO_LIMIT);
        spin.confirmLimit(board);
    }

    private void archiveOptions() {
        show(Page.ARCHIVE);
        Board b=board;
        MusicApi connection=api;
        boolean active=connection.archive.enabled();
        b.brand("Settings");
        b.title(RequestArchive.NAME,64,150,1120,75,48);
        b.text(active?"Saving new guest requests":"Save guest requests for later?",67,245,1120,57,29,MINT,true);
        b.copy(active?"Stopping leaves the saved playlist in Music Assistant and keeps request protection on.":
                "While PartyDeck is open, save new guest picks once to this account’s Music Assistant playlist. It will be created if missing and shared with household members. This requires library write access.",
                67,325,1070,130,23,WHITE);
        TextView status=b.text("",67,466,1130,49,20,PEACH,false);
        TextView cancel=b.button("Cancel",67,550,175,55,()->{if(!sending) settings();});
        TextView confirm=b.button(active?"Stop saving":"Start saving",262,550,225,55,()->{
            if(sending || api!=connection) return;
            if(active) connection.archive.cancel();
            sending=true;
            int generation=watchGeneration;
            status.setText("Checking playlist…");
            worker.execute(()->{
                String error="";
                try {
                    if(active) connection.archive.disable();
                    else connection.archive.enable(connection,()->generation==watchGeneration);
                } catch(Exception failure) {
                    error=failure instanceof MusicApi.Problem && ((MusicApi.Problem)failure).status==403
                            ? RequestArchive.DENIED : describe(failure);
                }
                String message=error;
                ui.post(()->{
                    sending=false;
                    if(isDestroyed() || api!=connection || board!=b) return;
                    if(message.isEmpty()) { settings(); schedule(0); }
                    else { status.setText(message); cancel.requestFocus(); }
                });
            });
        });
        row(cancel,confirm);
        cancel.requestFocus();
    }

    boolean pilotNeedsReview() {
        return api.pilot.mode()>=0 && api.pilot.mode()<AutoPilot.HISTORY && api.pilot.needsCheck();
    }

    String pilotLabel() {
        int mode=api.pilot.mode();
        if (mode==AutoPilot.OFF) return "";
        if (mode==AutoPilot.HISTORY) return data!=null && data.gate.dynamic?"Endless Mix":"History only";
        if (pilotNeedsReview()) return "AutoPilot · Check queue";
        return "AutoPilot · "+AutoPilot.MODES[mode];
    }

    private void pilotOptions() {
        if (data==null) { notice("Connect a party player first."); return; }
        show(Page.PILOT);
        pilotView=new PilotView(board,api.pilot,data,this::changePilot,this::freshPreview,()->listens(0),this::settings);
    }

    private void freshPreview(int selected) {
        MusicApi connection=api;
        MusicApi.Snapshot shown=data;
        if (!connection.pilot.review(true)) {
            notice("Check the last AutoPilot refill before starting fresh.");
            return;
        }
        show(Page.FRESH);
        Board b=board;
        int generation=watchGeneration;
        b.brand("AutoPilot");
        b.title("Start fresh with AutoPilot?",64,115,1148,76,48);
        b.text(AutoPilot.MODES[selected]+"   /   "+shown.room,67,197,1136,47,26,MINT,true);
        TextView status=b.copy("Checking the whole queue for boosts and requests…",67,296,1116,144,24,WHITE);
        TextView cancel=b.button("Cancel",67,573,181,54,()->{ if (!sending) pilotOptions(); });
        cancel.requestFocus();
        worker.execute(()->{
            java.util.concurrent.Callable<AutoPilot.Plan> read=connection.pilot.prepareFresh(
                    connection,shown,selected,true,()->generation==watchGeneration);
            ui.post(()->{
                if (isDestroyed() || board!=b || connection!=api) return;
                preview=catalog.submit(()->{
                    try {
                        AutoPilot.Plan plan=read.call();
                        ui.post(()->{
                            if (isDestroyed() || board!=b || connection!=api) return;
                            status.setText("");
                            FreshQueue q=plan.fresh;
                            String[] counts={MemoryView.count(q.boosts,"boost"),MemoryView.count(q.requests,"request"),
                                    MemoryView.count(plan.songs.size(),"fresh song"),q.standby.size()+" on standby"};
                            for (int i=0;i<4;i++) {
                                int x=67+i*291;
                                b.panel(x,272,272,80,16,0x1cffffff,0x23ffffff);
                                b.center(counts[i],x+8,276,256,72,23,i==0?PEACH:i==3?MUTED:MINT,true);
                            }
                            b.copy("The current song and buffered audio stay in place. Boosts go first, then requests and fresh picks. Your old songs stay in the queue. Choose History only to stop refills.",
                                    67,386,1114,119,22,WHITE);
                            TextView result=b.text("",67,509,1140,48,20,PEACH,false);
                            TextView start=b.button("Start fresh",268,573,210,54,
                                    ()->confirmFresh(connection,shown,plan,selected,b,result,cancel,generation));
                            row(cancel,start);
                        });
                    } catch (Exception error) {
                        ui.post(()->{if (board==b && !isDestroyed()) status.setText(describe(error));});
                    }
                });
            });
        });
    }

    private void confirmFresh(MusicApi connection,MusicApi.Snapshot shown,AutoPilot.Plan plan,int selected,
                              Board b,TextView result,TextView cancel,int generation) {
        if (sending || board!=b) return;
        if (generation!=watchGeneration) { result.setText("Reopen Start fresh to check the queue again."); return; }
        sending=true;
        result.setText("Checking the queue and lining up songs…");
        worker.execute(()->{
            String message="";
            try { connection.pilot.startFresh(connection,shown,plan,selected,()->generation==watchGeneration); }
            catch (Exception e) { message=describe(e); }
            String error=message;
            ui.post(()->{
                sending=false;
                if (isDestroyed() || board!=b || connection!=api) return;
                if (error.isEmpty()) { home(); schedule(0); }
                else { result.setText(error); cancel.requestFocus(); }
            });
        });
    }

    private void changePilot(int mode) {
        if (mode!=AutoPilot.OFF && (data==null || data.gate.queue.isEmpty())) {
            notice("Check the party player first.");
            return;
        }
        if (mode>=0 && mode<AutoPilot.HISTORY && api.pilot.needsCheck()) {
            show(Page.PILOT_CONFIRM);
            board.brand("AutoPilot");
            board.title("Check the queue first",64,166,1100,80,48);
            board.copy("The last refill could not be confirmed. Check the queue before starting again. PartyDeck will make a fresh selection and skip queued songs.",
                    67,290,1060,150,25,WHITE);
            TextView cancel=board.button("Cancel",67,530,177,54,this::pilotOptions);
            TextView confirm=board.button("Start again",264,530,210,54,()->{
                api.pilot.acknowledge();
                changePilot(mode);
            });
            row(cancel,confirm);
            cancel.requestFocus();
            return;
        }
        api.pilot.configure(mode,data);
        home();
    }

    private void listens(int at) {
        show(Page.HISTORY);
        PilotView.history(board,api.pilot.entries(),at,this::pilotOptions,
                ()->listens(at-6),()->listens(at+6),()->{
            show(Page.PILOT_CONFIRM);
            board.brand("AutoPilot");
            board.title("Clear listening history?",64,166,1100,80,48);
            board.copy("This clears plays, party recaps and learned skips on this TV. Your Music Assistant history and saved playlists stay unchanged.",
                    67,290,1060,150,25,WHITE);
            TextView cancel=board.button("Cancel",67,530,177,54,()->listens(at));
            TextView confirm=board.button("Clear history",264,530,220,54,()->{
                api.pilot.forget();
                listens(0);
            });
            row(cancel,confirm);
            cancel.requestFocus();
        });
    }

    private void memories(int at) {
        show(Page.MEMORY);
        List<PartyMemory.Party> parties=api.pilot.memory.parties();
        int index=at>=parties.size()?0:at;
        memoryBack=this::settings;
        Runnable here=()->memories(index);
        MemoryView.list(board,parties,index,api.pilot.skippedCount(),api.pilot.mode()==AutoPilot.OFF,
                party->recap(party,index,0,""),memoryBack,()->memories(index-MemoryView.PARTIES),
                ()->memories(index+MemoryView.PARTIES),()->memoryConfirm("Reset skips",
                        "AutoPilot will forget early skips. Your listening history and party recaps stay on this TV.",
                        here,status->{ api.pilot.resetSkips(); here.run(); }),this::pilotOptions);
    }

    private void recap(PartyMemory.Party party,int index,int at,String result) {
        show(Page.RECAP);
        memoryBack=()->memories(index);
        Runnable here=()->recap(party,index,at,"");
        MemoryView.detail(board,party,at,result,memoryBack,
                ()->recap(party,index,at-MemoryView.TRACKS,""),()->recap(party,index,at+MemoryView.TRACKS,""),
                ()->confirmSave(party,index,at,here),
                ()->memoryConfirm("End party","Music keeps playing. This recap closes and the next counted play starts a new one.",
                        here,status->{ api.pilot.memory.end(party.id); memories(0); }),
                ()->memoryConfirm("Forget party","Remove the recap from "+MemoryView.stamp(party)+
                        " on this TV. Listening history, learned skips and saved playlists stay unchanged.",
                        here,status->{ api.pilot.memory.forget(party.id); memories(index); }));
    }

    private interface MemoryAction { void run(TextView status); }

    private void memoryConfirm(String action,String message,Runnable cancel,MemoryAction proceed) {
        show(Page.MEMORY_CONFIRM);
        memoryBack=cancel;
        board.brand("Party memory");
        board.title(action+"?",64,144,1120,76,48);
        board.copy(message,67,263,1070,155,25,WHITE);
        TextView status=board.copy("",67,427,1130,88,21,PEACH);
        TextView back=board.button("Cancel",67,542,177,54,()->{ if(!sending) cancel.run(); });
        TextView confirm=board.button(action,264,542,224,54,()->{ if(!sending) proceed.run(status); });
        row(back,confirm);
        back.requestFocus();
    }

    private void confirmSave(PartyMemory.Party party,int index,int at,Runnable here) {
        int count=PartyExport.songs(party).size();
        if (count==0) { notice("No playable track links in this recap."); return; }
        String name=PartyExport.name(party);
        String message="Save "+MemoryView.count(count,"unique song")+" from this recap to “"+name+
                "” in Music Assistant. Only missing songs with usable links will be added. Playback stays the same.";
        memoryConfirm("Save playlist",message,here,status->{
            sending=true;
            MusicApi connection=api;
            Board shown=board;
            int generation=watchGeneration;
            status.setText("Checking the playlist in Music Assistant…");
            catalog.execute(()->{
                String error="";
                try { PartyExport.save(connection,party,()->generation==watchGeneration); }
                catch(Exception e) { error=describe(e); }
                String failure=error;
                ui.post(()->{
                    sending=false;
                    if(isDestroyed() || connection!=api || shown!=board) return;
                    if(failure.isEmpty()) recap(party,index,at,"Saved to "+name+"   /   Open + Playlist to play it again.");
                    else status.setText(failure);
                });
            });
        });
    }

    private void previewMix(List<SmartMix.Track> skip) {
        if(data==null) { notice("Connect a party player first."); return; }
        show(Page.MIX);
        Board b=board;
        MusicApi connection=api;
        MusicApi.Snapshot shown=data;
        b.brand("Smart Mix");
        b.title("Rediscover",64,164,1120,76,50);
        TextView status=b.copy("Looking for older favorites and checking your queue for repeats…",
                67,272,1086,158,25,WHITE);
        b.button("Back",67,521,165,54,this::settings).requestFocus();
        // Library reads may take several seconds. Keep the party worker free.
        preview=catalog.submit(()->{
            try {
                List<SmartMix.Track> prior=session.mixHistory();
                prior.addAll(skip);
                List<SmartMix.Track> songs=MixCatalog.preview(connection,shown.queueId,shown.count,prior,
                        connection.pilot.entries(),System.nanoTime());
                ui.post(()->{
                    if(!isDestroyed() && api==connection && board==b) mixPage(shown,songs,0);
                });
            } catch(Exception error) {
                ui.post(()->{if(board==b && !isDestroyed()) status.setText(describe(error));});
            }
        });
    }

    private void mixPage(MusicApi.Snapshot shown,List<SmartMix.Track> songs,int at) {
        show(Page.MIX);
        MixPreview.draw(board,songs,at,this::settings,()->previewMix(songs),()->{
            show(Page.MIX_CONFIRM);
            board.brand("Smart Mix");
            board.title("Add "+songs.size()+" songs?",65,174,1100,80,49);
            board.copy("Append these songs to the end of the queue on "+shown.room+
                    ". Guest requests keep their priority.",67,295,1070,129,26,WHITE);
            TextView status=board.text("",67,440,1130,55,20,PEACH,false);
            TextView cancel=board.button("Cancel",67,541,178,54,()->{if(!sending) mixPage(shown,songs,at);});
            TextView add=board.button("Add songs",264,541,208,54,()->{
                if(sending) return;
                sending=true;
                MusicApi connection=api;
                int generation=watchGeneration;
                status.setText("Sending mix…");
                worker.execute(()->{
                    String error="";
                    try { connection.appendMix(shown,songs,()->generation==watchGeneration); }
                    catch(Exception failure) { error=describe(failure); }
                    String message=error;
                    ui.post(()->{
                        sending=false;
                        if(isDestroyed() || api!=connection) return;
                        if(message.isEmpty()) session.rememberMix(songs);
                        notice(message.isEmpty()?"Smart Mix sent to the end of the queue.":message);
                        home();
                    });
                });
            });
            row(cancel,add);
            cancel.requestFocus();
        },()->mixPage(shown,songs,at-6),()->mixPage(shown,songs,at+6));
    }

    private void tokenOptions() {
        show(Page.TV_TOKEN);
        Board b=board;
        MusicApi current=api;
        b.brand("Settings");
        b.title("Use a 365-day token?",65,146,1130,82,50);
        TextView who=b.text("Checking the TV account…",67,251,1130,60,29,MINT,true);
        b.copy("Music Assistant will issue a token for this account with its existing permissions. PartyDeck will store it encrypted on this TV. Signing out revokes it.",67,340,1056,113,24,WHITE);
        TextView status=b.text("",67,461,1140,55,20,PEACH,false);
        TextView cancel=b.button("Cancel",67,551,177,56,()->{if(!signing) settings();});
        cancel.requestFocus();
        worker.execute(()->{
            try {
                JSONObject profile=current.account();
                MusicApi saved=session.checkedSession();
                boolean ready=saved!=null && saved.loginSession && current.token.equals(saved.token)
                        && !"guest".equals(value(profile,"role"));
                ui.post(()->{
                    if(isDestroyed() || board!=b || api!=current) return;
                    who.setText(value(profile,"username")+"  ·  "+current.server);
                    if(!ready) { status.setText("A saved sign-in with a non-guest account is required."); return; }
                    TextView create=b.button("Create token",262,551,214,56,
                            ()->switchToken(current,profile,status));
                    row(cancel,create);
                });
            } catch(Exception e) {
                ui.post(()->{if(board==b) who.setText("Unable to check the TV account.");});
            }
        });
    }

    private void switchToken(MusicApi current,JSONObject profile,TextView status) {
        if(signing || current!=api || page!=Page.TV_TOKEN) return;
        signing=true;
        status.setText("Verifying and saving the TV token…");
        worker.execute(()->{
            try {
                MusicApi next=current.issueTvToken(profile);
                if(!session.replace(current,next)) {
                    next.discardToken();
                    throw new java.io.IOException();
                }
                ui.post(()->{
                    signing=false;
                    if(isDestroyed() || api!=current) return;
                    clearPlayback();
                    api=next;
                    settings();
                    schedule(0);
                });
                try { current.logout(); }
                catch(Exception ignored) {
                    ui.post(()->notice("TV token saved. Check the previous session in Music Assistant."));
                }
            } catch(Exception failure) {
                ui.post(()->{
                    signing=false;
                    if(isDestroyed() || api!=current) return;
                    settings();
                    notice("Could not switch. Check your Music Assistant tokens before trying again.");
                    schedule(0);
                });
            }
        });
    }

    private void signOut() {
        stopWatching();
        MusicApi previous=api;
        previous.pilot.detach();
        api=null;
        data=null;
        session.clear();
        images.evictAll();
        boardLink="";
        boardQr=null;
        rackQr=null;
        login(false,previous.server,"");
        worker.execute(()->{
            try { previous.logout(); }
            catch(Exception ignored) {
                ui.post(()->notice("Signed out locally. Revoke the TV session in your Music Assistant profile."));
            }
        });
    }

    private static Bitmap qrBitmap(String link,int pixels) {
        if(link.isEmpty()) return null;
        try {
            Bitmap code=Visuals.qr(link,pixels);
            return code.getWidth()<=pixels?code:null;
        }
        catch(Exception e) { return null; }
    }

    Bitmap inviteFor(String link) {
        return link.equals(boardLink) ? (rackMode?rackQr:boardQr) : null;
    }

    void enlarge() {
        if(data.join.isEmpty()) {
            // A toast can outlive a fast refresh and cover the newly issued code.
            setTextIfChanged(playbackBoard.zoom,"Checking…");
            refresh(true);
            return;
        }
        show(Page.QR);
    }

    void artwork(ImageView view,JSONObject item,boolean large) {
        String id=value(item==null?null:item.optJSONObject("image"),"proxy_id");
        int seed=large?0:value(item,"name").hashCode() & 3;
        String fallback=large?"sleeve":"sleeve."+seed;
        String key=id.isEmpty()?fallback:(large?"big.":"small.")+id;
        if(key.equals(view.getTag())) return;
        view.setTag(key);
        Bitmap cached=images.get(key);
        if(cached!=null) { view.setImageBitmap(cached); return; }
        Bitmap sleeve=large?defaultCover:images.get(fallback);
        if(!large && sleeve==null) {
            sleeve=Visuals.sleeve(seed,false);
            images.put(fallback,sleeve);
        }
        if (sleeve==null) view.setImageDrawable(null);
        else view.setImageBitmap(sleeve);
        if(id.isEmpty()) return;
        MusicApi connection=api;
        String tag=key;
        covers.execute(()->{
            try {
                Bitmap image=connection.artwork(id,large?512:160);
                if(image==null) return;
                ui.post(()->{
                    if(connection==api && !isDestroyed()) {
                        images.put(tag,image);
                        if(tag.equals(view.getTag())) view.setImageBitmap(image);
                    }
                });
            } catch(Exception ignored) { /* Leave the original record sleeve visible. */ }
        });
    }

    void control(String action) { send(action,null); }

    boolean awaitingPlayback(MusicApi.Snapshot shown) {
        return pendingPlayback!=null && pendingPlayback.waiting(shown);
    }

    private void send(String action,String uri) {
        if(data==null || api==null || sending) return;
        if(!data.available) { notice("The Party player is offline."); return; }
        if(data.count==0 && uri==null) { notice("Add a playlist or request a song first."); return; }
        MusicApi.Snapshot shown=data;
        MusicApi connection=api;
        int generation=watchGeneration;
        boolean toggle="play_pause".equals(action) || "play".equals(action) || "pause".equals(action);
        if(toggle && (pendingPlayback!=null || ("play".equals(action) && shown.playing)
                || ("pause".equals(action) && !shown.playing))) return;
        PendingPlayback press=toggle ? new PendingPlayback(shown) : null;
        if(press!=null) {
            pendingPlayback=press;
            if(board instanceof PlaybackBoard) ((PlaybackBoard)board).updateStatus();
            ui.removeCallbacks(poll);
        } else clearPlayback();
        sending=true;
        worker.execute(()->{
            String failure=null;
            try { connection.command(shown,action,uri,()->generation==watchGeneration); }
            catch(Exception e) { failure=describe(e); }
            String error=failure;
            ui.post(()->{
                sending=false;
                if(isDestroyed() || api!=connection || generation!=watchGeneration) return;
                if(error!=null) {
                    clearPlayback();
                    notice(error);
                }
                else if(press!=null) press.deadline=SystemClock.elapsedRealtime()+12000;
                else if(uri!=null) notice("Playlist sent to Music Assistant.");
                if(page==Page.CONFIRM) home();
                else schedule(pendingPlayback==null?300:120);
            });
        });
    }

    static final int PAGE_SIZE=6;

    void openQueue() {
        if(page!=Page.PARTY || data==null || api==null) return;
        show(Page.QUEUE);
        queueView.open(api,data);
    }

    void playlists(int offset) {
        playlistPage=offset;
        show(Page.PLAYLISTS);
        Board b=board;
        MusicApi current=api;
        PlaylistView.show(this,b,current,rackMode,offset,worker,ui,
                ()->!isDestroyed() && board==b && api==current);
    }

    void confirm(String title,String uri,boolean dynamic) {
        show(Page.CONFIRM);
        if(!rackMode) board.brand("Playlists");
        int x=rackMode?125:67;
        board.title("Add to the party queue?",rackMode?x:65,rackMode?300:175,rackMode?1020:1130,rackMode?55:80,rackMode?34:49);
        board.text(title,x,rackMode?356:282,rackMode?1020:1130,rackMode?44:66,rackMode?24:32,MINT,true);
        board.copy(dynamic || data.gate.dynamic
                        ? "Music Assistant will mix this source into the queue on "+data.room
                            +". It may rebuild the upcoming songs. Check for guest requests first."
                        : "This adds the playlist to the end of the queue on "+data.room+". The current song and guests’ requests stay in place.",
                x,rackMode?407:369,rackMode?1015:1046,rackMode?88:119,rackMode?19:24,MUTED);
        TextView yes=board.button("Add playlist",x,rackMode?505:525,216,56,()->send("play_media",uri));
        TextView no=board.button("Cancel",x+235,rackMode?505:525,168,56,()->{ if(!sending) playlists(playlistPage); });
        row(yes,no);
        (dynamic || data.gate.dynamic?no:yes).requestFocus();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if(page==Page.PARTY || page==Page.QR) {
            String action=null;
            switch(event.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_MEDIA_REWIND: action="previous"; break;
                case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: action="next"; break;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: action="play_pause"; break;
                case KeyEvent.KEYCODE_MEDIA_PLAY: action="play"; break;
                case KeyEvent.KEYCODE_MEDIA_PAUSE: action="pause"; break;
            }
            if(action!=null) {
                if(event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0) control(action);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if(board instanceof RackView && ((RackView)board).hideTray()) return;
        switch(page) {
            case DISPLAY: if(displayFromSettings) settings(); else home(); break;
            case TV_AUDIO: settings(); break;
            case AUDIO_LIMIT: tvAudio(); break;
            case SERVERS: manual(); break;
            case SETTINGS: case QR: case QUEUE: case PLAYLISTS: home(); break;
            case TV_TOKEN: if(!signing) settings(); break;
            case PILOT: settings(); break;
            case HISTORY: case PILOT_CONFIRM: pilotOptions(); break;
            case FRESH: if (!sending) pilotOptions(); break;
            case MEMORY: case RECAP: case MEMORY_CONFIRM: if(!sending) memoryBack.run(); break;
            case MIX: case MIX_CONFIRM: case ARCHIVE: if(!sending) settings(); break;
            case CONFIRM: if(!sending) playlists(playlistPage); break;
            default: super.onBackPressed();
        }
    }
}
