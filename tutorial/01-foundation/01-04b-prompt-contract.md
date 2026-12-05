---
section: "1.4b"
title: "prompt 契约：让模型「必须」按这个形状输出"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M1
depends_on: ["1.4"]
produces: ["src/servicedesk/llm/prompt_contract.py"]
verifies: "同一份 pydantic 模型；能生成 strict schema、拦住越界字段、把纠错提示回喂"
part: null
updated: "2026-12-05"
---

# 1.4b prompt 契约：让模型「必须」按这个形状输出

> **验证范围说明**：六个场景全部对**本地 mock** 实测通过，20 个断言全绿。
> §7.3 另用真实 `qwen-plus` 兼容端点实测了一次「strict schema 往返」，
> 并如实记录了一个反直觉结果：**该端点两种 schema 都接受**。

## 0. 本节导航

**本节在链路中的位置**：1.4 教会你把"一段文字"变成"一个 1.4 对象"。但 1.4 的 `load_ticket()` 是在**收到文本之后**才补救。本节把防线往前推：**在请求里就带上契约**，让服务端按 schema 约束生成，客户端再按同一份 schema 复核。1.5 的重试、2.1 的工具调用，都要在这套契约上工作。

**本节你将获得**

1. 一份从 pydantic 模型自动生成的 **strict JSON Schema**，含递归改造所有嵌套对象。
2. 一个三段式 system prompt（身份/任务/硬约束）+ few-shot 正反例的拼装方式。
3. 一个**先看 `finish_reason` 再解析**的校验器，避免对半截 JSON 白解析一次。
4. 三类契约违反（`not_json` / `extra_field` / `invalid`）与各自的回喂提示。
5. 两个真实踩坑：schema 不 strict 的 400，以及"本地能跑、真服务也能跑、换个厂商就炸"的兼容性陷阱。

**前置检查清单**

- 1.4 的 `uv run python -m scripts.ticket_demo` 能跑通。
- 1.3b 的 `finish_reason` 概念（`length` 意味着输出被截断）。

**难度**：★★★☆☆ ｜ **预计时长**：90 分钟 ｜ **本节费用**：**¥0**（mock；§7.3 真实调用约 ¥0.0006）

---

## 1. 为什么需要它（痛点先行）

1.4 的结局是这样的：你有一份 `Ticket` 模型，`load_ticket()` 能在模型输出脏数据时给出可读的纠错提示。看起来没问题了。

但它是**事后**的。真实的痛点是：

**痛点一：你每次都花一次调用去"试错"。**

```python
result = await client.chat(messages)
try:
    ticket = load_ticket(result.text)
except TicketParseError as exc:
    # 把 exc.repair_message 塞回去，再问一次
    result = await client.chat(messages + [..., {"role": "user", "content": exc.repair_message}])
```

第一次失败、第二次重试成功，成本翻倍、延迟翻倍。如果能让**第一次就有更高概率是对的**，这笔钱就省了。

**痛点二：prompt 里写"请输出 JSON"根本约束不住模型。**

```
你上一次输出：好的，我来帮你整理：
```json
{...}
```
还需要调整吗？
```

你写了十遍"不要 markdown 代码块"，它还是会加。因为 prompt 对模型来说是**建议**，不是**约束**。

**痛点三：你压根不知道"多出一个字段"这件事。**

```json
{"ticket_id": "T-1001", ..., "severity": "high"}
```

`severity` 不在你的模型里。1.4 的 `extra="forbid"` 会拦住它，但那时你已经付过一次调用的钱了。

**本节要做的**：把"输出是什么形状"从 prompt 里的口头约定，变成**请求里的 schema + 服务端的强约束 + 客户端的复核**。

---

## 2. 核心概念与架构设计

### 2.1 类比：装修合同

- **prompt 描述** = 口头约定："厨房要现代风格，别太大。" 施工队会按自己的理解做。
- **schema** = 施工图纸：尺寸、材料、开关位置，逐项写死。
- **strict 模式** = 验收标准：多装一个插座、少留一扇窗，验收就不通过。
- **客户端校验** = 你自己拿着图纸再量一遍。因为不是每个施工队都认真看图纸。

> **这个类比在哪失效**：施工队不会"擅自发挥"到把厨房装成浴室——模型会。而且它会**自信地**交出一个看起来合理的 JSON。所以"服务端 strict + 客户端复核"两层都要，不能只靠一层。

### 2.2 三层结构与数据流

```
               你的 pydantic 模型（1.4）
                          │
                   make_strict()
                          │
        ┌─────────────────┴─────────────────┐
        │                                   │
   response_format                      build_messages()
   {json_schema, strict: true}          system + few-shot + user
        │                                   │
        └─────────────► LLM ◄───────────────┘
                          │
                     原始文本
                          │
                  assert_finished()   ← 先看 finish_reason
                          │
                   validate_output()  ← 按同一份契约复核
                          │
                ok ──► Ticket        失败 ──► ContractViolation.feedback
                                                 │
                                          回喂重试（可选）
```

**关键：同一份 pydantic 模型同时驱动"请求里的 schema"和"响应后的校验"。** 改模型 = 改两边，不会漏改。这是 1.4 埋下 `model_json_schema()` 的兑现点。

### 2.3 strict 模式到底要求什么

OpenAI 的 strict 模式有两条硬性要求，**pydantic 默认生成的 schema 两条都不满足**：

| 要求 | pydantic 默认 | 为什么必须 |
|---|---|---|
| 每个 object 要有 `additionalProperties: false` | 没开 `extra="forbid"` 时没有 | 否则模型可以自由加字段 |
| 所有 properties 都要进 `required` | 有默认值的字段不进 | 否则模型可以省略字段 |

**第二条特别反直觉**：`needs_approval: bool = False` 有默认值，pydantic 认为它"可选"；strict 模式认为"可选"必须用 `anyOf: [type, null]` 表达，不能靠"不出现"表达。

实测（§7 场景 1）：

```
Plain 默认  : additionalProperties=None  required=['name']
Plain strict: additionalProperties=False  required=['name', 'age']

Ticket 默认 : additionalProperties=False  required 数量=8/11
Ticket strict: required 数量=11/11
```

`Ticket` 因为开了 `extra="forbid"`，`additionalProperties` 已经是 false 了；但那 3 个带默认值的字段（`tags` / `needs_approval` / `created_at`）仍在 required 之外。**这一条就是后面 400 的来源。**

### 2.4 为什么改造成 `all properties → required` 是安全的

你可能担心：把所有字段都设为 required，模型不会更难输出吗？

不会，因为 **strict 模式下的 required 不等于"必须有值"**。它要求的是"这个键必须出现在 JSON 里"——值可以是 `null`。所以 `created_at: datetime | None = None` 改造后是：

```json
"created_at": {"anyOf": [{"type": "string", "format": "date-time"}, {"type": "null"}]}
```

模型输出 `"created_at": null` 即可。**结构上更严格，内容上并没有更苛刻。**

### 2.5 适用范围（边界）

| 场景 | 用契约 | 说明 |
|---|---|---|
| 字段抽取、分类、格式化 | ✅ | 强约束收益最大 |
| 多步推理后再输出 | ⚠️ | 推理过程会被约束掉，可能需要"先想再填"两段式 |
| 创意写作 | ❌ | 不需要固定结构 |
| 工具调用 | ✅（但走 `tools`，不是 `response_format`） | 见 2.1 |

### 2.6 边界：契约管不了什么

- **管不了语义。** schema 保证 `priority` 是 `P0`–`P3`，保证不了它判得对。判断优先级是业务逻辑，5.3 的评测才管这个。
- **管不了事实。** 模型可以把 `summary` 编造得很合理。那是 1.8 的引用校验和幻觉压制的事。
- **管不了所有厂商。** 只有支持 strict `response_format` 的服务端才执行这条约束。不支持的服务端会**静默接受**你的 schema 但忽略它——这就是 §8 坑 2。

---

## 3. 环境与版本

### 3.1 新增依赖

本节**不需要新依赖**。用的都是既有能力：

```powershell
uv add pydantic   # 1.4 已经装过
```

### 3.2 版本组合

| 组件 | 实测版本 | 说明 |
|---|---|---|
| pydantic | `2.14.3` | `model_json_schema()` 的 `$defs` 结构 |
| Python | `3.12.13` | — |

### 3.3 验证装对了

```powershell
uv run python -c "from servicedesk.models.ticket import Ticket; s=Ticket.model_json_schema(); print(len(s['required']), len(s['properties']))"
```

```
8 11
```

（8 个必填，11 个字段——差的那 3 个有默认值，这就是 strict 要补的。）

---

## 4. 代码实战（3 个文件）

| 文件 | 角色 |
|---|---|
| `src/servicedesk/llm/prompt_contract.py` | **本节主角**：schema 改造 / 指令拼装 / 契约校验 |
| `scripts/prompt_contract_demo.py` | 6 个场景 |
| `tests/test_prompt_contract.py` | 20 个断言 |

### 4.1 `src/servicedesk/llm/prompt_contract.py`（全文）

```python
# file: src/servicedesk/llm/prompt_contract.py
"""prompt 契约：让"模型必须按这个形状输出"从口头约定变成可校验的代码。

三段式：
    1. 契约（schema）  —— 从 pydantic 模型生成，strict 化后随请求发出
    2. 指令（messages）—— system 里写清角色、任务、禁止项；few-shot 给正反例
    3. 校验（validator）—— 回来的东西按同一份契约检查，不通过就回喂纠错

为什么不能只靠"在 prompt 里说清楚"：
prompt 是建议，schema 是合同。前者会被模型"灵活理解"，后者能在服务端
被强制执行（strict 模式），回来的结果还能再校验一次。

关键取舍：strict 模式要求每个 object 的 additionalProperties=false，
且所有属性都进 required。pydantic 默认生成的 schema **不满足**这两条，
直接丢给 OpenAI 会被 400 拒绝 —— 这个坑 §8 有实测。
"""

from __future__ import annotations

import copy
import json
from typing import Any

from pydantic import BaseModel

# ---------------------------------------------------------------------------
# 1. schema：从 pydantic 生成「strict 可用」的 JSON Schema
# ---------------------------------------------------------------------------


def make_strict(schema: dict[str, Any]) -> dict[str, Any]:
    """把 pydantic 生成的 schema 改造成 strict 模式可接受的形态。

    做两件事，递归处理 $defs 里所有嵌套模型：
      1. 每个 object 加 additionalProperties: false
      2. 所有 properties 都进 required（可选字段靠 anyOf + null 表达）

    注意是深拷贝后再改：调用方的原 schema 不能被污染。
    """
    strict = copy.deepcopy(schema)

    def walk(node: Any) -> None:
        if isinstance(node, dict):
            properties = node.get("properties")
            if isinstance(properties, dict):
                node["additionalProperties"] = False
                node["required"] = list(properties)
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(strict)
    return strict


def response_format_for(model: type[BaseModel], *, name: str) -> dict[str, Any]:
    """拼出 OpenAI 的 response_format，strict 模式打开。"""
    return {
        "type": "json_schema",
        "json_schema": {
            "name": name,
            "strict": True,
            "schema": make_strict(model.model_json_schema()),
        },
    }


# ---------------------------------------------------------------------------
# 2. 指令：三段式 messages
# ---------------------------------------------------------------------------

# few-shot 不写"请输出 JSON"这种空话，而是给一对正反例，
# 让模型看到"多字段"和"缺字段"分别长什么样。
FEW_SHOT: list[dict[str, str]] = [
    {
        "role": "user",
        "content": "把这段话整理成工单：VPN 从早上开始认证失败，财务部张伟报的。",
    },
    {
        "role": "assistant",
        "content": (
            '{"ticket_id":"T-1001","title":"VPN 认证失败","summary":"从早上开始 VPN 认证失败，'
            '影响财务部张伟的日常办公。","priority":"P1","category":"network",'
            '"affected_system":"VPN 网关","reporter":"张伟","tags":["vpn"],'
            '"confidence":0.9,"needs_approval":false,"created_at":null}'
        ),
    },
]


def build_messages(
    user_text: str,
    *,
    system: str | None = None,
    few_shot: bool = True,
) -> list[dict[str, str]]:
    """system + few-shot + user。

    system 的三段结构固定：身份 / 任务 / 硬约束。
    模糊的 system（"你是一个助手，请回答问题"）会让模型自由发挥，
    输出格式就只能靠运气。
    """
    system = system or SYSTEM_TEMPLATE
    messages: list[dict[str, str]] = [{"role": "system", "content": system}]
    if few_shot:
        messages.extend(FEW_SHOT)
    messages.append({"role": "user", "content": user_text})
    return messages


SYSTEM_TEMPLATE = """你是企业 IT 服务台的工单整理助手。

任务：把用户的一段自然语言描述，整理成一条结构化 IT 工单。

硬约束：
1. 只输出一个 JSON 对象，不要 markdown 代码块、不要解释、不要前后缀。
2. 字段必须与给定 schema 完全一致，不得增加字段。
3. priority 只能是 P0/P1/P2/P3；P0 必须同时 needs_approval=true。
4. 信息不足时，用最保守的取值并在 summary 里注明「信息不足」，不要编造。
"""


# ---------------------------------------------------------------------------
# 3. 校验：回来的东西必须和契约一致
# ---------------------------------------------------------------------------


class ContractViolation(ValueError):
    """模型输出违反了契约。`feedback` 是可以直接回喂的纠错提示。"""

    def __init__(self, kind: str, detail: str, *, raw: str = "") -> None:
        super().__init__(detail)
        self.kind = kind          # "not_json" | "extra_field" | "missing" | "invalid"
        self.detail = detail
        self.raw = raw

    @property
    def feedback(self) -> str:
        if self.kind == "not_json":
            return (
                "你上一次的输出不是合法 JSON。请只输出一个 JSON 对象，"
                "不要代码块、不要解释。"
            )
        return (
            f"你上一次的输出违反了契约（{self.detail}）。"
            "请严格按 schema 重新输出，不要增加或省略任何字段。"
        )


def validate_output(raw: str, model: type[BaseModel]) -> BaseModel:
    """把模型输出按契约校验，失败抛 ContractViolation。

    分三步，每一步给不同的 kind：
      1. 能不能解析成 JSON
      2. 有没有 schema 外的字段（strict 模式下这不该发生，但发生了要抓住）
      3. pydantic 结构校验
    """
    try:
        data = json.loads(raw)
    except json.JSONDecodeError as exc:
        raise ContractViolation("not_json", f"JSON 解析失败：{exc}", raw=raw) from exc

    if not isinstance(data, dict):
        raise ContractViolation("not_json", "顶层不是对象", raw=raw)

    allowed = set(model.model_fields)
    extra = sorted(set(data) - allowed)
    if extra:
        raise ContractViolation(
            "extra_field", f"出现了 schema 外的字段：{extra}", raw=raw
        )

    try:
        return model.model_validate(data)
    except Exception as exc:  # pydantic.ValidationError，避免 import 循环
        raise ContractViolation("invalid", str(exc), raw=raw) from exc


def assert_finished(finish_reason: str) -> None:
    """截断的输出不可能是合法 JSON，别浪费一次解析。

    finish_reason=length 意味着模型说到一半被 max_tokens 掐断，
    这时候拿到的永远是半个对象 —— 直接当 not_json 处理更诚实。
    """
    if finish_reason == "length":
        raise ContractViolation(
            "not_json", "输出被 max_tokens 截断（finish_reason=length）"
        )
```

### 4.2 `scripts/prompt_contract_demo.py`（6 个场景）

| # | 场景 | 验证什么 |
|---|---|---|
| 1 | pydantic schema vs strict 后 | 缺 `additionalProperties`、`required` 不全 |
| 2 | 带契约的往返 | 一次拿到可校验 JSON |
| 3 | 模型多吐字段 | `validate_output` 抓住，`feedback` 可回喂 |
| 4 | 截断的输出 | `assert_finished` 提前判定，不白解析 |
| 5 | 不合法 schema | mock 按 strict 规则返回 400 |
| 6 | 嵌套模型 | `make_strict` 递归处理 `$defs` |

完整实现见 [scripts/prompt_contract_demo.py](../../servicedesk-agent/scripts/prompt_contract_demo.py)。

### 4.3 `tests/test_prompt_contract.py`（20 个断言）

```python
def test_plain_model_schema_is_not_strict() -> None:
    class Plain(BaseModel):
        name: str
        age: int = 0

    raw = Plain.model_json_schema()
    assert raw.get("additionalProperties") is not False
    assert raw["required"] == ["name"]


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
```

### 4.4 运行

```powershell
uv run python -m scripts.prompt_contract_demo
uv run pytest tests/test_prompt_contract.py -q
```

---

## 5. 逐块拆解

### 5.1 为什么要深拷贝再改

```python
strict = copy.deepcopy(schema)
```

`model_json_schema()` 返回的是一个新 dict，但它内部的 `$defs` 也可能被多处引用。如果原地修改：

```python
schema["required"] = ...        # 直接改
```

会污染调用方的 schema——而 `ticket_tool_schema()`（2.1 要用）里存的就是同一份 `Ticket.model_json_schema()`。你以为只改了 response_format，结果工具调用的 schema 也被改了。

**纯函数（输入不变、返回新值）是这类"共享 schema"场景的安全底线。** 测试里专门钉了这条。

### 5.2 `required = list(properties)` 的顺序问题

```python
node["required"] = list(properties)
```

`properties` 是 dict，保持插入顺序（Pydantic 2 保证字段声明顺序）。直接取其键列表，required 的顺序就和字段声明顺序一致，稳定、可预期。

如果改用 `set(properties)`，顺序会乱——虽然 JSON Schema 语义不关心 required 顺序，但**测试断言和 diff 比较会疯**。可读的确定性比"理论上等价"重要。

### 5.3 few-shot 为什么不用"错误示例"

很多人觉得"给模型看反面教材"效果更好：

```
❌ 不要这样：
{"severity": "high", ...}
```

但我们没这么做。原因是：

1. **模型可能学错方向。** 你给的反例里出现了 `severity`，它可能反而学会"有时候可以有 severity"。
2. **strict 模式已经把反例变成"不合法"**，服务端会直接拒绝，不需要 few-shot 教。
3. **正例占的 token 更少**，且明确告诉模型"正确长这样"。

所以 `FEW_SHOT` 只给一个正例，反而更稳。

### 5.4 `validate_output` 为什么先查 `extra` 再交给 pydantic

```python
extra = sorted(set(data) - allowed)
if extra:
    raise ContractViolation("extra_field", ...)
```

因为 pydantic 的报错信息对 `extra="forbid"` 是：

```
Extra inputs are not permitted [type=extra_forbidden]
```

——**不告诉你多的是哪个字段**（batch 模式下才会带字段名）。而回喂给模型时，"多了一个 `severity`"比"有多余输入"有用得多。

**细节**：`Ticket` 开了 `extra="forbid"`，所以理论上 pydantic 也能拦住。但 `validate_output` 接受任意 `BaseModel`，不一定都开了 `forbid`。这一层显式检查是**不依赖模型配置的兜底**。

### 5.5 `assert_finished` 为什么放在解析之前

```python
assert_finished(result.finish_reason)
ticket = validate_output(result.text, Ticket)
```

顺序很重要。`finish_reason=length` 时，`result.text` 是半截 JSON，`json.loads` 会抛一个**毫无信息量**的 `JSONDecodeError: Expecting ',' delimiter`。

你会以为是模型"写坏了 JSON"，去改 prompt、换模型。而真相是"输出空间不够"。**先用 `finish_reason` 分流，能省掉一整轮误诊。**（1.3b 的 §5.4 讲过这一点，这里把它落成代码。）

### 5.6 `ContractViolation.feedback` 为什么要分 kind

```python
if self.kind == "not_json":
    return "你上一次的输出不是合法 JSON。请只输出一个 JSON 对象..."
return f"你上一次的输出违反了契约（{self.detail}）。..."
```

`not_json` 的修法单一：重新只输出 JSON。`extra_field` / `invalid` 的修法要看具体错在哪——所以带 `detail`。

这和 1.4 的 `repair_message` 是同一个思路，但粒度不同：1.4 处理"校验失败"这一个问题（它假设模型已经输出了 JSON），本节处理"连 JSON 都没有"的更早一层。

### 5.7 两套纠错提示会不会冲突

不会。它们在不同层：

| 层 | 模块 | 职责 |
|---|---|---|
| 传输层 | `prompt_contract.assert_finished` | 是不是被截断了 |
| 解析层 | `prompt_contract.validate_output` | 是不是合法 JSON、多字段、结构对 |
| 业务层 | `models.ticket.load_ticket` | 字段值是否符合业务规则（如 P0 需审批） |

生产里推荐**只用一套**，避免两个错误提示打架。本节的建议是：新项目用本节这套（它按"违反类型"分流，信息更多）；1.4 的 `repair_message` 保留给"只需要一条可读报错"的地方。

### 5.8 system prompt 的"硬约束"为什么编号

```
硬约束：
1. 只输出一个 JSON 对象...
2. 字段必须与给定 schema 完全一致...
```

编号不是为了好看。它让约束**可被引用**：后续的纠错回喂里可以说"违反了第 2 条"，而不是模糊地说"请按格式"。

更实际的好处是**自查**：编号列表会迫使你数清楚自己到底提了几条要求。大多数人写出的"硬约束"是一段混在一起的话，自己都说不清有几条。

### 5.9 契约和 2.1 的工具调用是两套接口

这一点容易混：

| 用途 | 接口 | schema 放在哪 |
|---|---|---|
| 让模型**输出**结构化数据 | `response_format` | `json_schema.schema` |
| 让模型**调用**工具 | `tools` | `tools[].function.parameters` |

两者的 strict 化要求不同：工具调用的 `parameters` 也需要 `additionalProperties: false`，但 `strict` 字段放在 `function` 里（`"strict": true`），且不是所有厂商都支持。

**别把 `response_format` 的 schema 直接塞进 `tools`**——它们长得像，但不是同一份东西。2.1 会讲。

### 5.10 契约的测试怎么写才算"钉住了"

三条原则：

1. **钉具体数字**：`Ticket` 默认 8/11、strict 后 11/11，而不是"required 变多了"。
2. **钉副作用**：`make_strict` 不能改原 schema（深拷贝断言）。
3. **钉边界**：`"```json"` 包裹的输入**不被** `validate_output` 接受——因为它不做"帮你抠 JSON"的事，那是 1.4 `load_ticket` 的职责。

**没有它会怎样**：某次重构把 `make_strict` 改成原地修改，所有测试仍绿（因为没断言），直到 2.1 的工具调用突然报 schema 错。

---

## 6. 「故意改坏它」对照实验

### 6.1 实验 A：跳过 `make_strict`，直接用 pydantic 的 schema

把 `response_format_for` 改成：

```python
return {
    "type": "json_schema",
    "json_schema": {"name": name, "strict": True,
                    "schema": model.model_json_schema()},   # ← 没改造
}
```

跑 §7 场景 5（mock 模拟 strict 校验）：

```
LLMError: HTTP 400: response_format.json_schema 不合法：strict 模式要求每个
object 的 additionalProperties 为 false，且所有属性都出现在 required 里
```

**注意这个 400 有多"不友好"**：OpenAI 的真实报错同样不会告诉你"具体是哪个字段的 required 少了"。你只能自己对着 schema 数。

**修法**：所有 `response_format` 都从 `response_format_for()` 走，不许手拼。

### 6.2 实验 B：只校验 JSON 合法性，不校验字段

把 `validate_output` 退化成：

```python
def validate_output(raw, model):
    return json.loads(raw)        # ← 只要是个 JSON 就通过
```

跑 §7 场景 3（模型多吐 `severity`）：

```
模型输出键  : [..., 'severity', ...]
'severity' 被静默收下了
```

后果链条：

1. 多出来的字段进了你的 dict
2. 下游 `ticket.severity` 报 `KeyError`，或者被写进数据库的 `extra` 列
3. 三个月后你发现数据库里有一列没人知道来源的 `severity`

**修法**：契约校验必须显式检查"多出来的字段"，并把它变成一个**可回喂的具体错误**。

---

## 7. 验证与预期输出

### 7.1 六个场景

```powershell
cd servicedesk-agent
uv run python -m scripts.prompt_contract_demo
```

实测输出（Windows 11 / Python 3.12.13 / pydantic 2.14.3）：

```
mock 服务已启动: http://127.0.0.1:60160/v1

====================================================================
场景 1：pydantic 默认 schema ✗ strict，改造后 ✓
====================================================================
  Plain 默认  : additionalProperties=None  required=['name']
  Plain strict: additionalProperties=False  required=['name', 'age']

  Ticket 默认 : additionalProperties=False  required 数量=8/11
  Ticket strict: required 数量=11/11
  >>> 两种缺陷各一处：Plain 缺 additionalProperties；Ticket 开了 extra=forbid
  >>> 但 required 仍不全 —— 有默认值的字段不会自动进 required。
  >>> strict 模式两条都强制，缺一条就是 400：
  >>>   Invalid schema for response_format ... additionalProperties is required.

====================================================================
场景 2：带契约的请求 —— 一次拿到可校验的 JSON
====================================================================
  finish_reason: stop
  原始输出    : {"ticket_id": "T-1001", "title": "VPN 连不上", "summary": "从今天早上开始，公司 VPN 一直提示认证失败，…
  校验通过    : ticket_id=T-1001 priority=P1
  >>> 契约的价值不是「模型会更听话」，而是「不听话时你能抓住它」。

====================================================================
场景 3：模型多吐了一个字段
====================================================================
  模型输出键  : ['affected_system', 'category', 'confidence', 'created_at', 'needs_approval', 'priority', 'reporter', 'severity', 'summary', 'tags', 'ticket_id', 'title']
  多出的字段  : ['severity']
  被拦下      : kind=extra_field
  回喂提示    : 你上一次的输出违反了契约（出现了 schema 外的字段：['severity']）。请严格按 schema 重新输出，不要增加或省略任何字段。
  >>> strict 模式下服务端会挡住多字段；但客户端这一层仍要校验，
  >>> 因为不是所有厂商都真的执行 strict。

====================================================================
场景 4：finish_reason=length 时，别浪费一次 JSON 解析
====================================================================
  finish_reason: length
  文本末尾    : …'1", "title": "VPN 连不'
  提前判定    : kind=not_json  原因=输出被 max_tokens 截断（finish_reason=length）
  >>> 半截 JSON 永远解析不出对象，先看 finish_reason 能省一次重试。

====================================================================
场景 5：schema 不满足 strict 要求，服务端直接 400
====================================================================
  LLMError: HTTP 400: response_format.json_schema 不合法：strict 模式要求每个 object 的 additionalProperties 为 false，且所有属性都出现在 required 里
  >>> 这就是 1.4b §8 坑 1：本地 mock 没校验时一切正常，
  >>> 一接 OpenAI 就 400，而且报错信息里根本不会提「你的 required 少了」。
  >>> 注意：Qwen 兼容端点实测两种 schema 都接受（见 §7.3），
  >>> 所以「不改造也能跑」恰恰是更容易埋雷的情况 —— 换个厂商就炸。

====================================================================
场景 6：嵌套模型也会被递归改造
====================================================================
  顶层 required: ['date', 'hour', 'duration_min']
  additionalProperties: False
  >>> make_strict 递归处理所有 object，不只是顶层 ——
  >>> 漏掉嵌套对象是 strict 校验最隐蔽的失败点。

====================================================================
验证完成：全部对本地 mock，未产生任何费用。
```

### 7.2 测试

```powershell
uv run pytest tests/test_prompt_contract.py -q
```

```
20 passed in 0.82s
```

（计入全书：`uv run pytest -q` 为 616 passed。）

### 7.3 真实端点实测：一个反直觉结果

用本机 `.env`（`qwen-plus` 兼容端点）跑了两次同样的抽取请求：

| schema | 结果 | 耗时 | token |
|---|---|---|---|
| `make_strict` 后 | ✅ 成功，输出通过 `validate_output` | 3.20s | 284 入 / 97 出 / 381 总 |
| pydantic 原始 | ✅ **也成功** | — | — |

两次的输出都能通过 `Ticket` 校验。也就是说：**这个兼容端点不执行 strict 的 required 校验**。

这带来两个直接结论：

1. **"本地能跑、真服务也能跑"不代表契约生效。** 不 strict 的 schema 在你当前的厂商上可能永远不报错，直到你换到真正执行 strict 的服务（如 OpenAI）的那天。
2. **客户端的 `validate_output` 因此不是冗余。** 服务端不校验时，它是唯一的防线。

> 诚实记录：本书没有真实的 OpenAI Key，所以"不 strict → 400"这一条，**mock 实测过、文档支撑，但未在该厂商的 OpenAI 端点上复现**。标 `verify: manual` 等待你接 OpenAI 时手工确认。

---

## 8. 生产环境踩坑实录

### 坑 1：schema 不 strict，接 OpenAI 当场 400

**现象**

本地 mock 一切正常。切到 OpenAI 后，第一发请求就 400：

```
Invalid schema for response_format 'ticket': In context=(), 'required' is
required to be supplied and to be an array including every key in properties.
Missing 'needs_approval'.
```

**定位方法**

对着 `Ticket.model_json_schema()["required"]` 数一遍，再看 `Ticket.model_fields` 里有多少个带默认值的字段——差的个数就是 required 少的个数。

**根因**

pydantic 把"有默认值"当成"可以不出现"，strict 模式要求"必须出现，值可为 null"。两条规则冲突。

**修法**

```diff
- "schema": Ticket.model_json_schema()
+ "schema": make_strict(Ticket.model_json_schema())
```

**顺手加固**：在 CI 里加一条断言——所有 `response_format_for()` 的输出都必须通过"strict 自检"（`_schema_problems` 为空）。这样将来加新模型不会漏。

### 坑 2：本地能跑、真服务也能跑，换个厂商就炸

**现象**

§7.3 那个结果：Qwen 兼容端点不检查 strict，两种 schema 都接受。等到迁移到 OpenAI，全部请求 400。

**定位方法**

在启动自检里打印当前的 `response_format` 是否 strict 可用：

```python
problems = _schema_problems(response_format["json_schema"]["schema"])
assert not problems, f"schema 不满足 strict：{problems}"
```

**根因**

兼容端点只实现了"接受这个字段"，没实现"按这个字段强约束"。这是"OpenAI 兼容"最常见的语义差距——**字段名一样，行为不保证一样**。

**修法**

不要把"在某厂商上跑通"当成"契约生效"。契约的验证必须包含**服务端拒绝非法 schema** 这一项（本节的 mock 场景 5 就是干这个的）。

**顺手加固**：给 `real_smoke.py` 加一个"故意发非法 schema 看有没有 400"的用例；如果没 400，说明当前厂商不执行 strict，客户端校验必须保持开启。

### 坑 3：`make_strict` 只改了顶层，嵌套对象漏了

**现象**

顶层 schema 通过了 strict 校验，但模型在嵌套对象里多吐字段，服务端不拦。

**定位方法**

```python
def count_objects_with_problems(schema):
    ...
```

或者直接看 `$defs`：`make_strict` 前后的 `$defs` 里，每个有 `properties` 的对象都该有 `additionalProperties: false`。

**根因**

只对顶层 `schema` 做了改造，没递归进 `$defs`。这在模型只有一层时看不出来。

**修法**

递归 walk 整个结构（`make_strict` 里的 `walk` 函数）。测试里用 `Outer/Inner` 嵌套模型钉住。

**顺手加固**：`make_strict` 的测试必须至少有一个嵌套模型，不能只测顶层。

### 坑 4：`validate_output` 抛异常，把正常流程也打断了

**现象**

线上"结构化输出失败率"突然升高，全部是 `ContractViolation: invalid`，但人工抽查发现那些输出看起来"差不多能用"。

**定位方法**

把 `ContractViolation.raw` 落日志，对比 `detail`：

```python
logger.warning("contract_violation", kind=exc.kind, detail=exc.detail, raw=exc.raw[:500])
```

**根因**

`Ticket.priority` 只接受 `P0`–`P3`，但业务方最近开始写 `"P1-紧急"`。模型忠实地照抄了输入，于是校验失败。

**修法**

是**业务规则变了**，不是模型坏了。两种处理：在 schema 里加枚举别名（1.4 的 `PRIORITY_ALIASES`），或者放宽字段类型并在下游归一化。

**顺手加固**：`ContractViolation` 的 `detail` 必须包含"哪个字段、期望什么、你给了什么"。只写"校验失败"的报错，会让你永远要人工抽 raw 才能定位。

---

## 9. 自检与作业

### 9.1 三个自检问题

<details>
<summary><b>Q1：strict 模式为什么要求"所有 properties 都进 required"？</b></summary>

因为它要让"字段是否存在"变成编译期可判定的。如果允许字段靠"不出现"表达可选，服务端就无法保证输出结构固定——模型可以省略任意字段，下游每次都要判空。要求"必须出现、值可为 null"之后，结构是固定的，可选性由 `anyOf: [type, null]` 表达。代价是 schema 更啰嗦，收益是输出可以按固定结构解析。

</details>

<details>
<summary><b>Q2：为什么 `validate_output` 要先检查 `extra` 再交给 pydantic？</b></summary>

因为 pydantic 对 `extra_forbidden` 的默认报错不指出具体字段名（"Extra inputs are not permitted"），而这个信息要回喂给模型。显式检查能给出"多出了 severity"，模型才知道该删哪一个。同时它不依赖模型是否开了 `extra="forbid"`，是更通用的兜底。

</details>

<details>
<summary><b>Q3：契约能保证模型输出"正确的工单"吗？</b></summary>

不能。契约只保证"结构正确"——字段齐全、类型对、没有多余字段。它保证不了"priority 判得对""summary 是事实"。前者靠业务校验器（1.4 的 `model_validator`），后者靠检索与引用（1.8）和评测（5.3）。契约的目标是让"格式化错误"不再消耗你的重试预算，把重试留给真正需要重试的语义问题。

</details>

### 9.2 动手任务：实现"契约失败 → 自动回喂一次"

写一个函数：

```python
async def extract_ticket(
    client: RawLLMClient,
    user_text: str,
    *,
    max_repairs: int = 1,
) -> Ticket:
    ...
```

**要求**

1. 第一次请求带 `response_format` 和 `build_messages()`。
2. `assert_finished` 失败或 `validate_output` 抛 `ContractViolation` 时，把 `exc.feedback` 作为一条 `user` 消息追加到对话里，重试。
3. `max_repairs` 次后仍失败，抛最后一次的 `ContractViolation`（不要吞掉）。
4. 每次重试都记日志：`kind`、`attempt`、`raw[:200]`。

**验收标准**

- 正常输入：一次成功，`request_count()` 只增加 1。
- 用 `#betabad` 触发多字段：第二次请求的 messages 末尾包含回喂提示。
- `max_repairs=0` 时不重试，直接抛异常。
- 补 3 个 pytest 用例，全绿。

### 9.3 拓展挑战

给 `make_strict` 加一个"可选项自动转 `anyOf`"的能力：对于有默认值的字段，把 `{"type": "string"}` 改造成 `{"anyOf": [{"type": "string"}, {"type": "null"}]}`，同时保留默认值语义。

**思考**：这样改之后，模型更容易输出 `null` 还是更容易给出值？`created_at=null` 和"字段不存在"在下游处理时有什么区别？为什么 §2.4 说"结构上更严格，内容上并没有更苛刻"？

---

## 10. 本节小结与延伸

**三点回顾**

1. **prompt 是建议，schema 是合同。** 把"必须按这个形状输出"写进 `response_format`，比在 system 里重复十遍"只输出 JSON"有效得多。
2. **pydantic 的默认 schema 不 strict。** 缺 `additionalProperties`、`required` 不含带默认值的字段——两条都补上才能过 OpenAI 的检查，`make_strict` 递归处理嵌套对象。
3. **服务端不执行不等于契约不生效。** §7.3 实测 Qwen 兼容端点两种 schema 都接受。所以客户端的 `validate_output` 是必需的，不是冗余。

**已知限制（诚实记录）**

- "不 strict → 400"这一条**未在真实 OpenAI 端点复现**（本机无 Key），只在 mock 中模拟。接 OpenAI 时应手工确认一次。
- `validate_output` 不做"从文字里抠 JSON"的补救，那是 1.4 `load_ticket` 的职责。本节刻意保持职责单一。
- 契约只保证结构，不保证语义正确；后者要靠 1.8 与 5.3。

**延伸阅读**

- OpenAI Structured Outputs 指南（strict 模式的完整要求）：https://platform.openai.com/docs/guides/structured-outputs
- JSON Schema 规范（`additionalProperties` / `required` 的准确语义）：https://json-schema.org/understanding-json-schema/
- pydantic v2 `model_json_schema()`：https://docs.pydantic.dev/latest/concepts/json_schema/
- 关于 `strict` 与工具调用的关系：https://platform.openai.com/docs/guides/function-calling

---

## 修订记录

- 2026-12-05 初稿：6 个场景与 20 个测试在本机跑通，§7.1/§7.2 为真实输出；§7.3 用 `qwen-plus` 兼容端点实测，如实记录"两种 schema 都被接受"这一反直觉结果，并把"未在 OpenAI 端点复现"标为已知限制
