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
直接丢给 OpenAI 会被 400 拒绝 —— 这个坑 1.4b §8 有实测。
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
      2. 所有 properties 都进 required（可选字段要靠 anyOf + null 表达）

    title/description 等注解保留不动：strict 只校验结构与 required。
    深拷贝后再改，调用方的原 schema 不能被污染（2.1 的 tools 用同一份）。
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


def strict_problems(schema: dict[str, Any]) -> list[str]:
    """检查一份 schema 是否满足 strict 的两条硬性要求，返回缺陷列表。

    空列表 = 合规。它和 make_strict 是一对：一个负责改，一个负责验。
    对 mock 的服务端校验、CI 里的自检、以及接入新模型时的回归都直接复用。
    """
    problems: list[str] = []

    def walk(node: Any, path: str) -> None:
        if isinstance(node, dict):
            properties = node.get("properties")
            if isinstance(properties, dict):
                label = path or "$"
                if node.get("additionalProperties") is not False:
                    problems.append(f"{label} 缺 additionalProperties: false")
                required = set(node.get("required") or [])
                missing = sorted(set(properties) - required)
                if missing:
                    problems.append(f"{label} 的 required 少了：{missing}")
                for name, value in properties.items():
                    walk(value, f"{path}.{name}" if path else name)
            defs = node.get("$defs")
            if isinstance(defs, dict):
                for name, value in defs.items():
                    walk(value, f"$defs.{name}")
            # 其余位置（items / anyOf / allOf）也要递归
            for key in ("items", "anyOf", "oneOf", "allOf"):
                value = node.get(key)
                if isinstance(value, (dict, list)):
                    walk(value, path)
        elif isinstance(node, list):
            for index, value in enumerate(node):
                walk(value, f"{path}[{index}]")

    walk(schema, "")
    return problems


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
