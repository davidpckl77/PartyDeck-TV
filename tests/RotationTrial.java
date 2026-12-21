package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Compare the current 14-day rule with hypothetical 30- and 60-day
 * exclusions and variations of the former 60-day preference.
 * Never writes preferences, touches a server or changes the app's settings.
 */
public final class RotationTrial {
    private static final long DAY=86400, START=1800000000L;
    private enum Rule { CURRENT_14, STRICT_30, STRICT_60, PREFER_60, OLDEST_FIRST, EXPAND_FIRST }

    private static Track song(int id,boolean youtube,long played) {
        return new Track((youtube?"ytmusic":"library")+"://track/"+id,
                "Track "+id+(youtube?" (Remastered)":""),"Artist "+id%73,
                youtube?"Liked Music":id%7==0?"Favorites":"Library",played);
    }

    private static void trial(int pool,Rule rule) {
        List<Track> catalog=new ArrayList<>(), history=new ArrayList<>();
        Map<String,Long> last=new HashMap<>();
        Random guests=new Random(741);
        for (int i=0;i<pool;i++) {
            catalog.add(song(i,i%4==1,i%3==0?0:START-200*DAY));
            if (i%4==0) catalog.add(song(i,true,0));
        }
        int filled=0, returned=0, fallback=0, within30=0, pages=0;
        int minimumDays=rule==Rule.CURRENT_14?14:rule==Rule.STRICT_60?60:30;
        boolean allowFallback=rule==Rule.PREFER_60 || rule==Rule.OLDEST_FIRST || rule==Rule.EXPAND_FIRST;
        for (int week=0;week<10;week++) {
            long now=START+7*week*DAY;
            List<Track> queue=new ArrayList<>();
            for (int batch=0;batch<8;batch++) {
                // The same eight phone requests per night across all rules.
                Track guest=song(guests.nextInt(pool),true,now);
                queue.add(guest);
                history.add(guest);
                last.put(SmartMix.key(guest),now);
                List<Track> skip=new ArrayList<>(queue);
                if (rule!=Rule.CURRENT_14) for (Track play:history)
                    if (now-play.lastPlayed<(allowFallback?60:minimumDays)*DAY) skip.add(play);
                int offset=batch*10;
                long seed=1234+week*8+batch;
                List<Track> picks=PilotSelector.select(catalog,skip,queue,history,10,now,seed,week%4,offset);
                // Hypothetical extra library pages, each with 45 aliases of
                // existing songs and 105 genuinely different YouTube tracks.
                // Cache up to three such pages for the duration of this trial.
                while (rule==Rule.EXPAND_FIRST && picks.size()<10 && pages<3) {
                    for (int i=0;i<150;i++) {
                        int id=i<45?pages*45+i:pool+pages*105+i-45;
                        catalog.add(song(id,true,0));
                    }
                    pages++;
                    picks=PilotSelector.select(catalog,skip,queue,history,10,now,seed,week%4,offset);
                }
                int[] windows=rule==Rule.OLDEST_FIRST?new int[]{56,49,42,35,30}:new int[]{30};
                for (int window:windows) {
                    if (!allowFallback || picks.size()>=10) break;
                    List<Track> ahead=new ArrayList<>(queue);
                    ahead.addAll(picks);
                    List<Track> blocked=new ArrayList<>(ahead);
                    for (Track t:history) if (now-t.lastPlayed<window*DAY) blocked.add(t);
                    List<Track> extra=PilotSelector.select(catalog,blocked,ahead,history,10-picks.size(),
                            now,seed,week%4,offset+picks.size());
                    fallback+=extra.size();
                    picks.addAll(extra);
                }
                for (Track t:picks) {
                    Long previous=last.put(SmartMix.key(t),now);
                    if (previous!=null && now-previous<minimumDays*DAY)
                        throw new AssertionError("Early repeat for "+rule);
                    if (previous!=null && now-previous<60*DAY) returned++;
                    if (previous!=null && now-previous<30*DAY) within30++;
                    queue.add(t);
                    history.add(new Track(t.uri,t.title,t.artist,t.source,now));
                    filled++;
                }
            }
        }
        if (rule==Rule.STRICT_60 && returned!=0) throw new AssertionError("60-day repeat");
        if (allowFallback && returned!=fallback)
            throw new AssertionError("Unexpected replay");
        System.out.println(pool+" distinct songs, "+rule+" / filled "+filled+
                " of 800 / returns in 14-29 days "+within30+" / 30-59 days "+(returned-within30)+" / empty slots "+(800-filled)
                +" / extra pages "+pages);
    }

    public static void main(String[] args) {
        for (int pool:new int[]{500,750,1000})
            for (Rule rule:Rule.values()) trial(pool,rule);
    }
}
