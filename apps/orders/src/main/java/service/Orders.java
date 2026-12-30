package service;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The orders in the database. One without a tracking code waits for shipping, one with it is on its way. */
@Component
class Orders {

    private final JdbcClient database;
    private final TransactionTemplate transaction;

    Orders(JdbcClient database, TransactionTemplate transaction) {
        this.database = database;
        this.transaction = transaction;
    }

    record Order(
            long id,
            @JsonProperty("product_id") String productId,
            int quantity,
            @JsonProperty("tracking_code") String trackingCode) {}

    long add(String productId, int quantity) {
        return database.sql("INSERT INTO orders (product_id, quantity) VALUES (?, ?) RETURNING id")
                .params(productId, quantity)
                .query(Long.class)
                .single();
    }

    /** The latest that are on their way, the newest first. */
    List<Order> latest() {
        return database.sql("""
                        SELECT id, product_id, quantity, tracking_code FROM orders
                        WHERE tracking_code IS NOT NULL ORDER BY id DESC LIMIT 50""")
                .query((row, _) -> new Order(
                        row.getLong("id"),
                        row.getString("product_id"),
                        row.getInt("quantity"),
                        row.getString("tracking_code")))
                .list();
    }

    /**
     * The number of the order that is next for shipping. An order gets its number before others can see it: the lock
     * waits for those that are being written, or a later one could overtake them. It is held for this query only.
     */
    Optional<Long> oldestWaiting() {
        return transaction.execute(_ -> {
            database.sql("LOCK TABLE orders IN SHARE MODE").update();
            return database.sql("SELECT id FROM orders WHERE tracking_code IS NULL ORDER BY id LIMIT 1")
                    .query(Long.class)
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
