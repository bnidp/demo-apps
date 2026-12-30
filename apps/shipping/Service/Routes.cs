using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Service;

internal sealed record Parcel([property: JsonPropertyName("order_id")] long OrderId);

internal sealed record Shipment(
    [property: JsonPropertyName("order_id")] long OrderId,
    [property: JsonPropertyName("tracking_code")] string TrackingCode);

/// <summary>The answer to every error.</summary>
internal sealed record Problem(string Error)
{
    /// <summary>Gives an error without a body one. The client learns nothing about the inside.</summary>
    public static async Task WriteAsync(HttpResponse response)
    {
        if (response.StatusCode < 400 || response.HasStarted || response.ContentLength is not null)
        {
            return;
        }

        var text = response.StatusCode switch
        {
            StatusCodes.Status400BadRequest => "the body is not the JSON this route expects",
            StatusCodes.Status404NotFound => "not found",
            StatusCodes.Status405MethodNotAllowed => "method not allowed",
            StatusCodes.Status408RequestTimeout => "the body took too long",
            StatusCodes.Status413PayloadTooLarge => "the body is too large",
            StatusCodes.Status415UnsupportedMediaType => "unsupported media type",
            StatusCodes.Status503ServiceUnavailable => "timeout",
            _ => "internal error",
        };
        await response.WriteAsJsonAsync(new Problem(text), Json.Default.Problem);
    }
}

/// <summary>What the routes read and write. Compiled in: no reflection.</summary>
[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.CamelCase)]
[JsonSerializable(typeof(Parcel))]
[JsonSerializable(typeof(Shipment))]
[JsonSerializable(typeof(Problem))]
internal sealed partial class Json : JsonSerializerContext;

/// <summary>/healthz and /readyz are for the kubelet; the other is the app's own.</summary>
internal static class Routes
{
    public static void Map(IEndpointRouteBuilder app, string trackingKey, CancellationToken stopping)
    {
        // The process answers. It asks no other system: a restart would not repair that one.
        app.MapGet("/healthz", () => TypedResults.Ok());
        // Fails while the app shuts down, so that the endpoint leaves the Service.
        app.MapGet("/readyz", () => TypedResults.Text("", statusCode: stopping.IsCancellationRequested ? 503 : 200));

        app.MapPost("/v1/shipments", (Parcel parcel) => parcel.OrderId > 0
            ? TypedResults.Ok(new Shipment(parcel.OrderId, TrackingCode(trackingKey, parcel.OrderId)))
            : throw new BadHttpRequestException("order_id is not a positive number"));
    }

    /// <summary>The same for an order however often it is sent, so there is nothing to store.</summary>
    private static string TrackingCode(string key, long orderId)
    {
        var number = orderId.ToString(CultureInfo.InvariantCulture);
        var mac = HMACSHA256.HashData(Encoding.UTF8.GetBytes(key), Encoding.UTF8.GetBytes(number));
        // 64 bits: with fewer, two orders would soon have the same code.
        return $"BN-{Convert.ToHexString(mac, 0, 8)}";
    }
}
