package service;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.json.JsonMapper;

/** The app of the other team, which can be away. */
final class FakeShipping implements AutoCloseable {

    private enum State {
        HERE,
        AWAY,
        HANGING
    }

    private final HttpServer server;
    private final List<Long> received = new CopyOnWriteArrayList<>();
    private volatile State state = State.HERE;
    private final AtomicInteger unanswered = new AtomicInteger();

    FakeShipping() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/shipments", this::answer);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void goAway() {
        state = State.AWAY;
    }

    void hang() {
        unanswered.set(0);
        state = State.HANGING;
    }

    void comeBack() {
        state = State.HERE;
    }

    /** Calls since it hangs. */
    int unanswered() {
        return unanswered.get();
    }

    /** The orders that got a code, in the order they came. */
    List<Long> received() {
        return received;
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            var id = JsonMapper.shared()
                    .readTree(exchange.getRequestBody())
                    .get("order_id")
                    .asLong();
            switch (state) {
                case HERE -> {
                    received.add(id);
                    respond(exchange, 200, "{\"order_id\":%d,\"tracking_code\":\"BN-%d\"}".formatted(id, id));
                }
                case AWAY -> respond(exchange, 503, "away");
                case HANGING -> {
                    unanswered.incrementAndGet();
                    while (state == State.HANGING) {
                        LockSupport.parkNanos(1_000_000);
                    }
                }
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
