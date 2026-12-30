"""What a euro is in other currencies, from an app on the internet."""

import asyncio
import time
from collections.abc import Mapping
from dataclasses import dataclass
from decimal import Decimal

import httpx2
from pydantic import BaseModel, ConfigDict, ValidationError

from service.traces import call_span

# The European Central Bank has new ones once a day.
KEPT_SECS = 60 * 60
# Less than a request may take, so that its answer still says why it failed.
FETCH_TIMEOUT_SECS = 5


class RatesError(Exception):
    """The rates cannot be had."""


class _Answer(BaseModel):
    model_config = ConfigDict(frozen=True)

    base: str
    rates: Mapping[str, Decimal]


@dataclass(frozen=True, slots=True)
class _Kept:
    rates: Mapping[str, Decimal]
    until: float


class Rates:
    """Asks once an hour. Rates that are older are not used, also when there are no new ones."""

    def __init__(self, url: str) -> None:
        self._url = url
        self._kept: _Kept | None = None
        # Requests that come together ask once.
        self._asking = asyncio.Lock()

    async def of_euro(self) -> Mapping[str, Decimal]:
        async with self._asking:
            if self._kept is None or time.monotonic() >= self._kept.until:
                with call_span(self._url):
                    self._kept = _Kept(await self._fetch(), time.monotonic() + KEPT_SECS)
            return self._kept.rates

    async def _fetch(self) -> Mapping[str, Decimal]:
        try:
            # A client for one call an hour: no connection to keep.
            async with asyncio.timeout(FETCH_TIMEOUT_SECS), httpx2.AsyncClient() as client:
                response = await client.get(self._url)
        except (httpx2.HTTPError, TimeoutError) as error:
            raise RatesError(f"GET {self._url}: no answer: {error!r}") from error
        if response.status_code != httpx2.codes.OK:
            raise RatesError(f"GET {self._url}: {response.status_code} {response.text[:200]}")
        try:
            answer = _Answer.model_validate_json(response.content)
        except ValidationError as error:
            raise RatesError(f"GET {self._url}: not the expected answer: {error}") from error
        if answer.base != "EUR":
            raise RatesError(f"GET {self._url}: the rates are of {answer.base}, not of EUR")
        return answer.rates
