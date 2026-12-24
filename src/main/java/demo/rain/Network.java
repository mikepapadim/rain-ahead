package demo.rain;

import ai.beestream.jitnn.F;
import ai.beestream.jitnn.Tensor;
import ai.beestream.jitnn.nn.Conv2d;
import ai.beestream.jitnn.nn.GroupNorm;
import ai.beestream.jitnn.nn.Linear;
import ai.beestream.jitnn.nn.Module;

/**
 * Sees the last half hour, where the rain would be if it only kept moving, and noise. Says in which direction a possible next hour lies.
 * A U-Net in jitNN: down to 16 x 16 for the whole storm, back up for the detail.
 */
final class Network extends Module {

    static final int SIDE = 128; // squares of 4 km
    static final int DOTS = SIDE * SIDE;
    static final int PAST = 4; // pictures, ten minutes apart
    static final int NEXT = 6;
    static final int SEEN = PAST + NEXT; // the past, and the rain carried on
    static final int TIMES = 128; // numbers that describe the time
    private static final int KNOWN = 256;

    // tag::network[]
    private final Linear time = child(new Linear(TIMES, KNOWN, 1));
    private final Linear both = child(new Linear(KNOWN, KNOWN, 2));
    private final Conv2d in = child(new Conv2d(4 * (NEXT + SEEN), 64, 3, 1, 1, 3));
    private final Block down64 = child(new Block(64, 64, 10));
    private final Conv2d to32 = child(new Conv2d(64, 128, 3, 2, 1, 4));
    private final Block down32 = child(new Block(128, 128, 20));
    private final Conv2d to16 = child(new Conv2d(128, 256, 3, 2, 1, 5));
    private final Block down16 = child(new Block(256, 256, 30));
    private final Attention whole = child(new Attention(256, 40));
    private final Block middle = child(new Block(256, 256, 50));
    private final Block up16 = child(new Block(512, 256, 60));
    private final Block up32 = child(new Block(256 + 128, 128, 70));
    private final Block up64 = child(new Block(128 + 64, 64, 80));
    private final GroupNorm norm = child(new GroupNorm(8, 64, 1e-5f, true));
    private final Conv2d out = child(new Conv2d(64, 4 * NEXT, 3, 1, 1, 6));

    /** @param noisy six pictures, on the way from noise to a possible hour @param seen what is known */
    Tensor forward(Tensor noisy, Tensor seen, Tensor times) {
        Tensor known = both.forward(time.forward(times).silu()).silu();
        Tensor x64 = down64.forward(in.forward(F.spaceToDepth(Tensor.cat(1, noisy, seen), 2)), known);
        Tensor x32 = down32.forward(to32.forward(x64), known);
        Tensor x16 = down16.forward(to16.forward(x32), known);
        Tensor y = middle.forward(whole.forward(x16), known);
        y = up16.forward(Tensor.cat(1, y, x16), known);
        y = up32.forward(Tensor.cat(1, twice(y), x32), known);
        y = up64.forward(Tensor.cat(1, twice(y), x64), known);
        return F.depthToSpace(out.forward(norm.forward(y).silu()), 2, "DCR");
    }

    private static Tensor twice(Tensor x) {
        return F.interpolate(x, 2 * x.dim(2), 2 * x.dim(3), false, false);
    }

    /** Two convolutions and a way around them. The time scales and shifts what is in between. */
    private static final class Block extends Module {
        private final GroupNorm first;
        private final Conv2d one;
        private final Linear known;
        private final GroupNorm second;
        private final Conv2d two;
        private final Conv2d around;
        private final int channels;

        Block(int in, int out, long seed) {
            channels = out;
            first = child(new GroupNorm(8, in, 1e-5f, true));
            one = child(new Conv2d(in, out, 3, 1, 1, seed));
            known = child(new Linear(KNOWN, 2 * out, seed + 1));
            second = child(new GroupNorm(8, out, 1e-5f, false));
            two = child(new Conv2d(out, out, 3, 1, 1, seed + 2));
            around = in == out ? null : child(new Conv2d(in, out, 1, 1, 0, seed + 3));
        }

        Tensor forward(Tensor x, Tensor about) {
            Tensor y = second.forward(one.forward(first.forward(x).silu()));
            Tensor change = known.forward(about).reshape(x.dim(0), 2 * channels, 1, 1);
            y = y.mul(change.narrow(1, 0, channels).add(1f)).add(change.narrow(1, channels, channels));
            return two.forward(y.silu()).add(around == null ? x : around.forward(x));
        }

        @Override
        public Tensor forward(Tensor x) {
            throw new UnsupportedOperationException();
        }
    }
    // end::network[]

    /** Lets every part of the picture see every other: a front is longer than a cloud. */
    private static final class Attention extends Module {
        private static final int HEADS = 4;
        private final GroupNorm norm;
        private final Linear ask;
        private final Linear result;

        Attention(int channels, long seed) {
            norm = child(new GroupNorm(8, channels, 1e-5f, true));
            ask = child(new Linear(channels, 3 * channels, seed));
            result = child(new Linear(channels, channels, seed + 1));
        }

        @Override
        public Tensor forward(Tensor x) {
            int batch = x.dim(0);
            int channels = x.dim(1);
            int places = x.dim(2) * x.dim(3);
            int each = channels / HEADS;
            Tensor all = ask.forward(norm.forward(x).reshape(batch, channels, places).permute(0, 2, 1).reshape(batch * places, channels)).reshape(batch, places, 3 * channels);
            Tensor[] qkv = new Tensor[3];
            for (int i = 0; i < 3; i++) {
                qkv[i] = all.narrow(2, i * channels, channels).reshape(batch, places, HEADS, each).permute(0, 2, 1, 3);
            }
            Tensor y = F.scaledDotProductAttention(qkv[0], qkv[1], qkv[2], null, false, (float) (1 / Math.sqrt(each)));
            y = result.forward(y.permute(0, 2, 1, 3).reshape(batch * places, channels));
            return x.add(y.reshape(batch, places, channels).permute(0, 2, 1).reshape(x.dim(0), channels, x.dim(2), x.dim(3)));
        }
    }

    @Override
    public Tensor forward(Tensor x) {
        throw new UnsupportedOperationException("needs what is known and the time too");
    }

    /** Describes a time from 0 (noise) to 1 (rain) by waves of different length. */
    static void describe(float time, float[] to, int at) {
        for (int i = 0; i < TIMES / 2; i++) {
            double wave = 1000 * time * Math.exp(-Math.log(10_000) * i / (TIMES / 2));
            to[at + i] = (float) Math.sin(wave);
            to[at + TIMES / 2 + i] = (float) Math.cos(wave);
        }
    }
}
