package demo.rain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.List;
import java.util.SplittableRandom;

import ai.beestream.jitnn.Backend;
import ai.beestream.jitnn.Grad;
import ai.beestream.jitnn.JitnnRuntime;
import ai.beestream.jitnn.Tensor;
import org.junit.jupiter.api.Test;

/** Needs a GPU. */
class RainTest {

    /** Round showers all over the country, moved by whole squares. */
    private static byte[] showers(int right, int down) {
        var picture = new byte[Radar.WIDTH * Radar.HEIGHT];
        var random = new SplittableRandom(3);
        for (int shower = 0; shower < 2500; shower++) {
            int x = random.nextInt(Radar.WIDTH) + right;
            int y = random.nextInt(Radar.HEIGHT) + down;
            int size = random.nextInt(3, 9);
            for (int v = Math.max(0, y - size); v < Math.min(Radar.HEIGHT, y + size); v++) {
                for (int u = Math.max(0, x - size); u < Math.min(Radar.WIDTH, x + size); u++) {
                    int rain = (int) (180 - 180 * Math.hypot(u - x, v - y) / size);
                    int i = v * Radar.WIDTH + u;
                    picture[i] = (byte) Math.max(picture[i] & 255, rain);
                }
            }
        }
        return picture;
    }

    @Test
    void theKernelSeesWhereTheRainGoes() throws Exception {
        try (var drift = new Drift()) {
            float[] ways = drift.find(new byte[][] {showers(0, 0), showers(5, -3), showers(10, -6)});
            for (int y = 8; y < Drift.DOWN - 8; y++) { // at the edge of the map nobody knows what comes in
                for (int x = 8; x < Drift.ACROSS - 8; x++) {
                    assertEquals(5, ways[2 * (y * Drift.ACROSS + x)], 0.2f);
                    assertEquals(-3, ways[2 * (y * Drift.ACROSS + x) + 1], 0.2f);
                }
            }
        }
    }

    @Test
    void theRainIsCarriedOn() {
        byte[] last = showers(0, 0);
        var ways = new float[2 * Drift.ACROSS * Drift.DOWN];
        for (int i = 0; i < ways.length; i += 2) {
            ways[i] = 2;
            ways[i + 1] = 1;
        }
        var next = new float[3 * Network.DOTS];
        Drift.carry(last, ways, 600, 300, Network.SIDE, 3, next, 0);
        for (int p = 0; p < 3; p++) {
            for (int k = 0; k < Network.DOTS; k += 7) {
                int x = 600 + k % Network.SIDE - 2 * (p + 1);
                int y = 300 + k / Network.SIDE - (p + 1);
                assertEquals(last[y * Radar.WIDTH + x] & 255, next[p * Network.DOTS + k], 1e-3f);
            }
        }
    }

    @Test
    void theNetworkOnTheGpuAgreesWithPlainJava() throws Exception {
        var random = new SplittableRandom(5);
        var noisy = new float[Network.NEXT * Network.DOTS];
        var seen = new float[Network.SEEN * Network.DOTS];
        for (int i = 0; i < seen.length; i++) {
            seen[i] = (float) Math.max(0, Math.sin(i % Network.SIDE * 0.1) + Math.sin(i / Network.SIDE * 0.07));
        }
        for (int i = 0; i < noisy.length; i++) {
            noisy[i] = (float) random.nextGaussian();
        }
        assertArrayEquals(JitnnRuntime.with(Backend.REFERENCE, () -> answer(noisy, seen)), answer(noisy, seen), 5e-3f);
    }

    private static float[] answer(float[] noisy, float[] seen) {
        var network = new Network(); // the same weights each time
        var time = new float[Network.TIMES];
        Network.describe(0.4f, time, 0);
        return Grad.inference(() -> network.forward(Tensor.of(noisy, 1, Network.NEXT, Network.SIDE, Network.SIDE),
                Tensor.of(seen, 1, Network.SEEN, Network.SIDE, Network.SIDE), Tensor.of(time, 1, Network.TIMES))).toFloatArray();
    }

    /** The storms on the page are from days that the network was not trained on. */
    @Test
    void theFuturesAreBetterThanTheTwoSimpleForecasts() throws Exception {
        double stays = 0;
        double moves = 0;
        double possible = 0;
        try (var drift = new Drift(); var futures = Station.network()) {
            for (var entry : Station.ARCHIVE) {
                var storm = Storm.read(LocalDateTime.parse(entry.time()), RainTest.class.getResourceAsStream("/storms/" + entry.id()));
                float[] ways = drift.find(storm.last());
                var example = Training.example(storm.pictures(), ways, Storm.NOW, entry.x() - 64, entry.y() - 64, true);
                float[] all = futures.imagine(example.seen(), 1, Station.STEPS, null);
                int last = (Network.NEXT - 1) * Network.DOTS; // after an hour
                for (int k = 0; k < Network.DOTS; k++) {
                    float truth = Radar.unpack(example.next()[last + k]);
                    stays += Math.abs(truth - Radar.unpack(example.seen()[Storm.NOW * Network.DOTS + k]));
                    moves += Math.abs(truth - Radar.unpack(example.seen()[Network.PAST * Network.DOTS + last + k]));
                    double off = 0;
                    double apart = 0;
                    for (int i = 0; i < Futures.COUNT; i++) {
                        float one = Radar.unpack(all[i * Network.NEXT * Network.DOTS + last + k]);
                        off += Math.abs(one - truth);
                        for (int j = 0; j < i; j++) {
                            apart += Math.abs(one - Radar.unpack(all[j * Network.NEXT * Network.DOTS + last + k]));
                        }
                    }
                    possible += off / Futures.COUNT - apart / (Futures.COUNT * (Futures.COUNT - 1));
                }
            }
        }
        int dots = Station.ARCHIVE.size() * Network.DOTS;
        System.out.printf("after an hour, mm an hour: nothing changes %.3f, keeps moving %.3f, eight futures %.3f%n", stays / dots, moves / dots, possible / dots);
        assertTrue(possible < 0.8 * Math.min(stays, moves));
    }

    @Test
    void rainFitsIntoAByte() {
        assertEquals(0, Radar.pack(0));
        for (float rain : List.of(0.2f, 1f, 5f, 30f, 120f)) {
            assertEquals(rain, Radar.unpack(Radar.pack(rain)), 0.03f * rain + 0.02f);
        }
        assertEquals(255, Radar.pack(5000));
    }
}
