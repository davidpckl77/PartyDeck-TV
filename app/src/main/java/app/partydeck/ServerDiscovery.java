package app.partydeck;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** One user-initiated DNS-SD search. No credentials, sign-in, or HTTP probing here. */
final class ServerDiscovery implements NsdManager.DiscoveryListener {
    interface Listener {
        void found(String name, String origin);
        void finished(boolean failed);
    }

    private static final String TYPE = "_mass._tcp.";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final NsdManager nsd;
    private final ConnectivityManager connectivity;
    private OneShotDiscovery fallback;
    private boolean nativeFailed;
    private final ArrayDeque<NsdServiceInfo> waiting = new ArrayDeque<>();
    private final Set<String> present = new HashSet<>();
    private final Set<String> reported = new HashSet<>();
    private Listener listener;
    private boolean resolving;

    ServerDiscovery(Context context, Listener listener) {
        nsd = (NsdManager)context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        connectivity = (ConnectivityManager)context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        this.listener = listener;
    }

    void start() {
        ui.postDelayed(() -> finish(nativeFailed), 12000);
        ui.postDelayed(this::tryDirectReplies, 1800);
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, this);
        } catch (RuntimeException unavailable) { nativeFailed = true; }
    }

    // Prefer the active LAN over virtual adapters. Do not issue a local multicast
    // query over mobile data or a VPN. Older versions use the system route.
    private NetworkInterface localInterface() throws IOException {
        if (Build.VERSION.SDK_INT < 23) return null;
        Network active = connectivity.getActiveNetwork();
        if (active == null) throw new IOException("No active network");
        NetworkCapabilities caps = connectivity.getNetworkCapabilities(active);
        if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))) throw new IOException("No LAN");
        LinkProperties link = connectivity.getLinkProperties(active);
        if (link == null || link.getInterfaceName()==null) throw new IOException("No interface");
        NetworkInterface nic = NetworkInterface.getByName(link.getInterfaceName());
        if (nic == null) throw new IOException("Interface disappeared");
        return nic;
    }

    private void tryDirectReplies() {
        if (listener==null || !reported.isEmpty() || fallback!=null) return;
        OneShotDiscovery lookup = new OneShotDiscovery();
        fallback = lookup;
        new Thread(() -> {
            try {
                lookup.search(localInterface(), result -> ui.post(() -> {
                    if (listener==null) return;
                    try { report(result.name, MusicApi.address(result.origin)); }
                    catch (MusicApi.Problem unsupported) { /* Keep native discovery running. */ }
                }));
            } catch (IOException | RuntimeException unavailable) {
                // Native DNS-SD and manual entry are independent of this fallback.
            }
        }, "PartyDeck-discovery").start();
    }

    private void report(String name, String origin) {
        if (listener!=null && origin!=null && reported.add(origin)) listener.found(name,origin);
    }

    void stop() {
        if (listener==null) return;
        listener = null;
        if (fallback!=null) fallback.stop();
        ui.removeCallbacksAndMessages(null);
        waiting.clear();
        try { nsd.stopServiceDiscovery(this); }
        catch (RuntimeException alreadyStopped) { /* Service may be unavailable on this TV. */ }
    }

    private void finish(boolean failed) {
        Listener active = listener;
        if (active == null) return;
        stop();
        active.finished(failed);
    }

    @Override public void onDiscoveryStarted(String type) {}
    @Override public void onDiscoveryStopped(String type) {}
    @Override public void onStartDiscoveryFailed(String type, int code) { ui.post(() -> nativeFailed=true); }
    @Override public void onStopDiscoveryFailed(String type, int code) {}

    @Override public void onServiceFound(NsdServiceInfo info) {
        ui.post(() -> {
            if (listener==null || !present.add(info.getServiceName())) return;
            waiting.add(info);
            resolveNext();
        });
    }

    @Override public void onServiceLost(NsdServiceInfo info) {
        ui.post(() -> present.remove(info.getServiceName()));
    }

    // Older Android versions allow only one active resolver per process.
    private void resolveNext() {
        if (listener==null || resolving || waiting.isEmpty()) return;
        NsdServiceInfo service = waiting.removeFirst();
        resolving = true;
        try {
            nsd.resolveService(service, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo info, int code) {
                    ui.post(() -> resolved(service.getServiceName(), null));
                }
                @Override public void onServiceResolved(NsdServiceInfo info) {
                    ui.post(() -> resolved(service.getServiceName(), info));
                }
            });
        } catch (RuntimeException ignored) { ui.post(() -> resolved(service.getServiceName(), null)); }
    }

    private void resolved(String name, NsdServiceInfo info) {
        resolving = false;
        if (listener==null) return;
        if (info!=null && present.contains(name)) {
            byte[] label=info.getAttributes().get("name");
            String display=label==null?name:new String(label, StandardCharsets.UTF_8);
            report(OneShotDiscovery.displayName(display,"Music Assistant"), origin(info));
        }
        resolveNext();
    }

    private static String origin(NsdServiceInfo info) {
        // Preserve an advertised HTTPS host for certificate verification. For local
        // HTTP use the resolved IP so devices without .local DNS can still connect.
        InetAddress address = info.getHost();
        if (Build.VERSION.SDK_INT >= 34) {
            for (InetAddress candidate: info.getHostAddresses()) {
                if (candidate instanceof Inet4Address && candidate.isSiteLocalAddress()) {
                    address=candidate;
                    break;
                }
            }
        }
        int port = info.getPort();
        byte[] bytes = info.getAttributes().get("base_url");
        if (bytes!=null) {
            try {
                String advertised = MusicApi.address(new String(bytes, StandardCharsets.UTF_8));
                if (advertised.startsWith("https://")) return advertised;
                int webPort = URI.create(advertised).getPort();
                if (webPort>0) port = webPort;
                if (!(address instanceof Inet4Address) || !address.isSiteLocalAddress()) return advertised;
            } catch (Exception malformed) { /* Use the resolved DNS-SD record. */ }
        }
        if (address==null || port<=0 || port>65535) return null;
        try { return MusicApi.address("http://" + address.getHostAddress() + ":" + port); }
        catch (MusicApi.Problem unsupported) { return null; }
    }
}
