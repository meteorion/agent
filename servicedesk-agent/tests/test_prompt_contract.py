# file: tests/test_prompt_contract.py
"""1.4b 的断言：schema 改造、契约校验、截断判定与纠错提示。"""

from __future__ import annotations

import json

import pytest
from pydantic import BaseModel

from scripts.mock_llm_server import clear_faults, start_mock_server
from servicedesk.config import Settings
from servicedesk.llm.prompt_contract import (
    FEW_SHOT,
    ContractViolation,
    assert_finished,
    build_messages,
    make_strict,
    response_format_for,
    strict_problems,
    validate_output,
)
from servicedesk.llm.raw_client import LLMError, RawLLMClient
from servicedesk.models.ticket import Ticket

VALID = {
    "ticket_id": "T-1001",
    "title": "VPN 连不上",
    "summary": "从今天早上开始，公司 VPN 一直提示认证失败，重启客户端无效。",
    "priority": "P1",
    "category": "network",
    "affected_system": "VPN 网关",
    "reporter": "张伟",
    "tags": ["vpn"],
    "confidence": 0.8,
    "needs_approval": False,
    "created_at": None,
}


@pytest.fixture(scope="module")
def base_url():
    server, url = start_mock_server()
    yield url
    server.shutdown()


def make_settings(base_url: str) -> Settings:
    return Settings(
        _env_file=None,
        llm_base_url=base_url,
        llm_model="mock-model",
        llm_api_key="mock-key",
        request_timeout_s=5.0,
    )


# ------------------------------- schema 改造 -------------------------------


def test_plain_model_schema_is_not_strict() -> None:
    class Plain(BaseModel):
        name: str
        age: int = 0

    raw = Plain.model_json_schema()
    assert raw.get("additionalProperties") is not False
    assert raw["required"] == ["name"]


def test_make_strict_fills_required_and_closes_object() -> None:
    class Plain(BaseModel):
        name: str
        age: int = 0

    strict = make_strict(Plain.model_json_schema())
    assert strict["additionalProperties"] is False
    assert strict["required"] == ["name", "age"]


def test_make_strict_recurses_into_nested_defs() -> None:
    class Inner(BaseModel):
        a: str

    class Outer(BaseModel):
        inner: Inner
        b: int = 1

    strict = make_strict(Outer.model_json_schema())
    assert strict["required"] == ["inner", "b"]
    assert strict["$defs"]["Inner"]["required"] == ["a"]
    assert strict["$defs"]["Inner"]["additionalProperties"] is False


def test_make_strict_does_not_mutate_input() -> None:
    raw = Ticket.model_json_schema()
    before = json.dumps(raw, sort_keys=True)
    make_strict(raw)
    assert json.dumps(raw, sort_keys=True) == before


def test_response_format_shape() -> None:
    fmt = response_format_for(Ticket, name="ticket")
    assert fmt["type"] == "json_schema"
    assert fmt["json_schema"]["strict"] is True
    assert fmt["json_schema"]["name"] == "ticket"
    assert fmt["json_schema"]["schema"]["required"]


def test_strict_problems_reports_both_defects() -> None:
    class Plain(BaseModel):
        name: str
        age: int = 0

    problems = strict_problems(Plain.model_json_schema())
    assert any("additionalProperties" in item for item in problems)
    assert any("required" in item for item in problems)


def test_strict_problems_is_empty_for_ticket_after_make_strict() -> None:
    assert strict_problems(make_strict(Ticket.model_json_schema())) == []


def test_strict_problems_recurses_into_defs() -> None:
    class Inner(BaseModel):
        a: str

    class Outer(BaseModel):
        inner: Inner

    strict = make_strict(Outer.model_json_schema())
    strict["$defs"]["Inner"].pop("required")     # 人为制造缺陷
    problems = strict_problems(strict)
    assert any("$defs.Inner" in item for item in problems)


# ------------------------------- 指令拼装 -------------------------------


def test_build_messages_has_system_then_few_shot_then_user() -> None:
    messages = build_messages("整理一下")
    assert messages[0]["role"] == "system"
    assert messages[-1] == {"role": "user", "content": "整理一下"}
    assert len(messages) == 2 + len(FEW_SHOT)


def test_build_messages_can_skip_few_shot() -> None:
    messages = build_messages("整理一下", few_shot=False)
    assert len(messages) == 2


# ------------------------------- 契约校验 -------------------------------


def test_valid_output_passes() -> None:
    ticket = validate_output(json.dumps(VALID, ensure_ascii=False), Ticket)
    assert ticket.ticket_id == "T-1001"


def test_not_json_is_reported_as_not_json() -> None:
    with pytest.raises(ContractViolation) as excinfo:
        validate_output("好的，我整理好了。", Ticket)
    assert excinfo.value.kind == "not_json"


def test_markdown_fence_is_not_silently_accepted() -> None:
    """契约层不做"帮你抠 JSON"，那是 1.4 的 load_ticket 的职责。"""
    wrapped = "```json\n" + json.dumps(VALID, ensure_ascii=False) + "\n```"
    with pytest.raises(ContractViolation):
        validate_output(wrapped, Ticket)


def test_extra_field_is_reported_as_extra_field() -> None:
    with pytest.raises(ContractViolation) as excinfo:
        validate_output(json.dumps({**VALID, "severity": "high"}), Ticket)
    assert excinfo.value.kind == "extra_field"
    assert "severity" in excinfo.value.feedback


def test_missing_field_fails_pydantic_validation() -> None:
    data = dict(VALID)
    data.pop("summary")
    with pytest.raises(ContractViolation) as excinfo:
        validate_output(json.dumps(data), Ticket)
    assert excinfo.value.kind == "invalid"


def test_p0_requires_approval_is_enforced() -> None:
    data = {**VALID, "priority": "P0", "needs_approval": False}
    with pytest.raises(ContractViolation) as excinfo:
        validate_output(json.dumps(data), Ticket)
    assert excinfo.value.kind == "invalid"


# ------------------------------- 截断判定 -------------------------------


def test_length_finish_is_rejected_before_parsing() -> None:
    with pytest.raises(ContractViolation) as excinfo:
        assert_finished("length")
    assert excinfo.value.kind == "not_json"
    assert "max_tokens" in excinfo.value.detail


def test_stop_finish_passes() -> None:
    assert_finished("stop")


# ------------------------------- 端到端 -------------------------------


async def test_contract_request_round_trip(base_url: str) -> None:
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(
            build_messages("整理工单"),
            response_format=response_format_for(Ticket, name="ticket"),
        )

    assert result.finish_reason == "stop"
    ticket = validate_output(result.text, Ticket)
    assert ticket.ticket_id == "T-1001"


async def test_bad_schema_is_rejected_by_server(base_url: str) -> None:
    """不改造就发，服务端 400 —— 这是 1.4b §8 坑 1 的可执行版本。"""
    bad = {
        "type": "json_schema",
        "json_schema": {
            "name": "ticket",
            "strict": True,
            "schema": Ticket.model_json_schema(),
        },
    }
    clear_faults()
    async with RawLLMClient(make_settings(base_url)) as client:
        with pytest.raises(LLMError) as excinfo:
            await client.chat(build_messages("整理工单"), response_format=bad)

    assert excinfo.value.status_code == 400
