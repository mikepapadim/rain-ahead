package demo.rain;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Where is the rain going? Compares the last three pictures of the whole country, block by block. */
final class Drift implements AutoCloseable {

    static final int BLOCK = 16; // squares between two answers
    static final int ACROSS = Radar.WIDTH / BLOCK + 1;
    static final int DOWN = Radar.HEIGHT / BLOCK + 1;
    private static final int BLOCKS = ACROSS * DOWN;
    private static final int FAR = 8; // squares in ten minutes, which is a storm at 190 km an hour
    private static final int WAYS = (2 * FAR + 1) * (2 * FAR + 1);
    private static final int TEAM = 64; // GPU threads for each block

    // tag::drift[]
    /** A TornadoVM kernel in plain Java. 64 GPU threads take a block of the map and try 289 ways to push the old rain onto the new. */
    static void search(KernelContext gpu, FloatArray pictures, FloatArray ways, int width, int height) {
        float[] least = gpu.allocateFloatLocalArray(TEAM);
        int[] best = gpu.allocateIntLocalArray(TEAM);
        int me = gpu.localIdx;
        int block = gpu.groupIdx;
        int x = block % ACROSS * BLOCK;
        int y = block / ACROSS * BLOCK;
        float smallest = 1e30f;
        int found = 0;
        float wet = 0f;
        for (int way = me; way < WAYS; way += TEAM) {
            int dx = way % (2 * FAR + 1) - FAR;
            int dy = way / (2 * FAR + 1) - FAR;
            float wrong = 0f;
            float rain = 0f;
            for (int k = 0; k < 24 * 24; k++) { // every other square of 48 x 48
                int toX = x - 24 + 2 * (k % 24);
                int toY = y - 24 + 2 * (k / 24);
                float now = look(pictures, 2, toX, toY, width, height);
                float before = look(pictures, 1, toX - dx, toY - dy, width, height);
                float first = look(pictures, 0, toX - 2 * dx, toY - 2 * dy, width, height);
                wrong += TornadoMath.abs(now - before) + 0.5f * TornadoMath.abs(now - first);
                rain += now;
            }
            wrong += (0.002f * rain + 0.05f) * TornadoMath.sqrt((float) (dx * dx + dy * dy)); // if in doubt, not so fast
            if (wrong < smallest) {
                smallest = wrong;
                found = way;
            }
            wet = rain;
        }
        least[me] = smallest;
        best[me] = found;
        for (int half = TEAM / 2; half > 0; half /= 2) { // a knockout tournament
            gpu.localBarrier();
            if (me < half && least[me + half] < least[me]) {
                least[me] = least[me + half];
                best[me] = best[me + half];
            }
        }
        if (me == 0) {
            int winner = best[0];
            ways.set(3 * block, (float) (winner % (2 * FAR + 1) - FAR));
            ways.set(3 * block + 1, (float) (winner / (2 * FAR + 1) - FAR));
            ways.set(3 * block + 2, wet);
        }
    }

    private static float look(FloatArray pictures, int picture, int x, int y, int width, int height) {
        int inX = TornadoMath.min(TornadoMath.max(x, 0), width - 1);
        int inY = TornadoMath.min(TornadoMath.max(y, 0), height - 1);
        return pictures.get((picture * height + inY) * width + inX);
    }
    // end::drift[]

    private final FloatArray pictures = new FloatArray(3 * Radar.WIDTH * Radar.HEIGHT);
    private final FloatArray ways = new FloatArray(3 * BLOCKS);
    private final TornadoExecutionPlan plan;

    Drift() {
        var gpu = new KernelContext();
        var graph = new TaskGraph("drift").transferToDevice(DataTransferMode.EVERY_EXECUTION, pictures)
                .task("search", Drift::search, gpu, pictures, ways, Radar.WIDTH, Radar.HEIGHT).transferToHost(DataTransferMode.EVERY_EXECUTION, ways);
        var grid = new WorkerGrid1D(BLOCKS * TEAM);
        grid.setLocalWork(TEAM, 1, 1);
        plan = new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(new GridScheduler("drift.search", grid));
    }

    /** @param last three pictures, ten minutes apart @return for each block: squares to the right and down in ten minutes */
    float[] find(byte[][] last) {
        for (int p = 0; p < 3; p++) {
            for (int i = 0; i < last[p].length; i++) {
                pictures.set(p * last[p].length + i, (last[p][i] & 255) / 64f);
            }
        }
        plan.execute();
        return calm(ways.toHeapArray());
    }

    /** Neighbours agree on a direction; those with more rain have more to say. Where it is dry, those from further away decide. */
    static float[] calm(float[] ways) {
        var result = new float[2 * BLOCKS];
        var all = new float[BLOCKS];
        for (int reach : new int[] {2, 5, 14, 40}) {
            float[] sum = new float[3 * BLOCKS];
            for (int i = 0; i < BLOCKS; i++) {
                float rain = Math.min(ways[3 * i + 2], 60);
                sum[3 * i] = ways[3 * i] * rain;
                sum[3 * i + 1] = ways[3 * i + 1] * rain;
                sum[3 * i + 2] = rain;
            }
            sum = blur(blur(sum, reach, true), reach, false);
            float share = reach == 2 ? 1 : 1f / (reach * reach);
            for (int i = 0; i < BLOCKS; i++) {
                result[2 * i] += share * sum[3 * i];
                result[2 * i + 1] += share * sum[3 * i + 1];
                all[i] += share * sum[3 * i + 2];
            }
        }
        for (int i = 0; i < BLOCKS; i++) {
            result[2 * i] /= all[i] + 1e-3f;
            result[2 * i + 1] /= all[i] + 1e-3f;
        }
        return result;
    }

    private static float[] blur(float[] values, int reach, boolean along) {
        var result = new float[values.length];
        for (int y = 0; y < DOWN; y++) {
            for (int x = 0; x < ACROSS; x++) {
                float weights = 0;
                for (int k = -2 * reach; k <= 2 * reach; k++) {
                    int u = along ? x + k : x;
                    int v = along ? y : y + k;
                    float weight = (float) Math.exp(-0.5 * k * k / (reach * reach));
                    weights += weight;
                    if (u >= 0 && u < ACROSS && v >= 0 && v < DOWN) {
                        for (int c = 0; c < 3; c++) {
                            result[3 * (y * ACROSS + x) + c] += weight * values[3 * (v * ACROSS + u) + c];
                        }
                    }
                }
                for (int c = 0; c < 3; c++) {
                    result[3 * (y * ACROSS + x) + c] /= weights;
                }
            }
        }
        return result;
    }

    /** "The rain keeps moving": the last picture, carried on. @param to pictures of side x side squares, one behind the other, 0 to 255 */
    static void carry(byte[] last, float[] ways, int left, int top, int side, int pictures, float[] to, int at) {
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                float u = left + x;
                float v = top + y;
                for (int p = 0; p < pictures; p++) { // back along the way that the air came
                    float dx = between(ways, 0, u, v);
                    float dy = between(ways, 1, u, v);
                    u -= dx;
                    v -= dy;
                    to[at + (p * side + y) * side + x] = sample(last, u, v);
                }
            }
        }
    }

    private static float between(float[] ways, int part, float x, float y) {
        float u = Math.clamp(x / BLOCK, 0, ACROSS - 1.001f);
        float v = Math.clamp(y / BLOCK, 0, DOWN - 1.001f);
        int i = (int) v * ACROSS + (int) u;
        float a = u - (int) u;
        float b = v - (int) v;
        return (1 - b) * ((1 - a) * ways[2 * i + part] + a * ways[2 * i + 2 + part]) + b * ((1 - a) * ways[2 * (i + ACROSS) + part] + a * ways[2 * (i + ACROSS) + 2 + part]);
    }

    private static float sample(byte[] picture, float x, float y) {
        if (x < 0 || y < 0 || x >= Radar.WIDTH - 1 || y >= Radar.HEIGHT - 1) {
            return 0;
        }
        int i = (int) y * Radar.WIDTH + (int) x;
        float a = x - (int) x;
        float b = y - (int) y;
        return (1 - b) * ((1 - a) * (picture[i] & 255) + a * (picture[i + 1] & 255)) + b * ((1 - a) * (picture[i + Radar.WIDTH] & 255) + a * (picture[i + Radar.WIDTH + 1] & 255));
    }

    @Override
    public void close() throws Exception {
        plan.freeDeviceMemory();
        plan.close();
    }
}
