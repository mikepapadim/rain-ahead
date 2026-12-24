package demo.rain;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.stream.IntStream;

import ai.beestream.jitnn.F;
import ai.beestream.jitnn.Tensor;
import ai.beestream.jitnn.io.StateDict;
import ai.beestream.jitnn.nn.optim.Adam;
import ai.beestream.jitnn.nn.optim.LRScheduler;

/** Trains the network on the GPU, on stormy days from NOAA's archive. Not needed to run the demo. */
final class Training {

    private static final int BATCH = 16;
    private static final int EVERY = 20; // steps between looks at the weights, for their average
    /** What motion alone gets wrong is small; this makes it about as large as the noise. */
    static final float SCALE = 24;

    /** @param ways the drift for every picture that has two before it */
    record Day(byte[][] pictures, float[][] ways) {

        boolean whole(int now) {
            for (int i = now - Network.PAST + 1; i <= now + Network.NEXT; i++) {
                if (i < 0 || i >= pictures.length || pictures[i] == null) {
                    return false;
                }
            }
            return true;
        }
    }

    /** @param seen the past and the rain carried on @param next what came, in the same units, 0 to 255 */
    record Example(float[] seen, float[] next) {
    }

    private record Batch(float[] noisy, float[] seen, float[] times, float[] direction) {
    }

    private Training() {
    }

    static List<Day> days(List<Path> files) throws Exception {
        var days = new ArrayList<Day>();
        try (var drift = new Drift()) {
            for (Path file : files) {
                byte[][] pictures = Archive.read(file);
                var ways = new float[pictures.length][];
                for (int i = 2; i < pictures.length; i++) {
                    if (pictures[i] != null && pictures[i - 1] != null && pictures[i - 2] != null) {
                        ways[i] = drift.find(new byte[][] {pictures[i - 2], pictures[i - 1], pictures[i]});
                    }
                }
                days.add(new Day(pictures, ways));
            }
        }
        return days;
    }

    /** @param now the last picture that is known */
    record Place(Day day, int now, int left, int top) {

        Example example() {
            return Training.example(day.pictures, day.ways[now], now, left, top, true);
        }
    }

    /** Some place where it rains, at some time. */
    static Place place(List<Day> days, SplittableRandom random) {
        while (true) {
            Day day = days.get(random.nextInt(days.size()));
            int now = random.nextInt(Network.PAST - 1, Archive.PICTURES - Network.NEXT);
            if (!day.whole(now)) {
                continue;
            }
            for (int attempt = 0; attempt < 200; attempt++) {
                int x = random.nextInt(Radar.WIDTH);
                int y = random.nextInt(Radar.HEIGHT);
                if ((day.pictures[now][y * Radar.WIDTH + x] & 255) > 50) {
                    int left = Math.clamp(x - random.nextInt(16, Network.SIDE - 16), 0, Radar.WIDTH - Network.SIDE);
                    int top = Math.clamp(y - random.nextInt(16, Network.SIDE - 16), 0, Radar.HEIGHT - Network.SIDE);
                    return new Place(day, now, left, top);
                }
            }
        }
    }

    static Example example(byte[][] pictures, float[] ways, int now, int left, int top, boolean next) {
        int side = Network.SIDE;
        var seen = new float[Network.SEEN * Network.DOTS];
        var after = next ? new float[Network.NEXT * Network.DOTS] : null;
        for (int p = 0; p < Network.PAST; p++) {
            cut(pictures[now - Network.PAST + 1 + p], left, top, seen, p);
        }
        Drift.carry(pictures[now], ways, left, top, side, Network.NEXT, seen, Network.PAST * Network.DOTS);
        for (int p = 0; next && p < Network.NEXT; p++) {
            cut(pictures[now + 1 + p], left, top, after, p);
        }
        return new Example(seen, after);
    }

    private static void cut(byte[] picture, int left, int top, float[] to, int p) {
        for (int i = 0; i < Network.DOTS; i++) {
            to[p * Network.DOTS + i] = picture[(top + i / Network.SIDE) * Radar.WIDTH + left + i % Network.SIDE] & 255;
        }
    }

    static void run(List<Path> files, Path before, int steps, float speed, Path result) throws Exception {
        var days = days(files);
        var network = new Network();
        if (before != null) {
            load(network, before);
        }
        var weights = network.parameters();
        var optimizer = Adam.adamW(weights, speed, 0.01f);
        var rate = LRScheduler.warmupCosine(optimizer, Math.min(500, steps / 10), steps, 0.02f);
        System.out.printf("%,d parameters, %d days, %,d steps%n", network.parameterCount(), days.size(), steps);
        var ready = new ArrayBlockingQueue<Batch>(16);
        for (int thread = 0; thread < 8; thread++) {
            var random = new SplittableRandom(before == null ? 42 + thread : 4242 + thread);
            Thread.ofPlatform().daemon().start(() -> {
                while (true) {
                    try {
                        ready.put(batch(days, random));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
        }
        float[][] average = null;
        double sum = 0;
        long start = System.nanoTime();
        int report = Math.max(1, Math.min(500, steps / 5));
        for (int step = 1; step <= steps; step++) {
            Batch batch = ready.take();
            Tensor guess = network.forward(pictures(batch.noisy, Network.NEXT), pictures(batch.seen, Network.SEEN), Tensor.of(batch.times, BATCH, Network.TIMES));
            Tensor loss = F.mseLoss(guess, pictures(batch.direction, Network.NEXT));
            loss.backward();
            optimizer.clipGradNorm(1f);
            optimizer.step();
            sum += loss.item();
            optimizer.zeroGrad();
            rate.step();
            if (step % EVERY == 0 && step >= steps / 4) {
                average = blend(average, weights, 0.985f);
            }
            if (step % report == 0) {
                System.out.printf("step %,d: loss %.4f, %.1f ms a step%n", step, sum / report, (System.nanoTime() - start) / 1e6 / report);
                sum = 0;
                if (step % 5000 == 0) {
                    save(average, weights, result);
                }
                start = System.nanoTime();
            }
        }
        save(average, weights, result);
        System.out.println("saved " + result.toAbsolutePath());
    }

    private static Tensor pictures(float[] dots, int layers) {
        return Tensor.of(dots, BATCH, layers, Network.SIDE, Network.SIDE);
    }

    private static Batch batch(List<Day> days, SplittableRandom random) {
        int next = Network.NEXT * Network.DOTS;
        int seen = Network.SEEN * Network.DOTS;
        var batch = new Batch(new float[BATCH * next], new float[BATCH * seen], new float[BATCH * Network.TIMES], new float[BATCH * next]);
        for (int i = 0; i < BATCH; i++) {
            var example = place(days, random).example();
            int turn = random.nextInt(4); // the same storm in a mirror
            float time = (float) (1 / (1 + Math.exp(-random.nextGaussian())));
            Network.describe(time, batch.times, i * Network.TIMES);
            for (int k = 0; k < seen; k++) {
                batch.seen[i * seen + k] = example.seen[mirror(k, turn)] / 64;
            }
            for (int k = 0; k < next; k++) {
                int from = mirror(k, turn);
                float change = (example.next[from] - example.seen[Network.PAST * Network.DOTS + from]) / SCALE;
                float noise = (float) random.nextGaussian();
                batch.noisy[i * next + k] = (1 - time) * noise + time * change;
                batch.direction[i * next + k] = change - noise;
            }
        }
        return batch;
    }

    private static int mirror(int k, int turn) {
        int dot = k % Network.DOTS;
        int x = dot % Network.SIDE;
        int y = dot / Network.SIDE;
        x = (turn & 1) != 0 ? Network.SIDE - 1 - x : x;
        y = (turn & 2) != 0 ? Network.SIDE - 1 - y : y;
        return k - dot + y * Network.SIDE + x;
    }

    private static float[][] blend(float[][] average, List<Tensor> weights, float keep) {
        var now = weights.stream().map(Tensor::toFloatArray).toArray(float[][]::new);
        if (average == null) {
            return now;
        }
        IntStream.range(0, now.length).parallel().forEach(i -> {
            for (int k = 0; k < now[i].length; k++) {
                average[i][k] = keep * average[i][k] + (1 - keep) * now[i][k];
            }
        });
        return average;
    }

    /** In half precision: half the size, and no visible difference. */
    private static void save(float[][] average, List<Tensor> weights, Path file) throws IOException {
        var values = average == null ? blend(null, weights, 0) : average; // all of them before the first new tensor, which may take over a buffer
        var state = new StateDict();
        for (int i = 0; i < weights.size(); i++) {
            state.put("weights." + i, Tensor.of(values[i].clone(), weights.get(i).shape().dims()).half());
        }
        state.save(file);
    }

    static void load(Network network, Path file) throws IOException {
        var state = StateDict.load(file);
        var weights = network.parameters();
        for (int i = 0; i < weights.size(); i++) {
            weights.get(i).copyFrom(state.tensor("weights." + i).toFloatArray());
        }
    }
}
