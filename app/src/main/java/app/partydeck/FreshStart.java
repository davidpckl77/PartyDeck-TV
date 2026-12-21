package app.partydeck;

import app.partydeck.FreshQueue.Row;
import app.partydeck.SmartMix.Track;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static app.partydeck.MusicApi.value;

/** Read-only preview, then an explicit, non-destructive append and ID-based promotion. */
final class FreshStart {
    private static final String CHECK="Check the queue. Some songs may already be lined up.";
    private static final int PAGE=150;

    private static void require(boolean valid) throws MusicApi.Problem {
        if (!valid || Thread.currentThread().isInterrupted()) throw new MusicApi.Problem(0,FreshQueue.CHANGED);
    }

    private static Row row(JSONObject item,Map<String,Boolean> badges) throws MusicApi.Problem {
        require(item!=null);
        String id=value(item,"queue_item_id");
        JSONObject tags=item.optJSONObject("extra_attributes");
        Boolean badge=badges.get(id);
        boolean boost=Boolean.TRUE.equals(badge) || tags!=null && tags.optBoolean("party_boosted");
        boolean guest=badge!=null || tags!=null && tags.optBoolean("party_guest");
        return new Row(id,MixCatalog.observed(item),boost?FreshQueue.BOOST:guest?FreshQueue.REQUEST:FreshQueue.MUSIC);
    }

    private static boolean transientRead(IOException failure) {
        if (failure instanceof MusicApi.Problem) {
            int status=((MusicApi.Problem)failure).status;
            return status==408 || status==502 || status==503 || status==504;
        }
        return failure instanceof SocketTimeoutException || failure instanceof SocketException
                || failure instanceof EOFException;
    }

    // Retry one read-only scan, starting at row zero. Do not combine pages
    // across an outage or retry any queue mutation.
    private static FreshQueue scan(MusicApi api,PilotGate gate,Set<String> prior,Map<String,Boolean> badges,
                                   MusicApi.Watch watch) throws Exception {
        try { return readQueue(api,gate,prior,badges,watch); }
        catch (IOException failure) {
            if (!transientRead(failure) || !watch.enabled()) throw failure;
            Thread.sleep(250);
            require(watch.enabled() && FreshQueue.sameGate(gate,api.liveGate()));
            return readQueue(api,gate,prior,badges,watch);
        }
    }

    private static FreshQueue readQueue(MusicApi api,PilotGate gate,Set<String> prior,Map<String,Boolean> badges,
                           MusicApi.Watch watch) throws Exception {
        String reason=FreshQueue.blocked(gate);
        if (!reason.isEmpty()) throw new MusicApi.Problem(0,reason);
        List<Row> rows=new ArrayList<>();
        for (int offset=0;offset<=gate.count;offset+=PAGE) {
            require(watch.enabled());
            int expect=Math.min(PAGE,gate.count-offset);
            JSONArray page=api.items(gate.queue,offset,Math.min(PAGE,gate.count-offset+1));
            require(page.length()==expect);
            for (int i=0;i<expect;i++) rows.add(row(page.optJSONObject(i),badges));
        }
        require(watch.enabled() && FreshQueue.sameGate(gate,api.liveGate()));
        try { return new FreshQueue(gate,rows,prior); }
        catch(IllegalArgumentException invalid) { throw new MusicApi.Problem(0,invalid.getMessage()); }
    }

    static AutoPilot.Plan plan(MusicApi api,MusicApi.Snapshot s,int mode,int offset,
                               List<Track> plays,List<Track> skips,Set<String> prior,
                               Map<String,Boolean> badges,MusicApi.Watch watch) throws Exception {
        if (s.count>PilotGate.MAX_QUEUE-PilotGate.BATCH)
            throw new MusicApi.Problem(0,"Start fresh needs room for ten songs. Try a shorter queue.");
        FreshQueue q=scan(api,s.gate,prior,badges,watch);
        if (q.standby.isEmpty()) throw new MusicApi.Problem(0,"No background songs to put on standby.");
        // Only count the contiguous lead-in. A group of new guest tags far
        // beyond the first standby song must not defer its own promotion.
        if (prior!=null && !q.nearStandby())
            throw new MusicApi.Problem(0,"Waiting for guests and upcoming picks to play.");
        AutoPilot.Plan plan=MixCatalog.refill(api,s,plays,mode,offset,skips,q);
        if (plan.songs.isEmpty()) throw new MusicApi.Problem(0,"Queue unchanged. No picks left after excluding queued songs, early skips and plays from the last "
                +SmartMix.REPEAT_DAYS+" days.");
        // Check the operation budget before offering confirmation or attempting an append.
        List<Row> sample=new ArrayList<>();
        for (Track t:plan.songs) sample.add(new Row("",t,FreshQueue.MUSIC));
        try { q.arrange(sample,null); }
        catch(IllegalArgumentException tooMany) { throw new MusicApi.Problem(0,tooMany.getMessage()); }
        require(watch.enabled());
        return plan;
    }

    // Never trust the preview across a confirmation, even for a same-length change.
    static void validate(MusicApi api,FreshQueue q,MusicApi.Watch watch) throws Exception {
        require(!api.protection.uncertainCopies() && q.matches(scan(api,q.gate,q.standby,
                api.protection.snapshotBadges(),watch)));
    }

    private static void verifyAt(MusicApi api,String queue,int index,Row expected,
                                 Map<String,Boolean> badges) throws Exception {
        JSONArray one=api.items(queue,index,1);
        require(one.length()==1 && expected.same(row(one.optJSONObject(0),badges)));
    }

    // The caller persists a pending marker before entering. An uncertain response
    // never triggers a second append, an inverse move, or a destructive rollback.
    static List<String> place(MusicApi api,AutoPilot.Plan plan,MusicApi.Watch watch) throws Exception {
        FreshQueue q=plan.fresh;
        Map<String,Boolean> badges=api.protection.snapshotBadges();
        require(watch.enabled());
        String stage="append";
        try {
            api.enqueueTracks(q.gate.queue,plan.songs,false);
            stage="verify append";
            require(watch.enabled());
            PilotGate gate=api.liveGate();
            require(gate.count==q.gate.count+plan.songs.size() && q.gate.sameMix(gate));
            FreshQueue actual=scan(api,gate,q.standby,badges,watch);
            require(q.appended(actual,plan.songs));
            List<Row> added=actual.rows.subList(q.rows.size(),actual.rows.size());
            stage="promote songs";
            List<Row> expected=q.arrange(added,(source,from,destination,to)->{
                require(watch.enabled());
                verifyAt(api,gate.queue,from,source,badges);
                verifyAt(api,gate.queue,to,destination,badges);
                require(FreshQueue.sameGate(gate,api.liveGate()) && watch.enabled());
                api.moveItem(gate.queue,source.id,to-from);
                verifyAt(api,gate.queue,to,source,badges);
            });
            stage="verify order";
            FreshQueue result=scan(api,gate,q.standby,badges,watch);
            require(FreshQueue.identical(expected,result.rows));
            List<String> ids=new ArrayList<>();
            for (Row pick:added) ids.add(pick.id);
            return ids;
        } catch(Exception uncertain) {
            // No response bodies, track details, addresses or authentication data.
            String reason=uncertain instanceof MusicApi.Problem
                    ? "status "+((MusicApi.Problem)uncertain).status : uncertain.getClass().getSimpleName();
            android.util.Log.w("PartyDeck","Start fresh stopped at "+stage+" ("+reason+")");
            throw new MusicApi.Problem(0,CHECK);
        }
    }
}
