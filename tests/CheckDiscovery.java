package app.partydeck;

import java.net.NetworkInterface;
import java.util.HashSet;
import java.util.Set;

/** Run the app's optional Music Assistant lookup on a desktop LAN, without HTTP or sign-in. */
public final class CheckDiscovery {
    public static void main(String[] args) throws Exception {
        NetworkInterface network = args.length == 0 ? null : NetworkInterface.getByIndex(Integer.parseInt(args[0]));
        if (args.length > 0 && network==null) throw new IllegalArgumentException("Unknown network interface");
        Set<String> found = new HashSet<>();
        new OneShotDiscovery().search(network, server -> {
            if (found.add(server.origin)) System.out.println("Music Assistant at " + server.origin);
        });
        System.out.println("Distinct servers: " + found.size());
        if (found.isEmpty()) System.exit(1);
    }
}
