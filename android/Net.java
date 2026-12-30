package uz.bit.chess;

import android.app.Activity;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.WifiManager;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Связь по местной сети. Поиск игр — короткие UDP-сообщения, сама игра — TCP, одна строка JSON на сообщение.
 * Правил шахмат здесь нет: всё, что пришло, проверяет программа.
 */
public class Net {
    static final int UDP = 47815, TCP = 47816, MAX = 16384, MAX_CONN = 8;
    static final String ASK = "BIT?1", ANS = "BIT!1";

    private final Activity act;
    private final WebView web;
    private final ConnectivityManager cm;
    private final WifiManager.MulticastLock lock;
    private final ConnectivityManager.NetworkCallback watch;
    private final AtomicInteger ids = new AtomicInteger();
    private final Map<Integer, Conn> conns = new ConcurrentHashMap<>();
    private volatile Network wifi;
    private volatile String beacon = "";
    private volatile boolean finding, hosting, dead;
    private ServerSocket server;
    private Udp udp;

    Net(Activity a, WebView w) {
        act = a;
        web = w;
        cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
        WifiManager wm = (WifiManager) a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        lock = wm.createMulticastLock("bit");
        lock.setReferenceCounted(false);
        /* Wi-Fi без интернета телефон не считает главной сетью, поэтому запоминаем его и привязываем связь к нему */
        watch = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { wifi = n; restartUdp(); }
            @Override public void onLost(Network n) { if (n.equals(wifi)) { wifi = null; restartUdp(); } }
        };
        cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), watch);
    }

    private void emit(String type, int id, String data) {
        if (dead) return;
        String js = "window.bitNet&&bitNet(" + JSONObject.quote(type) + "," + id + "," + JSONObject.quote(data) + ")";
        act.runOnUiThread(() -> { if (!dead) web.evaluateJavascript(js, null); });
    }

    /* ---- вызывает программа ---- */
    @JavascriptInterface
    public String ver() {
        try { return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    @JavascriptInterface
    public String ips() {
        StringBuilder s = new StringBuilder();
        for (InterfaceAddress a : addrs()) s.append(s.length() > 0 ? " или " : "").append(a.getAddress().getHostAddress());
        return s.toString();
    }

    @JavascriptInterface
    public void awake(boolean on) {
        act.runOnUiThread(() -> {
            if (on) act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    @JavascriptInterface
    public void beacon(String json) { beacon = json.length() > 600 ? "" : json; }

    @JavascriptInterface
    public synchronized boolean host() {
        if (hosting) return true;
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(TCP));
            server = s;
            hosting = true;
            Thread t = new Thread(() -> accept(s), "bit-accept");
            t.setDaemon(true);
            t.start();
        } catch (IOException e) {
            return false;
        }
        updateUdp();
        return true;
    }

    @JavascriptInterface
    public synchronized void find(boolean on) { finding = on; updateUdp(); }

    @JavascriptInterface
    public synchronized void stop() {
        finding = hosting = false;
        beacon = "";
        close(server);
        server = null;
        for (Conn c : conns.values()) c.end();
        updateUdp();
    }

    @JavascriptInterface
    public void connect(String ip) {
        Thread t = new Thread(() -> {
            Socket s = null;
            try {
                if (!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) throw new IOException("bad address");
                InetAddress a = InetAddress.getByName(ip);
                if (!local(a)) throw new IOException("not a local address");
                Network n = wifi;
                if (n != null) try {
                    s = new Socket();
                    n.bindSocket(s);
                    s.connect(new InetSocketAddress(a, TCP), 2500);
                } catch (IOException e) {
                    close(s);
                    s = null;
                }
                if (s == null) {
                    s = new Socket();
                    s.connect(new InetSocketAddress(a, TCP), 2500);
                }
                new Conn(s).start();
            } catch (Exception e) {
                close(s);
                emit("fail", 0, "");
            }
        }, "bit-connect");
        t.setDaemon(true);
        t.start();
    }

    @JavascriptInterface
    public void send(int id, String text) { Conn c = conns.get(id); if (c != null) c.send(text); }

    @JavascriptInterface
    public void kick(int id) { Conn c = conns.get(id); if (c != null) c.end(); }

    void shutdown() {
        stop();
        dead = true;
        try { cm.unregisterNetworkCallback(watch); } catch (Exception e) { /* уже снят */ }
    }

    /* ---- адреса ---- */
    static boolean local(InetAddress a) { return a instanceof Inet4Address && (a.isSiteLocalAddress() || a.isLinkLocalAddress()); }

    /** Адреса этого телефона в местных сетях; мобильный интернет и VPN пропускаем. */
    static Set<InterfaceAddress> addrs() {
        Set<InterfaceAddress> out = new LinkedHashSet<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint() || n.getName().matches("(rmnet|ccmni|pdp|tun|ppp|dummy|clat|v4-).*")) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses())
                    if (a.getAddress() != null && local(a.getAddress()) && a.getBroadcast() != null) out.add(a);
            }
        } catch (Exception e) { /* сети нет */ }
        return out;
    }

    /** Куда спрашивать про игры: всем в сети и отдельно роутеру — в точке доступа это сам телефон друга. */
    private Set<InetAddress> targets() {
        Set<InetAddress> out = new LinkedHashSet<>();
        for (InterfaceAddress a : addrs()) out.add(a.getBroadcast());
        try {
            Network n = wifi;
            LinkProperties p = n == null ? null : cm.getLinkProperties(n);
            if (p != null) for (RouteInfo r : p.getRoutes()) if (r.getGateway() != null && local(r.getGateway())) out.add(r.getGateway());
            out.add(InetAddress.getByName("255.255.255.255"));
        } catch (Exception e) { /* хватит и остальных */ }
        return out;
    }

    /* ---- поиск игр ---- */
    private synchronized void restartUdp() { if (udp != null) { udp.end(); udp = null; } updateUdp(); }

    private synchronized void updateUdp() {
        boolean need = !dead && (finding || hosting);
        try { if (need) lock.acquire(); else if (lock.isHeld()) lock.release(); } catch (Exception e) { /* поиск сработает и без этого */ }
        if (need && udp == null) { udp = new Udp(); udp.start(); }
        else if (!need && udp != null) { udp.end(); udp = null; }
    }

    private class Udp {
        private volatile boolean stop;
        /** main слушает общий порт; free и bound шлют вопросы и получают ответы (bound — через Wi-Fi). */
        private DatagramSocket main, free, bound;

        void start() {
            try { main = new DatagramSocket(null); main.setReuseAddress(true); main.bind(new InetSocketAddress(UDP)); } catch (IOException e) { close(main); main = null; }
            free = open(null);
            Network n = wifi;
            if (n != null) bound = open(n);
            for (DatagramSocket s : new DatagramSocket[]{main, free, bound}) if (s != null) run(() -> listen(s));
            run(() -> {
                while (!stop) {
                    for (InetAddress a : targets()) {
                        if (finding) put(ASK, a, UDP);
                        if (hosting && !beacon.isEmpty()) put(ANS + beacon, a, UDP);
                    }
                    try { Thread.sleep(1200); } catch (InterruptedException e) { return; }
                }
            });
        }

        private DatagramSocket open(Network n) {
            DatagramSocket s = null;
            try {
                s = new DatagramSocket();
                s.setBroadcast(true);
                if (n != null) n.bindSocket(s);
                return s;
            } catch (IOException e) { close(s); return null; }
        }

        private void run(Runnable r) { Thread t = new Thread(r, "bit-udp"); t.setDaemon(true); t.start(); }

        private void put(String text, InetAddress a, int port) {
            byte[] b = text.getBytes(StandardCharsets.UTF_8);
            for (DatagramSocket s : new DatagramSocket[]{free, bound}) if (s != null)
                try { s.send(new DatagramPacket(b, b.length, a, port)); } catch (Exception e) { /* этой сети сейчас нет */ }
        }

        private void listen(DatagramSocket s) {
            byte[] buf = new byte[2048];
            while (!stop) try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                if (!local(p.getAddress())) continue;
                String t = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                if (t.equals(ASK)) { if (hosting && !beacon.isEmpty()) put(ANS + beacon, p.getAddress(), p.getPort()); }
                else if (t.startsWith(ANS) && finding) emit("room", 0, new JSONObject(t.substring(ANS.length())).put("ip", p.getAddress().getHostAddress()).toString());
            } catch (IOException e) {
                if (stop || s.isClosed()) return;
                try { Thread.sleep(300); } catch (InterruptedException x) { return; }
            } catch (Exception e) { /* чужое или испорченное сообщение */ }
        }

        void end() { stop = true; close(main); close(free); close(bound); }
    }

    /* ---- соединение ---- */
    private void accept(ServerSocket s) {
        while (!s.isClosed()) {
            Socket c = null;
            try {
                c = s.accept();
                if (conns.size() >= MAX_CONN || !(local(c.getInetAddress()) || c.getInetAddress().isLoopbackAddress())) { close(c); continue; }
                new Conn(c).start();
            } catch (IOException e) { close(c); }
        }
    }

    private class Conn {
        final int id = ids.incrementAndGet();
        final Socket sock;
        final ExecutorService out = Executors.newSingleThreadExecutor();

        Conn(Socket s) throws IOException { sock = s; s.setTcpNoDelay(true); s.setKeepAlive(true); }

        void start() {
            conns.put(id, this);
            Thread t = new Thread(() -> {
                emit("open", id, "");
                try {
                    InputStream in = new BufferedInputStream(sock.getInputStream());
                    ByteArrayOutputStream line = new ByteArrayOutputStream();
                    for (int b; (b = in.read()) >= 0; ) {
                        if (b == '\n') { emit("msg", id, new String(line.toByteArray(), StandardCharsets.UTF_8)); line.reset(); }
                        else { line.write(b); if (line.size() > MAX) break; }
                    }
                } catch (IOException e) { /* связь оборвалась */ }
                end();
            }, "bit-conn");
            t.setDaemon(true);
            t.start();
        }

        void send(String text) {
            byte[] b = (text.replace('\n', ' ') + "\n").getBytes(StandardCharsets.UTF_8);
            try { out.execute(() -> { try { sock.getOutputStream().write(b); } catch (IOException e) { end(); } }); } catch (RejectedExecutionException e) { /* уже закрыто */ }
        }

        void end() {
            if (conns.remove(id) == null) return;
            out.shutdown();
            close(sock);
            emit("close", id, "");
        }
    }

    private static void close(java.io.Closeable c) { if (c != null) try { c.close(); } catch (IOException e) { /* и так закрыт */ } }
}
