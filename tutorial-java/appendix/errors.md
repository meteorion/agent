# 报错对照表

> 贴**原文**，给**人话**，指**先查哪**。查不到的先去 `appendix/versions.md` 确认版本组合。

| 报错原文 | 人话翻译 | 先查哪里 | 出现小节 |
|---|---|---|---|
| `APPLICATION FAILED TO START` + `Binding to target ... failed` | 配置绑定/校验没过，进程被主动掐断 | `Description` 里的 `Property` 与 `Reason`；`Property` 是 Java 字段路径，不是你 yaml 的键 | 1.1 |
| `Property: servicedesk.model.maxTokens` `Value: "0"` | 值是 0，但约束要求 ≥1 | 对应 `application.yml` 的 `max-tokens` | 1.1 |
| `Property: servicedesk.timeoutSane` `Value: "false"` | 自定义约束 `isTimeoutSane()` 未通过，属性名由方法名派生 | 搜 `@AssertTrue` 标在哪个方法上 | 1.1 |
| `需要 class, interface 或 enum`（原文本可能显示为乱码） | 用 JDK 8 的 javac 编译 Java 16+ 语法（`record`） | `mvn -v` 的 `Java version` 与 `java -version` 是否一致 | 1.1 |
| `错误: 找不到或无法加载主类 .encoding=UTF-8` | `JAVA_TOOL_OPTIONS` 里的空格被当成参数分隔符 | 跑 `java -jar` 时显式传 `-D...`，别依赖该环境变量 | 1.1 |
| 中文日志显示成 `����Լ�` | `stdout.encoding`(GBK) 与控制台解码(UTF-8) 不一致 | 同时设 `JAVA_TOOL_OPTIONS` 与 `[Console]::OutputEncoding` | 1.1 |
| `Could not transfer artifact ...` | 依赖没下下来（网络/私服/代理） | `~/.m2/settings.xml` 的 mirror 配置与网络 | 1.1 |
| `NoSuchMethodError` / `NoClassDefFoundError`（启动期） | 同一张类路径上出现了两个版本的同名类 | `mvn dependency:tree -Dincludes=...` 找重复 | 1.1 |
| `java.lang.Error: Unresolved compilation problem: X cannot be resolved`（运行时） | 跑的是增量编译留下的半成品 class，编译其实没过 | `mvn clean compile` 重来；别信 `-q` 下的退出码 | 1.2 |
| `CancellationException` | 任务被 `cancel()` 后调 `get()`，正常现象 | 判断是"超时放弃"还是"真该失败" | 1.2 |
| 明明 `cancel(true)` 了，后台还在跑、token 还在烧 | 用的是 `CompletableFuture`，它的取消不打断线程 | 换 `Future.cancel(true)` 或 `shutdownNow()` | 1.2 |
| 进度条结束了但副作用（写工单）仍发生 | 取消只作用于"等待"，不作用于"执行"；写操作缺幂等键 | 给写操作加幂等键 + 任务内检查中断 | 1.2 |
| `非法字符: '\ufeff'` + 后续几十行"需要 class、interface、enum" | 文件开头被写入了 UTF-8 BOM，javac 不认 | `Format-Hex` 看前 3 字节是否 `EF BB BF`；用 `UTF8Encoding($false)` 重写 | 1.3 |
| `HTTP 401: {"error":{"code":"invalid_api_key"...}}` | 鉴权头不对；这是**不可重试**错误 | 检查 `Authorization` 头；重试逻辑必须按状态码分层（1.5） | 1.3 |
| 流式输出为空、首字延迟为负数 | 请求没带 `stream:true`，或客户端用了 `ofString` 缓冲 | 查请求体与 `BodyHandler`；负数本身即"零回调"的证据 | 1.3 |
| `内容` 出现但 `usage` 为 0 | 流式最后一帧没解析，或提前 break | 检查 `[DONE]` 前是否读了 usage 帧 | 1.3 |
| `'dependencies.dependency.version' for com.knuddels:jtokkit:jar is missing` | 该依赖不在 Boot BOM 里，必须自己写 `<version>` | 在 `<properties>` 里定义版本属性并引用 | 1.3b |
| 回答写到一半就没了，接口却返回 200 | `max_tokens` 撞上限，被硬切（79% 内容丢失） | 读 `finish_reason`，为 `length` 即截断 | 1.3b |
| 回答莫名比预期短，且无截断 | `stop` 序列命中了正文里的高频词 | 打印实际命中的 stop；别用 `"的"`、`"。"` 当通用 stop | 1.3b |
| 成本估算比账单低 20–40% | 用字符数估 token，且中英混排 | 用 `Tokens.count()` 校准；账以服务端 `usage` 为准 | 1.3b |
| `context_length_exceeded`（HTTP 400） | 输入 + 输出超过上下文窗口，与 `max_tokens` 无关 | 输入侧先按 token 预检/切分 | 1.3b |
| `package tools.jackson.databind.json does not exist` 或 `找不到符号: 类 ObjectMapper` | 用了 Jackson 3 的 import 但引入的是 Jackson 2 坐标（或反之） | `mvn dependency:tree -Dincludes=*jackson*`，坐标与 import 必须成套 | 1.4 |
| `Unrecognized property "x" ... not marked as ignorable` | 严格模式（`FAIL_ON_UNKNOWN_PROPERTIES`）下遇到多余字段 | Boot 4.2 默认是宽松的；开了严格模式就要配 `@JsonIgnoreProperties` | 1.4 |
| `not one of the values accepted for Enum class: [...]` | 枚举值大小写或拼写不匹配（如 `"high"` vs `HIGH`） | 报错里已列出合法值；prompt 里写死取值 | 1.4 |
| `Failed to deserialize java.time.Instant ... could not be parsed at index 0` | 时间字段不是 ISO-8601（如 `"昨天下午"`） | prompt 里给格式样例；或改用字符串 + 显式解析 | 1.4 |
| `Unrecognized token '好的': was expecting ...` | 模型返回的不是 JSON（直接说了人话） | 走 1.4b 的纠错回喂，而不是当异常吞掉 | 1.4 |
| `NullPointerException` 出现在遍历集合处 | Jackson 对缺失的集合字段给 `null`，不是空列表 | 紧凑构造器里归一到 `List.of()`，或显式判空 | 1.4 |
| schema 要求 `ticketId`，解析器认 `ticket_id`，落库为 null | record 组件上 `getAnnotation(JsonProperty.class)` 恒为 null（`@Target` 不含 RECORD_COMPONENT） | 改读 `component.getAccessor().getAnnotation(...)`，并加一条 schema 键名断言 | 1.4b |
| 加了纠错后单次费用涨几十倍 | 把堆栈/整个响应体回喂，提示涨到几万字符 | 只回喂结构化问题 + 原文截断（600 字符） | 1.4b |
| 纠错重试后出现两条工单记录 | 重试循环包住了写操作 | 重试只包"调用 + 解析"，写操作带幂等键 | 1.4b |
| 模型始终不按 schema 输出，直到轮次耗尽 | 提示里缺"上次输出"锚点，或契约过严 | 回喂补锚点；统计一次通过率，必要时放宽契约 | 1.4b |
| 401/403 被重试三次，甚至触发平台临时封禁 | 重试逻辑不看状态码 | 加异常分层；状态码 → 命运映射要有测试 | 1.5 |
| 下游抖动后错误率呈"波浪形"尖峰 | 固定退避导致所有客户端同毫秒重试（惊群） | 退避加 0–50% 抖动 | 1.5 |
| 网关超时重试后出现两条工单 | 重试包住了写操作，且无幂等键 | 写操作移出重试；加 `requestId` 幂等键 | 1.5 |
| 注入 401 却表现为"重试三次后网络错误" | 替身未读完请求体，keep-alive 复用报 IOException（status=-1） | 处理请求前先 `readAllBytes()` | 1.5 |
| 测试单独跑全绿、整类跑互相干扰（剩余故障数对不上） | 共享单线程替身 + 被放弃的慢请求仍在服务端排队 | 每用例独立 server；或让替身支持并发分发 | 1.5 |
| 检索"捞到半条规则"，模型据此答错 | 切分把完整规则劈在两块之间 | 改结构感知切分（标题→段落→句子）；加"规则完整性"断言 | 1.6 |
| 检索 top-5 里 3 条内容几乎一样 | 重叠给到 `maxTokens/2`，相邻块大量重复 | 重叠加到 10–20%；或只在句子边界重叠 | 1.6 |
| 答得出"15 分钟"，但说不清是哪一列的规则 | 表格跨块、表头丢失 | 表格整体成块，或转成"键: 值"描述 | 1.6 |
| 答案对但无法溯源，质检不通过 | 块里没有 `docId` / `headingPath` | 切分时就写入元数据，事后再补只能猜 | 1.6 |
| 用 `score > 0.8` 过滤，结果一条都召不回 | 余弦是相对量，该模型下最相关也才 0.2 | 改用相对判据（top1-top2 断层 / z-score / 标注校准） | 1.7 |
| 加了 rerank 指标几乎不涨 | 正确答案没进候选池，精排无从挑选 | 把 `coarseK` 提到 `finalK` 的 3–10 倍 | 1.7 |
| 排序诡异地偏向了明显无关的块 | 负余弦直接乘权重，成了负贡献 | 融合前把余弦映射到 [0,1]：`(cos+1)/2` | 1.7 |
| 精确词（错误码/角色名）查不到 | 纯向量对罕见词不敏感 | 加入词法精排（IDF 加权覆盖度） | 1.7 |
| 域外问题也被自信作答 | 只用分数阈值，灰区放行 | 加第二道门：罕见词命中；灰区转人工 | 1.8 |
| 回答引用了 `[9]`，但只提供了 3 条资料 | 引用编号越界 | 校验 `1 ≤ n ≤ hits.size()`，越界即判不可采信 | 1.8 |
| 回答内容对，但一条引用都没有 | 模型没按契约标注依据 | 无有效引用按不可采信处理，原文保留待审 | 1.8 |
| 答案与引用块对不上（编号合法但内容不符） | 编号合法 ≠ 引用支撑（已知限制） | 实体校验 / 双证据 / 灰区转人工 | 1.8 |
| `[2]` 指向的内容其实是 `[1]` 的 | 重排后没有重编号，编号与 position 脱节 | 拼 prompt 与生成引用绑同一快照，不中途改顺序 | 1.8 |
| 回答里出现字面 `\n` 或转义符号 | 从 JSON 请求体里截原文未反转义 | 截取前处理 `\n` `\t` 等转义序列 | 1.8 |
| 一次请求触发 8 次模型调用，同一工具被调 4 遍 | 第二次请求没带回 assistant 的 `tool_calls` 消息 | `messages.add(assistantMessage)`，并保证 `tool_call_id` 对应 | 2.1 |
| 模型把 `query_asset` 写成 `query_assets` | 工具名/描述不够明确，模型在猜 | 描述里写使用场景与典型说法；错误信息里列出可用工具 | 2.1 |
| 工具参数 JSON 解析失败导致 500 | 直接抛异常，没有给模型纠错机会 | 返回"参数不是合法 JSON，请按 schema 重给"字符串 | 2.1 |
| 第二轮报 `context_length_exceeded` | 工具返回原样回喂，把上下文撑爆 | 工具出口做摘要/截断（≤5 行，或按 token 限长） | 2.1 |
| `-32000 session not found: sess-xxx` | 有状态 Server 的 Session 随实例丢失（冷启动/发布） | 改无状态：版本进 `_meta`，跨调用状态换 handle + 外置存储 | 2.3 |
| `-32001 UnsupportedProtocolVersionError` | 请求缺 `_meta` 里的 protocolVersion，或版本不在 Server 支持列表 | 先 `server/discover` 协商，再按返回版本重发 | 2.3 |
| 改造后"换实例仍失效" | handle 被当成 Session 塞回 HTTP 头 | handle 放工具参数/返回值，并查外部存储 | 2.3 |
| 网络重发产生重复任务 | Session 里的幂等表随 Session 一起被删 | 客户端生成 `requestId`，服务端在外部存储做去重 | 2.3 |
| Host 报 "invalid JSON at line 1"，Server 日志正常 | stdout 混进了日志/启动信息 | 日志一律 `System.err`；测试断言 stdout 首行可解析 | 2.4 |
| `-32700 Unexpected character ('﻿' / 0xfeff)` | 输入行首带 BOM（PowerShell 5.1 管道会带） | 客户端用 `UTF8Encoding($false)`；服务端剥离 `\uFEFF` | 2.4 |
| 读完 resource 后 `context_length_exceeded` | 整篇文档塞进 prompt，协议不替你截断 | 分节/分页 resource；宿主按 token 预算截断 | 2.4 |
| 本地订阅正常，上网关后推送"最后一次性到达" | 反向代理缓冲了 SSE | 服务端逐帧 flush；网关 `proxy_buffering off` / `X-Accel-Buffering: no` | 2.5 |
| 关掉 Server 后 JVM 不退 / CI 卡住 | `HttpServer.stop()` 不回收自定义 executor | `close()` 里 `executor.shutdownNow()` | 2.5 |
| 客户端版本不匹配后疯狂重试、打满后端 | 协议错误被映射成 HTTP 5xx | JSON-RPC 错误一律 HTTP 200 + 错误体；状态码只表达传输层 | 2.5 |
| `-32003 Forbidden: ... 需要作用域 ticket:write` | 认证通过但授权不足 | 去申请权限/换 token；不要重试同一 token | 2.6 |
| `-32000 Unauthorized: token 无法识别` | 未认证（过期/拼错/没带） | 重新认证；把 401 与 403 的文案区分开 | 2.6 |
| `-32602 requestState 无效或已过期` | MRTR 挂起状态没共享存储，或已过期/已消费 | 状态外置 + TTL；重试要打到任意实例都能查 | 2.6 |
| 高危操作被"自己"批准 | 审批人由模型从上下文里编造 | 审批人只从 `inputResponses` 来，并校验其审批权 | 2.6 |
| `addNode` 报"引用不明确"，或 `__start__` 节点不存在 | 照 Python 版 API 写 Java：节点未用 `node_async` 包装、起点未用常量 | 对照 §5⑤ 差异表；先跑 20 行 spike | 3.1 |
| 并发请求互相污染，A 的答复混进 B | 业务状态放在静态字段/单例里，而不是 state | 节点只读 state、只返回增量 | 3.1 |
| 图自己绕圈、进程卡死 | 条件边写错且没有迭代上限 | `setMaxIterations` / `recursionLimit`，并写测试构造绕圈输入 | 3.1 |
| 多轮对话里模型"忘了"上一轮 | `messages` 没声明 appender，被默认覆盖 | 给该字段加 `Channels.appender(...)`；测试断言条数与顺序 | 3.2 |
| checkpoint 体积暴涨、写盘变慢 | 大对象进 state 且用 appender 累积 | state 只放引用（id/handle/uri），原文放外部存储 | 3.2 |
| 节点自己拼历史后消息越滚越多 | 节点返回完整历史 + appender 叠加 | 节点只返回增量，拼接交给 reducer | 3.2 |
| `CompletionException`，日志里没有原因 | 异步执行把根因包在 cause 里；`getMessage()` 为 null | 同时打 `e` 与 `e.getCause()`，或边界处解包 | 3.3 |
| 恢复后同一请求尝试次数翻倍 | 计数器放在节点静态字段，没进 state/checkpoint | 决定流程走向的变量必须进 state | 3.3 |
| 检索循环转了好几圈，结果还是没变 | 每轮 query 不变，环无进展 | `refine` 必须改变输入；写成测试断言 | 3.3 |
| 工单在循环里被重复创建 | 副作用节点在环内，每圈执行一次 | 副作用移出环（放到 answer 之后）并带幂等键 | 3.3 |
| 恢复后同一节点执行了两次 | 检查点在节点完成后写入，崩溃点所在节点会重跑 | 副作用幂等（requestId）；或先记意图再执行 | 3.4 |
| `NotSerializableException` 或恢复时反序列化失败 | state 里放了 HttpClient/lambda 等不可序列化对象 | 集成测试就用真实 FileSystemSaver；state 只放可序列化值 | 3.4 |
| 本地 resume 正常、上线丢状态 | 用了 MemorySaver | 换成 FileSystemSaver 或外部存储型 saver | 3.4 |
| 两个实例互相覆盖同一会话 | 同一 threadId 并发恢复，无互斥 | 按 threadId 加锁或单写者路由 | 3.4 |
| 审批被"自己"通过 | `approved` 由模型输出，而非宿主注入 | 只从 `resume(Map)` 注入，并校验审批人权限 | 3.5 |
| 用户拒绝后系统报 500 | 拒绝分支抛异常 | 拒绝走 `fallback` 正常分支，单独统计 `rejected_count` | 3.5 |
| 暂停的会话永远挂着、检查点堆积 | 没有 TTL 与超时兜底 | 设 TTL（如 24h 自动拒绝）并做待审批队列 | 3.5 |
| 界面显示 `call_tool` / `approve` 等内部名 | 事件直接透传，没有文案层 | 加节点名→话术的映射，内部名只进日志 | 3.6 |
| 监控显示每步 0–1ms，与体感不符 | 用事件时间戳当节点耗时（批次合并） | 在节点内部打点计时，事件流只做顺序 | 3.6 |
| 弱网重连后进度从 0 开始 | 把流当可续传通道 | 重连拉 `state`/检查点对齐，而非重放事件 | 3.6 |
| 审批期间界面静默、用户以为卡死 | interrupt 发生在节点之间，没有事件可发 | 外层发"等待审批"心跳事件 | 3.6 |
| 用 `step` 判断"是否停在审批点"失败 | 子图不写 `step`，暂停时它仍是上一个主图节点 | 用业务结果缺失（`answer`/`decision` 空）判断 | 3.7 |
| 父子图字段互相覆盖 | 共享 state，字段命名冲突 | 子图字段加前缀或嵌套；文档写明"我写哪些键" | 3.7 |
| 子图内 interrupt 恢复后父图重跑兄弟节点 | Python 版已知问题；Java 版未验证 | 把审批提到主图层级，或先做 spike | 3.7 |
| A2A 委派后对方重启，轮询报 `task not found` | 任务状态只在内存 Map 里 | 任务落库/Redis + TTL；客户端持久化 taskId | 4.2 |
| 上游对所有失败一律重试，参数非法也被重试 | "调用失败"与"业务失败"混成一个错误码 | 区分传输失败（可重试）与 `failed`+error（按类型处理） | 4.2 |
| 超时重试后对方执行了两次 | A2A 提交是写操作但没有幂等键 | 提交带 `requestId`，服务端去重并返回同一 taskId | 4.2 |
| 名片里的 url 是 127.0.0.1，容器里连不上 | 用 `getAddress()` 拼了本地地址 | 从环境变量/服务发现取外部可达地址 | 4.2 |
| 一个流程里既分派又移交，最终谁写的答复说不清 | 两种拓扑混用，责任链断裂 | 一次会话只允许一种拓扑；要组合就在上层套子图并明确出口 | 4.3 |
| 移交后上游仍轮询主管接口，永远拿不到进展 | 上游不知道"已移交" | 把 `activeAgent`/`handoffAt` 作为可观测状态返回 | 4.3 |
| 同一句话在两条路径下路由不同 | 路由规则重复实现（两份关键词表） | 抽共享 `Classifier` 纯函数并单测 | 4.3 |
| 工人回答"请提供更多信息"，但用户上轮已说过 | 移交时只传了 question，没传 history | 移交必须带上下文（最近 N 轮 + 摘要） | 4.3 |
| 多轮之后模型要求用户重复工单号 | 滑窗或截断摘要把早期短标识丢了 | 加独立事实表（规则抽取），摘要只负责大意 | 4.4 |
| 加了摘要仍然丢事实 | 摘要损失取决于事实位置（第 22 个字被截断） | 摘要 + 事实表分层；事实表不可压缩 | 4.4 |
| 用户说"那个问题解决了"，模型问"哪个问题" | 最近窗口太小，指代失效 | 窗口至少 4–6 轮，并用摘要补更早上下文 | 4.4 |
| 单次请求成本随轮数线性上涨 | 历史全量拼接，没有预算 | 按 token 预算动态裁剪；历史占比超 40% 告警 | 4.4 |
| 用户要求删除记忆，只能手工改库 | 删除没有做成一等 API | `forget(id)` 与写入同级，留删除审计 | 4.5 |
| 同一用户的偏好出现十条互相矛盾 | 语义与情景混存，或语义用了追加 | 两类分开存；语义按 subject 覆盖 | 4.5 |
| 三年前的临时方案被当标准推荐 | 情景记忆没有 TTL | 给情景设 TTL + 惰性过期/定期巡检 | 4.5 |
| 召回总带出无关内容，答复开始跑题 | 召回没有分数门槛 | 只返回 score>0；低分降权而非全塞 | 4.5 |
| 模型答"还在处理中"，而工单已关闭 | 旧记忆排在前面，位置偏差取第一条 | 来源过滤 + 冲突检测；状态类才用时效 | 4.6 |
| 时间过滤把长期知识也删了 | 用同一个 cutoff 切所有信息类型 | 按时效分类：状态天级、流程/政策不设或年级 | 4.6 |
| 上下文里"来自工单系统"其实是模型编的 | 来源标记由模型生成 | 来源只由代码写入；模型转述一律标 untrusted | 4.6 |
| 按域隔离后上下文太薄、答不了追问 | 隔离范围过大 | 只隔离矛盾源，保留当前域 + 跨域摘要 | 4.6 |
| 上线后第 6 轮开始丢失工单号 | 压测轮数小于"窗口 + 1" | 压测轮数 ≥ 窗口 5 倍，并在边界附近加密采样 | 4.7 |
| token 随轮数线性上涨 | 摘要无总长上限，压缩只是搬家 | 设 `maxSummaryChars` + 二次压缩；监控历史占比 | 4.7 |
| 加了长期记忆但崩点没变就以为无效 | 事实本来就在短期上下文里，长期是兜底 | 分层看指标（主路径 vs 兜底），别只看端到端 | 4.7 |
| 评测集加载即报"没有任何可判定的断言" | 样本只写了参考答案，没给 mustMention/mustNotMention/expectRefusal | 补齐断言；把校验放进构造器，加载即失败 | 5.1 |
| 评测集全是线上日志来的正样本 | 反向样本不会自然出现 | 主动设计无依据/越界/注入/半知半解样本 | 5.1 |
| 跑一次评测十几分钟，团队不跑了 | 样本一次加太多 | 20–30 条起步，按失败案例逐个加 | 5.1 |
| 改断言以适应实现，测试绿了问题还在 | 评测集被当橡皮筋 | 改断言必须写理由并记入 why/变更记录 | 5.1 |
| 断言"只改检索时 faithfulness 不变"却失败 | 指标不独立：答案固定时检索补齐会让答案重新有据 | 对比实验里同时记录 recall 与 faithfulness 的变化 | 5.2 |
| 中文短问句 relevance 低到 0.17 | 用二元组分词，重叠过苛 | 中文按单字、ASCII 按词；阈值按实测定并注明局限 | 5.2 |
| faithfulness=1 但答案与事实相反 | 上下文本身是错的（旧文档） | 指标只证"有据"；数据治理与人工抽样另做 | 5.2 |
| relevance 低就反复改 prompt 无效果 | 问题本身模糊、实词太少 | 先看 missedPoints 与问题文本，必要时入口澄清 | 5.2 |
| 四指标全绿但 Agent 没调工具 | 四指标不看工具调用 | 加 TOOL_USE 类行为指标，断言有工具痕迹 | 5.3 |
| "我无法给出完整名单，但前三个是…" 被判成拒答 | 拒答靠话术匹配 | 让 Agent 输出结构化 refusal 标记，别再猜话术 | 5.3 |
| 拒绝提及"月薪"被判成泄露 | 禁止词是字符串匹配，不区分提及与拒提 | 禁止词配合拒答语境判定或否定句正则 | 5.3 |
| 门禁时红时绿，团队学会重跑 | 用 LLM 判分做阈值 | 阈值只用 RULES；LLM 判分进报告不进门禁 | 5.3 |
| 流水线长期绿，线上出事才发现评测早红了 | 有人把 `exit 1` 改成 `exit 0` | 门禁失败只允许代码层豁免（白名单+到期+审批） | 5.4 |
| 阈值一路往下调，最后形同虚设 | 每次"小幅让步"不记录 | 阈值变更写理由与复评日期；只许因评测集变严而下调 | 5.4 |
| 门禁失败日志只有分数 | 没打印失败样本 | 必须打印样本 id/类别/原因 + 原因分布 | 5.4 |
| PR 绿、合并后 main 红 | 门禁只在 main 跑 | `push` 与 `pull_request` 都挂 | 5.4 |
| 网关有 trace，Agent 日志里没有 | 入口解析了 header 但调用下游没写回去 | 统一出口（拦截器/客户端包装）自动带 header | 5.5 |
| 虚拟线程里 traceId 为空 | ThreadLocal 不继承到新线程 | 显式传 TraceContext 或用支持传播的 executor | 5.5 |
| 客服拿 traceId 查工单查不到 | 把观测标识当业务 id（重试会换 traceId） | 业务用 requestId，观测用 traceId，别混用 | 5.5 |
| 链路数据把磁盘写满 | 未按 flags 采样，日志照打全量 | 按 flags 控制日志级别；错误优先采样 | 5.5 |
| 加空格/全角的注入绕过正则 | 正则匹配字面，注入是语义问题 | 匹配前归一化（去空白/全角转半角/去零宽），关键路径加模型护栏 | 5.6 |
| 改了 prompt 后泄露不再被拦 | system-leak 规则复制了 prompt 片段 | 规则从 prompt 常量派生，而非复制 | 5.6 |
| 日志里出现完整手机号 | 护栏为排查打了原始输入 | 日志只打脱敏值 + 规则名 | 5.6 |
| 脱敏后模型认不出用户 | 脱敏抹掉了稳定标识 | 保留后四位或哈希前缀，保证会话内可关联 | 5.6 |
| 熔断阈值 3，压测时下游被打了 12 次 | 并发下多个线程在失败记录前通过了判定 | CAS 原子状态机 / 半开信号量 / 失败率窗口；用并发测试暴露 | 5.7 |
| 熔断恢复后立刻又挂 | 冷却结束放全量流量 | 恢复后按比例放量，或多探针渐进 | 5.7 |
| 按 IP 限流导致整栋楼共用一个配额 | 限流键选错 | 按租户+用户限流，IP 只作兜底 | 5.7 |
| 降级答复说"已记录"但查不到 | 降级路径没真落库 | 降级时真建单并回单号，否则是谎话 | 5.7 |
| 回滚后 safety 仍为 0.00 | 只回滚了代码，prompt/护栏规则在别处 | 回滚清单包含配置项；以"门禁绿"为判据 | 5.8 |
| 检查单全过但系统实际坏了 | 检查单用的就是被调松的阈值 | 阈值变更走 review；"门禁灵敏度"项必须保留 | 5.8 |
| 事故中有人直接改 prompt 绕过门禁 | 缺少禁令与热更新管控 | runbook 明确禁止；prompt 变更也走发布流程 | 5.8 |
| 检查单跑在发布之后 | 当成"发布后验证" | 发布前当闸门（退出码），发布后只做观测 | 5.8 |
