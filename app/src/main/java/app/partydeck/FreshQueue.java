package app.partydeck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Exact queue snapshot. Identity is the queue occurrence, never the song or its position. */
final class FreshQueue {
    static final int BOOST=0, REQUEST=1, MUSIC=2;
    static final int MAX_MOVES=64;
    static final String CHANGED="Queue changed. Review Start fresh again.";
    static final class Row {
        final String id, uri;
        final int tier;
        final SmartMix.Track track;
        Row(String id, SmartMix.Track track, int tier) {
            this.id=id;
            this.track=track;
            this.uri=track==null?"":track.uri;
            this.tier=tier;
        }
        boolean same(Row other) {
            return id.equals(other.id) && uri.equals(other.uri) && tier==other.tier;
        }
    }

    final PilotGate gate;
    final List<Row> rows, front;
    final Set<String> standby;
    final int boosts, requests;

    static String blocked(PilotGate g) {
        if (g.dynamic) return "Endless Mix is active. Use Start AutoPilot for one pick at a time.";
        if (g.managed) return "Turn off shuffle, repeat and Music Assistant Autoplay first.";
        if (g.count>PilotGate.MAX_QUEUE) return "Start fresh supports up to 3,000 queue items.";
        if (!g.bound(g.player,g.queue) || g.item.isEmpty() || g.index<0 || g.locked<g.index ||
                g.locked>=g.count || !g.editable) return "Choose a queue with a current song and a known playback position.";
        return "";
    }

    static boolean sameGate(PilotGate a, PilotGate b) {
        return a.sameMix(b) && blocked(b).isEmpty() && a.count==b.count && a.index==b.index
                && a.active==b.active && a.item.equals(b.item) && a.locked==b.locked;
    }

    // A null prior set means explicit confirmation. On subsequent refills only the
    // original background IDs are on standby. Leave new manual additions alone.
    FreshQueue(PilotGate gate,List<Row> input,Set<String> prior) {
        this.gate=gate;
        String reason=blocked(gate);
        if (!reason.isEmpty()) throw new IllegalArgumentException(reason);
        if (input.size()!=gate.count || !input.get(gate.index).id.equals(gate.item))
            throw new IllegalArgumentException(CHANGED);
        Set<String> seen=new HashSet<>(), waiting=new HashSet<>();
        List<Row> high=new ArrayList<>(), normal=new ArrayList<>(), active=new ArrayList<>();
        for (int i=0;i<input.size();i++) {
            Row row=input.get(i);
            if (row.id.isEmpty() || !seen.add(row.id)) throw new IllegalArgumentException(CHANGED);
            if (i<=gate.locked) continue;
            if (row.tier==BOOST) high.add(row);
            else if (row.tier==REQUEST) normal.add(row);
            else if (prior==null || prior.contains(row.id)) waiting.add(row.id);
            else if (waiting.isEmpty()) active.add(row);
        }
        boosts=high.size();
        requests=normal.size();
        high.addAll(normal);
        high.addAll(active);
        rows=Collections.unmodifiableList(new ArrayList<>(input));
        front=Collections.unmodifiableList(high);
        standby=Collections.unmodifiableSet(waiting);
    }

    boolean nearStandby() {
        int start=gate.locked+1;
        for (int i=start;i<rows.size() && i<=start+PilotGate.LOW;i++)
            if (standby.contains(rows.get(i).id)) return true;
        return false;
    }

    boolean matches(FreshQueue other) {
        return sameGate(gate,other.gate) && identical(rows,other.rows);
    }

    static boolean identical(List<Row> a,List<Row> b) {
        if (a.size()!=b.size()) return false;
        for (int i=0;i<a.size();i++) if (!a.get(i).same(b.get(i))) return false;
        return true;
    }

    boolean appended(FreshQueue after,List<SmartMix.Track> batch) {
        PilotGate b=after.gate;
        if (!gate.sameMix(b) || b.index!=gate.index || !gate.item.equals(b.item)
                || b.locked!=gate.locked || gate.active!=b.active || b.count!=gate.count+batch.size()
                || !identical(rows,after.rows.subList(0,rows.size()))) return false;
        for (int i=0;i<batch.size();i++) {
            Row added=after.rows.get(rows.size()+i);
            SmartMix.Track wanted=batch.get(i);
            if (added.tier!=MUSIC || added.track==null || !(added.uri.equals(wanted.uri)
                    || SmartMix.key(added.track).equals(SmartMix.key(wanted)))) return false;
        }
        return true;
    }

    interface Mover { void forward(Row row,int from,Row destination,int to) throws Exception; }

    // The only allowed operation promotes a protected or freshly added item by ID.
    // No deletion, replacement, clear, replay or untagged copy of a guest song.
    List<Row> arrange(List<Row> appended,Mover mover) throws Exception {
        List<Row> order=new ArrayList<>(rows);
        order.addAll(appended);
        int at=gate.locked+1, moves=0;
        for (List<Row> group:java.util.Arrays.asList(front,appended)) {
            for (Row target:group) {
                if (order.get(at)!=target) {
                    if (++moves>MAX_MOVES) throw new IllegalArgumentException("Too many changes to line up safely.");
                    int from=order.indexOf(target);
                    if (from<at) throw new IllegalArgumentException(CHANGED);
                    if (mover!=null) mover.forward(target,from,order.get(at),at);
                    order.add(at,order.remove(from));
                }
                at++;
            }
        }
        return order;
    }
}
