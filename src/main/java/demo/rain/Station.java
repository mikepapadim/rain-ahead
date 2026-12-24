package demo.rain;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import ai.beestream.jitnn.Backend;
import ai.beestream.jitnn.JitnnRuntime;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.jboss.logging.Logger;

/** The weather station: one thread for the GPU. The last question counts; an older one stops halfway. */
@ApplicationScoped
public class Station {

    private static final Logger LOG = Logger.getLogger("Rain");
    static final int STEPS = 16;
    static final int HEAD = 16;

    /** @param id also the name of its file @param x of the middle of the first look, in squares */
    public record Entry(String id, String name, String time, int x, int y) {
    }

    /** All from days that the network was not trained on. */
    static final List<Entry> ARCHIVE = List.of(
            new Entry("alabama", "Storms over Alabama", "2026-05-25T17:00", 1062, 588),
            new Entry("carolina", "The Carolina coast", "2026-10-11T09:30", 1318, 505),
            new Entry("florida", "Florida", "2026-11-01T17:30", 1240, 706));

    public record Status(boolean ready, String problem, String device) {
    }

    /** @param ways where the rain is going */
    record Sky(Storm storm, float[] ways) {
    }

    private record Question(int number, String storm, int left, int top, Consumer<byte[]> page) {
    }

    private final ExecutorService gpu = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("station").daemon().factory());
    private final Map<String, Sky> skies = new ConcurrentHashMap<>();
    private final AtomicReference<Question> next = new AtomicReference<>();
    private volatile Status status = new Status(false, "", "");
    private volatile long gpuMillis;
    private Drift drift;
    private Futures futures;

    void start(@Observes StartupEvent event) {
        gpu.execute(() -> {
            try {
                long begin = System.nanoTime();
                drift = new Drift();
                futures = network();
                var sky = sky(ARCHIVE.getFirst().id); // compiles everything for the GPU; later storms replay it
                var example = Training.example(sky.storm.pictures(), sky.ways, Storm.NOW, 800, 400, false);
                futures.imagine(example.seen(), 1, 2, null);
                String device = JitnnRuntime.backend() != Backend.TORNADO ? "CPU, slowly: jitNN found no GPU" : JitnnRuntime.onMetal() ? "GPU (Metal)" : JitnnRuntime.onCuda() ? "GPU (CUDA)" : "GPU";
                gpuMillis = Start.millis();
                LOG.infof("the network is on the %s after %d ms", device, (System.nanoTime() - begin) / 1_000_000);
                status = new Status(true, "", device);
            } catch (Throwable e) { // TornadoVM reports a missing GPU as an Error
                LOG.error("the station has stopped", e);
                status = new Status(false, String.valueOf(e.getMessage()), "");
            }
        });
    }

    void stop(@Observes ShutdownEvent event) throws InterruptedException {
        next.set(null);
        gpu.submit(() -> {
            if (futures != null) {
                futures.close();
                drift.close();
            }
            return null;
        });
        gpu.shutdown();
        gpu.awaitTermination(3, TimeUnit.SECONDS);
    }

    static Futures network() throws IOException {
        var file = Files.createTempFile("rain", ".safetensors");
        try (var in = Station.class.getResourceAsStream("/rain.safetensors")) {
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            return new Futures(file);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** On the GPU thread. */
    private Sky sky(String id) throws IOException, InterruptedException {
        var sky = skies.get(id);
        if (!id.equals("live")) {
            if (sky == null) {
                var entry = ARCHIVE.stream().filter(e -> e.id.equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("no storm " + id));
                sky = look(Storm.read(LocalDateTime.parse(entry.time), Station.class.getResourceAsStream("/storms/" + id)));
                skies.put(id, sky);
            }
            return sky;
        }
        return sky != null ? sky : refresh(Storm.live());
    }

    private Sky look(Storm storm) {
        return new Sky(storm, drift.find(storm.last()));
    }

    private Sky refresh(Storm storm) {
        var sky = skies.get("live");
        if (sky == null || sky.storm != storm) {
            sky = look(storm);
            skies.put("live", sky);
        }
        return sky;
    }

    /** For the page. The download happens on the thread of the caller. */
    Sky show(String id) throws IOException, InterruptedException {
        var storm = id.equals("live") ? Storm.live() : null;
        try {
            return gpu.submit(() -> storm == null ? sky(id) : refresh(storm)).get();
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        }
    }

    /** @param page gets the futures after every step */
    void ask(int number, String storm, int left, int top, Consumer<byte[]> page) {
        var question = new Question(number, storm, Math.clamp(left, 0, Radar.WIDTH - Network.SIDE), Math.clamp(top, 0, Radar.HEIGHT - Network.SIDE), page);
        next.set(question);
        gpu.execute(() -> {
            if (next.get() != question) {
                return;
            }
            try {
                var sky = sky(storm);
                long begin = System.nanoTime();
                var example = Training.example(sky.storm.pictures(), sky.ways, Storm.NOW, question.left, question.top, false);
                var step = new int[1];
                futures.imagine(example.seen(), number, STEPS, rain -> {
                    page.accept(answer(question, ++step[0], (System.nanoTime() - begin) / 1e6f, rain));
                    return next.get() == question;
                });
            } catch (Exception e) {
                LOG.error("no forecast", e);
            }
        });
    }

    private static byte[] answer(Question question, int step, float millis, float[] rain) {
        var answer = ByteBuffer.allocate(HEAD + rain.length).order(ByteOrder.LITTLE_ENDIAN);
        answer.putInt(question.number).putInt(step).putInt(STEPS).putFloat(millis);
        for (float value : rain) {
            answer.put((byte) Math.round(value));
        }
        return answer.array();
    }

    Status status() {
        return status;
    }

    long gpuMillis() {
        return gpuMillis;
    }
}
