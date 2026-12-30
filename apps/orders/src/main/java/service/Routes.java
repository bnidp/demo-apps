package service;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** All routes. /healthz and /readyz are for the kubelet; the others are the app's own. */
@RestController
class Routes {

    private final Readiness readiness;
    private final Orders orders;

    Routes(Readiness readiness, Orders orders) {
        this.readiness = readiness;
        this.orders = orders;
    }

    record Basket(@JsonProperty("product_id") String productId, int quantity) {

        Basket {
            if (productId.isEmpty() || productId.length() > 64 || quantity < 1 || quantity > 100) {
                throw new IllegalArgumentException("no product or no quantity from 1 to 100");
            }
        }
    }

    record Accepted(long id) {}

    record Latest(List<Orders.Order> orders) {}

    /** The process answers. It asks no other system: a restart would not repair that one. */
    @GetMapping("/healthz")
    void healthz() {}

    /** Fails while the app shuts down, so that the endpoint leaves the Service. */
    @GetMapping("/readyz")
    ResponseEntity<Void> readyz() {
        var status = readiness.isReady() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).build();
    }

    @GetMapping("/v1/orders")
    Latest latest() {
        return new Latest(orders.latest());
    }

    /** Does not wait for shipping: {@link Dispatch} asks it later. */
    @PostMapping("/v1/orders")
    @ResponseStatus(HttpStatus.CREATED)
    Accepted order(@RequestBody Basket basket) {
        return new Accepted(orders.add(basket.productId(), basket.quantity()));
    }
}
