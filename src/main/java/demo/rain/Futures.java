package demo.rain;

import java.io.IOException;
import java.nio.file.Path;
import java.util.SplittableRandom;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import ai.beestream.jitnn.Grad;
import ai.beestream.jitnn.Tensor;

/** Several possible next hours at once: each starts from its own noise and walks where the network points. */
final class Futures implements AutoCloseable {

    static final int COUNT = 8;
    private static final int NEXT = Network.NEXT * Network.DOTS;
    private static final int SEEN = Network.SEEN * Network.DOTS;

    private final Network network = new Network();

    Futures(Path weights) throws IOException {
        network.train(false);
        Training.load(network, weights);
    }

    /**
     * @param seen what {@link Training#example} gives: the past, and the rain carried on, from 0 to 255
     * @param look sees the futures after every step, from 0 to 255, one behind the other; false stops
     * @return the futures, or null if stopped
     */
    float[] imagine(float[] seen, long seed, int steps, Predicate<float[]> look) {
        var known = new float[COUNT * SEEN];
        var change = new float[COUNT * NEXT];
        IntStream.range(0, COUNT).parallel().forEach(i -> {
            var random = new SplittableRandom(seed * 1000 + i);
            for (int k = 0; k < SEEN; k++) {
                known[i * SEEN + k] = seen[k] / 64;
            }
            for (int k = 0; k < NEXT; k++) {
                change[i * NEXT + k] = (float) random.nextGaussian();
            }
        });
        // tag::futures[]
        for (int step = 0; step < steps; step++) {
            float time = (float) step / steps;
            float[] direction = Grad.inference(() -> network.forward(pictures(change, Network.NEXT), pictures(known, Network.SEEN), times(time))).toFloatArray();
            for (int k = 0; k < change.length; k++) {
                change[k] += direction[k] / steps;
            }
            if (look != null && !look.test(rain(seen, change))) {
                return null;
            }
        }
        return rain(seen, change);
        // end::futures[]
    }

    /** The network speaks of what the motion alone gets wrong. */
    private static float[] rain(float[] seen, float[] change) {
        var rain = new float[change.length];
        IntStream.range(0, COUNT).parallel().forEach(i -> {
            for (int k = 0; k < NEXT; k++) {
                float value = seen[Network.PAST * Network.DOTS + k] + Training.SCALE * change[i * NEXT + k];
                rain[i * NEXT + k] = value < 4 ? 0 : Math.min(value, 255); // less than a sprinkle is dry
            }
        });
        return rain;
    }

    private static Tensor pictures(float[] dots, int layers) {
        return Tensor.of(dots, COUNT, layers, Network.SIDE, Network.SIDE);
    }

    private static Tensor times(float time) {
        var times = new float[COUNT * Network.TIMES];
        for (int i = 0; i < COUNT; i++) {
            Network.describe(time, times, i * Network.TIMES);
        }
        return Tensor.of(times, COUNT, Network.TIMES);
    }

    @Override
    public void close() {
        network.close();
    }
}
