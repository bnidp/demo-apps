import asyncio
import io
import json
import logging
import socket
from collections.abc import Iterator
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
from typing import override

import pytest
from fastapi.testclient import TestClient
from prometheus_client import generate_latest

from service import rates, server
from service.app import new_app
from service.config import Config
from service.log import configure
from service.metrics import Metrics, new_metrics
from service.observe import MAX_BODY_BYTES, Observe
from service.rates import Rates

ECB = '{"amount":1.0,"base":"EUR","date":"2026-12-30","rates":{"JPY":183.21,"USD":1.0667}}'


@dataclass(slots=True)
class Source:
    """The app on the internet that has the rates."""

    status: int = 200
    body: str = ECB
    asked: list[str] = field(default_factory=list)


@pytest.fixture
def source_url(source: Source) -> Iterator[str]:
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            source.asked.append(self.path)
            self.send_response(source.status)
            self.end_headers()
            self.wfile.write(source.body.encode())

        @override
        def log_message(self, format: str, *args: object) -> None:
            """Not on stderr."""

    with HTTPServer(("127.0.0.1", 0), Handler) as listener:
        thread = Thread(target=listener.serve_forever, args=(0.01,))
        thread.start()
        yield f"http://127.0.0.1:{listener.server_port}/latest"
        listener.shutdown()
        thread.join()


@pytest.fixture
def source() -> Source:
    return Source()


@dataclass(slots=True)
class Service:
    client: TestClient
    metrics: Metrics
    out: io.StringIO
    source: Source
    ready: bool

    def lines(self) -> list[dict[str, str | int | float]]:
        return [json.loads(line) for line in self.out.getvalue().splitlines()]


@pytest.fixture
def service(source: Source, source_url: str) -> Iterator[Service]:
    out = io.StringIO()
    configure(logging.INFO, out)
    metrics = new_metrics()
    app = new_app(lambda: created.ready, Rates(source_url))

    @app.get("/things/{number}")
    async def thing(number: int) -> int:
        return number

    @app.get("/slow")
    async def slow() -> None:
        await asyncio.sleep(5)

    @app.get("/broken")
    async def broken() -> None:
        raise ValueError("the reason")

    created = Service(TestClient(Observe(app, metrics, 1)), metrics, out, source, ready=True)
    yield created
    logging.basicConfig(force=True)


def test_health_and_readiness(service: Service) -> None:
    assert service.client.get("/readyz").status_code == 200
    service.ready = False
    assert service.client.get("/readyz").status_code == 503
    assert service.client.get("/healthz").status_code == 200


def convert(service: Service, cents: int, currency: str) -> tuple[int, dict[str, int | str]]:
    answer = service.client.post("/v1/convert", json={"cents": cents, "currency": currency})
    return answer.status_code, answer.json()


def test_a_price_is_converted_and_the_rates_are_kept_for_an_hour(
    service: Service, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(rates, "KEPT_SECS", 0)
    assert convert(service, 450, "USD") == (200, {"cents": 480, "currency": "USD"})
    monkeypatch.undo()
    # Half a cent is rounded up.
    assert convert(service, 50, "JPY") == (200, {"cents": 9161, "currency": "JPY"})
    assert convert(service, 10**12, "JPY") == (200, {"cents": 183210000000000, "currency": "JPY"})
    assert service.source.asked == ["/latest", "/latest"]


def test_euros_need_no_rate(service: Service) -> None:
    service.source.status = 500
    assert convert(service, 450, "EUR") == (200, {"cents": 450, "currency": "EUR"})
    assert service.source.asked == []


def test_a_currency_without_a_rate_is_refused(service: Service) -> None:
    assert convert(service, 450, "XXX") == (422, {"error": "there is no rate for this currency"})


@pytest.mark.parametrize(
    ("status", "body", "reason"),
    [
        (500, "broken", "500 broken"),
        (302, "", "302"),
        (200, "<html>", "not the expected answer"),
        (200, ECB.replace("EUR", "USD"), "of USD, not of EUR"),
    ],
)
def test_no_rates_are_a_502_with_the_reason_in_the_log(
    service: Service, status: int, body: str, reason: str
) -> None:
    service.source.status, service.source.body = status, body
    assert convert(service, 450, "USD") == (502, {"error": "the rates cannot be had"})
    assert reason in str(service.lines()[0]["message"])
    # The next request asks again.
    service.source.status, service.source.body = 200, ECB
    assert convert(service, 450, "USD") == (200, {"cents": 480, "currency": "USD"})


def test_a_source_that_does_not_answer_in_time_is_a_502(
    service: Service, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(rates, "FETCH_TIMEOUT_SECS", 0)
    assert convert(service, 450, "USD") == (502, {"error": "the rates cannot be had"})


@pytest.mark.parametrize(
    ("body", "status"),
    [
        ('{"', 400),
        ('{"cents":4.5,"currency":"EUR"}', 400),
        ('{"cents":"450","currency":"EUR"}', 400),
        ('{"cents":-1,"currency":"EUR"}', 400),
        ('{"cents":450,"currency":"euro"}', 400),
        ('{"cents":450,"currency":"EUR","more":1}', 400),
        ('{"cents":450,"currency":"EUR"} {}', 400),
        ('{"currency":"' + "a" * MAX_BODY_BYTES + '"}', 413),
    ],
)
def test_a_body_that_does_not_fit_is_refused(service: Service, body: str, status: int) -> None:
    answer = service.client.post("/v1/convert", content=body, headers={"content-type": "application/json"})
    assert answer.status_code == status
    assert list(answer.json()) == ["error"]


def test_a_large_body_without_a_length_is_refused(service: Service) -> None:
    parts = (b"a" * 1024 for _ in range(1025))
    assert service.client.post("/v1/convert", content=parts).status_code == 413


def test_every_answer_is_counted_by_route_template(service: Service) -> None:
    for path in ("/things/1", "/things/2", "/no-such-route"):
        service.client.get(path)
    service.client.request("BREW", "/no-such-route")
    assert service.client.get("/slow").status_code == 503
    assert service.client.get("/broken").json() == {"error": "internal error"}

    text = generate_latest(service.metrics.registry).decode()
    for sample in (
        'http_requests_total{method="GET",route="/things/{number}",status="200"} 2.0',
        'http_requests_total{method="GET",route="unmatched",status="404"} 1.0',
        'http_requests_total{method="other",route="unmatched",status="404"} 1.0',
        'http_requests_total{method="GET",route="/slow",status="503"} 1.0',
        'http_requests_total{method="GET",route="/broken",status="500"} 1.0',
        'http_request_duration_seconds_count{method="GET",route="/broken",status="500"} 1.0',
    ):
        assert sample in text
    assert "no-such-route" not in text
    assert "BREW" not in text


def test_a_request_is_logged_with_its_id_and_without_its_query(service: Service) -> None:
    service.client.post(
        "/v1/convert?token=hidden", json={"cents": 1, "currency": "EUR"}, headers={"x-request-id": "id-1"}
    )
    (line,) = service.lines()
    assert line.pop("timestamp")
    assert line.pop("seconds")
    assert line == {
        "level": "INFO",
        "message": "request",
        "request_id": "id-1",
        "method": "POST",
        "route": "/v1/convert",
        "status": 200,
    }


def test_the_reason_of_a_500_is_in_the_log_only(service: Service) -> None:
    service.client.get("/broken")
    assert [line["message"] for line in service.lines()] == ["request failed", "request"]
    assert "the reason" in str(service.lines()[0]["error"])


def test_a_client_that_does_not_finish_its_headers_is_cut_off(
    service: Service, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(server, "HEADERS_TIMEOUT_SECS", 0.1)
    with socket.socket() as free:
        free.bind(("127.0.0.1", 0))
        port = free.getsockname()[1]
    config = Config(
        port=port,
        metrics_port=1,
        log_level=logging.INFO,
        shutdown_delay_secs=0,
        request_timeout_secs=1,
        rates_url="http://unused",
    )
    running = server.new_server(
        Observe(new_app(lambda: service.ready, Rates(config.rates_url)), service.metrics, 1), config
    )

    async def answers(*parts: bytes) -> bytes:
        reader, writer = await asyncio.open_connection("127.0.0.1", port)
        for part in parts:
            writer.write(part)
            await asyncio.sleep(0.2)
        received = await asyncio.wait_for(reader.read(17), 1)
        writer.close()
        return received

    async def scenario() -> tuple[bytes, ...]:
        task = asyncio.create_task(running.serve())
        while not running.started:  # noqa: ASYNC110 # uvicorn has no event for it
            await asyncio.sleep(0.01)
        whole = b"GET /healthz HTTP/1.1\r\nhost: test\r\n\r\n"
        # More than the limit, and no end of the headers.
        long = whole[:-2] + b"x: " + b"a" * server.MAX_HEADERS_BYTES
        # The second request comes after the timeout: an idle connection is not a slow one.
        received = (
            await answers(),
            await answers(whole[:20]),
            await answers(long),
            await answers(whole, whole),
        )
        running.should_exit = True
        await task
        return received

    assert asyncio.run(scenario()) == (b"", b"", b"", b"HTTP/1.1 200 OK\r\n")
