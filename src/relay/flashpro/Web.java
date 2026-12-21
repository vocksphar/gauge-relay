package relay.flashpro;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Serves the gauge page at / and live readings at /stream. */
final class Web implements Hd.Sink {
    static final int PORT = 8080;

    /** What the web side needs from the phone. */
    interface Host {
        String layout();
        void saveLayout(String s);
        OutputStream newLog(String name) throws IOException;
    }

    private final String page;
    private final Map<Integer, String> names = new TreeMap<>();
    private final Host host;
    private final Object logLock = new Object(), commandTurn = new Object(), commandLock = new Object();
    private int wanted;
    private byte[] reply;
    private boolean recording;
    private Log log;
    private String logProblem = "";
    private final ServerSocket server = new ServerSocket();
    private String message = "{\"s\":\"Starting\"}";
    private long seq;
    volatile long lastHeard;
    volatile String status = "Starting";

    Web(String page, String channelNames, Host host) throws IOException {
        this.page = page;
        this.host = host;
        for (String line : channelNames.split("\\r?\\n"))
            if (line.length() > 5) names.put(Integer.parseInt(line.substring(0, 4), 16), line.substring(5));
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(PORT));
        new Thread(this::accept, "web").start();
    }

    @Override public void status(String s) {
        lastHeard = System.nanoTime();
        status = s;
        publish("{\"s\":\"" + s.replaceAll("[\"\\\\\\p{Cntrl}]", " ") + "\"}");
    }

    @Override public void frame(byte[] channels, byte[] data) {
        lastHeard = System.nanoTime();
        status = "Live";
        String rec = "";
        synchronized (logLock) {
            if (recording) try {
                if (log != null && !log.fits(channels)) { log.close(); log = null; }
                if (log == null) {
                    String name = "FlashPro-" + new SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(new Date()) + ".csv";
                    log = new Log(name, host.newLog(name), channels, names);
                }
                log.row(data);
                rec = ",\"log\":" + log.seconds();
            } catch (IOException | RuntimeException e) {
                stopLog();
                logProblem = "Log stopped, the phone could not save it. Check its storage.";
            }
        }
        // t: when the phone got it, so 0-60 times are not thrown off by Wi-Fi delays to the screen.
        publish("{\"s\":\"Live\"" + rec + ",\"v\":" + Hd.json(channels, data) + ",\"t\":" + lastHeard / 1_000_000 + "}");
    }

    private String startLog() {
        synchronized (logLock) {
            recording = true;
            logProblem = "";
            return "Recording";
        }
    }

    private String stopLog() {
        synchronized (logLock) {
            recording = false;
            if (log == null) return logProblem.isEmpty() ? "Nothing was recorded" : logProblem;
            String name = log.name;
            try { log.close(); } catch (IOException e) { return "The end of the log could not be saved"; } finally { log = null; }
            return "Saved on the phone: Download/FlashPro/" + name;
        }
    }

    private String config() {
        StringBuilder b = new StringBuilder("{\"names\":{");
        for (Map.Entry<Integer, String> e : names.entrySet())
            b.append(b.charAt(b.length() - 1) == '{' ? "" : ",").append('"').append(e.getKey()).append("\":\"").append(e.getValue()).append('"');
        b.append("},\"units\":{");
        for (int t = 0; t < 64; t++) b.append(t == 0 ? "" : ",").append('"').append(t).append("\":\"").append(Hd.unit(t)).append('"');
        return b.append("}}").toString();
    }

    /** Runs one trouble-code command between gauge readings; null if the car did not answer in time. */
    private byte[] command(int id) throws InterruptedException {
        synchronized (commandTurn) {
            synchronized (commandLock) {
                reply = null;
                wanted = id;
                long end = System.nanoTime() + 5_000_000_000L;
                while (reply == null && System.nanoTime() < end) commandLock.wait(100);
                wanted = 0; // never let a stale "clear" go out later
                return reply;
            }
        }
    }

    @Override public int takeCommand() {
        synchronized (commandLock) { int w = wanted; wanted = 0; return w; }
    }

    @Override public void reply(byte[] body) {
        lastHeard = System.nanoTime();
        synchronized (commandLock) { reply = body; commandLock.notifyAll(); }
    }

    private String codes() throws InterruptedException {
        byte[] r = command(Hd.CODES);
        List<String> l = r == null ? null : Hd.codes(r);
        if (l == null) return "{\"error\":\"" + (r == null ? "No answer. The gauges have to be live first." : "The car could not read its codes.") + "\"}";
        return "{\"codes\":[" + (l.isEmpty() ? "" : "\"" + String.join("\",\"", l) + "\"") + "]}";
    }

    private synchronized void publish(String m) {
        message = m;
        seq++;
        notifyAll();
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                new Thread(() -> serve(s), "web-client").start();
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void serve(Socket s) {
        try (Socket c = s) {
            if (onMobileData(c.getLocalAddress())) return;
            c.setSoTimeout(5000);
            c.setTcpNoDelay(true);
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), "US-ASCII"));
            String request = in.readLine();
            if (request == null) return;
            int length = 0;
            boolean ours = false; // other web pages cannot send this header, so they cannot press our buttons
            for (String h = in.readLine(); h != null && !h.isEmpty(); h = in.readLine()) {
                String k = h.toLowerCase(Locale.US);
                if (k.matches("content-length: *\\d{1,4}")) length = Integer.parseInt(k.substring(15).trim());
                if (k.startsWith("x-relay:")) ours = true;
            }
            OutputStream out = c.getOutputStream();
            if (request.startsWith("GET /stream ")) {
                stream(c, out);
            } else if (request.startsWith("GET / ")) {
                head(out, "200 OK", "text/html; charset=utf-8");
                out.write(page.getBytes("UTF-8"));
            } else if (request.startsWith("GET /config ")) {
                text(out, config());
            } else if (request.startsWith("GET /layout ")) {
                text(out, host.layout());
            } else if (ours && request.startsWith("POST /codes ")) {
                text(out, codes());
            } else if (ours && request.startsWith("POST /codes/clear ")) {
                command(Hd.CLEAR_CODES);
                text(out, codes()); // whatever is still there is the honest result
            } else if (ours && request.startsWith("POST /log/on ")) {
                text(out, startLog());
            } else if (ours && request.startsWith("POST /log/off ")) {
                text(out, stopLog());
            } else if (ours && request.startsWith("POST /layout ")) {
                char[] body = new char[length];
                int n = 0;
                for (int r; n < length && (r = in.read(body, n, length - n)) > 0; ) n += r;
                if (n == length) host.saveLayout(new String(body));
                text(out, "Saved");
            } else {
                head(out, "404 Not Found", "text/plain");
            }
        } catch (IOException | InterruptedException ignored) {
            // The gauge screen went away; it reconnects by itself.
        }
    }

    private void stream(Socket c, OutputStream out) throws IOException, InterruptedException {
        head(out, "200 OK", "text/event-stream");
        long sent = -1;
        while (!server.isClosed()) {
            String m;
            synchronized (this) {
                if (sent == seq) wait(1000);
                m = sent == seq ? null : message;
                sent = seq;
            }
            out.write((m == null ? ":\n\n" : "data: " + m + "\n\n").getBytes("UTF-8"));
            out.flush();
        }
    }

    private static void text(OutputStream out, String s) throws IOException {
        head(out, "200 OK", "text/plain; charset=utf-8");
        out.write(s.getBytes("UTF-8"));
    }

    private static void head(OutputStream out, String code, String type) throws IOException {
        out.write(("HTTP/1.1 " + code + "\r\nContent-Type: " + type
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
    }

    /** Only hotspot and Wi-Fi clients get readings, never anything arriving over the cell network. */
    private static boolean onMobileData(InetAddress local) throws IOException {
        NetworkInterface n = NetworkInterface.getByInetAddress(local);
        return n != null && n.getName().matches("(v4-)?(rmnet|ccmni).*");
    }

    void close() {
        stopLog();
        try { server.close(); } catch (IOException ignored) { }
        synchronized (this) { notifyAll(); }
    }
}
