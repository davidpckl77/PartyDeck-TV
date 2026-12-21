package app.partydeck;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Music Assistant 2.11 HTTP API. Artwork and read-only queue pages can load independently. */
final class MusicApi {
    final String server;
    final String token;
    final boolean loginSession;
    String tvExpiry = "";
    private long inviteExpires;
    private String invite;
    private JSONObject config;
    final GuestProtection protection = new GuestProtection();
    final RequestArchive archive = new RequestArchive();
    final AutoPilot pilot = new AutoPilot();
    private final Set<String> announced = new HashSet<>();
    private String watchedQueue = "";

    MusicApi(String server, String token, boolean loginSession) {
        this.server = server;
        this.token = token;
        this.loginSession = loginSession;
    }

    static class Problem extends IOException {
        final int status;
        Problem(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    static String address(String raw) throws Problem {
        try {
            String input = raw.trim();
            boolean shorthand = !input.contains("://");
            URI uri = new URI(shorthand ? "http://" + input : input);
            String host = uri.getHost();
            if (host == null || uri.getUserInfo() != null || uri.getQuery() != null ||
                    uri.getFragment() != null || uri.getPort() > 65535 || uri.getPort() == 0 ||
                    !uri.getPath().matches("/?")) throw new IllegalArgumentException();
            boolean lan = host.matches("(?i)(localhost|[a-z0-9.-]+\\.local|(?:10|127)\\.\\d+\\.\\d+\\.\\d+|(?:192\\.168|172\\.(?:1[6-9]|2\\d|3[01]))\\.\\d+\\.\\d+)");
            if ("http".equalsIgnoreCase(uri.getScheme()) && !lan) {
                throw new Problem(0, "Use HTTPS outside your LAN or enter the server’s local IP address.");
            }
            if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))
                throw new IllegalArgumentException();
            String port = shorthand && uri.getPort() == -1 ? ":8095" : "";
            return uri.getScheme().toLowerCase(Locale.US) + "://" + uri.getRawAuthority() + port;
        } catch (Problem e) {
            throw e;
        } catch (Exception e) {
            throw new Problem(0, "Enter the server IP or URL, for example http://musicassistant.local:8095");
        }
    }

    static MusicApi connect(String url, String user, String secret, boolean useToken) throws Exception {
        String server = address(url);
        if (useToken && !secret.trim().matches("[!-~]+")) throw new Problem(0, "Paste a Music Assistant token.");
        if (!useToken && (user.trim().isEmpty() || secret.isEmpty()))
            throw new Problem(0, "Enter your Music Assistant username and password.");
        // Catch a mis-typed address before sending any credentials. This does not replace TLS.
        MusicApi anonymous = new MusicApi(server, "", true);
        Object info = anonymous.http("/info", null);
        if (!(info instanceof JSONObject) || value((JSONObject)info, "server_version").isEmpty()
                || ((JSONObject)info).optInt("schema_version", 0) <= 0)
            throw new Problem(0, "This address did not return Music Assistant server information.");
        if (useToken) {
            String token = secret.trim();
            MusicApi api = new MusicApi(server, token, false);
            Object account = api.http("/auth/me", null);
            if (!(account instanceof JSONObject) || value((JSONObject)account, "user_id").isEmpty())
                throw new Problem(0, "Check your Music Assistant server address.");
            return api;
        }
        JSONObject credentials = new JSONObject().put("username", user.trim()).put("password", secret);
        JSONObject request = new JSONObject().put("credentials", credentials).put("provider_id", "builtin")
                .put("device_name", "PartyDeck TV");
        JSONObject response = (JSONObject) anonymous.http("/auth/login", request);
        String token = value(response, "token");
        if (token.isEmpty()) throw new Problem(401, "Sign-in failed.");
        return new MusicApi(server, token, true);
    }

    void logout() throws Exception {
        if (loginSession || !tvExpiry.isEmpty()) http("/auth/logout", new JSONObject());
    }

    JSONObject account() throws Exception {
        JSONObject profile = (JSONObject) http("/auth/me", null);
        if (value(profile, "user_id").isEmpty() || value(profile, "username").isEmpty())
            throw new Problem(0, "Music Assistant could not verify this account.");
        return profile;
    }

    // Only the current user can be selected. The token never passes through UI or ADB.
    MusicApi issueTvToken(JSONObject profile) throws Exception {
        if (!loginSession || "guest".equals(value(profile, "role"))) throw new IOException();
        String name = "PartyDeck TV " + UUID.randomUUID().toString().substring(0, 8);
        Object result = call("auth/token/create", new JSONObject().put("name", name));
        if (!(result instanceof String) || !((String)result).matches("[!-~]+") || token.equals(result))
            throw new IOException();
        MusicApi replacement = new MusicApi(server, (String)result, false);
        try {
            String user = value(profile, "user_id");
            if (!user.equals(value(replacement.account(), "user_id"))) throw new IOException();
            JSONArray tokens = (JSONArray)replacement.call("auth/tokens", new JSONObject());
            for (int i = 0; i < tokens.length(); i++) {
                JSONObject entry = tokens.getJSONObject(i);
                if (!name.equals(value(entry, "name")) || !user.equals(value(entry, "user_id"))
                        || !entry.optBoolean("is_long_lived")) continue;
                String expires = value(entry, "expires_at");
                if (!expires.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T.*")) throw new IOException();
                replacement.tvExpiry = expires.substring(0, 10);
                return replacement;
            }
            throw new IOException();
        } catch (Exception failure) {
            replacement.discardToken();
            throw failure;
        }
    }

    void discardToken() {
        try { http("/auth/logout", new JSONObject()); } catch (Exception ignored) {}
    }

    private Object http(String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(server + path).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(4500);
        c.setReadTimeout(8000);
        try {
            c.setRequestProperty("Accept", "application/json");
            if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setDoOutput(true);
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            }
            int code = c.getResponseCode();
            if (code == 401) throw new Problem(code, "Sign in again with your Music Assistant account or token.");
            if (code == 403) throw new Problem(code, "Check this Music Assistant user’s permissions for the party player.");
            if (code < 200 || code >= 300) {
                if (code == 400 && body != null && body.optString("command").startsWith("party/"))
                    throw new Problem(code, "Enable Party in Music Assistant → Settings → Plugins, then select a player.");
                throw new Problem(code, "Server returned HTTP " + code + ". Check the Music Assistant address and player.");
            }
            try (InputStream in = c.getInputStream()) {
                String json = new String(read(in, 4194304), StandardCharsets.UTF_8).trim();
                if (json.isEmpty() || json.equals("null")) return null;
                if (json.startsWith("<")) throw new Problem(0, "Enter the direct Music Assistant server address.");
                Object result = new JSONTokener(json).nextValue();
                return result == JSONObject.NULL ? null : result;
            }
        } finally { c.disconnect(); }
    }

    private static byte[] read(InputStream in, int max) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (result.size() + count > max) throw new IOException("Large response");
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    Bitmap artwork(String id, int size) throws Exception {
        if (!id.matches("[a-fA-F0-9]{64}")) return null;
        HttpURLConnection c = (HttpURLConnection) new URL(server + "/imageproxy/" + id +
                "?size=" + size + "&fmt=jpeg").openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(3500);
        c.setReadTimeout(5000);
        try {
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                byte[] data = read(in, 2500000);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                if (bounds.outWidth > 2048 || bounds.outHeight > 2048) return null;
                return BitmapFactory.decodeByteArray(data, 0, data.length);
            }
        } finally { c.disconnect(); }
    }

    Object call(String command, JSONObject args) throws Exception {
        return http("/api", new JSONObject().put("command", command)
                .put("message_id", UUID.randomUUID().toString()).put("args", args));
    }

    static String value(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : o.optString(key, "").trim();
    }

    private String player() throws Exception {
        Object id = call("party/player", new JSONObject());
        if (!(id instanceof String) || ((String)id).isEmpty())
            throw new Problem(0, "Choose a Party player in Music Assistant or start music on a player set to Auto.");
        return (String)id;
    }

    // The optional fourth display row must never influence AutoPilot or guest notices.
    private static final int UPCOMING_ROWS = 3, PREVIEW_ROWS = 4;

    static final class Snapshot {
        final String player, queueId, join, room, party, notice;
        final boolean requests, boosts, playing, paused, available;
        final int index, count;
        final JSONObject current;
        final JSONArray upcoming, preview;
        final Map<String,Boolean> recovered;
        final double elapsed, speed;
        final long sampledAt;
        final PilotGate gate;

        Snapshot(String player, JSONObject queue, JSONArray tracks, String url, JSONObject config,
                 String notice) {
            this(player,queue,tracks,url,config,notice,Collections.emptyMap());
        }

        Snapshot(String player, JSONObject queue, JSONArray tracks, String url, JSONObject config,
                 String notice, Map<String,Boolean> recovered) {
            this.recovered=recovered;
            this.player = player;
            this.notice = notice;
            queueId = value(queue, "queue_id").isEmpty() ? player : value(queue, "queue_id");
            join = url;
            party = value(config, "party_name");
            room = value(queue, "display_name");
            requests = config.optBoolean("enable_add_queue", true);
            boosts = config.optBoolean("enable_boost", false);
            available = queue.optBoolean("available", true);
            playing = "playing".equals(queue.optString("state"));
            paused = "paused".equals(queue.optString("state"));
            current = queue.optJSONObject("current_item");
            gate = gateOf(player,queue);
            index = queue.optInt("current_index", -1);
            count = queue.optInt("items", 0);
            preview = first(tracks, PREVIEW_ROWS);
            upcoming = first(preview, UPCOMING_ROWS);
            speed = playing ? queue.optDouble("playback_speed", 1) : 0;
            sampledAt = SystemClock.elapsedRealtime();
            double now = System.currentTimeMillis() / 1000.0;
            double delta = now - queue.optDouble("elapsed_time_last_updated", now);
            elapsed = queue.optDouble("elapsed_time", 0) + (delta > 0 && delta < 86400 ? delta * speed : 0);
        }

        private static JSONArray first(JSONArray tracks, int limit) {
            if (tracks.length() <= limit) return tracks;
            JSONArray rows = new JSONArray();
            for (int i = 0; i < limit; i++) rows.put(tracks.opt(i));
            return rows;
        }

        boolean sameTrack(Snapshot other) {
            return other!=null && gate.sameMix(other.gate) && gate.item.equals(other.gate.item)
                    && index==other.index;
        }

        double positionAt(long now) {
            return Math.max(0, elapsed + speed * (now - sampledAt) / 1000);
        }
    }

    interface Watch { boolean enabled(); }

    void stopWatching() {
        pilot.pause();
        protection.pause();
        archive.pause();
        watchedQueue = "";
        announced.clear();
    }

    private JSONObject queue(String player) throws Exception {
        Object data = call("player_queues/get", new JSONObject().put("queue_id", player));
        if (!(data instanceof JSONObject)) throw new Problem(0, "The Party player has no queue. Check it in Music Assistant.");
        return (JSONObject)data;
    }

    static PilotGate gateOf(String player,JSONObject queue) {
        JSONObject row=queue.optJSONObject("current_item");
        boolean active="playing".equals(value(queue,"state")) && queue.optBoolean("active")
                && queue.optBoolean("available") && !queue.optBoolean("ended")
                && "track".equals(value(row==null?null:row.optJSONObject("media_item"),"media_type"));
        boolean dynamic=queue.optBoolean("is_dynamic");
        Set<String> sources=new HashSet<>();
        JSONArray containers=queue.optJSONArray("sources");
        for (int i=0;dynamic && containers!=null && i<containers.length();i++) {
            String uri=value(containers.optJSONObject(i),"uri");
            if (!uri.isEmpty()) sources.add(uri);
        }
        boolean managed=(!dynamic && (queue.optBoolean("shuffle_enabled") || queue.optBoolean("autoplay_enabled")))
                || !"off".equals(queue.optString("repeat_mode","off"));
        return new PilotGate(player,value(queue,"queue_id"),value(row,"queue_item_id"),
                queue.optInt("current_index",-1),queue.optInt("items",0),active,managed,dynamic,
                queue.optInt("last_locked_index",-1),sources.hashCode(),
                queue.optBoolean("available") && !queue.optBoolean("ended")
                        && "track".equals(value(row==null?null:row.optJSONObject("media_item"),"media_type")));
    }

    PilotGate liveGate() throws Exception {
        String currentPlayer=player();
        return gateOf(currentPlayer,queue(currentPlayer));
    }

    private GuestProtection.State stateOf(String player, JSONObject queue) {
        int index = queue.optInt("current_index", -1);
        int locked = queue.optInt("last_locked_index", -1);
        return new GuestProtection.State(player, value(queue, "queue_id"), queue.optInt("items", 0),
                index, locked, value(queue.optJSONObject("current_item"), "queue_item_id"),
                "playing".equals(queue.optString("state")) && queue.optBoolean("active")
                        && queue.optBoolean("available") && !queue.optBoolean("ended")
                        && !invite.isEmpty() && config.optBoolean("enable_add_queue", true));
    }

    private interface Verification<T> { T read() throws Exception; }

    /** All recovery writes stay on the same serial worker as manual queue commands. */
    private final class Recovery implements GuestProtection.Port {
        final String queueId;
        final Watch watch;
        boolean attempted;

        Recovery(String queueId, Watch watch) {
            this.queueId = queueId;
            this.watch = watch;
        }

        public boolean enabled() { return watch.enabled(); }

        // A confirmed NEXT can leave the new copy ahead of older requests if
        // a verification read fails. Retry that read once, then require all
        // normal player, queue and order checks before moving any item.
        private <T> T verify(Verification<T> check) throws Exception {
            try { return check.read(); }
            catch(IOException e) {
                if(!attempted || !enabled() || Thread.currentThread().isInterrupted()) throw e;
                if(e instanceof Problem && ((Problem)e).status<500) throw e;
                return check.read();
            }
        }

        public GuestProtection.State state() throws Exception {
            return verify(()->{
                String player = player();
                return stateOf(player, queue(player));
            });
        }

        public List<GuestProtection.Row> read(int offset, int limit) throws Exception {
            JSONArray rows = verify(()->items(queueId, offset, limit));
            List<GuestProtection.Row> result = new ArrayList<>();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                JSONObject media = row.optJSONObject("media_item");
                JSONObject extra = row.optJSONObject("extra_attributes");
                String uri = "track".equals(value(media, "media_type")) && row.optBoolean("available", true)
                        ? value(media, "uri") : "";
                result.add(new GuestProtection.Row(value(row, "queue_item_id"), uri,
                        PartyView.titleOf(row), extra != null && extra.optBoolean("party_guest"),
                        extra != null && extra.optBoolean("party_boosted")));
            }
            return result;
        }

        public void next(List<String> uris) throws Exception {
            attempted = true;
            call("player_queues/play_media", new JSONObject().put("queue_id", queueId)
                    .put("media", new JSONArray(uris)).put("option", "next"));
        }

        public void move(String itemId, int shift) throws Exception {
            attempted = true;
            moveItem(queueId,itemId,shift);
        }
    }

    void moveItem(String queueId,String itemId,int shift) throws Exception {
        call("player_queues/move_item", new JSONObject().put("queue_id", queueId)
                .put("queue_item_id", itemId).put("pos_shift", shift));
    }

    private String guestNotice(String queueId, JSONArray tracks) throws Exception {
        boolean initial = !queueId.equals(watchedQueue);
        if (initial || announced.size() > 256) announced.clear();
        watchedQueue = queueId;
        int additions = 0;
        String message = "";
        for (int i = 0; i < Math.min(tracks.length(), PREVIEW_ROWS); i++) {
            JSONObject row = i < UPCOMING_ROWS ? tracks.getJSONObject(i) : tracks.optJSONObject(i);
            if (row == null) continue;
            String id = value(row, "queue_item_id");
            JSONObject extra = row.optJSONObject("extra_attributes");
            Boolean copy = protection.badge(id);
            if (copy != null) {
                // Decorate only this in-memory TV view. The server copy has no Party tags.
                if (extra == null) row.put("extra_attributes", extra = new JSONObject());
                extra.put("party_guest", true).put("party_boosted", copy || extra.optBoolean("party_boosted"));
            } else if (i < UPCOMING_ROWS && !id.isEmpty() && extra != null && extra.optBoolean("party_guest")
                    && announced.add(id) && !initial) {
                additions++;
                message = (extra.optBoolean("party_boosted") ? "Guest boost · " : "Guest request · ")
                        + PartyView.titleOf(row);
            }
        }
        return additions > 1 ? additions + " guest requests coming up" : message;
    }

    Snapshot snapshot(boolean renew, Watch watch) throws Exception {
        if (renew || SystemClock.elapsedRealtime() >= inviteExpires || config == null) {
            config = (JSONObject) call("party/config", new JSONObject());
            Object result = call("party/url", new JSONObject());
            invite = "";
            if (result instanceof String) {
                Uri url = Uri.parse((String)result);
                if (("http".equals(url.getScheme()) || "https".equals(url.getScheme()))
                        && url.getHost() != null && url.getUserInfo() == null
                        && url.getQueryParameter("join") != null && !url.getQueryParameter("join").isEmpty()
                        && !result.toString().contains(token)) invite = (String)result;
            }
            inviteExpires = SystemClock.elapsedRealtime() + (invite.isEmpty() ? 10000 : 60000);
        }
        String player = player();
        JSONObject queue = queue(player);
        String notice = "";
        Recovery recovery = new Recovery(value(queue, "queue_id"), watch);
        try {
            notice = protection.poll(recovery, stateOf(player, queue));
        } catch (Exception e) {
            if (e instanceof Problem && ((Problem)e).status == 401) throw e;
            // A dropped reply is ambiguous. Never retry a write or block the regular UI.
            notice = GuestProtection.CHECK;
        }
        if (recovery.attempted) {
            player = player();
            queue = queue(player);
        }
        String id = value(queue, "queue_id");
        String warning = archive.poll(this,id,queue.optInt("current_index",-1),queue.optInt("items",0),watch);
        if (!warning.isEmpty()) notice=warning;
        int offset = queue.optInt("current_index", -1) + 1;
        JSONArray tracks = queue.optInt("items", 0) > offset
                ? items(id.isEmpty() ? player : id, offset, PREVIEW_ROWS) : new JSONArray();
        String upcoming = guestNotice(id, tracks);
        // Only the serial worker owns the mutable recovery ledger. Give the
        // UI a snapshot, so a page read never consults another player's badges.
        return new Snapshot(player, queue, tracks, invite, config, notice.isEmpty() ? upcoming : notice,
                recovery.queueId.equals(id) ? protection.snapshotBadges() : Collections.emptyMap());
    }

    JSONArray items(String queue, int offset, int limit) throws Exception {
        return (JSONArray)call("player_queues/items", new JSONObject().put("queue_id", queue)
                .put("offset", offset).put("limit", limit));
    }

    JSONArray playlists(int offset, int limit) throws Exception {
        return (JSONArray)call("music/playlists/library_items", new JSONObject().put("limit", limit).put("offset", offset));
    }

    void appendMix(Snapshot shown, List<SmartMix.Track> songs, Watch watch) throws Exception {
        if (!shown.player.equals(player()) || songs.isEmpty()) throw new Problem(0,"Check the party player.");
        JSONObject fresh=queue(shown.player);
        if (!shown.gate.sameMix(gateOf(shown.player,fresh)) || shown.count!=fresh.optInt("items",-1))
            throw new Problem(0,"The queue changed. Build a new preview before adding songs.");
        if (!watch.enabled()) throw new Problem(0,"Preview closed.");
        enqueueTracks(shown.queueId,songs,false);
    }

    void enqueueTracks(String queueId,List<SmartMix.Track> songs,boolean next) throws Exception {
        JSONArray uris=new JSONArray();
        for (SmartMix.Track track:songs) uris.put(track.uri);
        call("player_queues/play_media",new JSONObject().put("queue_id",queueId)
                .put("media",uris).put("option",next?"next":"add"));
    }

    // Confirmation reads never run guest recovery, archive saves or refill work.
    // Reuse the preview only while the player, queue and current item still match.
    Snapshot transportStatus(Snapshot shown) throws Exception {
        if (config==null || invite==null || !shown.player.equals(player())) return null;
        JSONObject state=queue(shown.player);
        Snapshot status=new Snapshot(shown.player,state,shown.preview,invite,config,"",shown.recovered);
        return shown.sameTrack(status) && status.available ? status : null;
    }

    void command(Snapshot shown, String action, String playlist, Watch watch) throws Exception {
        pilot.cancelNext();
        if (!watch.enabled()) return;
        if (!shown.player.equals(player()))
            throw new Problem(0, "The Party player changed. Check the new player before trying again.");
        JSONObject args = new JSONObject().put("queue_id", shown.queueId);
        JSONObject current=queue(shown.player);
        Snapshot before=new Snapshot(shown.player,current,new JSONArray(),"",new JSONObject(),"");
        if (!shown.gate.sameMix(before.gate) || !before.available)
            throw new Problem(0,"The party queue changed. Check the player and try again.");
        if (action.equals("play_media")) {
            args.put("media", playlist).put("option", "add");
        } else {
            // A button press can wait behind a long queue read. Never apply
            // the old press to another song or undo a pause from a phone.
            if (!shown.gate.item.equals(before.gate.item) || shown.playing!=before.playing
                    || shown.paused!=before.paused)
                throw new Problem(0,"Playback changed. Check the current song and try again.");
            if ("play_pause".equals(action)) action=shown.playing?"pause":"play";
        }
        if (!watch.enabled()) return;
        try {
            call("player_queues/" + action, args);
        } catch (IOException failure) {
            // A timeout or a server-side error can follow a successful
            // transport write. Let the status checks determine the outcome.
            if (!"play".equals(action) && !"pause".equals(action)) throw failure;
            if (failure instanceof Problem && ((Problem)failure).status<500) throw failure;
        }
        if ("next".equals(action) && !current.isNull("elapsed_time")) pilot.nextSent(this,shown,before);
    }
}
