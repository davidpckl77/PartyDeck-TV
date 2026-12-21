package app.partydeck;

import android.content.SharedPreferences;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static app.partydeck.MusicApi.value;

/** Opt-in archive for accepted phone requests. Serialized on the queue worker. */
final class RequestArchive {
    static final String NAME = "PartyDeck Requests";
    static final String PREF = "requestPlaylist";
    static final String DENIED = "This TV account needs library write access to save requests.";
    private static final String CHECK = "Check PartyDeck Requests. Some saves could not be verified.";
    private final RequestObserver observer = new RequestObserver();
    private final List<SmartMix.Track> unsent = new ArrayList<>();
    private final Map<SmartMix.Track,Integer> pending = new LinkedHashMap<>();
    private long retryAt;
    private SharedPreferences prefs;
    private volatile String playlist = "";

    void restore(SharedPreferences store) {
        prefs = store;
        playlist = store.getString(PREF, "");
    }
    boolean enabled() { return !playlist.isEmpty(); }
    void pause() { observer.pause(); }

    // Invalidate immediately on the UI thread, even while the serial worker
    // is reading the playlist. No new write should start after opt-out.
    void cancel() { playlist = ""; }

    void disable() {
        cancel();
        if (prefs != null) prefs.edit().remove(PREF).apply();
        pause();
        pending.clear();
        unsent.clear();
        retryAt=0;
    }

    // Never choose an external playlist just because it has the same display name.
    private static String ownedId(JSONObject row, String uid, String name) throws Exception {
        JSONArray sources = row.optJSONArray("provider_mappings");
        String id = value(row,"item_id");
        if (!id.isEmpty() && name.equals(value(row,"name")) && !uid.isEmpty()
                && uid.equals(value(row.optJSONObject("access"), "owner"))
                && !row.optBoolean("is_dynamic") && row.optBoolean("is_editable",true)
                && sources != null && sources.length() == 1
                && "builtin".equals(value(sources.getJSONObject(0),"provider_domain"))) return id;
        throw new MusicApi.Problem(0,"A different playlist has that name. No tracks were added.");
    }

    String find(MusicApi api) throws Exception { return find(api, NAME); }

    static String find(MusicApi api, String name) throws Exception {
        String id = "";
        for (int offset=0; offset<1000; offset+=50) {
            JSONArray results = (JSONArray)api.call("music/playlists/library_items", new JSONObject()
                    .put("search",name).put("summary",false).put("limit",50).put("offset",offset));
            for (int i=0; i<results.length(); i++) {
                JSONObject row = results.getJSONObject(i);
                if (!name.equalsIgnoreCase(value(row,"name"))) continue;
                if (!id.isEmpty()) throw new MusicApi.Problem(0,"Multiple playlists have that name.");
                id = ownedId(row,value(api.account(),"user_id"),name);
            }
            if (results.length()<50) return id;
        }
        throw new MusicApi.Problem(0,"Too many matching playlists to check safely.");
    }

    static String create(MusicApi api, String name, MusicApi.Watch watch) throws Exception {
        String owner = value(api.account(),"user_id");
        if (!watch.enabled()) return "";
        JSONObject row = (JSONObject)api.call("music/playlists/create_playlist",new JSONObject()
                .put("name",name).put("provider_instance_or_domain","builtin")
                .put("media_types",new JSONArray().put("track")));
        if (row==null) throw new java.io.IOException("Missing playlist acknowledgement.");
        return ownedId(row,owner,name);
    }

    void enable(MusicApi api, MusicApi.Watch watch) throws Exception {
        if (enabled()) return;
        String id = find(api);
        if (id.isEmpty()) id = create(api,NAME,watch);
        if (id.isEmpty() || !watch.enabled()) return;
        pause();
        playlist = id;
        if (prefs != null) prefs.edit().putString(PREF,id).apply();
    }

    private List<RequestObserver.Item> rows(MusicApi api,String queue,int start,int limit) throws Exception {
        List<RequestObserver.Item> out = new ArrayList<>();
        if (limit <= 0) return out;
        JSONArray raw = api.items(queue,start,limit);
        for (int i=0; i<raw.length(); i++) {
            JSONObject item = raw.getJSONObject(i);
            JSONObject tags = item.optJSONObject("extra_attributes");
            boolean guest = tags != null && tags.optBoolean("party_guest");
            out.add(new RequestObserver.Item(value(item,"queue_item_id"),guest,
                    guest ? MixCatalog.track(item.optJSONObject("media_item"),"Request") : null));
        }
        return out;
    }

    static Set<String> saved(MusicApi api, String playlist, MusicApi.Watch watch) throws Exception {
        Set<String> keys = new HashSet<>();
        for (int offset=0; offset<=5000; offset+=125) {
            if (!watch.enabled()) throw new MusicApi.Problem(0,"Playlist check cancelled.");
            JSONArray page = (JSONArray)api.call("music/playlists/playlist_tracks",new JSONObject()
                    .put("item_id",playlist).put("provider_instance_id_or_domain","library")
                    .put("limit",125).put("offset",offset).put("force_refresh",offset==0));
            if (offset+page.length()>5000) break;
            for (int i=0; i<page.length(); i++) {
                JSONObject row = page.getJSONObject(i);
                SmartMix.Track t = MixCatalog.track(row,"Saved");
                // An unavailable item still occupies a slot in the playlist.
                if (t==null) t=MixCatalog.observed(new JSONObject().put("media_item",row));
                if (t!=null) { keys.add(t.uri); keys.add(SmartMix.key(t)); }
            }
            if (page.length()<125) return keys;
        }
        throw new MusicApi.Problem(0,"Playlist is too large to check safely.");
    }

    String poll(MusicApi api, String queue, int index, int count, MusicApi.Watch watch) {
        if (!enabled() || !watch.enabled() || SystemClock.elapsedRealtime()<retryAt) return "";
        try {
            int start=Math.max(0,index);
            List<RequestObserver.Item> front=rows(api,queue,start,Math.min(65,count-start));
            List<RequestObserver.Item> past=rows(api,queue,500,Math.min(33,index-499));
            if (!watch.enabled()) return "";
            unsent.addAll(observer.observe(queue,front,past));
            if (unsent.isEmpty() && pending.isEmpty()) return "";
            if (unsent.size()>256) throw new MusicApi.Problem(0,CHECK);
            if (!playlist.equals(find(api))) throw new MusicApi.Problem(0,CHECK);
            Set<String> known=saved(api,playlist,()->enabled() && watch.enabled());
            if(!enabled() || !watch.enabled()) return "";
            // An accepted write only starts a background task. Check subsequent
            // snapshots for actual membership, without blindly resending.
            String warning="";
            Iterator<Map.Entry<SmartMix.Track,Integer>> it=pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<SmartMix.Track,Integer> entry=it.next();
                SmartMix.Track t=entry.getKey();
                if (known.contains(t.uri) || known.contains(SmartMix.key(t))) it.remove();
                else {
                    known.add(t.uri); known.add(SmartMix.key(t));
                    if (entry.getValue()<=1) { it.remove(); warning=CHECK; }
                    else entry.setValue(entry.getValue()-1);
                }
            }
            JSONArray uris = new JSONArray();
            for (SmartMix.Track t : unsent) {
                if (known.contains(t.uri) || known.contains(SmartMix.key(t))) continue;
                known.add(t.uri);
                known.add(SmartMix.key(t));
                uris.put(t.uri);
                pending.put(t,5);
            }
            unsent.clear();
            if (uris.length()>0 && enabled() && watch.enabled()) {
                api.call("music/playlists/add_playlist_tracks",
                        new JSONObject().put("db_playlist_id",playlist).put("uris",uris));
            }
            return warning;
        } catch(Exception e) {
            // Never let archive errors affect playback or priority recovery.
            if (!enabled() || !watch.enabled()) return "";
            int code=e instanceof MusicApi.Problem ? ((MusicApi.Problem)e).status : -1;
            if(code<0 || code>=500 || code==429 || code==408) {
                retryAt=SystemClock.elapsedRealtime()+12000;
                return "Request saving delayed. PartyDeck will check the playlist again.";
            }
            disable();
            return code==403 ? DENIED : "Request saving off. "+CHECK;
        }
    }
}
