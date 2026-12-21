package app.partydeck.fixture;

import android.app.Activity;
import android.app.Service;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.Arrays;

/** Emulator-only DNS-SD test publisher. It never opens an HTTP socket. */
public final class Advertiser extends Activity {
    private static final String TAG = "PartyDeckFixture";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        int port = getIntent().getIntExtra("port", 0);
        if (port < 1 || port > 65535) {
            Log.e(TAG, "Supply --ei port with a valid TCP port");
            finish();
            return;
        }
        TextView text = new TextView(this);
        text.setText("PartyDeck discovery test on port " + port);
        setContentView(text);
        startService(new Intent(this, Publisher.class).putExtra("port", port)
                .putExtra("direct", getIntent().getBooleanExtra("direct",false)));
    }

    // Keep registration independent of the activity while PartyDeck is in front on API 25.
    public static final class Publisher extends Service implements NsdManager.RegistrationListener {
        private NsdManager manager;
        private volatile MulticastSocket direct;

        @Override public IBinder onBind(Intent request) { return null; }

        @Override public int onStartCommand(Intent request, int flags, int id) {
            if (request.getBooleanExtra("direct",false)) {
                final int port=request.getIntExtra("port",0);
                new Thread(new Runnable() {
                    @Override public void run() { localReply(port); }
                }).start();
                return START_NOT_STICKY;
            }
            if (manager != null) return START_NOT_STICKY;
            manager = (NsdManager) getSystemService(NSD_SERVICE);
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("PartyDeck Test");
            info.setServiceType("_mass._tcp.");
            info.setPort(request.getIntExtra("port", 0));
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, this);
            return START_NOT_STICKY;
        }

        @Override public void onServiceRegistered(NsdServiceInfo info) {
            Log.i(TAG, "Registered " + info.getServiceName() + " on " + info.getPort());
        }

        @Override public void onRegistrationFailed(NsdServiceInfo info, int error) {
            Log.e(TAG, "Registration failed " + error);
            stopSelf();
        }

        @Override public void onServiceUnregistered(NsdServiceInfo info) {
            Log.i(TAG, "Unregistered");
        }

        @Override public void onUnregistrationFailed(NsdServiceInfo info, int error) {
            Log.w(TAG, "Unregistration failed " + error);
        }

        @Override public void onDestroy() {
            if (direct!=null) direct.close();
            try {
                if (manager != null) manager.unregisterService(this);
            } catch (IllegalArgumentException ignored) {
                // Android removes the listener when registration fails.
            }
            super.onDestroy();
        }

        // Isolated emulator fixture. Only answer a local application's own one-shot question.
        // Never publish via Android NSD in this mode, so success must use the fallback.
        private void localReply(int port) {
            byte[] question = {5,'_','m','a','s','s',4,'_','t','c','p',5,'l','o','c','a','l',0,0,12,0,1};
            byte[] instance = {4,'t','e','s','t',(byte)192,12};
            byte[] host = {4,'t','e','s','t',5,'l','o','c','a','l',0};
            try (MulticastSocket socket = new MulticastSocket(5353)) {
                direct=socket;
                socket.joinGroup(InetAddress.getByName("224.0.0.251"));
                socket.setSoTimeout(60000);
                Log.i(TAG,"Ready for emulator-local direct replies");
                while (!socket.isClosed()) {
                    byte[] buf = new byte[512];
                    DatagramPacket packet=new DatagramPacket(buf,buf.length);
                    socket.receive(packet);
                    InetAddress src=packet.getAddress();
                    if (!(src instanceof Inet4Address) || NetworkInterface.getByInetAddress(src)==null
                            || packet.getPort()==5353 || packet.getLength()!=12+question.length
                            || !Arrays.equals(question,Arrays.copyOfRange(buf,12,packet.getLength()))) continue;
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    DataOutputStream out=new DataOutputStream(bytes);
                    out.write(buf,0,2); out.writeShort(0x8400); out.writeShort(1);
                    out.writeShort(1); out.writeShort(0); out.writeShort(4);
                    out.write(question);
                    record(out,new byte[]{(byte)192,12},12,instance);
                    byte[] srv=new byte[6+host.length];
                    srv[4]=(byte)(port>>8); srv[5]=(byte)port;
                    System.arraycopy(host,0,srv,6,host.length);
                    record(out,instance,33,srv);
                    byte[] label=" name=Direct Reply".getBytes("UTF-8");
                    label[0]=(byte)(label.length-1);
                    record(out,instance,16,label);
                    record(out,host,1,src.getAddress());
                    record(out,host,47,new byte[]{(byte)192,12,0,1,64});
                    byte[] response=bytes.toByteArray();
                    socket.send(new DatagramPacket(response,response.length,src,packet.getPort()));
                    Log.i(TAG,"Replied to emulator-local lookup");
                }
            } catch(IOException e) { Log.i(TAG,"Direct test ended: "+e.getClass().getSimpleName()); }
        }

        private static void record(DataOutputStream out,byte[] owner,int type,byte[] data) throws IOException {
            out.write(owner); out.writeShort(type); out.writeShort(1);
            out.writeInt(120); out.writeShort(data.length); out.write(data);
        }
    }
}
