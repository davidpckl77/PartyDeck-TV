package app.partydeck;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static app.partydeck.MusicApi.value;
import static app.partydeck.SmartMix.TRACK_URI;

/** Read-only sample of Music Assistant's library, history and YouTube playlists. */
final class MixCatalog {
    private static final int PAGE = DeepSearch.PAGE;
    private static final String LIBRARY = "music/tracks/library_items";
    private static final String TRACKS = "music/playlists/playlist_tracks";

    static SmartMix.Track track(JSONObject media, String source) {
        String uri = value(media, "uri");
        if (!TRACK_URI.matcher(uri).matches() || !"track".equals(media.optString("media_type", "track"))
                || !media.optBoolean("available", true) || !media.optBoolean("is_playable", true)
                || value(media, "name").isEmpty()) return null;
        JSONArray mappings = media.optJSONArray("provider_mappings");
        if (mappings != null && mappings.length() > 0) {
            boolean available = false;
            for (int i = 0; i < mappings.length(); i++) {
                JSONObject m = mappings.optJSONObject(i);
                if (m != null && m.optBoolean("available", true)) available = true;
            }
            if (!available) return null;
        }
        JSONObject metadata=media.optJSONObject("metadata");
        String genres=value(metadata,"genres");
        return new SmartMix.Track(uri, value(media,"name"), artist(media), source,
                media.optLong("last_played",0),genres);
    }

    private static String artist(JSONObject media) {
        JSONArray artists = media.optJSONArray("artists");
        String artist = artists == null ? "" : value(artists.optJSONObject(0), "name");
        if (artist.isEmpty()) artist = value(media, "artist_str");
        if (artist.isEmpty()) artist = value(media,"artist");
        return artist;
    }

    // Library IDs can refer to either service. Prefer the actual stream source
    // and label an ambiguous multi-provider mapping simply as Library.
    static SmartMix.Track observed(JSONObject row) {
        JSONObject media=row==null?null:row.optJSONObject("media_item");
        if (!"track".equals(value(media,"media_type"))) return null;
        String uri=value(media,"uri"), name=value(media,"name"), artist=artist(media);
        if (artist.isEmpty()) artist=PartyView.artistOf(row);
        String provider=value(row.optJSONObject("streamdetails"),"provider");
        if (provider.isEmpty()) provider=uri.split(":",2)[0];
        if (provider.isEmpty() || "library".equals(provider)) {
            JSONArray mappings=media.optJSONArray("provider_mappings");
            if (mappings!=null && mappings.length()==1)
                provider=value(mappings.optJSONObject(0),"provider_domain");
        }
        String source=provider.startsWith("ytmusic")?"YouTube Music":
                provider.startsWith("filesystem") || provider.startsWith("emby")
                        || provider.startsWith("plex") || provider.startsWith("jellyfin")?"Local":"Library";
        if (!TRACK_URI.matcher(uri).matches()) {
            // Match local file paths on metadata only. Never store raw paths,
            // stream URLs or query strings, or use these keys for playback.
            String key=SmartMix.key(new SmartMix.Track("",name,artist,source,0));
            if (key.isEmpty()) return null;
            uri="song:"+key;
        }
        return new SmartMix.Track(uri,name,artist,source,0);
    }

    private final MusicApi api;
    private final int randomSeed;
    private final long cutoff;
    private final DeepSearch search;
    private final List<SmartMix.Track> dates = new ArrayList<>();
    private final List<SmartMix.Track> pool = new ArrayList<>(), omit = new ArrayList<>();
    private final List<SmartMix.Track> tail = new ArrayList<>();
    private final List<String> anchors = new ArrayList<>();
    private boolean guestWaiting;
    private final Set<String> recent = new HashSet<>();

    private MixCatalog(MusicApi api, long seed, long now, DeepSearch search) {
        this.api = api;
        randomSeed = (int)(seed & 0x7fffffff);
        cutoff = now - SmartMix.REPEAT_SECONDS;
        this.search = search;
    }

    static List<SmartMix.Track> preview(MusicApi api, String queueId, int count,
                                        List<SmartMix.Track> prior, List<SmartMix.Track> plays, long seed) throws Exception {
        if (count < 0 || count > 3000)
            throw new MusicApi.Problem(0, "Smart Mix can check queues of up to 3,000 songs.");
        long now = System.currentTimeMillis() / 1000L;
        MixCatalog catalog = new MixCatalog(api, seed, now, null);
        if (prior != null) catalog.omit.addAll(prior);
        for (SmartMix.Track t : plays) if (SmartMix.isRecent(t.lastPlayed, now)) {
            catalog.omit.add(t);
            catalog.dates.add(t);
        }
        catalog.library();
        catalog.youtube();
        catalog.queue(queueId, count, -1, count);
        checkActive();
        List<SmartMix.Track> songs = SmartMix.select(catalog.pool, catalog.omit, 100, now, seed);
        if (songs.isEmpty()) catalog.explainRecentPlays(now);
        return songs;
    }

    static AutoPilot.Plan refill(MusicApi api, MusicApi.Snapshot shown,
                                 List<SmartMix.Track> plays, int mode, int offset,
                                 List<SmartMix.Track> skipped) throws Exception {
        return refill(api,shown,plays,mode,offset,skipped,null);
    }

    static AutoPilot.Plan refill(MusicApi api, MusicApi.Snapshot shown,
                                 List<SmartMix.Track> plays, int mode, int offset,
                                 List<SmartMix.Track> skipped, FreshQueue fresh) throws Exception {
        long now=System.currentTimeMillis()/1000L, seed=System.nanoTime();
        MixCatalog catalog=new MixCatalog(api,seed,now,new DeepSearch());
        catalog.omit.addAll(skipped);
        catalog.dates.addAll(plays);
        catalog.library();
        catalog.youtube();
        catalog.requests();
        boolean next=shown.gate.dynamic;
        if (fresh==null) catalog.queue(shown.queueId,shown.count,shown.index,next?shown.gate.locked+1:shown.count);
        else {
            // Standby songs still count as queued. Space artists against the
            // guests and audio directly before the picks, not the old tail.
            for (FreshQueue.Row row:fresh.rows) if (row.track!=null) catalog.omit.add(row.track);
            for (int i=Math.max(0,fresh.gate.locked-9);i<=fresh.gate.locked;i++) {
                SmartMix.Track t=fresh.rows.get(i).track;
                if (t!=null) catalog.tail.add(t);
            }
            for (FreshQueue.Row row:fresh.front) if (row.track!=null) catalog.tail.add(row.track);
        }
        checkActive();
        if (next && catalog.guestWaiting)
            return new AutoPilot.Plan(new ArrayList<>(),catalog.anchors,true);
        List<SmartMix.Track> songs=catalog.search.select(catalog.pool,catalog.omit,catalog.tail,catalog.dates,
                next?1:PilotGate.BATCH,now,seed,mode,offset);
        if (songs.isEmpty()) catalog.explainRecentPlays(now);
        return new AutoPilot.Plan(songs,catalog.anchors,false,fresh);
    }

    // A clean lookup with no usable songs is different from a failed server read.
    static final class RecentPlays extends MusicApi.Problem {
        RecentPlays() {
            super(0, "All matching songs played in the last " + SmartMix.REPEAT_DAYS
                    + " days. To hear one sooner, add it from a playlist.");
        }
    }

    private void explainRecentPlays(long now) throws RecentPlays {
        if (SmartMix.allRecentlyPlayed(pool, dates, recent, now)) throw new RecentPlays();
    }

    private void requests() throws Exception {
        checkActive();
        String id;
        try {
            id=api.archive.find(api);
        } catch (MusicApi.Problem unavailable) {
            // An ambiguous or inaccessible archive is never a source of picks.
            if (unavailable.status==0 || unavailable.status==403) return;
            throw unavailable;
        }
        if (id.isEmpty()) return;
        JSONObject args=new JSONObject().put("item_id",id).put("provider_instance_id_or_domain","library");
        for (int at=0;at<600;at+=PAGE) {
            if (sample(TRACKS,args,RequestArchive.NAME,at)<PAGE) break;
        }
    }

    private static void checkActive() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private JSONArray read(String command, JSONObject args) throws Exception {
        checkActive();
        Object result = api.call(command, args.put("limit", PAGE));
        if (!(result instanceof JSONArray))
            throw new MusicApi.Problem(0, "Music Assistant did not return a track listing.");
        return (JSONArray)result;
    }

    private void library() throws Exception {
        // Recent plays for this account can be bare ItemMappings without an
        // artist or play date. Match their URIs against library mappings too.
        JSONArray history = read("music/recently_played_items", new JSONObject()
                .put("media_types", new JSONArray().put("track")).put("played_after_timestamp", cutoff));
        for (int i = 0; i < history.length(); i++) {
            String uri = value(history.getJSONObject(i), "uri");
            if (!uri.isEmpty()) {
                recent.add(uri);
                omit.add(new SmartMix.Track(uri, "", "", "Recent", 0));
            }
        }
        JSONObject args = new JSONObject().put("summary", false).put("played_only", true)
                .put("sort_field", "last_played");
        // Library dates cover all users, including undated copies in other sources.
        for (int offset = 0; ; offset += PAGE) {
            if (offset >= 1800)
                throw new MusicApi.Problem(0, "The last " + SmartMix.REPEAT_DAYS
                        + " days exceed the 1,800-song history check. Try a playlist instead.");
            JSONArray rows = read(LIBRARY, args.put("sort_direction", "desc").put("offset", offset));
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                long played = row.optLong("last_played");
                if (played > cutoff) {
                    SmartMix.Track play = new SmartMix.Track(value(row,"uri"),value(row,"name"),artist(row),"Library",played);
                    dates.add(play);
                    omit.add(play);
                }
            }
            if (rows.length() < PAGE) break;
            long oldest = rows.getJSONObject(PAGE - 1).optLong("last_played");
            if (oldest <= cutoff) break;
        }
        for (int offset = 0; offset < 600; offset += PAGE) {
            JSONArray rows = read(LIBRARY, args.put("sort_direction", "asc").put("offset", offset));
            collect(rows, "Library", false);
            if (rows.length() < PAGE) break;
        }
        startSample(LIBRARY, new JSONObject().put("summary", false), "Library");
    }

    private void startSample(String command, JSONObject args, String source) throws Exception {
        args.put("sort_field", "random").put("random_seed", randomSeed);
        int count = sample(command, args, source, 0);
        if (search != null)
            search.continueAfter(count, TRACKS.equals(command), offset -> sample(command, args, source, offset));
    }

    // Each source retains its own args, including position order for playlists
    // that rejected random sorting. A failed optional page retires only that
    // source. Required exclusion and queue reads still fail closed.
    private int sample(String command, JSONObject args, String source, int offset) throws Exception {
        if (offset > 0) args.put("offset", offset);
        try {
            JSONArray rows;
            try {
                rows = read(command, args);
            } catch (MusicApi.Problem unsupported) {
                if (unsupported.status != 400 || offset != 0 || !TRACKS.equals(command)
                        || !args.has("random_seed")) throw unsupported;
                args.remove("sort_field");
                args.remove("random_seed");
                rows = read(command, args);
            }
            collect(rows, source, false);
            return rows.length();
        } catch (IOException | JSONException unavailable) {
            checkActive();
            if (search == null) throw unavailable;
            if (unavailable instanceof MusicApi.Problem) {
                int status = ((MusicApi.Problem) unavailable).status;
                if (status == 401 || status == 429) throw unavailable;
            }
            return 0;
        }
    }

    private void youtube() throws Exception {
        Set<String> sampled = new HashSet<>();
        for (int offset = 0; offset < 600 && sampled.size() < 3; offset += PAGE) {
            checkActive();
            JSONArray lists = api.playlists(offset, PAGE);
            for (int i = 0; i < lists.length(); i++) {
                JSONObject list = lists.getJSONObject(i);
                String id = value(list, "item_id");
                String name = value(list, "name").toLowerCase(Locale.ROOT);
                if (id.isEmpty() || !list.optBoolean("available", true)) continue;
                boolean replay = name.equals("replay mix (youtube music)");
                boolean liked = name.equals("liked music (youtube music)");
                if (!replay && !liked && !name.equals("my supermix (youtube music)")) continue;
                if (!sampled.add(name)) continue;
                JSONObject args = new JSONObject().put("item_id", id)
                        .put("provider_instance_id_or_domain", "library");
                if (!replay) {
                    startSample(TRACKS, args, liked ? "Liked Music" : "My Supermix");
                    continue;
                }
                // Replay Mix reflects recent favorites, not actual play dates.
                // Use it only as an exclusion, never as fabricated history.
                for (int at = 0; at < 600; at += PAGE) {
                    JSONArray rows = read(TRACKS, args.put("offset", at));
                    collect(rows, "Replay Mix", true);
                    if (rows.length() < PAGE) break;
                }
            }
            if (lists.length() < PAGE) break;
        }
    }

    private void queue(String queueId, int count, int current, int insert) throws Exception {
        // Ask for one extra row at the end to catch a growing queue.
        for (int offset = 0; offset <= count; offset += PAGE) {
            checkActive();
            JSONArray rows = api.items(queueId, offset, Math.min(PAGE, count - offset + 1));
            if (rows.length() != Math.min(PAGE, count - offset))
                throw new MusicApi.Problem(0, "The queue changed. Try building a fresh mix.");
            for (int i = 0; i < rows.length(); i++) {
                int at=offset+i;
                JSONObject row=rows.getJSONObject(i);
                JSONObject tags=row.optJSONObject("extra_attributes");
                if (current>=0 && at>current && tags!=null
                        && (tags.optBoolean("party_guest") || tags.optBoolean("party_boosted")))
                    guestWaiting=true;
                if (current>=0 && at>=current && at<current+5)
                    anchors.add(value(row,"queue_item_id"));
                SmartMix.Track t=observed(row);
                if (t==null) continue;
                omit.add(t);
                if (at>=insert-10 && at<insert) tail.add(t);
            }
        }
    }

    private void collect(JSONArray rows, String source, boolean exclude) throws Exception {
        for (int i = 0; i < rows.length(); i++) add(rows.getJSONObject(i), source, exclude);
    }

    private void add(JSONObject media, String source, boolean exclude) {
        if ("Library".equals(source) && media!=null
                && (media.optBoolean("favorite") || media.optInt("play_count")>=2)) source="Favorites";
        SmartMix.Track t = track(media, source);
        if (t == null) return;
        JSONArray mappings = media.optJSONArray("provider_mappings");
        if (exclude) { omit.add(t); return; }
        pool.add(t);
        for (int i = 0; mappings != null && i < mappings.length(); i++) {
            JSONObject m = mappings.optJSONObject(i);
            String path = "://track/" + value(m, "item_id");
            if (recent.contains(value(m, "provider_instance") + path)
                    || recent.contains(value(m, "provider_domain") + path)) {
                recent.add(t.uri);
                omit.add(t);
                break;
            }
        }
    }
}
