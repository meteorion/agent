import json
from typing import AsyncIterator, TypedDict
from dataclasses import dataclass
from pydantic import BaseModel
from servicedesk.config import Settings, get_settings
from servicedesk.logging_setup import get_logger
import httpx

logger = get_logger(__name__)

class Message(TypedDict):
    role: str
    content: str

class Usage(BaseModel):
    prompt_tokens: int
    completion_tokens: int
    total_tokens: int

@dataclass(frozen=True)
class Pricing:
    input_per_million: float
    output_per_million: float

PRICING: dict[str, Pricing] = {
    "mock-model": Pricing(
        input_per_million=0.0001,
        output_per_million=0.0001,
    ),
}
DEFAULT_PEICING = Pricing(1.00, 3.00)

def estimate_cost(usage: Usage, model: str) -> float:
    pricing = PRICING.get(model, DEFAULT_PEICING)
    return (
        usage.prompt_tokens * pricing.input_per_million
        + usage.completion_tokens * pricing.output_per_million
    ) / 1000000.0

@dataclass
class ChatResult:
    text: str
    usage: Usage
    cost_cny: float
    model: str

@dataclass
class StreamChunk:
    delta: str = ""
    usage: Usage | None = None

class LLMError(RuntimeError):
    
    def __init__(self, message: str, *, status_code: int | None = None) -> None:
        super().__init__(message)
        self.status_code = status_code

class RowLLMClient:
    def __init__(self, settings: Settings | None = None) -> None:
        self._settings = settings or get_settings()
        self._client: httpx.AsyncClient | None = None

    async def __aenter__(self) -> "RowLLMClient":
        timeout = httpx.Timeout(
            connect=5.0, 
            read=self._settings.request_timeout_s, 
            write=10, 
            pool=5.0)
        limits = httpx.Limits(max_connections=20, max_keepalive_connections=10)
        self._client = httpx.AsyncClient(
            base_url=f"{self._settings.llm_base_url.rstrip('/')}/",
            timeout=timeout,
            limits=limits,
        )
        return self

    async def __aexit__(self, *exc_info: object) -> None:
        if self._client is not None:
            await self._client.aclose()
        self._client = None

    def _require(self) -> httpx.AsyncClient:
        if self._client is None:
            raise LLMError("客户端未初始化，请先调用 __aenter__")
        return self._client
    
    def _headers(self) -> dict[str, str]:
        headers = {"Content-Type": "application/json"}
        key = self._settings.llm_api_key
        if key is not None:
            headers["Authorization"] = f"Bearer {key.get_secret_value()}"
        return headers
    
    def raise_for_error(self, response: httpx.Response) -> None:
        if response.status_code >= 400:
            detail = ""
            try:
                body = response.json()
                error = body.get("error") if isinstance(body, dict) else None
                detail = (error or {}).get("message") or json.dumps(body, ensure_ascii=False)
            except (json.JSONDecodeError, TypeError):
                detail = response.text[:200]
            raise LLMError(
                f"HTTP {response.status_code}: {detail}",
                status_code=response.status_code,
            )
        return response.json()

    async def chat(
        self,
        message: list[Message],
        *,
        model: str | None = None,
    ) -> ChatResult:
        client = self._require()
        model = model or self._settings.llm_model
        logger.info("llm.chat.start", model=model, msg_count=len(message))
        payload = {"model": model, "messages": message, "stream": False}

        response = await client.post("chat/completions", json=payload, headers=self._headers())
        data = self.raise_for_error(response)

        choices = data.get("choices") or []
        content = ""
        if choices:
            message = choices[0].get("message") or {}
            content = message.get("content") or ""
        usage = Usage(**data.get("usage", {}))
        cost = estimate_cost(usage, model)
        logger.info(
            "llm.chat.done",
            model=model,
            total_tokens=usage.total_tokens,
            cost_cny=cost,
        )

        logger.debug("llm.chat.done", content=content)

        return ChatResult(
            text=content,
            usage=usage,
            cost_cny=cost,
            model=model,
        )
    
    async def stream(
        self,
        meassage: list[Message],
        *,
        model: str | None = None,
        include_usage: bool = True,
    ) -> AsyncIterator[StreamChunk]:
        client = self._require()
        model = model or self._settings.llm_model
        payload = {"model": model, "messages": meassage, "stream": True}

        if include_usage:
            payload["stream_options"] = {"include_usage": True}
        
        async with client.stream(
            "POST",
            "chat/completions",
            json=payload,
            headers=self._headers(),
        ) as response:
            if response.status_code >= 400:
                await response.aread()
                self.raise_for_error(response)
            
            async for line in response.aiter_lines():
                if not line.startswith("data:"):
                    continue
                if not data or data == "[DONE]":
                    if data == "[DONE]":
                        break
                    continue

                event = json.loads(data)
                choices = event.get("choices") or []
                delta = ""
                if choices:
                    message = (choices[0].get("delta") or {}).get("content") or ""
                raw_usage = event.get("usage")

                if data or raw_usage:
                    yield StreamChunk(
                        text=delta,
                        usage=Usage(**raw_usage) if raw_usage else None
                    )
