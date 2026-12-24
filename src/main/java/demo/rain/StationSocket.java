package demo.rain;

import io.quarkus.websockets.next.OnTextMessage;
import io.quarkus.websockets.next.WebSocket;
import io.quarkus.websockets.next.WebSocketConnection;
import io.vertx.core.buffer.Buffer;
import jakarta.inject.Inject;

/** A place in, eight possible hours out, after every step from noise to rain. */
@WebSocket(path = "/rain")
public class StationSocket {

    /** @param number comes back with the answer @param storm its id, or "live" */
    public record Place(int number, String storm, int left, int top) {
    }

    @Inject
    Station station;

    @OnTextMessage
    void place(Place place, WebSocketConnection page) {
        station.ask(place.number, place.storm, place.left, place.top, answer -> page.sendBinary(Buffer.buffer(answer)).subscribe().with(done -> { }, failed -> { }));
    }
}
