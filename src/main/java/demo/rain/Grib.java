package demo.rain;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.GZIPInputStream;

import javax.imageio.ImageIO;

/** Reads one radar picture of the weather service: a GRIB2 file with a PNG of 16 bits inside. */
final class Grib {

    static final int WIDTH = 7000; // 0.01 degrees each, from 130 to 60 degrees west
    static final int HEIGHT = 3500; // from 55 to 20 degrees north

    private Grib() {
    }

    /** @return millimetres of rain an hour, less than 0 where no radar looks */
    static float[] read(byte[] zipped) throws IOException {
        ByteBuffer file;
        try (var in = new GZIPInputStream(new ByteArrayInputStream(zipped))) {
            file = ByteBuffer.wrap(in.readAllBytes());
        }
        if (file.getInt(0) != 0x47524942 || file.get(7) != 2) {
            throw new IOException("this is not a GRIB2 file");
        }
        float reference = 0;
        double scale = 1;
        int at = 16;
        while (file.getInt(at) != 0x37373737) { // "7777" is the end
            int length = file.getInt(at);
            int section = file.get(at + 4);
            if (section == 3 && (file.getInt(at + 30) != WIDTH || file.getInt(at + 34) != HEIGHT)) {
                throw new IOException("the grid is " + file.getInt(at + 30) + " x " + file.getInt(at + 34));
            }
            if (section == 5) {
                if (file.getShort(at + 9) != 41) {
                    throw new IOException("the data are not a PNG");
                }
                reference = file.getFloat(at + 11);
                scale = Math.pow(2, signed(file.getShort(at + 15))) / Math.pow(10, signed(file.getShort(at + 17)));
                reference /= (float) Math.pow(10, signed(file.getShort(at + 17)));
            }
            if (section == 7) {
                var image = ImageIO.read(new ByteArrayInputStream(file.array(), at + 5, length - 5)).getRaster();
                int[] dots = image.getSamples(0, 0, WIDTH, HEIGHT, 0, (int[]) null);
                var rain = new float[dots.length];
                for (int i = 0; i < rain.length; i++) {
                    rain[i] = (float) (reference + dots[i] * scale);
                }
                return rain;
            }
            at += length;
        }
        throw new IOException("there are no data in this file");
    }

    /** GRIB keeps the sign in the first bit. */
    private static int signed(short value) {
        return value < 0 ? -(value & 0x7fff) : value;
    }
}
