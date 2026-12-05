# file: scripts/prompt_contract_demo.py
"""1.4b 的场景：prompt 契约、strict schema、截断与纠错回喂。

全程对本地 mock 发请求，零成本。

用法：
    uv run python -m scripts.prompt_contract_demo
"""

from __future__ import annotations

import asyncio
import json

from pydantic import BaseModel

from scripts.mock_llm_server import start_mock_server
from servicedesk.config import Settings
from servicedesk.llm.prompt_contract import (
    ContractViolation,
    assert_finished,
    build_messages,
    make_strict,
    response_format_for,
    validate_output,
)
from servicedesk.llm.raw_client import RawLLMClient
from servicedesk.models.ticket import Ticket

QUESTION = "把这段话整理成工单：VPN 从早上开始认证失败，财务部张伟报的。"


def header(title: str) -> None:
    print()
    print("=" * 68)
    print(title)
    print("=" * 68)


def make_settings(base_url: str) -> Settings:
    return Settings(
        _env_file=None,
        llm_base_url=base_url,
        llm_model="mock-model",
        llm_api_key="mock-key",
        request_timeout_s=5.0,
    )


# -------------------- 场景 1：strict schema 长什么样 --------------------


class CalendarSlot(BaseModel):
    date: str
    hour: int
    duration_min: int


def demo_strict_schema() -> None:
    header("场景 1：pydantic 默认 schema ✗ strict，改造后 ✓")

    class Plain(BaseModel):
        """一个没开 extra='forbid' 的模型，pydantic 默认就是这样。"""

        name: str
        age: int = 0

    plain = Plain.model_json_schema()
    plain_strict = make_strict(plain)
    print(f"  Plain 默认  : additionalProperties={plain.get('additionalProperties')!r}"
          f"  required={plain.get('required')}")
    print(f"  Plain strict: additionalProperties={plain_strict.get('additionalProperties')!r}"
          f"  required={plain_strict.get('required')}")

    raw = Ticket.model_json_schema()
    strict = make_strict(raw)
    print()
    print(f"  Ticket 默认 : additionalProperties={raw.get('additionalProperties')!r}"
          f"  required 数量={len(raw.get('required', []))}/{len(raw.get('properties', {}))}")
    print(f"  Ticket strict: required 数量={len(strict.get('required', []))}/{len(strict.get('properties', {}))}")
    print("  >>> 两种缺陷各一处：Plain 缺 additionalProperties；Ticket 开了 extra=forbid")
    print("  >>> 但 required 仍不全 —— 有默认值的字段不会自动进 required。")
    print("  >>> strict 模式两条都强制，缺一条就是 400：")
    print("  >>>   Invalid schema for response_format ... additionalProperties is required.")


# -------------------- 场景 2：合法 schema 的往返 --------------------


async def demo_happy_path(base_url: str) -> None:
    header("场景 2：带契约的请求 —— 一次拿到可校验的 JSON")
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(
            build_messages(QUESTION),
            response_format=response_format_for(Ticket, name="ticket"),
            temperature=0.0,
        )

    print(f"  finish_reason: {result.finish_reason}")
    print(f"  原始输出    : {result.text[:80]}…")
    assert_finished(result.finish_reason)
    ticket = validate_output(result.text, Ticket)
    print(f"  校验通过    : ticket_id={ticket.ticket_id} priority={ticket.priority.value}")  # type: ignore[attr-defined]
    print("  >>> 契约的价值不是「模型会更听话」，而是「不听话时你能抓住它」。")


# -------------------- 场景 3：少字段 / 多字段 --------------------


async def demo_extra_field(base_url: str) -> None:
    header("场景 3：模型多吐了一个字段")
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(
            [{"role": "user", "content": QUESTION + " #betabad"}],
            response_format=response_format_for(Ticket, name="ticket"),
        )

    data = json.loads(result.text)
    print(f"  模型输出键  : {sorted(data)}")
    print(f"  多出的字段  : {sorted(set(data) - set(Ticket.model_fields))}")
    try:
        validate_output(result.text, Ticket)
    except ContractViolation as exc:
        print(f"  被拦下      : kind={exc.kind}")
        print(f"  回喂提示    : {exc.feedback}")
    print("  >>> strict 模式下服务端会挡住多字段；但客户端这一层仍要校验，")
    print("  >>> 因为不是所有厂商都真的执行 strict。")


# -------------------- 场景 4：截断的输出 --------------------


async def demo_truncated(base_url: str) -> None:
    header("场景 4：finish_reason=length 时，别浪费一次 JSON 解析")
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(
            build_messages(QUESTION),
            response_format=response_format_for(Ticket, name="ticket"),
            max_tokens=20,
        )

    print(f"  finish_reason: {result.finish_reason}")
    print(f"  文本末尾    : …{result.text[-20:]!r}")
    try:
        assert_finished(result.finish_reason)
    except ContractViolation as exc:
        print(f"  提前判定    : kind={exc.kind}  原因={exc.detail}")
    print("  >>> 半截 JSON 永远解析不出对象，先看 finish_reason 能省一次重试。")


# -------------------- 场景 5：不合法的 schema --------------------


async def demo_bad_schema(base_url: str) -> None:
    header("场景 5：schema 不满足 strict 要求，服务端直接 400")
    raw = Ticket.model_json_schema()   # 故意不改造
    bad_format = {
        "type": "json_schema",
        "json_schema": {"name": "ticket", "strict": True, "schema": raw},
    }
    async with RawLLMClient(make_settings(base_url)) as client:
        try:
            await client.chat(build_messages(QUESTION), response_format=bad_format)
        except Exception as exc:  # noqa: BLE001
            print(f"  {type(exc).__name__}: {exc}")
    print("  >>> 这就是 1.4b §8 坑 1：本地 mock 没校验时一切正常，")
    print("  >>> 一接 OpenAI 就 400，而且报错信息里根本不会提「你的 required 少了」。")
    print("  >>> 注意：Qwen 兼容端点实测两种 schema 都接受（见 §7.3），")
    print("  >>> 所以「不改造也能跑」恰恰是更容易埋雷的情况 —— 换个厂商就炸。")


# -------------------- 场景 6：从契约生成工具简介 --------------------


class CalendarSlot(BaseModel):
    date: str
    hour: int
    duration_min: int


def demo_nested_schema() -> None:
    header("场景 6：嵌套模型也会被递归改造")
    strict = make_strict(CalendarSlot.model_json_schema())
    print(f"  顶层 required: {strict.get('required')}")
    print(f"  additionalProperties: {strict.get('additionalProperties')}")
    print("  >>> make_strict 递归处理所有 object，不只是顶层 ——")
    print("  >>> 漏掉嵌套对象是 strict 校验最隐蔽的失败点。")


async def main() -> int:
    server, base_url = start_mock_server()
    print(f"mock 服务已启动: {base_url}")
    try:
        demo_strict_schema()
        await demo_happy_path(base_url)
        await demo_extra_field(base_url)
        await demo_truncated(base_url)
        await demo_bad_schema(base_url)
        demo_nested_schema()
    finally:
        server.shutdown()

    print()
    print("=" * 68)
    print("验证完成：全部对本地 mock，未产生任何费用。")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
