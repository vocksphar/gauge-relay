package relay.flashpro;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Hondata Bluetooth protocol v1.6. Everything sent is a read except CLEAR_CODES, which goes out only when the user asks. */
final class Hd {
    static final int INFO = 0x02, CODES = 0x20, CLEAR_CODES = 0x21, CHANNELS = 0x31, DATA = 0x35;

    interface Sink {
        void status(String s);
        void frame(byte[] channels, byte[] data);
        /** A command the user asked for, or 0. Each request is handed out once. */
        int takeCommand();
        void reply(byte[] body);
    }

    static void run(InputStream rawIn, OutputStream out, Sink sink) throws IOException, InterruptedException {
        DataInputStream in = new DataInputStream(rawIn);
        while (true) {
            byte[] info = ask(in, out, INFO);
            boolean ignition = info.length >= 2 && info[1] != 0;
            byte[] channels = ignition ? ask(in, out, CHANNELS) : new byte[0];
            if (channels.length < 3) {
                sink.status(ignition ? "Waiting for engine data" : "Ignition is off");
                Thread.sleep(1000);
                continue;
            }
            int need = dataSize(channels);
            int bad = 0;
            while (bad < 20) {
                int command = sink.takeCommand();
                if (command != 0) sink.reply(ask(in, out, command));
                byte[] data = ask(in, out, DATA);
                if (data.length < need) {
                    bad++;
                    Thread.sleep(100);
                    continue;
                }
                bad = 0;
                sink.frame(channels, data);
                Thread.sleep(40);
            }
        }
    }

    static byte[] ask(DataInputStream in, OutputStream out, int id) throws IOException {
        out.write(new byte[] {0, (byte) id, 4, 0});
        out.flush();
        int protocol = in.readUnsignedByte(), got = in.readUnsignedByte();
        int size = in.readUnsignedByte() | in.readUnsignedByte() << 8;
        boolean clear = id == CLEAR_CODES; // the spec's example answers a clear with the read id and leaves its result byte out of the size
        if (protocol != 0 || got != id && !(clear && got == CODES) || size < 4 || size > 4096)
            throw new IOException("Unexpected reply from the FlashPro");
        byte[] body = new byte[size - 4];
        in.readFully(body);
        if (clear && size == 4) {
            try { Thread.sleep(200); } catch (InterruptedException e) { throw new IOException(e); }
            while (in.available() > 0) in.read();
        }
        return body;
    }

    /** Trouble codes in a CODES reply, or null if the FlashPro reported a failure. */
    static List<String> codes(byte[] body) {
        if (body.length < 3 || body[0] == 0) return null;
        List<String> l = new ArrayList<>();
        int n = (body[1] & 255) | (body[2] & 255) << 8;
        for (int i = 0; i < n && 4 + 2 * i < body.length; i++) {
            int c = (body[3 + 2 * i] & 255) | (body[4 + 2 * i] & 255) << 8;
            l.add("PCBU".charAt(c >> 14) + String.format(Locale.US, "%04X", c & 0x3FFF));
        }
        return l;
    }

    static int width(int sizeType) {
        int s = sizeType & 0xC0;
        return s == 0xC0 ? 4 : s == 0x80 ? 2 : 1;
    }

    static int dataSize(byte[] channels) {
        int n = 0;
        for (int i = 0; i + 2 < channels.length; i += 3) n += width(channels[i + 2]);
        return n;
    }

    /** {"256":[value,raw,type],...} keyed by decimal channel id. */
    static String json(byte[] channels, byte[] data) {
        StringBuilder b = new StringBuilder("{");
        int at = 0;
        for (int i = 0; i + 2 < channels.length; i += 3) {
            int cid = id(channels, i);
            int w = width(channels[i + 2]), type = channels[i + 2] & 0x3F;
            long raw = raw(data, at, w);
            at += w;
            if (b.length() > 1) b.append(',');
            b.append('"').append(cid).append("\":[")
             .append(String.format(Locale.US, "%.3f", value(type, raw, w))).append(',')
             .append(raw).append(',').append(type).append(']');
        }
        return b.append('}').toString();
    }

    static int id(byte[] channels, int i) { return (channels[i] & 255) | (channels[i + 1] & 255) << 8; }

    static double[] values(byte[] channels, byte[] data) {
        double[] v = new double[channels.length / 3];
        int at = 0;
        for (int i = 0; i < v.length; i++) {
            int w = width(channels[i * 3 + 2]);
            v[i] = value(channels[i * 3 + 2] & 0x3F, raw(data, at, w), w);
            at += w;
        }
        return v;
    }

    private static long raw(byte[] data, int at, int width) {
        long raw = 0;
        for (int k = 0; k < width; k++) raw |= (data[at + k] & 255L) << (8 * k);
        return raw;
    }

    static String unit(int type) {
        switch (type) {
            case 0x04: return "km/h";
            case 0x05: case 0x06: return "kPa";
            case 0x07: case 0x11: case 0x12: case 0x13: return "%";
            case 0x08: return "ms";
            case 0x09: case 0x0B: return "deg";
            case 0x10: return "F";
            case 0x18: case 0x19: return "V";
            case 0x21: return "mm";
            default: return "";
        }
    }

    static double value(int type, long raw, int width) {
        long signed = raw << (64 - 8 * width) >> (64 - 8 * width);
        switch (type) {
            case 0x03: return raw * 0.25;            // rpm
            case 0x04: return raw * 0.01;            // km/h
            case 0x05: return raw / 10.0;            // mbar -> kPa
            case 0x06: return raw * 0.5;             // kPa; spec also says lsb=1, the page checks barometer
            case 0x07: return raw / 2.0 - 10;        // throttle %
            case 0x08: return raw / 1000.0;          // ms
            case 0x09: return (raw - 20) / 2.0;      // degrees
            case 0x0B: return raw / 4.0;             // retard; the spec's sample code says /2, its two tables say /4
            case 0x11: return raw / 2.56;            // %
            case 0x12: return (raw - 128) / 1.28;    // signed %
            case 0x13: return raw * 0.01;            // %
            case 0x18: return raw * 5 / 256.0;       // 0-5 V
            case 0x19: return 6 + raw / 20.0;        // battery V
            case 0x1E: return raw / 32768.0;         // lambda
            case 0x21: return raw / 1000.0;          // mm
            case 0x23: return signed;
            case 0x24: return signed / 100.0;
            default: return raw;                     // temp in F, numbers, bits, and types the spec gives no scale for
        }
    }
}
