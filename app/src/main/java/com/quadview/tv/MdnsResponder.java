package com.quadview.tv;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.util.Locale;

/**
 * Answers "quadview-shield.local"-style name lookups (multicast DNS, the same thing iPhones use
 * for AirPrint), so the phone remote can use a name that never changes instead of the TV's IP.
 */
final class MdnsResponder {

    private static final String GROUP = "224.0.0.251";
    private static final int PORT = 5353;
    private static volatile boolean started = false;
    private static volatile MulticastSocket socket;

    private MdnsResponder() {}

    static void start(Context ctx) {
        synchronized (MdnsResponder.class) {
            if (started) return;
            started = true;
        }
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> run(app), "qv-mdns");
        t.setDaemon(true);
        t.start();
    }

    /** Announce again after a rename so phones learn the new name straight away. */
    static void announce(Context c) {
        MulticastSocket s = socket;
        if (s == null) return;
        new Thread(() -> {
            try {
                byte[] r = response(0, Store.tvName(c) + ".local", Store.localIp());
                if (r != null) s.send(new DatagramPacket(r, r.length, InetAddress.getByName(GROUP), PORT));
            } catch (Exception ignored) {
            }
        }).start();
    }

    private static void run(Context app) {
        WifiManager.MulticastLock lock = null;
        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                lock = wm.createMulticastLock("quadview-mdns");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (Exception ignored) {
        }
        try {
            InetAddress group = InetAddress.getByName(GROUP);
            MulticastSocket s = new MulticastSocket(null);
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORT));
            s.joinGroup(group);
            s.setTimeToLive(255);
            socket = s;
            announce(app);
            byte[] buf = new byte[9000];
            while (true) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                try {
                    handle(app, s, group, p);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            synchronized (MdnsResponder.class) {
                started = false;
            }
            socket = null;
        } finally {
            if (lock != null) try { lock.release(); } catch (Exception ignored) {}
        }
    }

    private static void handle(Context app, MulticastSocket s, InetAddress group, DatagramPacket p) throws Exception {
        byte[] d = p.getData();
        int len = p.getLength();
        String fqdn = Store.tvName(app) + ".local";
        int id = answerFor(d, len, fqdn);
        if (id < 0) return;
        byte[] r = response(p.getPort() == PORT ? 0 : id, fqdn, Store.localIp());
        if (r == null) return;
        if (p.getPort() == PORT) {
            s.send(new DatagramPacket(r, r.length, group, PORT));
        } else {
            // "legacy" one-shot query: answer the asker directly
            s.send(new DatagramPacket(r, r.length, p.getSocketAddress()));
        }
    }

    /** If the packet is a query for our name (A or ANY), returns its id; otherwise -1. */
    static int answerFor(byte[] d, int len, String fqdn) {
        if (len < 12) return -1;
        int flags = u16(d, 2);
        if ((flags & 0x8000) != 0) return -1; // a response, not a query
        int qd = u16(d, 4);
        int off = 12;
        for (int i = 0; i < qd; i++) {
            StringBuilder name = new StringBuilder();
            int end = readName(d, len, off, name, 0);
            if (end < 0 || end + 4 > len) return -1;
            int type = u16(d, end);
            off = end + 4;
            if ((type == 1 || type == 255) && name.toString().equalsIgnoreCase(fqdn)) return u16(d, 0);
        }
        return -1;
    }

    /** One A record: fqdn -> ip, TTL 120 s, cache-flush set. */
    static byte[] response(int id, String fqdn, String ip) {
        if (ip == null) return null;
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        put16(o, id);
        put16(o, 0x8400); // response, authoritative
        put16(o, 0);      // questions
        put16(o, 1);      // answers
        put16(o, 0);
        put16(o, 0);
        for (String label : fqdn.toLowerCase(Locale.US).split("\\.")) {
            byte[] b = label.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            o.write(b.length);
            o.write(b, 0, b.length);
        }
        o.write(0);
        put16(o, 1);       // type A
        put16(o, 0x8001);  // class IN + cache flush
        put16(o, 0);
        put16(o, 120);     // TTL
        put16(o, 4);
        for (String part : parts) o.write(Integer.parseInt(part) & 0xFF);
        return o.toByteArray();
    }

    private static int readName(byte[] d, int len, int off, StringBuilder out, int depth) {
        if (depth > 8) return -1;
        while (off < len) {
            int l = d[off] & 0xFF;
            if (l == 0) return off + 1;
            if ((l & 0xC0) == 0xC0) { // compression pointer
                if (off + 1 >= len) return -1;
                int ptr = ((l & 0x3F) << 8) | (d[off + 1] & 0xFF);
                if (readName(d, len, ptr, out, depth + 1) < 0) return -1;
                return off + 2;
            }
            if (off + 1 + l > len) return -1;
            if (out.length() > 0) out.append('.');
            out.append(new String(d, off + 1, l, java.nio.charset.StandardCharsets.UTF_8));
            off += 1 + l;
        }
        return -1;
    }

    private static int u16(byte[] d, int i) {
        return ((d[i] & 0xFF) << 8) | (d[i + 1] & 0xFF);
    }

    private static void put16(ByteArrayOutputStream o, int v) {
        o.write((v >> 8) & 0xFF);
        o.write(v & 0xFF);
    }
}
