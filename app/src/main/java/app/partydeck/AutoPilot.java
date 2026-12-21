package app.partydeck;

import android.content.SharedPreferences;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import static app.partydeck.MusicApi.value;
import static app.partydeck.SmartMix.Track;

/** One opt-in per signed-in TV. Catalog reads never occupy the queue worker. */
final class AutoPilot {
    static final int OFF=-1, HISTORY=4;
    static final String[] MODES={"Social","Chill","Party","Surprise Me","History only"};
    private static final String CHECK="Check the queue before restarting AutoPilot.";
    private final ListenHistory history=new ListenHistory();
    final MemoryStore memory=new MemoryStore();
    private final SkipStore skips=new SkipStore();
    private SharedPreferences prefs;
    private String player="", queue="";
    private volatile int mode=OFF;
    private volatile String status="";
    private int offset, revision, selectedSources;
    private long retryAt;
    private boolean loaded, uncertain, dynamicSelected;
    private boolean reviewing;
    private Set<String> standby=Collections.emptySet();
    static final class Plan {
        final List<Track> songs;
        final List<String> anchors;
        final boolean guestWaiting;
        final FreshQueue fresh;
        Plan(List<Track> songs,List<String> anchors,boolean guestWaiting) {
            this(songs,anchors,guestWaiting,null);
        }
        Plan(List<Track> songs,List<String> anchors,boolean guestWaiting,FreshQueue fresh) {
            this.songs=songs;
            this.anchors=anchors;
            this.guestWaiting=guestWaiting;
            this.fresh=fresh;
        }
    }
    private Future<Plan> planning;
    private PilotGate initial;
    private List<Track> pending;
    private PilotGate pendingOrigin;
    private int pendingAt, checks;
    private boolean pendingNext;
    private String previousNext;
    private String ahead="";

    int mode() { return mode; }
    String status() { return status; }
    List<Track> entries() { return history.entries(); }

    synchronized void attach(SharedPreferences store) {
        prefs=store;
        memory.attach(store);
        skips.attach(store);
        player=store.getString("player","");
        queue=store.getString("queue","");
        offset=store.getInt("offset",0);
        uncertain=store.getBoolean("pending",false);
        dynamicSelected=store.getBoolean("dynamicSelected",false);
        selectedSources=store.getInt("sources",0);
        ahead=store.getString("ahead","");
        standby=store.getStringSet("standby",Collections.emptySet());
        int saved=store.getInt("mode",OFF);
        if (!player.isEmpty() && !queue.isEmpty() && saved>=0 && saved<=HISTORY)
            mode=saved;
    }

    // Load on the first regular poll, away from the UI and the sign-in path.
    private void load() {
        if (loaded || prefs==null) return;
        loaded=true;
        try {
            JSONArray rows=new JSONArray(prefs.getString("plays","[]"));
            List<Track> tracks=new ArrayList<>();
            for (int i=0;i<rows.length();i++) {
                JSONArray t=rows.getJSONArray(i);
                tracks.add(new Track(t.getString(0),t.getString(1),t.getString(2),
                        t.getString(3),t.getLong(4)));
            }
            history.restore(tracks,prefs.getString("last",""));
        } catch (org.json.JSONException invalid) {
            status="Stored history could not be read.";
        }
    }

    private void savePlay() {
        if (prefs==null) return;
        JSONArray rows=new JSONArray();
        for (Track t:history.entries())
            rows.put(new JSONArray().put(t.uri).put(t.title).put(t.artist).put(t.source).put(t.lastPlayed));
        prefs.edit().putString("plays",rows.toString()).putString("last",history.lastItemKey()).apply();
    }

    synchronized void forget() {
        pause();
        history.restore(new ArrayList<>(),"");
        memory.clear();
        skips.clear();
        if (prefs!=null) prefs.edit().remove("plays").remove("last").apply();
    }

    synchronized void configure(int next, MusicApi.Snapshot target) {
        pause();
        if (next==OFF || next==HISTORY || !target.gate.bound(player,queue) || target.gate.dynamic)
            standby=Collections.emptySet();
        // Never look for a previous room's unconfirmed write on this player.
        // Leave the marker set so a new start requires acknowledgement.
        if (pending!=null && next!=OFF && !pendingOrigin.bound(target.player,target.queueId))
            pending=null;
        mode=next;
        player=next==OFF?"":target.player;
        queue=next==OFF?"":target.queueId;
        dynamicSelected=next!=OFF && target.gate.dynamic;
        selectedSources=dynamicSelected?target.gate.sources:0;
        status=next==OFF?"":"Checking playback…";
        offset=0;
        retryAt=0;
        if (prefs!=null) prefs.edit().putInt("mode",mode).putString("player",player)
                .putString("queue",queue).putBoolean("dynamicSelected",dynamicSelected)
                .putStringSet("standby",standby).putInt("sources",selectedSources).putInt("offset",0).apply();
    }

    synchronized void acknowledge() {
        uncertain=false;
        pending=null;
        if (prefs!=null) prefs.edit().remove("pending").apply();
    }

    synchronized boolean needsCheck() { return uncertain && pending==null; }

    private boolean planningFresh;

    synchronized boolean review(boolean open) {
        if (open && uncertain) return false;
        reviewing=open;
        if (open) {
            // Poll may already be validating a completed catalog task.
            revision++;
            cancelPlan();
        }
        return true;
    }

    // Capture the worker's guest badges before handing read-only work to the catalog thread.
    synchronized java.util.concurrent.Callable<Plan> prepareFresh(MusicApi api,MusicApi.Snapshot s,
            int selected,boolean explicit,MusicApi.Watch watch) {
        Map<String,Boolean> badges=api.protection.snapshotBadges();
        boolean ambiguous=api.protection.uncertainCopies();
        Set<String> prior=explicit?null:standby;
        List<Track> plays=entries(), avoided=skips.avoided(System.currentTimeMillis()/1000L);
        int progress=explicit?0:offset;
        return ()->{
            if (ambiguous) throw new MusicApi.Problem(0,"Check the queue. A guest request is still unverified.");
            return FreshStart.plan(api,s,selected,progress,plays,avoided,prior,badges,watch);
        };
    }

    void startFresh(MusicApi api,MusicApi.Snapshot shown,Plan plan,int selected,MusicApi.Watch watch)
            throws Exception {
        FreshStart.validate(api,plan.fresh,watch);
        int rev;
        synchronized (this) {
            if (!watch.enabled() || uncertain || (selected>=0 && !reviewing))
                throw new MusicApi.Problem(0,FreshQueue.CHANGED);
            if (prefs!=null && !prefs.edit().putBoolean("pending",true).commit())
                throw new MusicApi.Problem(0,"Could not save the refill marker. Queue unchanged.");
            uncertain=true;
            if (selected>=0) configure(selected,shown);
            rev=revision;
            status="Lining up guests and AutoPilot picks…";
        }
        try {
            List<String> ids=FreshStart.place(api,plan,()->watch.enabled() && current(rev));
            synchronized (this) {
                if (!watch.enabled() || rev!=revision) throw new MusicApi.Problem(0,CHECK);
                standby=plan.fresh.standby;
                offset+=ids.size();
                skips.registerBatch(shown.player,shown.queueId,ids);
                if (prefs!=null) prefs.edit().putInt("offset",offset).putStringSet("standby",standby).apply();
                acknowledge();
                status="Lined up "+ids.size()+" fresh songs after guests";
            }
        } catch (Exception failure) {
            synchronized (this) { status=CHECK; }
            throw failure;
        }
    }

    private synchronized boolean current(int rev) { return rev==revision; }

    // The old background can be hundreds of rows long. Only refill when
    // its first unprotected ID appears in the TV's three-song preview.
    private boolean closeToStandby(MusicApi api,MusicApi.Snapshot s) {
        if (standby.isEmpty() || s.gate.dynamic) return false;
        for (int i=0;i<s.upcoming.length();i++) {
            JSONObject row=s.upcoming.optJSONObject(i);
            if (standby.contains(value(row,"queue_item_id")) && !priority(api,row)) return true;
        }
        return false;
    }

    private void cancelPlan() {
        if (planning!=null) planning.cancel(true);
        planning=null;
    }

    synchronized void pause() {
        revision++;
        history.pause();
        skips.pause();
        cancelPlan();
    }

    synchronized void detach() {
        pause();
        memory.detach();
        skips.detach();
        mode=OFF;
        prefs=null;
    }

    int skippedCount() { return skips.avoided(System.currentTimeMillis()/1000L).size(); }

    void cancelNext() { skips.pause(); }

    synchronized void resetSkips() {
        cancelPlan();
        retryAt=0;
        skips.resetFeedback();
    }

    synchronized boolean selecting(PilotGate gate) {
        return mode>=0 && mode<HISTORY && gate.active && gate.bound(player,queue);
    }

    synchronized void nextSent(MusicApi api, MusicApi.Snapshot shown, MusicApi.Snapshot before) {
        skips.pause();
        if (before==null || !selecting(before.gate) || !shown.gate.sameMix(before.gate)
                || !shown.gate.item.equals(before.gate.item) || !shown.gate.active
                || history.alreadyCounted(player,queue,before.gate.item)) return;
        skips.arm(player,queue,before.gate.item,MixCatalog.observed(before.current),
                (int)before.elapsed,PartyView.durationOf(before.current),
                priority(api,shown.current) || priority(api,before.current),before.sampledAt);
    }

    // Capture plays even with a long or server-managed queue. Keep all
    // catalog work, validation and writes out of the playback observer.
    private void listen(MusicApi api, MusicApi.Snapshot s) {
        long now=System.currentTimeMillis()/1000L;
        if (skips.observe(s.player,s.queueId,s.gate.item,s.gate.active,s.sampledAt,now)) {
            cancelPlan();
            retryAt=0;
        }
        Track t=MixCatalog.observed(s.current);
        if (history.observe(s.player,s.queueId,s.gate.item,t,s.gate.active,
                (int)s.elapsed,PartyView.durationOf(s.current),s.sampledAt,now)) {
            Track heard=history.latest();
            JSONObject tags=s.current.optJSONObject("extra_attributes");
            boolean boosted=(tags!=null && tags.optBoolean("party_boosted"))
                    || Boolean.TRUE.equals(api.protection.badge(s.gate.item));
            memory.record(s.player,s.queueId,s.room,heard,priority(api,s.current),boosted);
            skips.listened(heard);
            savePlay();
        }
    }

    void poll(MusicApi api, MusicApi.Snapshot s, MusicApi.Watch watch, ExecutorService catalog) {
        final int rev;
        final List<Track> batch;
        final List<String> anchors;
        final boolean verifying;
        Plan freshPlan=null;
        synchronized (this) {
            load();
            if (!watch.enabled() || mode==OFF) return;
            if (!s.gate.bound(player,queue)) {
                pause();
                status="Player changed. Select a mode here to switch rooms.";
                return;
            }
            // Selecting a new Endless Mix via + Playlist or a phone hands
            // selection back to Music Assistant until explicitly overridden.
            if (mode!=HISTORY && s.gate.dynamic &&
                    (!dynamicSelected || selectedSources!=s.gate.sources)) configure(HISTORY,s);
            if (!s.gate.dynamic && dynamicSelected) {
                dynamicSelected=false;
                if (prefs!=null) prefs.edit().putBoolean("dynamicSelected",false).apply();
            }
            listen(api,s);
            if (reviewing) return;
            if (mode==HISTORY && pending==null) {
                status=s.gate.dynamic?"Endless Mix is choosing songs":"History only · Queue unchanged";
                return;
            }
            rev=revision;
            if (uncertain) {
                if (pending==null) { status=CHECK; return; }
                verifying=true;
                batch=pending;
                anchors=null;
            } else {
                if (api.protection.uncertainCopies()) {
                    cancelPlan();
                    status="Waiting for an unverified guest request to play.";
                    return;
                }
                boolean fresh=closeToStandby(api,s);
                String waiting=fresh && s.gate.active && FreshQueue.blocked(s.gate).isEmpty() &&
                        s.count<=PilotGate.MAX_QUEUE-PilotGate.BATCH?"":s.gate.waiting();
                if (!fresh && !standby.isEmpty() && s.gate.active && !s.gate.managed
                        && !s.gate.dynamic && s.count-s.index-1>PilotGate.LOW)
                    waiting="Start fresh is active. AutoPilot picks play before standby songs.";
                if (waiting.isEmpty() && s.gate.dynamic) {
                    for (int i=0;i<s.upcoming.length();i++) {
                        JSONObject row=s.upcoming.optJSONObject(i);
                        if (priority(api,row)) { waiting="Guest requests play first"; break; }
                        if (ahead.equals(value(row,"queue_item_id"))) waiting="One AutoPilot song lined up";
                    }
                }
                if (!waiting.isEmpty()) { cancelPlan(); status=waiting; return; }
                if (SystemClock.elapsedRealtime()<retryAt) return;
                if (planning!=null && (fresh!=planningFresh ||
                        !(fresh?FreshQueue.sameGate(initial,s.gate):initial.matches(s.gate)))) cancelPlan();
                if (planning==null) {
                    initial=s.gate;
                    planningFresh=fresh;
                    if (fresh) planning=catalog.submit(prepareFresh(api,s,mode,false,watch));
                    else {
                        List<Track> plays=entries();
                        int selected=mode, progress=offset;
                        List<Track> avoided=skips.avoided(System.currentTimeMillis()/1000L);
                        planning=catalog.submit(()->MixCatalog.refill(api,s,plays,selected,progress,avoided));
                    }
                    status="Finding fresh songs…";
                    return;
                }
                if (!planning.isDone()) return;
                verifying=false;
                try {
                    Plan plan=planning.get();
                    if (plan.guestWaiting) { defer("Guest requests play first"); return; }
                    batch=plan.songs;
                    anchors=plan.anchors;
                    if (plan.fresh!=null) freshPlan=plan;
                }
                catch (Exception failed) {
                    Throwable cause=failed.getCause();
                    if (cause instanceof MixCatalog.RecentPlays)
                        defer("All matches played in the last "+SmartMix.REPEAT_DAYS+" days. Checking again in a minute.");
                    else if (cause instanceof MusicApi.Problem && (fresh || ((MusicApi.Problem)cause).status==0))
                        defer(cause.getMessage());
                    else defer("Library unavailable. Trying again in a minute.");
                    return;
                } finally { planning=null; }
                if (batch.isEmpty()) { defer("No picks after queue, skip and "+SmartMix.REPEAT_DAYS+"-day play checks. Trying again in a minute."); return; }
            }
        }
        try {
            if (freshPlan!=null) {
                startFresh(api,s,freshPlan,OFF,()->watch.enabled() && current(rev));
            } else if (verifying) {
                verify(api,s.gate,batch,rev,watch);
            } else {
                // Re-read the player after the catalog scan. Ensure even a
                // same-size edit to the remaining queue invalidates the plan.
                boolean ready=sameTail(api,s,anchors) && initial.matches(api.liveGate());
                synchronized (this) {
                    if (rev!=revision || !watch.enabled()) return;
                    if (!ready) {
                        status="Queue changed. Checking again…";
                        retryAt=SystemClock.elapsedRealtime()+12000;
                        return;
                    }
                    // A process death or lost HTTP acknowledgement must never
                    // cause a blind resend, including after a cold launch.
                    if (prefs!=null && !prefs.edit().putBoolean("pending",true).commit()) {
                        defer("Could not save the refill marker. No songs added.");
                        return;
                    }
                    uncertain=true;
                    pending=batch;
                    pendingOrigin=s.gate;
                    pendingNext=s.gate.dynamic;
                    pendingAt=pendingNext?s.gate.locked+1:s.count;
                    previousNext=pendingNext && pendingAt<s.count?anchors.get(pendingAt-s.index):"";
                    checks=0;
                    status="Checking the new songs…";
                    if (!watch.enabled()) { acknowledge(); return; }
                }
                api.enqueueTracks(s.queueId,batch,s.gate.dynamic);
                // A simultaneous request can land just before NEXT. Check now
                // while the new pick is still likely to be unbuffered.
                if (s.gate.dynamic && watch.enabled()) verify(api,api.liveGate(),batch,rev,watch);
            }
        } catch (Exception failure) {
            synchronized (this) {
                if (rev!=revision) return;
                if (uncertain) {
                    status=pending==null?CHECK:"Checking whether songs were added…";
                    if (verifying) failedCheck();
                } else defer("Queue unavailable. Trying again in a minute.");
            }
        }
    }

    private void defer(String message) {
        status=message;
        retryAt=SystemClock.elapsedRealtime()+60000;
    }

    private void failedCheck() {
        if (++checks>=4) { pending=null; status=CHECK; }
    }

    private void verify(MusicApi api, PilotGate s, List<Track> batch, int rev,
                        MusicApi.Watch watch) throws Exception {
        if (!s.bound(pendingOrigin.player,pendingOrigin.queue)) return;
        int at=pendingAt;
        String first="";
        List<String> ids=new ArrayList<>();
        int shift=Math.min(64,s.count-at-batch.size());
        if (shift>=0) {
            // A guest arriving during the write can shift the entire batch.
            JSONArray rows=api.items(s.queue,at,shift+batch.size());
            search: for (int j=0;j<=shift;j++) {
              for (int i=0;i<batch.size();i++) {
                JSONObject row=rows.optJSONObject(j+i);
                if (priority(api,row)) continue search;
                Track actual=MixCatalog.observed(row), expected=batch.get(i);
                if (actual==null || !(actual.uri.equals(expected.uri)
                        || SmartMix.key(actual).equals(SmartMix.key(expected)))) {
                    continue search;
                }
              }
              first=value(rows.optJSONObject(j),"queue_item_id");
              for (int i=0;i<batch.size();i++) ids.add(value(rows.optJSONObject(j+i),"queue_item_id"));
              if (pendingNext && !first.isEmpty() && j+1<rows.length() && priority(api,rows.optJSONObject(j+1))) {
                  if (!yieldToGuests(api,s,rows,j,rev,watch)) return;
              }
              break;
            }
        }
        synchronized (this) {
            if (revision!=rev || pending!=batch) return;
            if (first.isEmpty()) { failedCheck(); return; }
            skips.registerBatch(s.player,s.queue,ids);
            if (pendingNext) ahead=first;
            offset+=batch.size();
            if (prefs!=null) prefs.edit().putInt("offset",offset).putString("ahead",ahead).apply();
            acknowledge();
            status=pendingNext?"One AutoPilot song lined up":"Added "+batch.size()+" songs to the queue";
        }
    }

    // Require a contiguous guest group between the unchanged buffer and
    // original successor. Only the newly identified pick may be moved.
    private boolean yieldToGuests(MusicApi api,PilotGate gate,JSONArray rows,int pick,
                                  int rev,MusicApi.Watch watch) throws Exception {
        int guests=gate.count-pendingOrigin.count-1;
        String id=value(rows.optJSONObject(pick),"queue_item_id");
        if (!pendingOrigin.samePlayback(gate) || guests<=pick || guests>64
                || gate.locked+1!=pendingAt || id.equals(previousNext)) return conflict(rev);
        for (int i=0;i<=guests;i++) {
            if (i==pick) continue;
            JSONObject row=rows.optJSONObject(i);
            if (row==null || !priority(api,row) || value(row,"queue_item_id").isEmpty()) return conflict(rev);
        }
        JSONArray fresh=api.items(gate.queue,pendingAt,guests+2);
        for (int i=0;i<=guests;i++) {
            if (!value(rows.optJSONObject(i),"queue_item_id").equals(
                    value(fresh.optJSONObject(i),"queue_item_id"))) return conflict(rev);
        }
        if (!previousNext.equals(value(fresh.optJSONObject(guests+1),"queue_item_id"))
                || !gate.matches(api.liveGate())) return conflict(rev);
        synchronized (this) {
            if (revision!=rev || !watch.enabled() || mode<0 || mode==HISTORY) return false;
        }
        try {
            api.moveItem(gate.queue,id,guests-pick);
            JSONArray result=api.items(gate.queue,pendingAt,guests+1);
            for (int i=0;i<=guests;i++) {
                String expected=i==guests?id:value(rows.optJSONObject(i<pick?i:i+1),"queue_item_id");
                if (!expected.equals(value(result.optJSONObject(i),"queue_item_id"))) return conflict(rev);
            }
            return true;
        } catch (Exception lostReply) {
            // A move may already have happened. Never blindly repeat it.
            return conflict(rev);
        }
    }

    private synchronized boolean conflict(int rev) {
        if (revision==rev) { pending=null; status=CHECK; }
        return false;
    }

    private boolean priority(MusicApi api,JSONObject row) {
        JSONObject extra=row==null?null:row.optJSONObject("extra_attributes");
        return row==null || (extra!=null && (extra.optBoolean("party_guest") || extra.optBoolean("party_boosted")))
                || api.protection.badge(value(row,"queue_item_id"))!=null;
    }

    private boolean sameTail(MusicApi api, MusicApi.Snapshot s,List<String> tailIds) throws Exception {
        int count=Math.min(s.count-s.index,s.gate.dynamic?65:5);
        JSONArray rows=api.items(s.queueId,s.index,count);
        if (rows.length()!=count) return false;
        for (int i=0;i<count;i++) {
            JSONObject row=rows.optJSONObject(i);
            String id=value(row,"queue_item_id");
            if (id.isEmpty() || (i<tailIds.size() && !id.equals(tailIds.get(i)))) return false;
            if (i>0 && s.gate.dynamic && (priority(api,row) || id.equals(ahead))) return false;
        }
        return true;
    }
}
