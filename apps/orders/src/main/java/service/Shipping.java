package service;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.opentelemetry.api.trace.StatusCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** The app of the other team that sends the parcels. */
@Component
class Shipping {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(5);
    private static final JsonMapper JSON = JsonMapper.shared();

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    private final URI shipments;
    private final Traces traces;

    Shipping(Settings settings, Traces traces) {
        this.traces = traces;
        shipments = URI.create(settings.shippingUrl() + "/v1/shipments");
    }

    /** It answered, but not as it should. */
    static final class UnexpectedAnswerException extends IOException {
        UnexpectedAnswerException(String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    record Parcel(@JsonProperty("order_id") long orderId) {}

    record Shipment(
            @JsonProperty("order_id") long orderId,
            @JsonProperty("tracking_code") @Nullable String trackingCode) {}

    /** The tracking code of an order: the same, however often it is sent. */
    String send(long orderId) throws IOException, InterruptedException {
        var requestId = UUID.randomUUID().toString();
        var span = traces.startCall("POST", shipments.getHost(), shipments.getPath());
        // The IDs go along, so that the logs and the trace of both apps show the same request.
        try (var _ = MDC.putCloseable("request_id", requestId);
                var _ = span.makeCurrent()) {
            var request = HttpRequest.newBuilder(shipments)
                    .timeout(ANSWER_TIMEOUT)
                    .header("content-type", "application/json")
                    .header("x-request-id", requestId)
                    .POST(BodyPublishers.ofString(JSON.writeValueAsString(new Parcel(orderId))));
            traces.headers().forEach(request::header);
            var answer = client.send(request.build(), BodyHandlers.ofString());
            span.setAttribute("http.response.status_code", answer.statusCode());
            if (answer.statusCode() != 200) {
                throw unexpected(orderId, answer.statusCode() + " " + shortened(answer.body()), null);
            }
            return trackingCode(orderId, answer.body());
        } catch (IOException exception) {
            span.setStatus(StatusCode.ERROR, exception.getClass().getSimpleName());
            throw exception;
        } finally {
            span.end();
        }
    }

    private String trackingCode(long orderId, String body) throws UnexpectedAnswerException {
        try {
            var shipment = JSON.readValue(body, Shipment.class);
            var code = shipment.trackingCode();
            if (shipment.orderId() == orderId && code != null && !code.isBlank()) {
                return code;
            }
        } catch (JacksonException exception) {
            throw unexpected(orderId, shortened(body), exception);
        }
        throw unexpected(orderId, shortened(body), null);
    }

    private UnexpectedAnswerException unexpected(long orderId, String answer, @Nullable Throwable cause) {
        return new UnexpectedAnswerException(
                "POST %s for order %d: unexpected answer: %s".formatted(shipments, orderId, answer), cause);
    }

    private static String shortened(String body) {
        return body.substring(0, Math.min(body.length(), 200));
    }
}
