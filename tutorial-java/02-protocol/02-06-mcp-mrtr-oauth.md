---
section: "2.6"
title: "用 MRTR + OAuth 2.0 处理「缺信息」与「缺权限」"
stage: 2
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M2
depends_on: ["2.5"]
produces:
  - "src/main/java/com/example/servicedesk/mcp/Mrtr.java"
  - "src/main/java/com/example/servicedesk/mcp/Auth.java"
verifies: "演示「工具说缺审批人 → 补上后重试成功」的完整往返"
part: null
updated: "2026-12-06"
---

# 2.6 用 MRTR + OAuth 2.0 处理「缺信息」与「缺权限」

## 0. 本节导航

**位置**：2.5 的 Server 已经能并发、能订阅，但它对外**谁都能调**，且遇到"参数不全"只会报错。本节补上两块上线必被问的东西：**认证与授权**（缺权限），以及 **MRTR 多轮往返**（缺信息）。2.7 会把这三件能力接回 Agent，做 M2 验收。

**本节你将获得**

1. 分清 **401 与 403**：认不出你 vs 认出了但权限不够——下一步动作完全不同。
2. 一套 MRTR 往返：工具返回 `input_required` → 客户端补 `inputResponses` → **重发原请求** → 完成（实测跨实例可用）。
3. 一条安全原则：**审批人不能由模型提供**，必须来自用户/宿主补的输入。
4. 一个反例：`requestState` 不共享存储，跨实例就失效（和 2.3 的 Session 一个下场）。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.5 已完成 | `mvn test` | 95 个用例全绿（含本节 7 个） |
| `resultType` 的含义 | 2.3 | 知道 `complete` / `input_required` |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：把 401 和 403 混成一个。**

用户 token 过期，你返回"权限不足"。他去找管理员加权限，加完还是不行——因为真正的问题是**token 过期**，该重新登录。**客户端拿不到正确信号，就会做错误的自救。**

**场景二：缺审批人时，模型自己编一个。**

工具要审批人，模型顺手填了 `"li.si"`（它从历史对话里见过这个名字）。于是**一次没有真实审批的高危操作被执行了**。这不是模型坏，是你把"谁批准"的决定权交给了它。

**场景三：你报错"缺少参数"，用户只能重来一遍。**

正确做法是：Server 明确说"我还缺审批人"，Client 补上后**重发同一个请求**，上下文不丢、进度不退。这就是 MRTR。

---

## 2. 核心概念与架构设计

### 2.1 类比：银行柜台

| 情形 | 银行 | 本节 |
|---|---|---|
| 没带身份证 | 办不了，请先去取证件 | **401 未认证** |
| 带了身份证，但没有该账户的操作权 | 办不了，请让有权人授权 | **403 作用域不足** |
| 表格缺一个签字 | 先填，填完接着办，不用重新排队 | **MRTR `input_required`** |

> **这个类比在哪儿失效**：银行柜员会**当面核验**签字是不是本人；你的 Server 只会检查"这个字段有没有值"。所以审批人必须是**可信来源补进来的**（宿主/用户），不能是模型生成的。

### 2.2 两条完全不同的路

```
        ┌──────────────────────────────┐
        │ 请求进来（带 token）           │
        └──────────────────────────────┘
                    │
        token 认不出来？ ── 是 ──▶ 401（-32000）：去换 token / 重新登录
                    │ 否
        作用域够吗？ ── 否 ──▶ 403（-32003）：去申请权限，换 token 才有用
                    │ 是
        工具需要审批人？ ── 是且缺 ──▶ resultType=input_required + requestState
                    │                        │
                    │                        └─ Client 补 inputResponses，重发原请求
                    ▼
                 执行 → complete
```

**注意两条路的"下一步"不同**：401 要**重新认证**，403 要**改授权**，MRTR 要**补参数**。混在一起，用户就只会瞎试。

### 2.3 MRTR 的协议形状

```json
{
  "id": "2",
  "result": {
    "resultType": "input_required",
    "requestState": "mrtr-32eae830",
    "inputRequired": {
      "inputRequests": [
        { "id": "approver", "prompt": "请提供审批人账号，例如 li.si", "schema": { "type": "string" } }
      ]
    }
  }
}
```

客户端补齐后**重发同一个 `tools/call`**，并在 `params` 里加：

```json
{ "requestState": "mrtr-32eae830", "inputResponses": { "approver": "li.si" } }
```

### 2.4 `requestState` 的三条硬性质

| 性质 | 为什么 | 破坏后的后果 |
|---|---|---|
| **不透明** | 不能让客户端读出"还缺什么"并伪造 | 客户端可绕过服务端策略 |
| **一次性** | 用完即废 | 同一审批被重放，产生重复操作 |
| **可跨实例** | 无状态部署（2.3/2.5） | 换实例就"状态无效"（本节实测） |

所以它必须存**外部存储**，且带 TTL（本节先不做 TTL，作业里补）。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 95 个测试。

---

## 4. 代码实战

### 4.1 `Auth.java`

```java
// file: src/main/java/com/example/servicedesk/mcp/Auth.java
package com.example.servicedesk.mcp;

import java.util.Map;
import java.util.Set;

public final class Auth {

    public static final String ASSET_READ = "asset:read";
    public static final String PERMISSION_READ = "permission:read";
    public static final String TICKET_WRITE = "ticket:write";

    public record Identity(String name, Set<String> scopes) {
        public boolean authenticated() {
            return !"unauthenticated".equals(name);
        }

        public boolean hasScope(String scope) {
            return scopes.contains(scope) || scopes.contains("*");
        }
    }

    private final Map<String, Identity> tokens;

    public Auth(Map<String, Identity> tokens) {
        this.tokens = Map.copyOf(tokens);
    }

    public static Auth demo() {
        return new Auth(Map.of(
                // 空 token = 匿名：只保留只读能力（2.5 的 query_asset 因此仍可用）
                "", new Identity("anonymous", Set.of(ASSET_READ, PERMISSION_READ)),
                "readonly-token", new Identity("audit-bot", Set.of(ASSET_READ, PERMISSION_READ)),
                "dev-token", new Identity("dev", Set.of("*"))));
    }

    /** 未知 token 返回"未认证"，**不要**降级成匿名。 */
    public Identity authenticate(String token) {
        String key = token == null ? "" : token.strip();
        Identity identity = tokens.get(key);
        return identity == null ? new Identity("unauthenticated", Set.of()) : identity;
    }
}
```

### 4.2 `Mrtr.java`

```java
// file: src/main/java/com/example/servicedesk/mcp/Mrtr.java
package com.example.servicedesk.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class Mrtr {

    public record InputRequest(String id, String prompt, String schemaType) {
    }

    public record Pending(String tool, String argumentsJson, List<InputRequest> requests) {
    }

    private final Map<String, Pending> pending;

    public Mrtr() {
        this(new ConcurrentHashMap<>());
    }

    public Mrtr(Map<String, Pending> pending) {
        this.pending = pending;
    }

    /** 外部存储的实例池共用一个 Map 时，才能在任意实例上恢复挂起请求。 */
    public static Map<String, Pending> newSharedStore() {
        return new ConcurrentHashMap<>();
    }

    public String create(String tool, String argumentsJson, List<InputRequest> requests) {
        String state = "mrtr-" + UUID.randomUUID().toString().substring(0, 8);
        pending.put(state, new Pending(tool, argumentsJson, List.copyOf(requests)));
        return state;
    }

    public Pending get(String state) {
        return pending.get(state);
    }

    public void complete(String state) {
        pending.remove(state);
    }

    public int pendingCount() {
        return pending.size();
    }

    public static ObjectNode inputRequiredResult(String tool, String requestState, String inputId,
                                                 String prompt, String schemaType, boolean authenticated) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        result.put("resultType", "input_required");
        result.put("requestState", requestState);
        ObjectNode required = result.putObject("inputRequired");
        ObjectNode request = required.putArray("inputRequests").addObject();
        request.put("id", inputId);
        request.put("prompt", prompt);
        ObjectNode schema = request.putObject("schema");
        schema.put("type", schemaType);

        ObjectNode content = result.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", "还缺信息才能继续：" + prompt);
        result.put("isError", false);
        result.put("authState", authenticated ? "authenticated" : "unauthenticated");
        result.put("resultTypeHint", "客户端应补齐 inputResponses 后重发同一请求");
        return result;
    }

    public Map<String, Integer> pendingByTool() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Pending value : pending.values()) {
            counts.merge(value.tool(), 1, Integer::sum);
        }
        return counts;
    }

    public static List<InputRequest> singlePrompt(String id, String prompt) {
        List<InputRequest> requests = new ArrayList<>();
        requests.add(new InputRequest(id, prompt, "string"));
        return requests;
    }
}
```

### 4.3 `McpServer` 里的策略层（节选）

```java
    /** 工具 → 所需作用域。 */
    private static final Map<String, String> REQUIRED_SCOPE = Map.of(
            "reset_vpn_password", Auth.TICKET_WRITE);

    /** 需要"审批人"的工具：缺就返回 input_required。 */
    private static final java.util.Set<String> APPROVAL_REQUIRED = java.util.Set.of("reset_vpn_password");

    public static final int INSUFFICIENT_SCOPE = -32003;

    private ObjectNode callTool(String id, JsonNode params, Auth.Identity identity) {
        String name = params.path("name").asString("");
        if (!tools.names().contains(name)) {
            return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                    "未知工具: " + name + "，可用: " + tools.names());
        }
        String arguments = params.path("arguments").isMissingNode()
                ? "{}" : params.path("arguments").toString();

        // ① 权限：认得出人，但作用域不够 → 403
        String scope = REQUIRED_SCOPE.get(name);
        if (scope != null && !identity.hasScope(scope)) {
            return JsonRpc.error(id, INSUFFICIENT_SCOPE,
                    "Forbidden: 工具 " + name + " 需要作用域 " + scope + "，当前身份 "
                            + identity.name() + " 只有 " + identity.scopes() + "（403）。");
        }

        // ② 缺信息：缺审批人 → input_required，补齐后重试原请求
        if (APPROVAL_REQUIRED.contains(name)) {
            String requestState = params.path("requestState").asString("");
            String approver = params.path("inputResponses").path("approver").asString("");
            if (approver.isBlank()) {
                String state = mrtr.create(name, arguments,
                        Mrtr.singlePrompt("approver", "请提供审批人账号，例如 li.si"));
                return JsonRpc.result(id, Mrtr.inputRequiredResult(
                        name, state, "approver", "请提供审批人账号，例如 li.si", "string", true));
            }
            Mrtr.Pending pending = mrtr.get(requestState);
            if (pending == null || !pending.tool().equals(name)) {
                return JsonRpc.error(id, JsonRpc.INVALID_PARAMS,
                        "requestState 无效或已过期: " + requestState
                                + "（若跨实例重试，挂起状态必须放在共享存储里）");
            }
            arguments = withField(pending.argumentsJson(), "approver", approver);
            mrtr.complete(requestState);
        }

        String output = tools.execute(name, arguments);
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        result.putArray("content").addObject().put("type", "text").put("text", output);
        result.put("isError", false);
        result.put("resultType", "complete");
        return JsonRpc.result(id, result);
    }
```

### 4.4 测试

`mcp/MrtrAuthTest` 共 7 个用例：

| 用例 | 断言 |
|---|---|
| `anonymousWriteIsForbidden` | `-32003`，消息含 `ticket:write` 与 `anonymous` |
| `readScopeStillWorks` | 只读 token 仍能 `query_asset` |
| `missingApproverReturnsInputRequired` | `resultType=input_required`、`requestState` 以 `mrtr-` 开头、要 `approver` |
| `resendWithApproverCompletesOnAnotherInstance` | 共享存储下换实例完成，输出含"审批人 li.si" |
| `isolatedInstanceRejectsState` | 不共享存储 → `-32602`「requestState 无效或已过期」 |
| `stateIsOneShot` | 成功后重放同一 state 被拒 |
| `unknownTokenIsUnauthorized` | 未知 token → `-32000`「Unauthorized」 |

---

## 5. 逐块拆解

**① 为什么 401 与 403 必须分开**

因为客户端的**下一步动作**不同：401 → 重新登录/刷新 token；403 → 去申请权限或换一个有权限的 token。把 403 报成 401，用户会一直重登；把 401 报成 403，用户会去找管理员要权限——**两个都解决不了问题**。

**② 为什么"缺信息"不用错误码，而用 `input_required`**

因为它是**正常流程**，不是异常：任务没失败，只是需要补充。用错误码会让客户端把它记成失败、触发重试（2.1 的轮次上限），而 MRTR 要求的是"**带着新信息重发同一个请求**"。

**③ 为什么 `requestState` 不能让客户端自己拼参数**

如果客户端能拼，它就能伪造"审批人=自己"。所以服务端只接受**自己签发过的** state，且把它与"原始工具调用"绑定（`Pending.tool`），用完即废。

**④ 为什么审批人不能由模型填**

模型会从上下文里"找"一个名字（本节 §1 场景二）。**审批是人的决定**，必须来自宿主/用户补的 `inputResponses`。模型可以发起"我需要审批人"的调用，但不能替人签字。

**⑤ 为什么作用域按工具粒度，而不是"读写"两档**

因为高危工具（重置凭据）和只读查询的风险差几个数量级。两档意味着"要么全给、要么全不给"，实际结果是**为了查资产而授了重置权限**。按工具粒度授权，才能做到"够用就行"。

**⑥ 为什么未知 token 不降级成匿名**

因为"拼错 token"和"没带 token"是两件事。降级会让**配置错误静默通过**——你以为是只读，其实是 token 写错了，而系统一直没报错。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把作用域检查删掉

删掉 `REQUIRED_SCOPE` 那段，匿名 token 也能调 `reset_vpn_password`——**只要补个审批人就能重置任何人的密码**。这就是"只做认证、不做授权"的典型漏洞。

### 实验 B：`requestState` 改成明文参数（`state=approver:li.si`）

客户端可以自己构造 state，于是"审批人"变成客户端可控。**服务端必须能验证 state 是自己签发的**（本节用"查存储是否存在"实现；生产里还要加签名与 TTL）。

### 实验 C：成功后不 `mrtr.complete(state)`

同一 state 可以反复使用 → **同一审批被重放**，产生重复重置。本节 `stateIsOneShot` 就是拦这个的。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.MrtrDemo
```

实测输出（原文，完整）：

```
=== ① 匿名调高危工具：缺权限 → 403 ===
  错误(-32003): Forbidden: 工具 reset_vpn_password 需要作用域 ticket:write，当前身份 anonymous 只有 [asset:read, permission:read]（403）。

=== ② 有权限但缺审批人：缺信息 → input_required ===
  resultType : input_required
  requestState: mrtr-32eae830
  还缺什么   : 请提供审批人账号，例如 li.si
  给客户端的提示: 客户端应补齐 inputResponses 后重发同一请求

=== ③ 补齐 inputResponses 后重发同一请求（换到实例 B）===
  resultType : complete
  输出       : 已为 zhang.san 提交凭据重置，审批人 li.si，单号 RST-2026-0001。

=== ④ 反例：挂起状态不共享，实例 B 认不出 ===
  错误(-32602): requestState 无效或已过期: mrtr-aad7454f（若跨实例重试，挂起状态必须放在共享存储里）
  结论：MRTR 的 requestState 也必须放共享存储，否则和 2.3 的 Session 一个下场。

=== ⑤ 只读 token 也能查资产（作用域分层）===
  资产 NB-2041：ThinkPad X1 Carbon，归属 zhang.san，状态 在用，保修至 2027-03。
  只读 token 调重置 -> 错误(-32003): Forbidden: 工具 reset_vpn_password 需要作用域 ticket:write，当前身份 audit-bot 只有 [asset:read, permission:read]（403）。
```

**四个读数**

| 读数 | 含义 |
|---|---|
| ① 匿名 403 | 认得出"匿名"，但作用域不够 → 换 token 才有用 |
| ② `input_required` + `mrtr-…` | 缺信息走往返，不是失败 |
| ③ 换实例仍完成 | state 放共享存储 → 无状态部署下也能续 |
| ④ 不共享就失效 | 与 2.3 的 Session 同源的坑 |

跑测试：

```
[INFO] Tests run: 7 ... MrtrAuthTest
[INFO] Tests run: 95, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：把 401 文案写成"权限不足"

**现象**：token 过期后，用户按提示去找管理员加权限；加完仍然 401（因为 token 还是过期的）。

**根因**：认证（你是谁）与授权（你能干什么）混在一起写文案。

**修法**：401 的消息里写"token 无效或已过期，请重新认证"；403 写"需要 <scope>，请联系管理员授权或更换 token"。**错误文案是接口的一部分。**

### 坑 2：MRTR 状态放实例内存，跨实例重试失败（本节实测）

```
错误(-32602): requestState 无效或已过期: mrtr-…
```

**根因**：`Mrtr` 的默认 Map 是实例私有的，客户端重试打到另一个实例就查不到。

**修法**：注入共享存储（`Mrtr.newSharedStore()` 模拟 Redis），并加 TTL 与签名。

### 坑 3：审批人由模型填，形成"自我批准"

**现象**：审计发现多笔高危操作的审批人是同一个人，而那人根本没批过。

**根因**：工具 schema 里 `approver` 是普通字符串参数，模型从上下文里抓了个名字填进去。

**修法**：**审批人只能从 `inputResponses` 来**（由宿主 UI 收集），且服务端要校验这个人**确实有审批权**（本节未做，属于 3.5 的审批门禁）。模型可以"请求要审批"，不能"提供审批"。

---

## 9. 自检与作业

**Q1：`input_required` 的结果该不该计入"失败率"监控？**

<details><summary>答案</summary>

不该。它是**正常的分支**：任务在推进，只是需要补信息。计入失败率会让监控把"用户还没填表单"当成故障。应该单独记一个 `input_required_rate`，用来衡量**schema 设计是否有问题**（过高说明该字段本来就不该由模型填）。

</details>

**Q2：为什么 `requestState` 还要绑定 `tool` 名？**

<details><summary>答案</summary>

防"跨工具挪用"：A 工具产生的 state 被拿去补 B 工具的参数。绑定 tool 后，服务端发现 `pending.tool() != name` 就拒绝。这是最小化的防篡改检查。

</details>

**Q3：如果客户端补了 information，但服务端发现该值非法（比如审批人不存在），怎么办？**

<details><summary>答案</summary>

再返回一次 `input_required`，并把"为什么非法"写进 prompt；或返回 `content` + `isError:true` 走业务错误路径。**不要**静默改成一个默认审批人——那等于绕过审批。

</details>

**动手任务（做到这步算通过）**

给 `Mrtr` 加 **TTL**：`create` 时记 `createdAt`，`get` 时超过 5 分钟返回"已过期"，并清理。

通过标准：

- 新增一条测试：伪造一个过期 state（把时间改到 6 分钟前）→ `-32602`；
- 打印 `pendingCount()` 在过期清理前后的变化；
- 回答：TTL 该由**服务端时钟**还是客户端时间决定？为什么？

**拓展挑战**

把 `Auth` 换成**真实的 JWT 校验**（用 `java.security` 验签，不引库）：token 里带 `sub` 与 `scope`，服务端验签 + 检查过期。然后回答：**为什么"验签通过"不等于"有权调用这个工具"？**（提示：签名只证明"是谁"，不证明"能干什么"。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **401 与 403 是两条路**：认不出你 → 换 token；认出了但 scope 不够 → 改授权。文案写错，用户就会自救错方向。
2. **MRTR 把"缺信息"变成正常往返**：`input_required` + 不透明的一次性 `requestState` + 重发原请求；状态必须外置（实测跨实例可用）。
3. **审批权必须在人手里**：审批人只能来自 `inputResponses`（宿主/用户），模型可以请求，不能代替签字。

**延伸阅读**

- MCP 的 MRTR / `input_required`：<https://modelcontextprotocol.io/specification/2026-07-28/server/tools#input-required>
- MCP 授权（OAuth 2.0，含 DCR 弃用与 Client ID Metadata Documents）：<https://modelcontextprotocol.io/specification/2026-07-28/basic/authorization>
- OAuth 2.0 的 scope 语义（RFC 6749 §3.3）：<https://datatracker.ietf.org/doc/html/rfc6749#section-3.3>

**下一节预告**：2.7 收尾——把这台 MCP Server 的**三个工具**接回 Agent，做 M2 验收：**一次回答里串起"查资产 → 查权限 → 给结论"**，并补上 M2 的验收清单。

---

## 修订记录

- 2026-12-06 初稿（实测：匿名 403 / input_required / 跨实例补齐完成 / 不共享 state 失效 / 只读 token 受限；95 个测试）
