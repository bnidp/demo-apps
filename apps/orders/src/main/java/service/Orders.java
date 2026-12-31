package service;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The orders in the database. One without a tracking code waits for shipping, one with it is on its way. */
@Component
class Orders {

    /** The header of W3C trace context, and the column. */
    static final String TRACEPARENT = "traceparent";

    private final JdbcClient database;
    private final TransactionTemplate transaction;
    private final Traces traces;

    Orders(JdbcClient database, TransactionTemplate transaction, Traces traces) {
        this.database = database;
        this.transaction = transaction;
        this.traces = traces;
    }

    record Order(
            long id,
            @JsonProperty("product_id") String productId,
            int quantity,
            @JsonProperty("tracking_code") String trackingCode) {}

    /**
     * An order that shipping does not have yet.
     *
     * @param traceparent of the request that made it, so that sending it is part of the same trace; none when nothing
     *     is traced, and from versions before
     */
    record Waiting(long id, @Nullable String traceparent) {}

    long add(String productId, int quantity) {
        var traceparent = traces.headers().get(TRACEPARENT);
        return traces.query(
                "INSERT orders",
                () -> database.sql(
                                "INSERT INTO orders (product_id, quantity, traceparent) VALUES (?, ?, ?) RETURNING id")
                        .params(productId, quantity)
                        .param(traceparent)
                        .query(Long.class)
                        .single());
    }

    /** The latest that are on their way, the newest first. */
    List<Order> latest() {
        return traces.query(
                "SELECT orders",
                () -> database.sql("""
                        SELECT id, product_id, quantity, tracking_code FROM orders
                        WHERE tracking_code IS NOT NULL ORDER BY id DESC LIMIT 50""")
                        .query((row, _) -> new Order(
                                row.getLong("id"),
                                row.getString("product_id"),
                                row.getInt("quantity"),
                                row.getString("tracking_code")))
                        .list());
    }

    /**
     * The order that is next for shipping. An order gets its number before others can see it: the lock
     * waits for those that are being written, or a later one could overtake them. It is held for this query only.
     */
    Optional<Waiting> oldestWaiting() {
        return transaction.execute(_ -> {
            database.sql("LOCK TABLE orders IN SHARE MODE").update();
            return database.sql("SELECT id, traceparent FROM orders WHERE tracking_code IS NULL ORDER BY id LIMIT 1")
                    .query((row, _) -> new Waiting(row.getLong("id"), row.getString("traceparent")))
                    .optional();
        });
    }

    /** Does nothing when the order has a code already: another replica was faster. */
    void send(long id, String trackingCode) {
        database.sql("UPDATE orders SET tracking_code = ? WHERE id = ? AND tracking_code IS NULL")
                .params(trackingCode, id)
                .update();
    }
}
