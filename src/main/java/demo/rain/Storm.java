package demo.rain;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Pictures of the whole country, ten minutes apart. The first four are the past; a storm from the archive also has the six that came. */
record Storm(LocalDateTime time, byte[][] pictures) {

    static final int NOW = Network.PAST - 1;

    private static Storm live; // the newest that there was

    boolean known() {
        return pictures.length > Network.PAST;
    }

    byte[] now() {
        return pictures[NOW];
    }

    byte[][] last() {
        return new byte[][] {pictures[NOW - 2], pictures[NOW - 1], pictures[NOW]};
    }

    static Storm read(LocalDateTime time, InputStream from) throws IOException {
        try (var in = new DataInputStream(from)) {
            var pictures = new byte[in.readInt()][];
            for (int i = 0; i < pictures.length; i++) {
                var inflater = new Inflater();
                inflater.setInput(in.readNBytes(in.readInt()));
                pictures[i] = new byte[Radar.WIDTH * Radar.HEIGHT];
                inflater.inflate(pictures[i]);
                inflater.end();
            }
            return new Storm(time, pictures);
        } catch (DataFormatException e) {
            throw new IOException(e);
        }
    }

    void write(OutputStream to) throws IOException {
        try (var out = new DataOutputStream(to)) {
            out.writeInt(pictures.length);
            for (byte[] picture : pictures) {
                var deflater = new Deflater(9);
                deflater.setInput(picture);
                deflater.finish();
                var zipped = new byte[picture.length + 1000];
                int size = deflater.deflate(zipped);
                deflater.end();
                out.writeInt(size);
                out.write(zipped, 0, size);
            }
        }
    }

    /** The last half hour. Asks NOAA only if there can be a newer picture. */
    static synchronized Storm live() throws IOException, InterruptedException {
        var minute = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MINUTES);
        for (int late = 3; late < 30; late += 2) { // pictures appear a few minutes after their time
            var newest = minute.minusMinutes(late);
            newest = newest.minusMinutes(newest.getMinute() % 2);
            if (live != null && !newest.isAfter(live.time.plusMinutes(3))) {
                return live;
            }
            var pictures = fetch(newest);
            if (pictures != null) {
                live = new Storm(newest, pictures);
                return live;
            }
        }
        throw new IOException("the radar archive has no new pictures");
    }

    private static byte[][] fetch(LocalDateTime newest) throws IOException, InterruptedException {
        byte[] now = Radar.fetch(newest);
        if (now == null) {
            return null;
        }
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<byte[]>> parts = new ArrayList<>();
            for (int i = 0; i < NOW; i++) {
                var time = newest.minusMinutes((long) (NOW - i) * Radar.MINUTES);
                parts.add(threads.submit(() -> Radar.fetch(time)));
            }
            var pictures = new byte[Network.PAST][];
            pictures[NOW] = now;
            for (int i = 0; i < NOW; i++) {
                pictures[i] = parts.get(i).get();
                if (pictures[i] == null) {
                    return null;
                }
            }
            return pictures;
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        }
    }
}
