package demo.rain;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.StartupEvent;
import io.smallrye.common.annotation.Blocking;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

@Path("/api")
public class StationApi {

    public record Server(String version, int java, long pid, long startMillis, long gpuMillis, boolean aotCache) {
    }

    private static volatile long startMillis;

    @Inject
    Station station;

    @ConfigProperty(name = "quarkus.http.port")
    int port;

    void started(@Observes StartupEvent event) {
        startMillis = Start.millis();
        var log = Logger.getLogger("Quarkus");
        log.infof("Quarkus %s is running on Java %d, started in %d ms", server().version(), server().java(), startMillis);
        log.infof("open http://localhost:%d", port);
    }

    @GET
    @Path("/server")
    public Server server() {
        return new Server(Quarkus.class.getPackage().getImplementationVersion(), Runtime.version().feature(), ProcessHandle.current().pid(), startMillis, station.gpuMillis(), Start.AOT_CACHE);
    }

    @GET
    @Path("/status")
    public Station.Status status() {
        return station.status();
    }

    @GET
    @Path("/storms")
    public List<Station.Entry> storms() {
        return Station.ARCHIVE;
    }

    /** The pictures of the whole country, then where the rain is going. The time and the number of pictures are in the headers. */
    @GET
    @Path("/sky/{storm}")
    @Blocking
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response sky(@PathParam("storm") String id) throws IOException, InterruptedException {
        var sky = station.show(id);
        int size = Radar.WIDTH * Radar.HEIGHT;
        var pictures = sky.storm().pictures();
        var all = ByteBuffer.allocate(pictures.length * size + 4 * sky.ways().length).order(ByteOrder.LITTLE_ENDIAN);
        for (byte[] picture : pictures) {
            all.put(picture);
        }
        for (float way : sky.ways()) {
            all.putFloat(way);
        }
        return Response.ok(all.array()).header("X-Time", sky.storm().time()).header("X-Pictures", pictures.length).build();
    }

    /** The code that the page shows. */
    @GET
    @Path("/code")
    public Map<String, String> code() throws IOException {
        return Map.of("futures", source("Futures", "futures"), "drift", source("Drift", "drift"), "network", source("Network", "network"));
    }

    /** The part of a source file between two marks. */
    private static String source(String file, String part) throws IOException {
        try (var in = StationApi.class.getResourceAsStream("/code/" + file + ".java")) {
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            source = source.substring(source.indexOf('\n', source.indexOf("// tag::" + part)) + 1, source.indexOf("// end::" + part));
            return source.stripTrailing().stripIndent();
        }
    }
}
