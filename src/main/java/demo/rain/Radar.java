package demo.rain;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The radar of the United States, from NOAA's public archive. A few minutes old at most. */
final class Radar {

    static final int WIDTH = Grib.WIDTH / 4; // squares of about 4 km
    static final int HEIGHT = Grib.HEIGHT / 4;
    static final int MINUTES = 10; // between two pictures
    private static final String FILE = "https://noaa-mrms-pds.s3.amazonaws.com/CONUS/PrecipRate_00.00/%s/MRMS_PrecipRate_00.00_%s-%s00.grib2.gz";
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private Radar() {
    }

    /** @param time in UTC, a multiple of two minutes @return the rain, one byte for each square, or null if there is no such picture */
    static byte[] fetch(LocalDateTime time) throws IOException, InterruptedException {
        String day = time.format(DateTimeFormatter.BASIC_ISO_DATE).substring(0, 8);
        var request = HttpRequest.newBuilder(URI.create(FILE.formatted(day, day, time.format(DateTimeFormatter.ofPattern("HHmm"))))).build();
        var coming = CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        HttpResponse<byte[]> response;
        try {
            response = coming.get(25, TimeUnit.SECONDS); // a timeout of the request would not cover the body
        } catch (ExecutionException | TimeoutException e) {
            coming.cancel(true);
            throw new IOException("the radar archive does not answer", e);
        }
        return response.statusCode() == 200 ? squares(Grib.read(response.body())) : null;
    }

    /** The mean of 4 x 4 dots. */
    static byte[] squares(float[] rain) {
        var squares = new byte[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                float sum = 0;
                for (int k = 0; k < 16; k++) {
                    sum += Math.max(0, rain[(4 * y + k / 4) * Grib.WIDTH + 4 * x + k % 4]);
                }
                squares[y * WIDTH + x] = (byte) pack(sum / 16);
            }
        }
        return squares;
    }

    /** Light rain matters as much as heavy rain: 0.1 mm an hour is 19, 1 is 67, 10 is 129, 100 is 193. */
    static int pack(float rain) {
        return Math.clamp(Math.round(28 * (float) Math.log1p(10 * rain)), 0, 255);
    }

    static float unpack(float packed) {
        return (float) Math.expm1(Math.max(0, packed) / 28) / 10;
    }
}
