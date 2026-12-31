//! Sends spans to where `OTEL_EXPORTER_OTLP_ENDPOINT` says, which the platform sets. Without it, as on a laptop, there
//! are none. The SDK reads the other variables `OTEL_*` itself. A trace is never a reason to fail: what goes wrong is
//! logged, and the app goes on without.

use std::{fmt::Display, time::Duration};

use opentelemetry::{
    Context, KeyValue, global,
    propagation::Injector,
    trace::{SpanKind, Status, TraceContextExt, Tracer},
};
use opentelemetry_otlp::SpanExporter;
use opentelemetry_sdk::{propagation::TraceContextPropagator, trace::SdkTracerProvider};
use reqwest::{
    StatusCode,
    header::{HeaderMap, HeaderName, HeaderValue},
};

/// How long the last spans may hold up the end of the app.
const LAST_SPANS_TIMEOUT: Duration = Duration::from_secs(1);

/// None when nothing is sent. Hand it to [`stop`].
pub fn start(endpoint: Option<String>) -> Option<SdkTracerProvider> {
    endpoint?;
    match SpanExporter::builder().with_http().build() {
        Ok(exporter) => {
            let provider = SdkTracerProvider::builder()
                .with_batch_exporter(exporter)
                .build();
            global::set_tracer_provider(provider.clone());
            global::set_text_map_propagator(TraceContextPropagator::new());
            Some(provider)
        }
        Err(e) => {
            tracing::warn!("no traces: {e}");
            None
        }
    }
}

pub fn stop(provider: &SdkTracerProvider) {
    if let Err(e) = provider.shutdown_with_timeout(LAST_SPANS_TIMEOUT) {
        tracing::warn!("the last spans are lost: {e}");
    }
}

/// A call of another app: its span, and the headers that make the spans over there part of the same trace.
pub struct Call(Context);

impl Call {
    pub fn get(host: &str, path: &str) -> Self {
        let tracer = global::tracer("service");
        let span = tracer
            .span_builder(format!("GET {path}"))
            .with_kind(SpanKind::Client)
            .with_attributes([
                KeyValue::new("http.request.method", "GET"),
                KeyValue::new("server.address", host.to_owned()),
            ])
            .start(&tracer);
        Self(Context::new().with_span(span))
    }

    /// For the log. None when nothing is sent.
    pub fn trace_id(&self) -> Option<String> {
        let span = self.0.span().span_context().clone();
        span.is_valid().then(|| span.trace_id().to_string())
    }

    pub fn headers(&self) -> HeaderMap {
        let mut headers = Headers(HeaderMap::new());
        global::get_text_map_propagator(|p| p.inject_context(&self.0, &mut headers));
        headers.0
    }

    pub fn answered(&self, status: StatusCode) {
        self.0.span().set_attribute(KeyValue::new(
            "http.response.status_code",
            i64::from(status.as_u16()),
        ));
    }

    pub fn failed(&self, reason: impl Display) {
        self.0.span().set_status(Status::error(reason.to_string()));
    }
}

struct Headers(HeaderMap);

impl Injector for Headers {
    fn set(&mut self, key: &str, value: String) {
        if let (Ok(name), Ok(value)) = (
            HeaderName::try_from(key),
            HeaderValue::try_from(value.as_str()),
        ) {
            self.0.insert(name, value);
        }
    }
}
