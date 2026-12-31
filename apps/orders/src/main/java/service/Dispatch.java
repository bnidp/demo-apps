package service;

import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Hands the waiting orders to shipping, one by one, the oldest first. After one that fails it waits and starts with the
 * same one again: no order is lost while shipping is away, and they get on their way in the order of their numbers.
 *
 * <p>Every replica does this, without a lock between them. Two may send the same order at the same time; both get the
 * same code, the first one is kept, and neither goes on before it is there.
 */
@Component
class Dispatch implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(Dispatch.class);
    private static final Duration PAUSE = Duration.ofSeconds(2);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(1);

    private final Orders orders;
    private final Shipping shipping;
    private final Traces traces;
    private final Thread thread = Thread.ofVirtual().name("dispatch").unstarted(this::run);
    private volatile boolean running;

    Dispatch(Orders orders, Shipping shipping, Traces traces) {
        this.orders = orders;
        this.shipping = shipping;
        this.traces = traces;
    }

    @Override
    public void start() {
        running = true;
        thread.start();
    }

    /**
     * Spring calls this before it stops the server and closes the database. Whatever the job waits for ends at once: an
     * order that shipping has, but whose code is not written yet, is sent again by the next replica.
     */
    @Override
    public void stop() {
        running = false;
        thread.interrupt();
        try {
            if (!thread.join(STOP_TIMEOUT)) {
                LOG.warn("the job that sends orders did not stop in time");
            }
        } catch (InterruptedException exception) {
            throw new IllegalStateException("interrupted while stopping the job that sends orders", exception);
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void run() {
        try {
            while (running) {
                sendWaiting();
                if (running) {
                    Thread.sleep(PAUSE);
                }
            }
        } catch (InterruptedException _) {
            // Only `stop` interrupts.
        }
    }

    private void send(Orders.Waiting order) throws IOException, InterruptedException {
        try (var _ = traces.continued(name -> name.equals(Orders.TRACEPARENT) ? order.traceparent() : null)
                .makeCurrent()) {
            orders.send(order.id(), shipping.send(order.id()));
        }
    }

    private void sendWaiting() throws InterruptedException {
        try {
            for (var next = orders.oldestWaiting(); running && next.isPresent(); next = orders.oldestWaiting()) {
                send(next.get());
            }
        } catch (IOException exception) {
            LOG.atWarn()
                    .addKeyValue("reason", exception.toString())
                    .log("shipping did not take the oldest order, all wait");
        } catch (RuntimeException exception) {
            // The database, which reports an interrupt in its own way.
            if (running) {
                LOG.warn("the waiting orders could not be sent", exception);
            }
        }
    }
}
