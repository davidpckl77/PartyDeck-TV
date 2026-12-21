package app.partydeck;

/** A plan is only for the exact player and playing queue that requested it. */
final class PilotGate {
    static final int LOW = 4, BATCH = 10, MAX_QUEUE = 3000;
    final String player, queue, item;
    final int index, count;
    final boolean active, managed, dynamic, editable;
    final int locked, sources;

    PilotGate(String player, String queue, String item, int index, int count,
              boolean active, boolean managed) {
        this(player,queue,item,index,count,active,managed,false,index);
    }

    PilotGate(String player, String queue, String item, int index, int count,
              boolean active, boolean managed, boolean dynamic, int locked) {
        this(player,queue,item,index,count,active,managed,dynamic,locked,0);
    }

    PilotGate(String player, String queue, String item, int index, int count,
              boolean active, boolean managed, boolean dynamic, int locked, int sources) {
        this(player,queue,item,index,count,active,managed,dynamic,locked,sources,true);
    }

    PilotGate(String player, String queue, String item, int index, int count,
              boolean active, boolean managed, boolean dynamic, int locked, int sources, boolean editable) {
        this.editable=editable;
        this.player=player;
        this.queue=queue;
        this.item=item;
        this.index=index;
        this.count=count;
        this.active=active;
        this.managed=managed;
        this.dynamic=dynamic;
        this.locked=locked;
        this.sources=sources;
    }

    boolean bound(String expectedPlayer, String expectedQueue) {
        return !player.isEmpty() && !queue.isEmpty()
                && player.equals(expectedPlayer) && queue.equals(expectedQueue);
    }

    String waiting() {
        if (!active || item.isEmpty() || index<0 || index>=count)
            return "Waiting for music to play";
        if (managed) return "Waiting for shuffle, repeat and server auto-fill to be off";
        if (count>MAX_QUEUE-BATCH) return "Queue limit reached. Start a shorter queue to refill.";
        if (dynamic) return locked<index || locked>index+2 || locked>=count
                ? "Checking buffered audio…" : "";
        int remaining=count-index-1;
        if (remaining>LOW) return remaining+" songs ahead. Refills at "+LOW+".";
        return "";
    }

    boolean sameMix(PilotGate other) {
        return other!=null && bound(other.player,other.queue)
                && dynamic==other.dynamic && (!dynamic || sources==other.sources);
    }

    boolean samePlayback(PilotGate other) {
        return sameMix(other) && waiting().isEmpty() && other.waiting().isEmpty()
                && item.equals(other.item) && index==other.index && (!dynamic || locked==other.locked);
    }

    boolean matches(PilotGate other) {
        return samePlayback(other) && count==other.count;
    }
}
