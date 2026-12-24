package demo.rain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** A day of radar pictures in one file, to learn from: 144 lengths, then 144 zipped pictures. */
final class Archive {

    static final int PICTURES = 24 * 60 / Radar.MINUTES;

    private Archive() {
    }

    static void make(LocalDate day, Path folder, int threads) throws Exception {
        var file = folder.resolve(day + ".rain");
        if (Files.exists(file)) {
            return;
        }
        try (var pool = Executors.newFixedThreadPool(threads)) {
            var parts = IntStream.range(0, PICTURES).mapToObj(i -> pool.submit(() -> zipped(day, i))).toList();
            try (var out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(folder.resolve(day + ".part"))))) {
                for (Future<byte[]> part : parts) {
                    out.writeInt(part.get().length);
                }
                for (Future<byte[]> part : parts) {
                    out.write(part.get());
                }
            }
        }
        Files.move(folder.resolve(day + ".part"), file);
        System.out.printf("%s: %d MB%n", day, Files.size(file) >> 20);
    }

    private static byte[] zipped(LocalDate day, int i) throws InterruptedException {
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                byte[] squares = Radar.fetch(day.atStartOfDay().plusMinutes((long) i * Radar.MINUTES));
                if (squares == null) {
                    return new byte[0];
                }
                var deflater = new Deflater(6);
                deflater.setInput(squares);
                deflater.finish();
                var out = new byte[squares.length + 1000];
                int size = deflater.deflate(out);
                deflater.end();
                return java.util.Arrays.copyOf(out, size);
            } catch (IOException e) {
                Thread.sleep(1000L << attempt);
            }
        }
        return new byte[0]; // a gap; examples with a gap are not used
    }

    /** @return all pictures of a day; null where one is missing */
    static byte[][] read(Path file) throws Exception {
        var pictures = new byte[PICTURES][];
        try (var in = new java.io.DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(file)))) {
            var lengths = new int[PICTURES];
            for (int i = 0; i < PICTURES; i++) {
                lengths[i] = in.readInt();
            }
            for (int i = 0; i < PICTURES; i++) {
                if (lengths[i] > 0) {
                    var inflater = new Inflater();
                    inflater.setInput(in.readNBytes(lengths[i]));
                    pictures[i] = new byte[Radar.WIDTH * Radar.HEIGHT];
                    inflater.inflate(pictures[i]);
                    inflater.end();
                }
            }
        }
        return pictures;
    }
}
