# file: scripts/real_smoke.py
"""1.3 的真实 API 冒烟：发一次最短的请求，把真实 usage / 耗时 / 费用贴回章节。

为什么不进 pytest：
它要花真钱、要真 Key、还受网络抖动影响。CI 里跑它等于把门禁交给外部服务。
它是一个**手工验收脚本** —— 1.3 的 `verify: manual` 就靠它变成 `auto`。

用法（二选一）：
    uv run python -m scripts.real_smoke                  # 读 .env
    uv run python -m scripts.real_smoke --dry-run        # 只打印将要发什么

没有配置 Key 时打印提示并退出 0，不会制造失败。
"""

from __future__ import annotations

import argparse
import asyncio
import time

from servicedesk.config import get_settings
from servicedesk.llm.raw_client import RawLLMClient, price_is_known

QUESTION = "用一句话解释 TCP 和 UDP 的区别。"


async def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="真实 API 冒烟（会花极少量钱）")
    parser.add_argument("--dry-run", action="store_true", help="只打印配置，不发请求")
    args = parser.parse_args(argv)

    settings = get_settings()
    print(f"base_url : {settings.llm_base_url}")
    print(f"model    : {settings.llm_model}")
    print(f"key      : {'已配置' if settings.has_llm_key else '未配置'}")
    print(f"问题     : {QUESTION}")

    if args.dry_run:
        return 0
    if not settings.has_llm_key:
        print("\n未配置 LLM_API_KEY，跳过真实调用（这是预期行为）。")
        return 0

    async with RawLLMClient(settings) as client:
        started = time.perf_counter()
        result = await client.chat(
            [{"role": "user", "content": QUESTION}],
            temperature=0.0,          # 冒烟要可复现：同问题同温度
        )
        elapsed = time.perf_counter() - started

    print()
    print(f"回答       : {result.text}")
    print(f"finish     : {result.finish_reason}")
    print(f"prompt     : {result.usage.prompt_tokens} tokens")
    print(f"completion : {result.usage.completion_tokens} tokens")
    print(f"总耗时     : {elapsed:.3f}s")
    print(f"估价       : ¥{result.cost_cny:.8f}")

    if not price_is_known(result.model):
        print()
        print(f"⚠️ PRICING 表里没有 {result.model!r}，上面的估价实际按 DEFAULT_PRICING 算的，")
        print("   只能当量级参考。真实账单以服务商后台为准。")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
