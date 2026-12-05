# file: scripts/sampling_demo.py
"""1.3b 的场景：采样参数、token 计数、截断与可复现性。

全程对本地 mock 发请求，零成本。

用法：
    uv run python -m scripts.sampling_demo
"""

from __future__ import annotations

import asyncio
import json

from scripts.mock_llm_server import last_payload, start_mock_server
from servicedesk.config import Settings
from servicedesk.llm.raw_client import RawLLMClient
from servicedesk.llm.tokens import (
    count_message_tokens,
    count_tokens,
    estimate_tokens,
    fit_messages,
    has_real_tokenizer,
)

USER = [{"role": "user", "content": "异步到底解决什么问题？"}]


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


# -------------------- 场景 1：tokenizer vs 粗估 --------------------


def demo_token_counting() -> None:
    header("场景 1：同一个句子，三种算法给出三个答案")
    samples = [
        "异步不是让计算更快，而是让等待重叠。",
        "VPN authentication failed after the certificate rotated.",
        "用户说：财务共享系统页面一直白屏，整个部门都无法使用。",
    ]
    print(f"  {'真实':>6}{'粗估':>6}{'字符':>6}{'误差':>9}  文本")
    for text in samples:
        real = count_tokens(text, "gpt-4.1-mini")
        est = estimate_tokens(text)
        error = (est - real) / real * 100
        print(f"  {real:>6}{est:>6}{len(text):>6}{error:>8.1f}%  {text}")
    print("  >>> 粗估的误差方向不固定：中文常常高估，短英文句子有时低估有时高估。")
    print("  >>> 拿它卡预算可以，拿它对账不行；差异本身就是要去掉它的理由。")


def demo_tokenizer_boundary() -> None:
    header("场景 2：不在价目表 / 编码表里的模型，必须明确拒绝")
    print(f"  has_real_tokenizer('gpt-4.1-mini') = {has_real_tokenizer('gpt-4.1-mini')}")
    print(f"  has_real_tokenizer('qwen-plus')    = {has_real_tokenizer('qwen-plus')}")
    try:
        count_tokens("你好", "qwen-plus")
    except ValueError as exc:
        print(f"  >>> {exc}")
    print("  >>> 用 GPT 的 tokenizer 数 Qwen 的 token，误差能到 30%。")
    print("  >>> 这时候应该用 estimate_tokens() 并明确标注「估算」，而不是假装算准。")


# -------------------- 场景 3：max_tokens 截断 --------------------


async def demo_truncation(base_url: str) -> None:
    header("场景 3：max_tokens 不够时，输出会被拦腰截断")
    async with RawLLMClient(make_settings(base_url)) as client:
        for max_tokens in (None, 6):
            result = await client.chat(USER, max_tokens=max_tokens)
            label = "不设上限" if max_tokens is None else f"max_tokens={max_tokens}"
            print(f"  {label:<18} finish_reason={result.finish_reason:<7} 文本={result.text!r}")
    print("  >>> finish_reason=length 是唯一可靠的「我还没说完」信号。")
    print("  >>> 它不会抛异常、不会报错，只会让你拿到半句话 —— 必须自己检查。")


# -------------------- 场景 4：stop 提前结束 --------------------


async def demo_stop(base_url: str) -> None:
    header("场景 4：stop 让生成在指定串处停下")
    async with RawLLMClient(make_settings(base_url)) as client:
        result = await client.chat(USER, stop=["而是"])
        print(f"  文本        : {result.text!r}")
        print(f"  finish_reason: {result.finish_reason}")
        print(f"  completion  : {result.usage.completion_tokens} tokens（截断后只算已生成的）")
    print("  >>> stop 很适合把「只要第一段」变成服务端的一次行为，而不是客户端再切一次。")


# -------------------- 场景 5：参数确实发出去了 --------------------


async def demo_payload(base_url: str) -> None:
    header("场景 5：不传的参数不会出现在请求体里")
    async with RawLLMClient(make_settings(base_url)) as client:
        await client.chat(USER)
        bare = last_payload() or {}
        await client.chat(USER, temperature=0.0, seed=42, max_tokens=64)
        tuned = last_payload() or {}

    print(f"  默认请求体键: {sorted(bare)}")
    print(f"  调参后键    : {sorted(tuned)}")
    print(f"  temperature : {tuned.get('temperature')}")
    print(f"  seed        : {tuned.get('seed')}")
    print("  >>> 「不传」和「传默认值」不是一回事：不同厂商默认值不同，")
    print("  >>> 硬编码一个默认值，换模型后行为变了你会找不到原因。")


# -------------------- 场景 6：上下文预算 --------------------


def demo_budget() -> None:
    header("场景 6：按 token 预算裁上下文")
    messages = [{"role": "system", "content": "你是工单助手。"}]
    messages += [{"role": "user", "content": f"这是第 {i} 轮的历史消息，内容比较长。" * 8} for i in range(1, 6)]
    messages.append({"role": "user", "content": "最后的问题：VPN 又断了吗？"})

    before = count_message_tokens(messages, "gpt-4.1-mini")
    kept = fit_messages(messages, 120, model="gpt-4.1-mini")
    after = count_message_tokens(kept, "gpt-4.1-mini")

    print(f"  原始消息数: {len(messages)}，token: {before}")
    print(f"  裁剪后    : {len(kept)}，token: {after}")
    print(f"  保留了 system: {kept[0]['role'] == 'system'}")
    print(f"  最后一条保留: {kept[-1]['content']}")
    print("  >>> 永远是「丢最旧的」，而不是「丢最长的」：对话是有因果顺序的。")
    print("  >>> 最后一条是当前问题，它永远不该被丢。")


async def main() -> int:
    server, base_url = start_mock_server()
    print(f"mock 服务已启动: {base_url}")
    try:
        demo_token_counting()
        demo_tokenizer_boundary()
        await demo_truncation(base_url)
        await demo_stop(base_url)
        await demo_payload(base_url)
        demo_budget()
    finally:
        server.shutdown()

    print()
    print("=" * 68)
    print("验证完成：全部对本地 mock，未产生任何费用。")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
