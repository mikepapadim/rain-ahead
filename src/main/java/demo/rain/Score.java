package demo.rain;

import java.nio.file.Path;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * How good are the futures, on days that the network has never seen? Not needed to run the demo.
 *
 * <p>A single forecast cannot say "perhaps", and measures for chances punish it for that. So the network also has to beat
 * a rival that can: eight futures in which the rain keeps moving, each with its own error in speed and strength.
 */
final class Score {

    private static final int NEXT = Network.NEXT;
    private static final int COUNT = Futures.COUNT;
    private static final float[] LIMITS = {1, 5}; // millimetres an hour

    /** What one way to forecast got right and wrong. */
    private static final class Sums {
        final String name;
        final double[] crps = new double[NEXT];
        final double[] brier = new double[LIMITS.length];
        final double[][] hits = new double[LIMITS.length][3]; // hits, misses, false alarms

        Sums(String name) {
            this.name = name;
        }

        /** @param futures in millimetres an hour, one behind the other @param truth what came */
        void add(float[][] futures, float[] truth) {
            int count = futures.length;
            for (int at = 0; at < truth.length; at++) {
                double off = 0;
                double apart = 0;
                for (int i = 0; i < count; i++) {
                    off += Math.abs(futures[i][at] - truth[at]);
                    for (int j = 0; j < i; j++) {
                        apart += Math.abs(futures[i][at] - futures[j][at]);
                    }
                }
                crps[at / Network.DOTS] += off / count - (count == 1 ? 0 : apart / (count * (count - 1.0))); // fair to a small number of futures
                for (int limit = 0; limit < LIMITS.length; limit++) {
                    double chance = 0;
                    for (float[] future : futures) {
                        chance += future[at] >= LIMITS[limit] ? 1.0 / count : 0;
                    }
                    boolean rains = truth[at] >= LIMITS[limit];
                    boolean said = chance >= 0.5;
                    if (said || rains) {
                        hits[limit][said && rains ? 0 : rains ? 1 : 2]++;
                    }
                    brier[limit] += (chance - (rains ? 1 : 0)) * (chance - (rains ? 1 : 0));
                }
            }
        }

        void print(int places) {
            double dots = (double) places * Network.DOTS;
            var line = new StringBuilder(String.format("%-28s", name));
            for (double sum : crps) {
                line.append(String.format(" %.3f", sum / dots));
            }
            for (int limit = 0; limit < LIMITS.length; limit++) {
                double[] h = hits[limit];
                line.append(String.format(" | %.4f %.3f", brier[limit] / dots / NEXT, h[0] / (h[0] + h[1] + h[2])));
            }
            System.out.println(line);
        }
    }

    private Score() {
    }

    /**
     * @param weights of the network, or null for only the simple forecasts
     * @param speeds errors in speed to try for the rival, in squares in ten minutes
     * @param strengths errors in strength to try for it; they grow with time
     */
    static void run(List<Path> files, Path weights, int places, int steps, float[] speeds, float[] strengths) throws Exception {
        var days = Training.days(files);
        var random = new SplittableRandom(7);
        var stays = new Sums("nothing changes");
        var moves = new Sums("keeps moving");
        var network = new Sums("the network, 8 futures");
        var rivals = new Sums[speeds.length * strengths.length];
        for (int r = 0; r < rivals.length; r++) {
            rivals[r] = new Sums(String.format("moving, 8 ways (%.2f, %.2f)", speeds[r / strengths.length], strengths[r % strengths.length]));
        }
        try (var futures = weights == null ? null : new Futures(weights)) {
            for (int n = 0; n < places; n++) {
                var place = Training.place(days, random);
                var example = place.example();
                float[] truth = rain(example.next(), 0);
                var now = new float[truth.length];
                for (int p = 0; p < NEXT; p++) {
                    System.arraycopy(rain(example.seen(), Storm.NOW * Network.DOTS), 0, now, p * Network.DOTS, Network.DOTS);
                }
                stays.add(new float[][] {now}, truth);
                moves.add(new float[][] {rain(example.seen(), Network.PAST * Network.DOTS)}, truth);
                int seed = n;
                IntStream.range(0, rivals.length).parallel().forEach(r -> rivals[r].add(ways(place, speeds[r / strengths.length], strengths[r % strengths.length], seed), truth));
                if (futures != null) {
                    float[] all = futures.imagine(example.seen(), n, steps, null);
                    var each = new float[COUNT][];
                    for (int i = 0; i < COUNT; i++) {
                        each[i] = rain(all, i * truth.length);
                    }
                    network.add(each, truth);
                }
            }
        }
        System.out.printf("%d places on %d days. CRPS in mm an hour after 10 to 60 minutes | from 1 mm an hour: Brier, overlap | from 5 mm an hour: the same%n", places, days.size());
        stays.print(places);
        moves.print(places);
        for (var rival : rivals) {
            rival.print(places);
        }
        if (weights != null) {
            network.print(places);
        }
    }

    /** The rain keeps moving, but nobody knows exactly how fast, and it grows or fades. */
    private static float[][] ways(Training.Place place, float speed, float strength, int seed) {
        var random = new SplittableRandom(seed);
        var result = new float[COUNT][];
        float[] ways = place.day().ways()[place.now()];
        for (int i = 0; i < COUNT; i++) {
            float right = speed * (float) random.nextGaussian();
            float down = speed * (float) random.nextGaussian();
            float more = strength * (float) random.nextGaussian();
            var own = new float[ways.length];
            for (int k = 0; k < ways.length; k += 2) {
                own[k] = ways[k] + right;
                own[k + 1] = ways[k + 1] + down;
            }
            var packed = new float[NEXT * Network.DOTS];
            Drift.carry(place.day().pictures()[place.now()], own, place.left(), place.top(), Network.SIDE, NEXT, packed, 0);
            result[i] = rain(packed, 0);
            for (int k = 0; k < packed.length; k++) {
                result[i][k] *= (float) Math.exp(more * Math.sqrt((k / Network.DOTS + 1) / 6.0));
            }
        }
        return result;
    }

    /** Six pictures, or one if there are no more, in millimetres an hour. */
    private static float[] rain(float[] packed, int from) {
        var rain = new float[Math.min(packed.length - from, NEXT * Network.DOTS)];
        for (int k = 0; k < rain.length; k++) {
            rain[k] = Radar.unpack(packed[from + k]);
        }
        return rain;
    }
}
