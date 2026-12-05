# file: tests/test_llm_sampling.py
"""1.3b 的断言：采样参数、token 计数、截断与上下文预算。"""

from __future__ import annotations

import pytest

from scripts.mock_llm_server import clear_faults, last_payload, start_mock_server
from servicedesk.config import Settings
from servicedesk.llm.raw_client import RawLLMClient
from servicedesk.llm.tokens import (
    count_message_tokens,
    count_tokens,
    estimate_message_tokens,
    estimate_tokens,
    fit_messages,
    has_real_tokenizer,
)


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


USER = [{"role": "user", "content": "异步到底解决什么问题？"}]


# ------------------------------- token 计数 -------------------------------


def test_real_tokenizer_matches_known_text() -> None:
    """同一段文本，o200k 编码下是 15 个 token（本机 tiktoken 0.14.0 实测）。"""
    assert count_tokens("异步不是让计算更快，而是让等待重叠。", "gpt-4.1-mini") == 15


def test_unknown_model_refuses_to_guess() -> None:
    with pytest.raises(ValueError) as excinfo:
        count_tokens("你好", "qwen-plus")
    assert "estimate_tokens" in str(excinfo.value)


def test_has_real_tokenizer() -> None:
    assert has_real_tokenizer("gpt-4.1-mini")
    assert not has_real_tokenizer("qwen-plus")


def test_estimate_error_is_measured_not_assumed() -> None:
    """粗估的真实误差，逐条钉死 —— 不写"±15%"这种没量过的结论。

    实测（tiktoken o200k_base，中文业务文本 + 英文技术句）：
    中英混排的短句误差可达 30%~75%，纯中文长句约 15%。
    所以 estimate_tokens 只能卡预算，不能对账。
    """
    cases = [
        ("异步不是让计算更快，而是让等待重叠。", 15, 16, 0.07),
        ("用户说：财务共享系统页面一直白屏，整个部门都无法使用。", 18, 24, 0.34),
        ("VPN authentication failed after the certificate rotated.", 8, 14, 0.75),
    ]
    for text, real, est, ratio in cases:
        assert count_tokens(text, "gpt-4.1-mini") == real
        assert estimate_tokens(text) == est
        assert abs(estimate_tokens(text) - real) / real == pytest.approx(ratio, abs=0.02)


def test_estimate_handles_empty() -> None:
    assert estimate_tokens("") == 0


def test_message_count_includes_per_message_overhead() -> None:
    """单条消息的计数必须大于 content 本身的 token 数。"""
    messages = [{"role": "user", "content": "你好"}]
    body = count_tokens("你好", "gpt-4.1-mini")
    assert count_message_tokens(messages, "gpt-4.1-mini") > body


def test_message_count_includes_tool_calls() -> None:
    base = [{"role": "assistant", "content": ""}]
    with_calls = [
        {
            "role": "assistant",
            "content": "",
            "tool_calls": [{"id": "call_1", "function": {"name": "query_asset", "arguments": "{}"}}],
        }
    ]
    assert count_message_tokens(with_calls, "gpt-4.1-mini") > count_message_tokens(
        base, "gpt-4.1-mini"
    )


def test_estimate_message_tokens_is_close_to_real() -> None:
    messages = [{"role": "user", "content": "异步到底解决什么问题？"}]
    real = count_message_tokens(messages, "gpt-4.1-mini")
    est = estimate_message_tokens(messages)
    assert abs(est - real) <= 3


# ------------------------------- 上下文预算 -------------------------------


def test_fit_messages_drops_oldest_first() -> None:
    messages = [{"role": "system", "content": "规则"}]
    messages += [{"role": "user", "content": "很长的历史。" * 40} for _ in range(3)]
    messages.append({"role": "user", "content": "当前问题"})

    kept = fit_messages(messages, 20, model="gpt-4.1-mini")
    assert kept[0]["role"] == "system"
    assert kept[-1]["content"] == "当前问题"
    assert len(kept) < len(messages)


def test_fit_messages_never_drops_the_last_message() -> None:
    messages = [{"role": "system", "content": "规则" * 100}, {"role": "user", "content": "问题"}]
    kept = fit_messages(messages, 5, model="gpt-4.1-mini")
    assert kept[-1]["content"] == "问题"


# ------------------------------- 截断与 stop -------------------------------


async def test_max_tokens_produces_length_finish(base_url: str) -> None:
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(USER, max_tokens=6)

    assert result.finish_reason == "length"
    # mock 按 "1 token ≈ 2 字符" 粗略截断：6 token → 12 字符
    assert result.text == "异步不是让计算更快，而是"

    async with RawLLMClient(make_settings(base_url)) as client:
        full = await client.chat(USER)
    assert full.finish_reason == "stop"
    assert full.text.startswith(result.text) and len(full.text) > len(result.text)


async def test_without_max_tokens_finishes_normally(base_url: str) -> None:
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(USER)

    assert result.finish_reason == "stop"


async def test_stop_sequence_cuts_output(base_url: str) -> None:
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(USER, stop=["而是"])

    assert "而是" not in result.text
    assert result.text == "异步不是让计算更快，"


# --------------------------- 参数确实发出去了 ---------------------------


async def test_defaults_are_not_sent(base_url: str) -> None:
    clear_faults()
    async with RawLLMClient(make_settings(base_url)) as client:
        await client.chat(USER)

    payload = last_payload() or {}
    assert "temperature" not in payload
    assert "max_tokens" not in payload
    assert "seed" not in payload
    assert "stop" not in payload


async def test_explicit_sampling_params_are_sent(base_url: str) -> None:
    clear_faults()
    async with RawLLMClient(make_settings(base_url)) as client:
        await client.chat(USER, temperature=0.0, seed=42, max_tokens=64)

    payload = last_payload() or {}
    assert payload["temperature"] == 0.0
    assert payload["seed"] == 42
    assert payload["max_tokens"] == 64


async def test_extra_passes_through_vendor_specific_params(base_url: str) -> None:
    clear_faults()
    async with RawLLMClient(make_settings(base_url)) as client:
        await client.chat(USER, extra={"top_p": 0.9})

    assert (last_payload() or {}).get("top_p") == 0.9
