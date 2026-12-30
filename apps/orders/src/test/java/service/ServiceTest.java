package service;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Against the service as it runs, over real connections. */
class ServiceTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    // The version the platform runs.
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18.7-alpine");
    private static final FakeShipping SHIPPING = new FakeShipping();

    private static ConfigurableApplicationContext service;

    private final ListAppender<ILoggingEvent> events = new ListAppender<>();

    @BeforeAll
    static void start() throws SQLException, IOException {
        DATABASE.start();
        try (var database = Store.connect(settings().databaseUrl())) {
            Store.migrate(database);
            // The hook runs before every release.
            Store.migrate(database);
        }
        service = Main.start(settings());
    }

    private static Settings settings() {
        var databaseUrl = "postgresql://%s:%s@%s:%d/%s"
                .formatted(
                        DATABASE.getUsername(),
                        DATABASE.getPassword(),
                        DATABASE.getHost(),
                        DATABASE.getFirstMappedPort(),
                        DATABASE.getDatabaseName());
        return new Settings(0, 0, Level.INFO, databaseUrl, SHIPPING.url(), Duration.ZERO, Duration.ofSeconds(1));
    }

    @AfterAll
    static void stop() {
        service.close();
        DATABASE.stop();
        SHIPPING.close();
    }

    @BeforeEach
    void record() {
        events.start();
        logger().addAppender(events);
    }

    @AfterEach
    void forget() {
        logger().detachAppender(events);
    }

    private static Logger logger() {
        return (Logger) LoggerFactory.getLogger("service");
    }

    private static HttpRequest.Builder to(ConfigurableApplicationContext app, String port, String path) {
        return HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + app.getEnvironment().getRequiredProperty(port) + path));
    }

    private static HttpRequest.Builder to(String port, String path) {
        return to(service, port, path);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return CLIENT.send(request.build(), BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(ConfigurableApplicationContext app, String path)
            throws IOException, InterruptedException {
        return send(to(app, "local.server.port", path));
    }

    private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return get(service, path);
    }

    private static HttpResponse<String> post(HttpRequest.BodyPublisher body) throws IOException, InterruptedException {
        return send(to("local.server.port", "/v1/orders")
                .header("content-type", "application/json")
                .POST(body));
    }

    private List<JsonNode> lines() {
        return events.list.stream()
                .map(event -> JsonMapper.shared().readTree(new JsonLayout().doLayout(event)))
                .toList();
    }

    @Test
    void healthAndReadiness() throws Exception {
        assertThat(get("/healthz").statusCode()).isEqualTo(200);
        assertThat(get("/readyz").statusCode()).isEqualTo(200);
    }

    @Test
    void connectionsEndWithTheirAnswerWhileDraining() throws Exception {
        try (var draining = Main.start(settings())) {
            var readiness = draining.getBean(Readiness.class);
            assertThat(get(draining, "/healthz").headers().firstValue("connection"))
                    .isEmpty();
            readiness.stop();
            for (var expected : Map.of("/readyz", 503, "/healthz", 200, "/no-such-route", 404)
                    .entrySet()) {
                var answer = get(draining, expected.getKey());
                assertThat(answer.statusCode()).isEqualTo(expected.getValue());
                assertThat(answer.headers().firstValue("connection")).contains("close");
            }
        }
    }

    private static long order(String productId) throws IOException, InterruptedException {
        var answer = post(BodyPublishers.ofString("{\"product_id\":\"%s\",\"quantity\":2}".formatted(productId)));
        assertThat(answer.statusCode()).isEqualTo(201);
        return JsonMapper.shared().readTree(answer.body()).get("id").asLong();
    }

    private static String latest() throws IOException, InterruptedException {
        return get("/v1/orders").body();
    }

    private static String onItsWay(long id, String productId) {
        return "{\"id\":%d,\"product_id\":\"%s\",\"quantity\":2,\"tracking_code\":\"BN-%d\"}"
                .formatted(id, productId, id);
    }

    @Test
    void ordersWaitWhileShippingIsAwayAndThenGoInTheOrderOfTheirNumbers() throws Exception {
        SHIPPING.goAway();
        var tea = order("tea");
        var mug = order("mug");
        await().until(() -> lines().stream()
                .anyMatch(line -> line.path("reason").asString("").endsWith("unexpected answer: 503 away")));
        assertThat(latest()).doesNotContain("BN-" + tea, "BN-" + mug);

        SHIPPING.comeBack();
        await().untilAsserted(() ->
                assertThat(latest()).startsWith("{\"orders\":[" + onItsWay(mug, "mug") + "," + onItsWay(tea, "tea")));
    }

    @Test
    void anOrderThatIsStillBeingWrittenIsNotOvertaken() throws Exception {
        try (var database = Store.connect(settings().databaseUrl());
                var connection = database.getConnection();
                var insert = connection.prepareStatement(
                        "INSERT INTO orders (product_id, quantity) VALUES ('slow', 2) RETURNING id")) {
            connection.setAutoCommit(false);
            var row = insert.executeQuery();
            row.next();
            var slow = row.getLong(1);
            var waiting = CompletableFuture.supplyAsync(
                    () -> service.getBean(Orders.class).oldestWaiting());
            assertThat(waiting).failsWithin(Duration.ofMillis(500)).withThrowableOfType(TimeoutException.class);
            connection.commit();
            await().untilAsserted(() -> assertThat(latest()).contains(onItsWay(slow, "slow")));
            var later = order("later");
            await().untilAsserted(() -> assertThat(latest()).contains(onItsWay(later, "later")));
            assertThat(SHIPPING.received().indexOf(slow))
                    .isLessThan(SHIPPING.received().indexOf(later));
        }
    }

    @Test
    void twoReplicasSendTheOrdersInTheOrderOfTheirNumbers() throws Exception {
        SHIPPING.goAway();
        var ids = new ArrayList<Long>();
        for (var number = 0; number < 40; number++) {
            ids.add(order("many"));
        }
        try (var _ = Main.start(settings())) {
            SHIPPING.comeBack();
            await().untilAsserted(() -> assertThat(latest()).contains(onItsWay(ids.getLast(), "many")));
        }
        // An order can come twice, but none before the one with the number below has its code.
        var received = SHIPPING.received().stream().filter(ids::contains).toList();
        assertThat(received.stream().distinct()).isEqualTo(ids);
        assertThat(latest())
                .contains(
                        ids.reversed().stream().map(id -> onItsWay(id, "many")).collect(Collectors.joining(",")));
    }

    @Test
    void theJobStopsAtOnceWhileItWaitsForShipping() throws Exception {
        SHIPPING.hang();
        var late = order("late");
        try (var stopping = Main.start(settings())) {
            // Both replicas wait for an answer.
            await().until(() -> SHIPPING.unanswered() == 2);
            var begin = Instant.now();
            stopping.getBean(Dispatch.class).stop();
            assertThat(Duration.between(begin, Instant.now())).isLessThan(Duration.ofMillis(500));
        } finally {
            SHIPPING.comeBack();
        }
        await().untilAsserted(() -> assertThat(latest()).contains(onItsWay(late, "late")));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = ';',
            quoteCharacter = '\'',
            value = {
                "{\"",
                "{}",
                "{\"product_id\":1,\"quantity\":2}",
                "{\"product_id\":\"\",\"quantity\":2}",
                "{\"product_id\":\"tea\"}",
                "{\"product_id\":\"tea\",\"quantity\":0}",
                "{\"product_id\":\"tea\",\"quantity\":101}",
                "{\"product_id\":\"tea\",\"quantity\":\"2\"}",
                "{\"product_id\":\"tea\",\"quantity\":2.5}",
                "{\"product_id\":\"tea\",\"quantity\":2,\"more\":1}",
                "{\"product_id\":\"tea\",\"quantity\":2} {}"
            })
    void aBodyThatDoesNotFitIsRefused(String body) throws Exception {
        var answer = post(BodyPublishers.ofString(body));
        assertThat(answer.statusCode()).isEqualTo(400);
        assertThat(answer.body()).isEqualTo("{\"error\":\"the body is not the JSON this route expects\"}");
    }

    @Test
    void aLargeBodyIsRefusedWithAndWithoutALength() throws Exception {
        var body = ("{\"product_id\":\"" + "a".repeat(LimitedBody.MAX_BYTES) + "\"}").getBytes(UTF_8);
        assertThat(post(BodyPublishers.ofByteArray(body)).statusCode()).isEqualTo(413);
        assertThat(post(BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))
                        .statusCode())
                .isEqualTo(413);
    }

    @Test
    void everyAnswerIsCountedByRouteTemplate() throws Exception {
        for (var path : List.of("/things/1", "/things/2", "/no-such-route")) {
            get(path);
        }
        send(to("local.server.port", "/no-such-route").method("BREW", BodyPublishers.noBody()));
        assertThat(get("/slow").statusCode()).isEqualTo(503);
        assertThat(get("/broken").body()).isEqualTo("{\"error\":\"internal error\"}");

        var metrics = send(to("local.management.port", "/metrics")).body();
        assertThat(metrics)
                .contains(
                        "http_requests_total{method=\"GET\",route=\"/things/{id}\",status=\"200\"} 2.0",
                        "http_requests_total{method=\"GET\",route=\"unmatched\",status=\"404\"} ",
                        "http_requests_total{method=\"other\",route=\"unmatched\",status=\"404\"} ",
                        "http_requests_total{method=\"GET\",route=\"/slow\",status=\"503\"} 1.0",
                        "http_requests_total{method=\"GET\",route=\"/broken\",status=\"500\"} 1.0",
                        "http_request_duration_seconds_count{method=\"GET\",route=\"/broken\",status=\"500\"} 1")
                .doesNotContain("no-such-route", "BREW");
    }

    @Test
    void theActuatorIsOnThePortForMetricsOnlyAndHasNothingElse() throws Exception {
        for (var path : List.of("/metrics", "/actuator", "/health", "/env")) {
            assertThat(get(path).statusCode()).isEqualTo(404);
        }
        for (var path : List.of("/", "/actuator", "/health", "/env", "/v1/orders")) {
            assertThat(send(to("local.management.port", path)).statusCode()).isEqualTo(404);
        }
    }

    @Test
    void aRequestIsLoggedWithItsIdAndWithoutItsQuery() throws Exception {
        send(to("local.server.port", "/v1/orders?token=hidden").header("x-request-id", "id-1"));
        assertThat(lines()).singleElement().satisfies(line -> {
            assertThat(line.get("level").asString()).isEqualTo("INFO");
            assertThat(line.get("message").asString()).isEqualTo("request");
            assertThat(line.get("request_id").asString()).isEqualTo("id-1");
            assertThat(line.get("route").asString()).isEqualTo("/v1/orders");
            assertThat(line.get("status").asInt()).isEqualTo(200);
            assertThat(line.toString()).doesNotContain("hidden");
        });
    }

    @Test
    void theReasonOfA500IsInTheLogOnly() throws Exception {
        assertThat(get("/broken").body()).doesNotContain("reason");
        assertThat(lines())
                .extracting(line -> line.get("message").asString())
                .containsExactly("request failed", "request");
        assertThat(lines().getFirst().get("error").asString()).contains("the reason");
    }
}
