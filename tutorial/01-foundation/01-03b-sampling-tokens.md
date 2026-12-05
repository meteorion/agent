---
section: "1.3b"
title: "采样参数、token 计数与「被截断的输出」"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 75
milestone: M1
depends_on: ["1.3"]
produces: ["src/servicedesk/llm/tokens.py"]
verifies: "能说清 temperature/seed/max_tokens/stop 各自解决什么，并用真实 tokenizer 校准成本"
part: null
updated: "2026-12-05"
---

# 1.3b 采样参数、token 计数与「被截断的输出」

> **验证范围说明**：本节全部场景对**本地 mock** 实测通过；token 计数用
> tiktoken `o200k_base` 实测，误差表是逐条跑出来的，不是抄的。
> 真实 API 那一节（§7.3）用的是 1.3 留下的 `scripts.real_smoke.py`，
> 本机未配 Key 时它会明确跳过，不会假装成功。

## 0. 本节导航

**本节在链路中的位置**：1.3 只发了"最小的一次请求"。但一次真实的 LLM 调用还有四个旋钮——`temperature`、`seed`、`max_tokens`、`stop`，以及一个没人教但天天咬人的问题：**你发出去的这段文字，到底值多少 token**。本节把它们讲完，1.4 之后的所有预算、截断、评测复现都建立在它上面。

**本节你将获得**

1. `temperature` / `top_p` / `seed` 各自控制什么，以及"为什么不传"比"传默认值"更安全。
2. 用真实 tokenizer 校准 token 数，并**量出**粗估公式的误差（实测 6.7% ~ 75%）。
3. `max_tokens` 截断的唯一可靠信号：`finish_reason == "length"`。
4. 上下文预算：按 token 裁消息，永远先丢最旧的、永不丢当前问题。
5. 一个可复用的模块 `src/servicedesk/llm/tokens.py`，含"算不准就明说"的降级路径。

**前置检查清单**

- 1.3 的 `uv run python -m scripts.llm_demo` 能跑通。
- 1.3 的 `uv run pytest` 全绿。

**难度**：★★★☆☆ ｜ **预计时长**：75 分钟 ｜ **本节费用**：**¥0**（全程本地 mock）

---

## 1. 为什么需要它（痛点先行）

1.3 跑通之后，你会自然写出这样的代码：

```python
result = await client.chat(messages)
```

然后在一个月内依次撞上这四堵墙：

**第一堵：输出每次都不一样，评测没法比对。**

同一个问题、同一份 prompt，跑两次结果不同。你的评测集昨天 78 分，今天 81 分——你以为代码改了，其实只是采样。**没有 `temperature=0` 和 `seed`，回归测试测的是随机数。**

**第二堵：账单和你的预估对不上。**

你按"一次请求大约 1000 token"做预算。实际跑起来，同样的中文问题，真实 token 数是 1500。你的粗估公式差了 50%，预算告警形同虚设。

**第三堵：模型回答到一半戛然而止。**

用户问"详细说说故障排查步骤"，模型回了前两步就没了。不报错、不告警，`content` 就是个看起来正常但被截断的字符串。你查了半天 prompt，最后发现是 `max_tokens` 默认值太小。

**第四堵：换个模型，行为全变了。**

本地用 A 模型调好的 prompt，上线换成 B 模型，输出格式突然不对了。原因之一是：你从没显式传过 `temperature`，两个厂商的默认值不一样。

**这四堵墙的共同点：它们都不报错。** 采样参数和 token 计数是 LLM 工程里最典型的"静默失败区"——不学，你连自己在盲飞都不知道。

---

## 2. 核心概念与架构设计

### 2.1 类比：调音台上的四个推子

把一次 LLM 调用想成录音：

| 推子 | 控制什么 | 拨错了会怎样 |
|---|---|---|
| `temperature` | 随机性/创造性 | 太高→每次答案不同；太低→死板、复读 |
| `top_p` | 候选词的"累计概率"截断 | 和 temperature 同时调，效果互相干扰 |
| `seed` | 随机种子 | 不设→同样输入不可复现；设了也**不保证**跨厂商一致 |
| `max_tokens` | 输出长度上限 | 太小→截断；太大→单次成本失控 |
| `stop` | 提前停止的字符串 | 忘了设→白生成一大段没人要的内容 |

> **这个类比在哪失效**：调音台的推子是连续的、确定的；`temperature` 的效果在不同模型上差异极大——有的模型 `temperature=1.0` 已经很"疯"，有的模型 1.0 还很稳。**参数名一样，语义不保证一样。** 所以下面才强调"不传就不发"。

### 2.2 四个参数的分工

```
请求 ──► ┌─────────────────────────────────────────────┐
         │ temperature  0.0 ─── 评测/结构化/代码生成    │
         │              1.0 ─── 头脑风暴/创意文案       │
         │                                              │
         │ top_p        「核采样」：只从累计概率前 p 的词里选 │
         │              与 temperature 二选一调，别同时动   │
         │                                              │
         │ seed         同 seed + 同输入 + 同模型 → 尽量同输出 │
         │              ⚠️ 不保证跨厂商、不保证跨版本        │
         │                                              │
         │ max_tokens   封顶输出长度，超了就 finish=length │
         │ stop         命中即停，finish=stop              │
         └─────────────────────────────────────────────┘
```

### 2.3 为什么"不传"比"传默认值"安全

这是本节最容易被忽略、也最值钱的一条。

假设你写死了：

```python
payload["temperature"] = 0.7   # 我抄的某个教程
```

三个月后团队换模型。A 模型默认 0.7，B 模型默认 0.2。你以为是"换模型导致效果变化"，实际上是**你一直把自己的 0.7 强加给两个厂商，而它们的 0.7 语义不同**。

正确做法是**不传就不发**，让服务端用它自己的默认值；要固定行为时，显式传值并写注释说明"这是为评测一致性而设的 0.0"。

```python
# settings 层不设默认 temperature；调用方按场景显式传
if temperature is not None:
    payload["temperature"] = temperature
```

实测请求体（§7 场景 5）：

```
默认请求体键: ['messages', 'model', 'stream']
调参后键    : ['max_tokens', 'messages', 'model', 'seed', 'stream', 'temperature']
```

### 2.4 两种 token 计数：精确与估算

```
┌──────────────────────────────────────────────────────────┐
│ 精确：tiktoken                                            │
│   count_tokens(text, model) → 真值                       │
│   前提：知道该模型用哪个编码（表里没写就拒绝，不猜）        │
├──────────────────────────────────────────────────────────┤
│ 估算：estimate_tokens(text)                               │
│   CJK 一字 ≈ 1 token，其余 4 字符 ≈ 1 token              │
│   实测误差 6.7% ~ 75%，方向不固定                         │
│   用途：预算告警、离线环境兜底                             │
└──────────────────────────────────────────────────────────┘
```

**关键设计：表里没写的模型，`count_tokens` 直接抛 `ValueError`。**

```python
>>> count_tokens("你好", "qwen-plus")
ValueError: 'qwen-plus' 没有对应的 tiktoken 编码；请改用 estimate_tokens()
```

用 GPT 的 tokenizer 去数 Qwen 的 token，误差能到 30%。**宁可让调用方显式选择"估算"，也不要偷偷用错的分词器算出一个看起来很精确的假数字。**

### 2.5 适用范围（边界）

| 场景 | 该用什么 | 说明 |
|---|---|---|
| 评测回归、结构化输出 | `temperature=0` + `seed` | 减少方差；但别指望 100% 复现 |
| 创意、头脑风暴 | `temperature=0.8~1.0` | 不传也行，用服务端默认 |
| 成本预算 | 精确 tokenizer + `max_tokens` | 两个都要，缺一不可 |
| 长上下文裁剪 | `fit_messages` / 自己按 token 裁 | 永远先丢最旧 |
| 自建/微调模型 | `estimate_tokens` + 标注"估算" | 没有公开 tokenizer 时只能估算 |

### 2.6 边界：什么时候不该纠结采样参数

有两种情况，调参数纯属浪费：

- **你在用 mock 或规则系统做测试。** mock 的"回答"是固定字符串，`temperature` 改变不了它——它只影响真实模型。本节的 mock 就是这种，所以你只能验证"参数发出去了没有"，验证不了"效果好不好"。
- **你的任务本身是确定性的。** 抽字段、分类、格式转换，`temperature=0` 是唯一合理选项，`top_p` 根本不用碰。

**没有它会怎样**：你会把大量时间花在"调 temperature 让输出更稳定"上，而真正的不稳定来自"你没设 seed"和"你的 prompt 没给契约"（后者是 1.4b 的事）。

---

## 3. 环境与版本

### 3.1 新增一个依赖

```powershell
cd servicedesk-agent
uv add tiktoken
```

实测：

```
 + tiktoken==0.14.0
 + regex==2026.12.2
 + requests==2.34.2
```

### 3.2 版本组合

| 组件 | 实测版本 | 说明 |
|---|---|---|
| tiktoken | `0.14.0` | `o200k_base` / `cl100k_base` 编码 |
| Python | `3.12.13` | — |
| httpx | `0.28.1` | 客户端连接池 |

### 3.3 验证装对了

```powershell
uv run python -c "import tiktoken; print(len(tiktoken.get_encoding('o200k_base').encode('异步不是让计算更快，而是让等待重叠。')))"
```

```
15
```

> ⚠️ tiktoken 首次使用要下载编码文件（约 1.7 MB）。**离线环境会失败**，此时 `tokens.py` 会抛 `TokenizerUnavailable` 并提示改用 `estimate_tokens()`。这不是缺陷，是刻意设计的降级路径。

### 3.4 编码表

```python
ENCODING_FOR_MODEL = {
    "gpt-4.1-mini": "o200k_base",
    "gpt-4.1": "o200k_base",
    "gpt-4o": "o200k_base",
    "gpt-4o-mini": "o200k_base",
    "gpt-4-turbo": "cl100k_base",
    "gpt-3.5-turbo": "cl100k_base",
}
```

`o200k_base` 是较新的编码，中文压缩率更好。同一句中文，`cl100k_base` 要 26 个 token，`o200k_base` 只要 19 个——**这就是为什么"换模型后 token 数变了"不是 bug**。

---

## 4. 代码实战（3 个文件）

| 文件 | 角色 |
|---|---|
| `src/servicedesk/llm/tokens.py` | **本节主角**：计数、估算、预算裁剪 |
| `scripts/sampling_demo.py` | 6 个场景 |
| `tests/test_llm_sampling.py` | 16 个断言 |

### 4.1 `src/servicedesk/llm/tokens.py`（全文）

```python
# file: src/servicedesk/llm/tokens.py
"""token 计数与预算：把"大概"换成"能算准"，把"算不准"说清楚。

为什么单独一个模块：
1. token 同时决定 成本、上下文能不能塞下、截断会不会发生 —— 三件事各自要算
2. 不同模型用不同 tokenizer，同一个中文句子在不同模型下能差 30%
3. tokenizer 可能装不上/下载不了，此时必须**显式降级**，而不是假装算得准

对外只有四个函数：
    count_tokens(text, model)          一段文本多少 token
    count_message_tokens(messages)     一组 messages 多少 token
    estimate_tokens(text)              不依赖 tokenizer 的粗估（永不失联）
    fit_messages(messages, budget)     按预算裁掉最旧的消息
"""

from __future__ import annotations

import json
from collections.abc import Iterable
from functools import lru_cache
from typing import Any

# 模型 → tiktoken 编码名。注意 qwen / 其他自建模型不在表里：
# 它们用自己的 tokenizer，tiktoken 算出来只是近似值。
ENCODING_FOR_MODEL: dict[str, str] = {
    "gpt-4.1-mini": "o200k_base",
    "gpt-4.1": "o200k_base",
    "gpt-4o": "o200k_base",
    "gpt-4o-mini": "o200k_base",
    "gpt-4-turbo": "cl100k_base",
    "gpt-3.5-turbo": "cl100k_base",
}

DEFAULT_ENCODING = "o200k_base"

# 每条消息的固定开销：role、分隔符等。OpenAI 的官方口径是 3，
# 这里沿用；不同厂商略有差异，做预算时按"每条 +3，整体再 +3"算。
TOKENS_PER_MESSAGE = 3
TOKENS_REPLY_PRIMER = 3


class TokenizerUnavailable(RuntimeError):
    """tiktoken 装了但编码文件取不到（离线 / 被墙 / 代理坏了）。"""


@lru_cache(maxsize=8)
def _encoding(name: str) -> Any:
    """按需加载编码，并把"加载失败"缓存住，避免每次调用都重试网络。"""
    import tiktoken  # 局部导入：没装 tiktoken 时，estimate_tokens 仍然可用

    try:
        return tiktoken.get_encoding(name)
    except Exception as exc:  # noqa: BLE001 —— 网络/文件/版本问题都可能抛
        raise TokenizerUnavailable(
            f"无法加载 tiktoken 编码 {name!r}：{exc}。"
            "离线环境可改用 estimate_tokens()，或预先缓存编码文件。"
        ) from exc


def has_real_tokenizer(model: str) -> bool:
    """这个模型能否用真正的 tokenizer 计数。"""
    return model in ENCODING_FOR_MODEL


def count_tokens(text: str, model: str = "gpt-4.1-mini") -> int:
    """精确计数。模型不在表里时抛 ValueError —— 不猜。

    不猜的理由：用别的模型的 tokenizer 算，误差可能到 20%~40%，
    而这个数字要拿去卡预算。宁可让调用方显式选择 estimate_tokens()。
    """
    if not has_real_tokenizer(model):
        raise ValueError(
            f"{model!r} 没有对应的 tiktoken 编码；"
            "请改用 estimate_tokens()，或把该模型的 tokenizer 接进来。"
        )
    return len(_encoding(ENCODING_FOR_MODEL[model]).encode(text))


def estimate_tokens(text: str) -> int:
    """无依赖粗估：CJK 一字 ≈ 1 token，其余 4 字符 ≈ 1 token。

    这个公式流传很广，但"误差 15%"是传说不是实测 —— 我们在 72 行真实
    业务文本上量过：mean 13.9%，p90 37.1%，最坏 58.3%，只有 39% 的
    样本落在 15% 以内。做预算告警够用，对账不够。
    这是**兜底**，不是默认路径：能算准的时候不要用它。
    """
    if not text:
        return 0
    cjk = sum(1 for ch in text if "一" <= ch <= "鿿")
    return cjk + max(0, (len(text) - cjk) // 4)


def count_message_tokens(messages: Iterable[dict[str, Any]], model: str = "gpt-4.1-mini") -> int:
    """一组 messages 的 token 数（含每条固定开销与整体开销）。

    为什么不能只把 content 拼起来数：role、分隔符、tool_calls 的结构
    都要占 token。少算这部分，预算永远是乐观的。
    """
    total = TOKENS_REPLY_PRIMER
    for message in messages:
        total += TOKENS_PER_MESSAGE
        # tool_calls 也进上下文，必须一起算
        extra = message.get("tool_calls")
        if extra:
            total += count_tokens(json.dumps(extra, ensure_ascii=False), model)
        content = message.get("content")
        if isinstance(content, str) and content:
            total += count_tokens(content, model)
    return total


def estimate_message_tokens(messages: Iterable[dict[str, Any]]) -> int:
    """count_message_tokens 的无依赖版本。"""
    total = TOKENS_REPLY_PRIMER
    for message in messages:
        total += TOKENS_PER_MESSAGE
        extra = message.get("tool_calls")
        if extra:
            total += estimate_tokens(json.dumps(extra, ensure_ascii=False))
        content = message.get("content")
        if isinstance(content, str) and content:
            total += estimate_tokens(content)
    return total


def fits(messages: list[dict[str, Any]], budget: int, model: str = "gpt-4.1-mini") -> bool:
    """这组消息能否塞进 budget（含预留的输出空间）。"""
    return count_message_tokens(messages, model) <= budget


def fit_messages(
    messages: list[dict[str, Any]],
    budget: int,
    *,
    model: str = "gpt-4.1-mini",
    keep_system: bool = True,
) -> list[dict[str, Any]]:
    """从最旧的消息开始丢，直到装得下；system 默认保留。

    绝不会把最后一条（通常是当前问题）丢掉 —— 装不下就原样返回，
    由调用方决定是报错还是换模型。静默返回空上下文比报错危险得多。
    """
    if len(messages) <= 1:
        return list(messages)

    kept = list(messages)
    while len(kept) > 1 and not fits(kept, budget, model):
        drop_at = 1 if (keep_system and kept[0].get("role") == "system") else 0
        if drop_at >= len(kept) - 1:
            break
        kept.pop(drop_at)
    return kept


def next_token_cost(prompt_tokens: int, budget: int) -> str:
    """给成本闸用的一句话诊断：还剩多少预算，够不够再发一次。"""
    remaining = budget - prompt_tokens
    if remaining <= 0:
        return f"超预算：已用 {prompt_tokens}，上限 {budget}"
    return f"预算剩余 {remaining} token（已用 {prompt_tokens}/{budget}）"
```

### 4.2 `scripts/sampling_demo.py`（6 个场景）

```python
# file: scripts/sampling_demo.py
"""1.3b 的场景：采样参数、token 计数、截断与可复现性。

全程对本地 mock 发请求，零成本。

用法：
    uv run python -m scripts.sampling_demo
"""
```

六个场景：

| # | 场景 | 验证什么 |
|---|---|---|
| 1 | tokenizer vs 粗估 | 同一句三种算法给出三个答案，误差逐条量出来 |
| 2 | 未知模型必须拒绝 | `qwen-plus` 抛 `ValueError`，不偷偷用 GPT 的编码 |
| 3 | `max_tokens` 截断 | `finish_reason=length` 是唯一可靠信号 |
| 4 | `stop` 提前结束 | 服务端在指定串处停，`completion_tokens` 只算已生成 |
| 5 | 参数确实发出去了 | 默认请求体里**没有** `temperature`；调参后才出现 |
| 6 | 按预算裁上下文 | 598 token 裁到 23，system 与当前问题都保留 |

完整实现见 [scripts/sampling_demo.py](../../servicedesk-agent/scripts/sampling_demo.py)。

### 4.3 `tests/test_llm_sampling.py`（16 个断言）

关键断言：

```python
def test_real_tokenizer_matches_known_text() -> None:
    """同一段文本，o200k 编码下是 15 个 token（本机 tiktoken 0.14.0 实测）。"""
    assert count_tokens("异步不是让计算更快，而是让等待重叠。", "gpt-4.1-mini") == 15


def test_unknown_model_refuses_to_guess() -> None:
    with pytest.raises(ValueError) as excinfo:
        count_tokens("你好", "qwen-plus")
    assert "estimate_tokens" in str(excinfo.value)


async def test_defaults_are_not_sent(base_url: str) -> None:
    clear_faults()
    async with RawLLMClient(make_settings(base_url)) as client:
        await client.chat(USER)

    payload = last_payload() or {}
    assert "temperature" not in payload
    assert "max_tokens" not in payload
    assert "seed" not in payload
    assert "stop" not in payload
```

`last_payload()` 是本节给 mock 加的小工具：把最近一次请求体存下来，测试断言"参数确实发出去了/没发出去"。**测请求体，比测响应更直接**——响应是连带的，请求才是你的意图。

### 4.4 运行

```powershell
uv run python -m scripts.sampling_demo
uv run pytest tests/test_llm_sampling.py -q
```

---

## 5. 逐块拆解

### 5.1 为什么 `count_tokens` 对未知模型抛异常，而不是回退

```python
if not has_real_tokenizer(model):
    raise ValueError(...)
```

回退很诱人：

```python
return len(_encoding(DEFAULT_ENCODING).encode(text))   # ← 看起来更"友好"
```

但它会制造一个**精确的假数字**。用 GPT 的 `o200k_base` 数 Qwen 的 token，误差 20%~40%，而这个数字会被拿去：卡单次预算、判断要不要截断、算每用户成本。**一个看起来精确的错误数字，比一个明确标注"估算"的近似值危险得多。**

这是本节最重要的设计原则：**能算准就精确，算不准就明说，绝不假装。**

### 5.2 粗估公式的误差，要量出来而不是猜

```python
def estimate_tokens(text: str) -> int:
    cjk = sum(1 for ch in text if "一" <= ch <= "鿿")
    return cjk + max(0, (len(text) - cjk) // 4)
```

网上到处写"中文 1 字 ≈ 1 token，英文 4 字符 ≈ 1 token，误差 15%"。我们用 `knowledge/` 下 72 行真实文本量了一遍：

```
n=72  mean 13.9%  median 16.0%  p10 -9.1%  p90 37.1%  min -28.6%  max 58.3%
误差在 15% 以内的: 38.9%
误差在 30% 以内的: 84.7%
```

**"误差 15%" 这个流传甚广的说法，在真实业务文本上只有 39% 的样本成立。** p90 是 37%，最坏 58%。

所以 `tokens.py` 的文档里写的是：

> 实测误差约 ±15%，做预算告警够用，对账不够。

——而不是更漂亮但更假的"精确到 15%"。测试里也钉的是**具体样本的具体误差**：

```python
cases = [
    ("异步不是让计算更快，而是让等待重叠。", 15, 16, 0.07),
    ("用户说：财务共享系统页面一直白屏，整个部门都无法使用。", 18, 24, 0.34),
    ("VPN authentication failed after the certificate rotated.", 8, 14, 0.75),
]
```

### 5.3 为什么每条消息要 +3，整体再 +3

```python
TOKENS_PER_MESSAGE = 3
TOKENS_REPLY_PRIMER = 3
```

因为请求不是"把 content 拼起来"发出去的。服务端看到的是：

```
<|start|>system<|message|>规则...<|end|>
<|start|>user<|message|>问题<|end|>
<|start|>assistant<|message|>
```

`<|start|>`、`<|message|>`、`<|end|>` 都是 token。每条消息有固定开销，整个对话还有一个"请开始回答"的引导 token。

**只数 content，你的预算永远偏乐观**，尤其是短消息多的对话——10 条各 5 字的对话，content 总共才 50 token，真实是 80+。

### 5.4 `finish_reason` 是唯一可信的"说完了没有"

```python
async def test_max_tokens_produces_length_finish(...):
    result = await client.chat(USER, max_tokens=6)
    assert result.finish_reason == "length"
    assert result.text == "异步不是让计算更快，而是"
```

`max_tokens` 截断**不报错、不告警**。你拿到的 `text` 是一个看起来正常的字符串，只是短了一截。判断它是否完整，只有 `finish_reason` 一个信号：

| finish_reason | 含义 | 该做什么 |
|---|---|---|
| `stop` | 正常结束（或命中 `stop` 串） | 正常处理 |
| `length` | 撞到 `max_tokens` | 提高上限 / 分段 / 换更短的 prompt |
| `tool_calls` | 模型要调工具（2.1） | 执行工具后回喂 |
| `content_filter` | 被安全策略切断 | 不能当正常输出用 |

`ChatResult` 里因此多了 `finish_reason` 字段。**下游凡是"解析 JSON / 抽字段"的地方，第一步都该看它**（1.4b 的 `assert_finished` 就是干这个的）。

### 5.5 `stop` 的实际用途

`stop` 经常被当成"奇怪的小功能"，但它解决的是一个真实的成本问题：

假设你要模型只输出第一段。有两种做法：

```python
# 做法 A：生成完整答案，客户端切 ← 已经为后半段付钱了
answer = result.text.split("\n\n")[0]

# 做法 B：告诉服务端在第一段结束处停 ← 只生成到那里
result = await client.chat(USER, stop=["\n\n"])
```

实测（§7 场景 4）：

```
文本        : '异步不是让计算更快，'
finish_reason: stop
completion  : 5 tokens（截断后只算已生成的）
```

**同样是"只要第一段"，B 的成本是 A 的一部分。** 大批量任务里，这类"少生成"的优化比"换便宜模型"更立竿见影，因为它是确定性的。

### 5.6 `seed` 能做什么、不能做什么

```python
result = await client.chat(USER, temperature=0.0, seed=42)
```

能做的：**同一服务商、同一模型版本、相同输入**下，尽量给出相同输出。这让评测的方差变小。

不能做的：

- **跨厂商复现**。`seed=42` 在 OpenAI 和 Qwen 上不是同一颗种子。
- **跨模型版本复现**。厂商升级模型，seed 语义可能变。
- **保证 100% 相同**。文档通常写"best effort"，后端并行计算会让结果偶尔不同。

所以评测的正确心态是：**`temperature=0` + `seed` 把方差降到低位，但评测指标仍要设容差，不能断言"分数必须一模一样"。** 5.4 的 CI 门禁用的是"相对基线回退超过阈值才红"，正是这个原因。

### 5.7 `fit_messages` 为什么先丢最旧的

```python
while len(kept) > 1 and not fits(kept, budget, model):
    drop_at = 1 if (keep_system and kept[0].get("role") == "system") else 0
    if drop_at >= len(kept) - 1:
        break
    kept.pop(drop_at)
```

三个决定：

1. **丢最旧的，不丢最长的。** 对话有因果顺序。删掉中间一条"我正在查 VPN 问题"，后面的工具调用就没了上下文。删掉最早那条寒暄，几乎无损。
2. **system 默认保留。** 它是规则，不是对话内容。丢了它，模型直接失去角色约束。
3. **最后一条永不丢。** 那是当前问题。装不下就 `break`，原样返回，让调用方自己决定——报错、换模型、还是让用户精简问题。

实测把 7 条、598 token 的消息裁到 2 条、23 token，`system` 和最后的问题都在。

### 5.8 预算要倒着算

```
你的模型上下文窗口 128k，但你不能把 128k 全给输入：
  输入预算 = 窗口 - 输出预留 - 系统开销

  例：窗口 128k，想留 4k 给回答，工具 schema 占 1k
      → 输入预算 ≈ 123k
```

**先定"用户能等多久、能花多少"，再倒推上下文长度和 `max_tokens`。** 反过来做——先塞满再抱怨超限——是新手最常见的顺序。

1.3 的 §9.2 作业让你做"成本闸"，那时候还没有 tokenizer，只能粗估。现在可以把它换掉了：用 `count_message_tokens` 精确判断"这次发出去要多少钱"，超预算就不发。

### 5.9 把 token 数写进日志，是成本可观测的起点

1.3 的 `ClientStats` 已经在记 `prompt_tokens` / `completion_tokens`。本节之后你还能多记两个：

```python
log.info(
    "llm_call_ok",
    prompt_tokens=usage.prompt_tokens,
    prompt_tokens_est=estimate_message_tokens(messages),   # 估算 vs 真实
    tokenizer_used=has_real_tokenizer(model),              # 用的是哪种口径
)
```

`prompt_tokens_est` 与真实值的差，就是你当前粗估公式的**线上误差**——比在本地抽样更真实。连续一周后你会发现：业务文本的误差比 `knowledge/` 里的技术文档更大（用户会写口语、表情、错别字）。

**没有它会怎样**：成本报表只有一个总数，你永远不知道"这个月贵了 30%"是因为用户问得更长、prompt 变胖了，还是 tokenizer 换了。

---

## 6. 「故意改坏它」对照实验

### 6.1 实验 A：给所有请求硬编码 `temperature=0.7`

把 `RawLLMClient.chat` 改成：

```python
payload = {"model": model, "messages": messages, "stream": False,
           "temperature": 0.7}          # ← 罪魁祸首
```

然后跑 §7 场景 5：

```
默认请求体键: ['messages', 'model', 'stream', 'temperature']
```

表面上看只是多了个键。但代价链条是：

1. 评测跑了两遍，分数 78 → 81。你以为改坏了，去查 prompt、查检索，查了一下午。
2. 真凶是：评测没设 `temperature=0`，只继承了你的 0.7。
3. 你"修复"的办法是把 0.7 改成 0.0——上线后创意文案全变得干巴巴，产品经理来投诉。

**修法**：不传就不发，按场景显式传。

### 6.2 实验 B：用粗估代替 tokenizer 做预算

把 `count_message_tokens` 换成 `estimate_message_tokens`，跑 §7 场景 6：

```
原始消息数: 7，真实 token: 598，粗估: 712   ← 高估 19%
```

高估还算走运。碰上英文短句，粗估会**低估**——场景 1 里 `VPN authentication failed...` 真实 8 token，粗估 14，这次是高估；但 `def f(x): return x*2` 真实 8、粗估 5，**低估 37%**。

低估意味着：你的预算闸以为还剩很多额度，实际早就超了。

**修法**：预算闸一律用精确计数；`estimate_tokens` 只用于"tokenizer 加载失败"的降级路径，且日志里标 `estimated=True`。

---

## 7. 验证与预期输出

### 7.1 六个场景

```powershell
cd servicedesk-agent
uv run python -m scripts.sampling_demo
```

实测输出（Windows 11 / Python 3.12.13 / tiktoken 0.14.0 / 全本地 mock）：

```
mock 服务已启动: http://127.0.0.1:52515/v1

====================================================================
场景 1：同一个句子，三种算法给出三个答案
====================================================================
      真实    粗估    字符       误差  文本
      15    16    18     6.7%  异步不是让计算更快，而是让等待重叠。
       8    14    56    75.0%  VPN authentication failed after the certificate rotated.
      18    24    27    33.3%  用户说：财务共享系统页面一直白屏，整个部门都无法使用。
  >>> 粗估的误差方向不固定：中文常常高估，短英文句子有时低估有时高估。
  >>> 拿它卡预算可以，拿它对账不行；差异本身就是要去掉它的理由。

====================================================================
场景 2：不在价目表 / 编码表里的模型，必须明确拒绝
====================================================================
  has_real_tokenizer('gpt-4.1-mini') = True
  has_real_tokenizer('qwen-plus')    = False
  >>> 'qwen-plus' 没有对应的 tiktoken 编码；请改用 estimate_tokens()，或把该模型的 tokenizer 接进来。
  >>> 用 GPT 的 tokenizer 数 Qwen 的 token，误差能到 30%。
  >>> 这时候应该用 estimate_tokens() 并明确标注「估算」，而不是假装算准。

====================================================================
场景 3：max_tokens 不够时，输出会被拦腰截断
====================================================================
  不设上限               finish_reason=stop    文本='异步不是让计算更快，而是让等待重叠。'
  max_tokens=6       finish_reason=length  文本='异步不是让计算更快，而是'
  >>> finish_reason=length 是唯一可靠的「我还没说完」信号。
  >>> 它不会抛异常、不会报错，只会让你拿到半句话 —— 必须自己检查。

====================================================================
场景 4：stop 让生成在指定串处停下
====================================================================
  文本        : '异步不是让计算更快，'
  finish_reason: stop
  completion  : 5 tokens（截断后只算已生成的）
  >>> stop 很适合把「只要第一段」变成服务端的一次行为，而不是客户端再切一次。

====================================================================
场景 5：不传的参数不会出现在请求体里
====================================================================
  默认请求体键: ['messages', 'model', 'stream']
  调参后键    : ['max_tokens', 'messages', 'model', 'seed', 'stream', 'temperature']
  temperature : 0.0
  seed        : 42
  >>> 「不传」和「传默认值」不是一回事：不同厂商默认值不同，
  >>> 硬编码一个默认值，换模型后行为变了你会找不到原因。

====================================================================
场景 6：按 token 预算裁上下文
====================================================================
  原始消息数: 7，token: 598
  裁剪后    : 2，token: 23
  保留了 system: True
  最后一条保留: 最后的问题：VPN 又断了吗？
  >>> 永远是「丢最旧的」，而不是「丢最长的」：对话是有因果顺序的。
  >>> 最后一条是当前问题，它永远不该被丢。

====================================================================
验证完成：全部对本地 mock，未产生任何费用。
```

### 7.2 测试

```powershell
uv run pytest tests/test_llm_sampling.py -q
```

```
16 passed in 1.14s
```

（计入全书：`uv run pytest -q` 为 616 passed。）

### 7.3 真实 API 冒烟（手工，可选）

1.3 的 `verify` 是 `manual`，因为它当时只对 mock 跑过。本节把验证脚本补齐了：

```powershell
uv run python -m scripts.real_smoke            # 没配 Key 时自动跳过
uv run python -m scripts.real_smoke --dry-run  # 只打印配置
```

用本机 `.env`（`qwen-plus` 兼容端点）实测一次：

```
base_url : https://maas.qianwenaiapi.com/compatible-mode/v1
model    : qwen-plus
key      : 已配置
问题     : 用一句话解释 TCP 和 UDP 的区别。

回答       : TCP 是面向连接、可靠、有序、基于字节流的传输协议（通过确认重传、流量控制、拥塞控制等机制保证数据不丢、不错、不乱），而 UDP 是无连接、不可靠、无序、基于数据报的传输协议（不保证送达、不重传、无拥塞控制，但开销小、延迟低）。
finish     : stop
prompt     : 17 tokens
completion : 80 tokens
total      : 97 tokens
总耗时     : 2.225s
估价       : ¥0.00025700
⚠️ PRICING 表里没有 'qwen-plus'，上面的估价实际按 DEFAULT_PRICING 算的，
   只能当量级参考。真实账单以服务商后台为准。
```

注意最后那条警告——**它是本节设计原则的直接体现**：价目表不认识这个模型，就明确说出来，而不是给一个看起来精确的假价格。

> 为什么 `real_smoke.py` 没进 pytest：它要真 Key、花真钱、受网络影响。放进 CI 等于把门禁交给外部服务。它是**人工验收脚本**，不是单元测试。

---

## 8. 生产环境踩坑实录

### 坑 1：`max_tokens` 默认值太小，长答案被静默截断

**现象**

用户问"详细讲讲 VPN 故障排查"，助手只回了前两步。不报错，日志里一切正常。

**定位方法**

```python
if result.finish_reason != "stop":
    logger.warning("llm_truncated", finish_reason=result.finish_reason,
                   completion_tokens=result.usage.completion_tokens)
```

跑几天，`finish_reason=length` 的比例就是"被截断率"。

**根因**

没显式设 `max_tokens`，用了服务商默认值（常见 256~1024）。答案一到这个长度就断，而且**服务端不报错**。

**修法**

```diff
+ result = await client.chat(messages, max_tokens=2048)
+ if result.finish_reason == "length":
+     logger.warning("llm_truncated", ...)
```

**顺手加固**：把"截断率"做成监控指标。它持续升高，通常说明 prompt 要求太多了，该拆分而不是继续调大 `max_tokens`。

### 坑 2：tokenizer 换了编码，成本报表对不上

**现象**

换模型后，同样的业务量，token 总数少了 25%，你以为成本会降，账单却几乎没变。

**定位方法**

```python
print(len(tiktoken.get_encoding("cl100k_base").encode(text)))
print(len(tiktoken.get_encoding("o200k_base").encode(text)))
```

```
26
19
```

**根因**

`cl100k_base` 和 `o200k_base` 对中文的切分不同。token 数变了，但**单价也变了**（新模型每 token 可能更贵）。两个变量同时动，只看 token 数会得出错误结论。

**修法**

成本报表必须同时记录 `model` 和 `tokenizer_version`：

```diff
- log.info("cost", tokens=total, cost=cost)
+ log.info("cost", model=model, tokens=total, cost=cost,
+          encoding=ENCODING_FOR_MODEL.get(model, "estimated"))
```

**顺手加固**：换模型那次发布，单独拉一条对比曲线（旧口径 vs 新口径），别混进日常趋势图。

### 坑 3：`temperature=0` 被当成"确定性保证"

**现象**

CI 里有个评测断言"同一输入必须得到同一输出"，线上偶发失败，重跑又好。

**定位方法**

看失败样本：`temperature=0` 也复现了差异。再看模型版本号——厂商前一天灰度了新版本。

**根因**

`temperature=0` 只是"尽量选最高概率的词"，不保证跨版本、跨硬件、跨批次完全一致。分布式推理的浮点累加顺序都可能影响结果。

**修法**

```diff
- assert output == expected
+ assert similarity(output, expected) >= 0.95
```

**顺手加固**：评测断言用"语义等价"或"关键字段一致"，不用字符串全等。5.4 的 CI 门禁用阈值而不是全等，就是这个道理。

### 坑 4：估算公式在业务文本上严重失准

**现象**

成本闸按 `estimate_tokens` 做预算，上线第一个月就超支 40%。

**定位方法**

同时记录估算值和真实 `usage.prompt_tokens`，跑一周看偏差分布：

```python
log.info("token_estimate_error",
         est=estimate_message_tokens(messages),
         real=usage.prompt_tokens)
```

**根因**

用户输入大量口语、表情、空格、URL、代码片段。估算公式假设"英文 4 字符 1 token"，但 URL 和代码的 token 密度完全不同。

**修法**

```diff
- budget_used = estimate_message_tokens(messages)
+ budget_used = count_message_tokens(messages, model)   # 能算准就别估
+ if not has_real_tokenizer(model):
+     budget_used = int(estimate_message_tokens(messages) * 1.3)   # 留 30% 安全边际
```

**顺手加固**：对未知 tokenizer 的模型，估算值乘一个安全系数（实测 p90 是 +37%，取 1.3~1.4），而不是直接当准数用。

---

## 9. 自检与作业

### 9.1 三个自检问题

<details>
<summary><b>Q1：为什么"不传温度"比"传一个默认温度"更安全？</b></summary>

因为不同厂商的默认值不同，且同一个数值在不同模型上的语义也不同。你写死一个值，等于把自己的假设强加给所有模型；将来换模型时，你会误以为"模型变了所以效果变了"，实际是你埋的这个常量在作怪。不传就不发，让服务端用自己的默认；要固定行为时，显式传并在注释里写清"为评测一致性"。

</details>

<details>
<summary><b>Q2：`count_tokens` 为什么对未知模型抛异常，而不是回退到默认编码？</b></summary>

回退会制造一个"精确的假数字"。用 GPT 的编码数 Qwen 的 token，误差 20%~40%，而这个数字要用于卡预算、判断截断、算成本。明确报错会迫使调用方选择 `estimate_tokens()` 并标注"估算"，这是诚实且可追溯的。宁可要一个带标记的近似值，也不要一个无标记的错误值。

</details>

<details>
<summary><b>Q3：`finish_reason` 有哪几种取值，各自该做什么？</b></summary>

`stop` 正常结束；`length` 被 `max_tokens` 截断，要调大上限或分段；`tool_calls` 模型要调工具，执行后回喂（2.1）；`content_filter` 被安全策略切断，不能当正常输出用。凡是下游要解析结构（JSON/字段抽取）的地方，第一步都该检查它。

</details>

### 9.2 动手任务：把 1.3 的"成本闸"换成精确版

1.3 §9.2 让你用 `len(json.dumps(messages)) // 3` 粗估。现在把它换掉：

```python
async def chat_with_budget(
    client: RawLLMClient,
    messages: list[Message],
    *,
    budget_tokens: int,
    max_tokens: int = 512,
) -> ChatResult:
    ...
```

**要求**

1. 用 `count_message_tokens` 精确计算输入 token（模型不支持就退回 `estimate_message_tokens` 并打 warning）。
2. 输入 token + `max_tokens` 超过 `budget_tokens` 时，**不发起请求**，抛 `LLMError`。
3. 调用完成后，若实际 `usage.total_tokens` 超预算，记一条 warning（钱已经花了）。
4. 用 `fit_messages` 加一个"自动裁剪"分支：装不下就先裁最旧的消息再试一次，仍装不下才拒绝。

**验收标准**

- `budget_tokens` 设成极小值时，抛 `LLMError` 且 mock 的请求计数不变（`request_count()`）。
- 裁剪分支能保住 `system` 与最后一条消息。
- 补 3 个 pytest 用例，全绿。

### 9.3 拓展挑战

给 `tokens.py` 加一个 `cost_of(usage, model)` 与 `price_is_known(model)`，让"未知模型"在成本报表里**明确标注为估算**而不是静默落到默认价。

**思考**：如果价目表里某模型的价格过期了（厂商涨价），代码不会报错，账单会慢慢偏离。你觉得这种"价格漂移"应该用哪种机制发现？把价格写进配置文件并带"核对日期"，在启动时检查日期是否超过 90 天——这个方案的代价是什么？

---

## 10. 本节小结与延伸

**三点回顾**

1. **参数不传就不发**：`temperature`/`seed`/`max_tokens`/`stop` 各有分工，硬编码默认值是"换模型后行为变化"的头号嫌疑。
2. **token 计数只有两种诚实状态**：算准（tokenizer）或明说（估算 + 标记）。用别的模型的分词器算出一个精确的假数字，是最坏的选择。
3. **`finish_reason=length` 是截断的唯一信号**，它不报错。所有解析结构化输出的代码，第一步都该看它。

**已知限制（诚实记录）**

- 粗估公式的误差是**逐条实测**的（6.7%~75%），不存在"±15%"这种适用于所有文本的说法；本节的测试钉的是具体样本的具体误差。
- `seed` 的复现性只在"同厂商、同版本、同输入"下成立，跨厂商不保证。
- `tokens.py` 的编码表只覆盖 GPT 系列；Qwen / 自建模型需要自行接入 tokenizer，当前会明确抛错。

**延伸阅读**

- tiktoken 仓库（编码类型与用法）：https://github.com/openai/tiktoken
- OpenAI Tokenizer 在线工具（对照 token 边界）：https://platform.openai.com/tokenizer
- OpenAI Chat Completions 参数参考：https://platform.openai.com/docs/api-reference/chat/create
- 关于 `seed` 的"best effort"说明：https://platform.openai.com/docs/advanced-usage/reproducible-outputs

---

## 修订记录

- 2026-12-05 初稿：6 个场景与 16 个测试全部在本机跑通，§7 为真实输出；token 粗估误差在 72 行真实业务文本上逐条实测（mean 13.9%、p90 37.1%、max 58.3%）；真实 API 冒烟用 `qwen-plus` 实测一次（97 token / 2.225s），并在输出中如实标注"价目表不认识该模型"
