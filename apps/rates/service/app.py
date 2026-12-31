"""All routes. /healthz and /readyz are for the kubelet; the other is the app's own."""

import logging
from collections.abc import Callable
from decimal import ROUND_HALF_UP, Decimal
from http import HTTPStatus
from typing import Annotated

from fastapi import FastAPI, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field
from starlette.exceptions import HTTPException

from service.log import log
from service.rates import Rates, RatesError

_PROBLEMS = {
    404: "not found",
    408: "the body took too long",
    413: "the body is too large",
    422: "there is no rate for this currency",
    502: "the rates cannot be had",
}


class Price(BaseModel):
    # Refuse what does not match instead of changing it.
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)

    # As many digits as Decimal multiplies exactly.
    cents: Annotated[int, Field(ge=0, le=10**12)]
    currency: Annotated[str, Field(pattern="^[A-Z]{3}$")]


class Converted(BaseModel):
    cents: int
    currency: str


def new_app(is_ready: Callable[[], bool], rates: Rates) -> FastAPI:
    # The documentation of the API would be public. Its schema is `app.openapi()`.
    # Its own spans would be a second one for every request, with the path and the address of the client.
    app = FastAPI(openapi_url=None, docs_url=None, redoc_url=None, telemetry={"tracing": False})
    app.add_exception_handler(RequestValidationError, _answer_invalid)
    app.add_exception_handler(HTTPException, _answer_problem)
    app.add_exception_handler(Exception, _answer_unexpected)

    @app.get("/healthz")
    async def healthz() -> Response:
        """The process answers. It asks no other system: a restart would not repair that one."""
        return Response()

    @app.get("/readyz")
    async def readyz() -> Response:
        """Fails while the app shuts down, so that the endpoint leaves the Service."""
        return Response(status_code=200 if is_ready() else 503)

    @app.post("/v1/convert")
    async def convert(euros: Price) -> Converted:
        if euros.currency == "EUR":
            return Converted(cents=euros.cents, currency=euros.currency)
        try:
            of_euro = await rates.of_euro()
        except RatesError as error:
            log(logging.ERROR, str(error), {})
            raise HTTPException(502) from error
        if euros.currency not in of_euro:
            raise HTTPException(422)
        cents = (euros.cents * of_euro[euros.currency]).quantize(Decimal(1), ROUND_HALF_UP)
        return Converted(cents=int(cents), currency=euros.currency)

    return app


async def _answer_invalid(_request: Request, _error: Exception) -> Response:
    """The client is not told the validator's error: it repeats the input and names our types."""
    return JSONResponse({"error": "the body is not the JSON this route expects"}, 400)


async def _answer_problem(_request: Request, error: Exception) -> Response:
    if not isinstance(error, HTTPException):
        raise error
    problem = _PROBLEMS.get(error.status_code, HTTPStatus(error.status_code).phrase.lower())
    return JSONResponse({"error": problem}, error.status_code, error.headers)


async def _answer_unexpected(_request: Request, _error: Exception) -> Response:
    """The error is raised again after this answer, and observe.py logs it: the client learns nothing."""
    return JSONResponse({"error": "internal error"}, 500)
