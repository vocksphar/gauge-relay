package relay.flashpro;

import java.io.*;
import java.net.*;
import java.nio.file.*;

/** java relay.flashpro.Check        runs the checks against a fake FlashPro
 *  java relay.flashpro.Check serve  serves the gauge page with fake driving data on :8080 */
public class Check {
    static final int[][] CH = { // id, size|type, matching an FK8-like list
        {0x100, 0x83}, {0x101, 0x84}, {0x102, 0x42}, {0x110, 0x85}, {0x112, 0x58}, {0x150, 0x50}, {0x160, 0x50},
        {0x170, 0x46}, {0x180, 0x59}, {0x320, 0x9E}, {0x322, 0x9E}, {0x330, 0x52}, {0x332, 0x52}, {0x410, 0x4B}, {0xB11, 0xA3}};

    public static void main(String[] a) throws Exception {
        if (a.length > 0) { serve(); return; }
        // Worked examples printed in Hondata's spec.
        eq(Hd.value(3, 0x1220, 2), 1160);
        eq(Hd.value(5, 0x0123, 2), 29.1);
        eq(Hd.value(7, 0x55, 1), 32.5);
        eq(Hd.value(0x23, 0xFFFE, 2), -2);
        eq(Hd.value(0x24, 0xFF, 1), -0.01);
        byte[] ch = {0, 1, (byte) 0x83, 1, 1, (byte) 0x84, 2, 1, 0x42, 0x10, 1, (byte) 0x85, 0x20, 1, 0x47};
        byte[] d = {0x20, 0x12, 0, 0, 1, 0x23, 1, 0x55};
        eq(Hd.dataSize(ch), d.length);
        same(Hd.json(ch, d), "{\"256\":[1160.000,4640,3],\"257\":[0.000,0,4],\"258\":[1.000,1,2],\"272\":[29.100,291,5],\"288\":[32.500,85,7]}");

        Host host = new Host();
        Web web = new Web("PAGE", "0100=RPM\n0110=MAP\n", host);
        Thread t = new Thread(() -> { try { device(web, 3); } catch (Exception e) { System.out.println("device: " + e.getMessage()); } });
        t.start();
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:8080/stream").openConnection();
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()));
        boolean off = false; String line;
        while (!(line = r.readLine()).contains("\"v\"")) off |= line.contains("Ignition is off");
        same(String.valueOf(off), "true");
        if (!line.startsWith("data: {\"s\":\"Live\",\"v\":{\"256\":[")) throw new AssertionError(line);
        same(new BufferedReader(new InputStreamReader(new URL("http://127.0.0.1:8080/").openStream())).readLine(), "PAGE");
        same(String.valueOf(((HttpURLConnection) new URL("http://127.0.0.1:8080/../x").openConnection()).getResponseCode()), "404");

        // Codes: never cleared by anything but a clear request, and the result is re-read from the car.
        same(post("/codes", "", true), "{\"codes\":[\"P0611\",\"P0505\",\"U0100\"]}");
        same(post("/codes/clear", "", false), "404");
        same(String.valueOf(clears), "0");
        same(post("/codes/clear", "", true), "{\"codes\":[]}");
        same(String.valueOf(clears), "1");
        // Logging
        same(post("/log/off", "", true), "Nothing was recorded");
        same(post("/log/on", "", false), "404");
        post("/log/on", "", true);
        Thread.sleep(1500);
        String saved = post("/log/off", "", true);
        if (!saved.matches("Saved on the phone: Download/FlashPro/FlashPro-[\\d-]+\\.csv")) throw new AssertionError(saved);
        String[] rows = host.file.toString("UTF-8").split("\r\n");
        if (!rows[0].startsWith("\uFEFFTime (s),RPM,Channel 0x101 (km/h),Channel 0x102,MAP (kPa),")) throw new AssertionError(rows[0]);
        if (rows.length < 10) throw new AssertionError("only " + rows.length + " rows");
        for (String row : rows) eq(row.split(",", -1).length, CH.length + 1);
        // Layout round trip
        post("/layout", "{\"shift\":6800}", true);
        same(new BufferedReader(new InputStreamReader(new URL("http://127.0.0.1:8080/layout").openStream())).readLine(), "{\"shift\":6800}");
        if (Hd.codes(new byte[] {0, 0, 0}) != null) throw new AssertionError("failed read shown as no codes");

        try { // garbage must disconnect, not show wrong numbers
            Hd.ask(new DataInputStream(new ByteArrayInputStream(new byte[] {0x41, 0x42, 1, 1})), new ByteArrayOutputStream(), Hd.INFO);
            throw new AssertionError("accepted garbage");
        } catch (IOException expected) { }
        System.out.println("ALL CHECKS PASSED");
        System.exit(0);
    }

    static void serve() throws Exception {
        Web web = new Web(new String(Files.readAllBytes(Paths.get("assets/index.html")), "UTF-8"),
                new String(Files.readAllBytes(Paths.get("assets/channels.txt")), "UTF-8"), new Host());
        while (true) { try { device(web, 2); } catch (IOException e) { web.status("FlashPro not connected, retrying"); Thread.sleep(2000); } }
    }

    /** A fake FlashPro on a local socket; ignition is off for the first `offAsks` info requests. */
    static void device(Web sink, int offAsks) throws Exception {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                long t0 = System.currentTimeMillis(); int asks = 0; byte[] q = new byte[4];
                while (true) {
                    in.readFully(q);
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    boolean clear = q[1] == Hd.CLEAR_CODES;
                    if (clear) { clears++; stored = 0; s.getOutputStream().write(new byte[] {0, 0x20, 4, 0, 1}); continue; } // as printed in the spec
                    if (q[1] == Hd.CODES) { b.write(1); b.write(stored); b.write(0); int[] c = {0x611, 0x505, 0xC100};
                        for (int i = 0; i < 20; i++) { int v = i < stored ? c[i] : 0; b.write(v); b.write(v >> 8); } }
                    else if (q[1] == Hd.INFO) { b.write(0xC2); b.write(asks++ < offAsks ? 0 : 1); }
                    else if (q[1] == Hd.CHANNELS) for (int[] c : CH) { b.write(c[0]); b.write(c[0] >> 8); b.write(c[1]); }
                    else if (q[1] == Hd.DATA) {
                        double p = ((System.currentTimeMillis() - t0) % 6000) / 6000.0; // a pull, over and over
                        int[] raw = {(int) ((1500 + 5700 * p) * 4), (int) ((30 + 70 * p) * 160.9), 3, (int) ((101 + 160 * Math.min(1, p * 2)) * 10),
                            (int) ((1.5 + 3.4 * p) * 51.2), 88, 192, 202, 164, (int) (32768 * (1 - .2 * p)), (int) (32768 * (1 - .2 * p)), 131, 124, p > .8 ? 4 : 0, 65500};
                        for (int i = 0; i < CH.length; i++) { b.write(raw[i]); if (Hd.width(CH[i][1]) == 2) b.write(raw[i] >> 8); }
                    } else throw new IOException("the app sent a command it never should: " + q[1]);
                    int n = b.size() + 4;
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    o.write(0); o.write(q[1]); o.write(n); o.write(n >> 8); o.write(b.toByteArray());
                    byte[] all = o.toByteArray(); // split the reply the way Bluetooth does
                    s.getOutputStream().write(all, 0, 3); s.getOutputStream().flush(); s.getOutputStream().write(all, 3, all.length - 3);
                }
            } catch (IOException e) { System.out.println("fake device closed: " + e.getMessage()); }
        }).start();
        try (Socket s = new Socket(ss.getInetAddress(), ss.getLocalPort())) { Hd.run(s.getInputStream(), s.getOutputStream(), sink); }
    }

    static int stored = 3, clears;

    static class Host implements Web.Host {
        String layout = ""; ByteArrayOutputStream file;
        public String layout() { return layout; }
        public void saveLayout(String s) { layout = s; }
        public OutputStream newLog(String n) { return file = new ByteArrayOutputStream(); }
    }

    static String post(String path, String body, boolean ours) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:8080" + path).openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        if (ours) c.setRequestProperty("X-Relay", "1");
        c.getOutputStream().write(body.getBytes());
        if (c.getResponseCode() != 200) return "" + c.getResponseCode();
        return new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8")).readLine();
    }

    static void eq(double a, double b) { if (Math.abs(a - b) > 1e-6) throw new AssertionError(a + " != " + b); }
    static void same(String a, String b) { if (!a.equals(b)) throw new AssertionError(a + " != " + b); }
}
