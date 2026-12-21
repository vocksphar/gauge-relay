package relay.flashpro;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

/** One CSV file: every channel the FlashPro reports, one row per reading. */
final class Log {
    final String name;
    final byte[] channels;
    private final BufferedWriter out;
    private final long start = System.nanoTime();
    private long flushed = start;

    Log(String name, OutputStream file, byte[] channels, Map<Integer, String> names) throws IOException {
        this.name = name;
        this.channels = channels;
        out = new BufferedWriter(new OutputStreamWriter(file, "UTF-8"));
        StringBuilder b = new StringBuilder("\uFEFFTime (s)");
        for (int i = 0; i + 2 < channels.length; i += 3) {
            int cid = Hd.id(channels, i);
            String n = names.get(cid), u = Hd.unit(channels[i + 2] & 0x3F);
            b.append(',').append(n == null ? "Channel 0x" + Integer.toHexString(cid) : n);
            if (!u.isEmpty()) b.append(" (").append(u).append(')');
        }
        out.write(b.append("\r\n").toString());
    }

    boolean fits(byte[] other) { return Arrays.equals(channels, other); }

    int seconds() { return (int) ((System.nanoTime() - start) / 1_000_000_000L); }

    void row(byte[] data) throws IOException {
        long now = System.nanoTime();
        StringBuilder b = new StringBuilder(String.format(Locale.US, "%.3f", (now - start) / 1e9));
        for (double v : Hd.values(channels, data)) b.append(',').append(String.format(Locale.US, "%.3f", v));
        out.write(b.append("\r\n").toString());
        if (now - flushed > 1_000_000_000L) { // lose a second at most if the phone dies
            out.flush();
            flushed = now;
        }
    }

    void close() throws IOException { out.close(); }
}
