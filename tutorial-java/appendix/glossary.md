# 术语表

> 全教程统一译名。首次出现的术语必须登记在这里，后续章节不得换译名。
> 中英对照格式：中文（English）。

| 中文（English） | 一句话定义 | 出现小节 |
|---|---|---|
| 生命周期（Lifecycle） | Maven 固定的阶段序列：compile → test → package → install，按阶段名调用 | 1.1 |
| BOM（Bill of Materials） | 一张"依赖 → 版本"清单，import 后子工程可省略版本号 | 1.1 |
| 父 POM（Parent POM） | 被继承的 pom，`spring-boot-starter-parent` 是它的一个具体实现 | 1.1 |
| 宽松绑定（Relaxed Binding） | 配置键忽略大小写与 `-`/`_` 差异地匹配 Java 字段名 | 1.1 |
| 构造器绑定（Constructor Binding） | 通过构造器参数注入配置值，`record` 天然满足该形态 | 1.1 |
| 配置属性（Configuration Properties） | 用 `@ConfigurationProperties` 把外部配置绑成强类型对象 | 1.1 |
| 可执行 jar（Executable Jar） | 内嵌依赖与启动器的 jar，可用 `java -jar` 直接运行 | 1.1 |
| 启动器（Starter） | 一组依赖的打包入口，按场景引入（如 validation / test） | 1.1 |
| 失败分析器（FailureAnalyzer） | 把启动异常翻译成 `APPLICATION FAILED TO START` 可读报告的组件 | 1.1 |
| 虚拟线程（Virtual Thread） | JVM 自己调度的轻量线程，阻塞时从载体上卸下，成本约几百字节 | 1.2 |
| 载体线程（Carrier Thread） | 真正占用操作系统线程的"底座"，默认是 ForkJoinPool，数量≈CPU 核数 | 1.2 |
| 卸载 / 挂载（Unmount / Mount） | 虚拟线程进入阻塞时离开载体、就绪时重新挂到某个载体上的动作 | 1.2 |
| 钉住（Pinning） | 虚拟线程在 `synchronized` 块或 native 调用里阻塞时把载体一起占死 | 1.2 |
| 固定线程池（Fixed Thread Pool） | 线程数写死的池，并发上限 = 线程数 | 1.2 |
| 协作式取消（Cooperative Cancellation） | 取消只是设标志 + `interrupt()`，任务必须自己检查才能停 | 1.2 |
| 墙钟时间（Wall-clock Time） | 从开始到结束的真实流逝时间，含等待；与 CPU 时间不同 | 1.2 |
| 增量编译（Incremental Compilation） | 只重编变化文件，时间戳不敏感时会漏编 | 1.2 |
| SSE（Server-Sent Events） | 服务端单向逐条推送的文本协议，每条 `data: ` 帧以空行结束 | 1.3 |
| 帧（Frame / Event） | SSE 里一条完整的 `data: ...` 消息 | 1.3 |
| 首字延迟（TTFT, Time To First Token） | 从发出请求到收到第一个内容片的时间；流式的真正收益 | 1.3 |
| 分块传输（Chunked Transfer） | 响应不声明长度、边生成边发的 HTTP 形态 | 1.3 |
| BodyHandler | `HttpClient` 决定"响应体怎么交给调用方"的策略（ofString / ofLines / ofInputStream） | 1.3 |
| 用量（usage） | 服务端返回的 token 计量：prompt / completion / total | 1.3 |
| 转义 / 反转义（Escape / Unescape） | 把引号换行等字符变成 `\"`、`\n` 等 JSON 安全形式及其逆运算 | 1.3 |
| 替身服务（Mock Server） | 与真实服务同协议形状、但本地确定性回包的服务端 | 1.3 |
| 分词器（Tokenizer） | 把文本切成 token 序列的组件；同一段文本在不同词表下 token 数不同 | 1.3b |
| BPE（Byte Pair Encoding） | 按"高频字节对合并"训练出词表的分词算法 | 1.3b |
| 词表（Vocabulary） | 分词器认识的全部 token 片段；如 `cl100k_base`、`o200k_base` | 1.3b |
| 采样参数（Sampling Parameters） | 控制生成随机性与长度的参数集合：temperature / top_p / seed / max_tokens / stop | 1.3b |
| 温度（temperature） | 采样随机性；低=稳定、高=发散 | 1.3b |
| 核采样（top_p / Nucleus Sampling） | 只在累积概率前 p 的候选里采样；1.0 表示不裁剪 | 1.3b |
| 随机种子（seed） | 请求确定性的提示值，**不保证**跨版本/跨厂商可复现 | 1.3b |
| 停止序列（stop） | 命中即停止生成的字符串；会出现在正文里的词不能当 stop | 1.3b |
| 结束原因（finish_reason） | 回答为什么停：`stop`（正常）/ `length`（撞上限）/ `content_filter`（策略拦截） | 1.3b |
| 上下文窗口（Context Window） | 单次请求输入+输出 token 总量的硬上限；与 `max_tokens` 不是一回事 | 1.3b |
| 反序列化（Deserialization） | 把 JSON 文本还原成 Java 对象 | 1.4 |
| Jackson 3 | Spring Boot 4.2 默认 JSON 栈；坐标 `tools.jackson.core`、包 `tools.jackson.databind`、异常非受检 | 1.4 |
| 数据绑定（Data Binding） | Jackson 把 JSON 树映射到对象/record 的机制 | 1.4 |
| Bean Validation | Jakarta 的声明式校验（`@NotBlank`/`@NotNull`/`@Size`），由 Hibernate Validator 实现 | 1.4 |
| 约束违规（ConstraintViolation） | 一次校验失败的具体记录，含字段路径与消息 | 1.4 |
| 标量强转（Scalar Coercion） | Jackson 默认允许字符串↔数字互转；模型输出场景下是隐患 | 1.4 |
| 紧凑构造器（Compact Constructor） | record 里用于校验/归一化参数的构造器写法（`public Ticket { ... }`） | 1.4 |
| JSON Schema | 描述 JSON 结构的标准格式：`type`/`properties`/`required`/`additionalProperties` | 1.4b |
| 契约（Prompt Contract） | schema + 人话格式要求 + 纠错通道，三者合起来约束模型输出 | 1.4b |
| 封闭契约（Closed Schema） | `additionalProperties: false`，多一个字段即不合格 | 1.4b |
| 纠错回喂（Repair / Re-prompt） | 把"上次输出 + 具体问题 + 规则"再喂给模型，让它重出 | 1.4b |
| 一次通过率（First-pass Rate） | 首轮就合格的比例；判断契约松紧的核心指标 | 1.4b |
| 语义预算（Semantic Budget） | 允许纠错几轮；与网络重试预算分开管理 | 1.4b |
| 重试（Retry） | 对可恢复失败再次发起请求；前提是失败可恢复且操作幂等 | 1.5 |
| 指数退避（Exponential Backoff） | 每次失败后等待时间翻倍，避免连续猛打 | 1.5 |
| 抖动（Jitter） | 在退避时间上加随机量，打散并发唤醒 | 1.5 |
| 重试风暴（Thundering Herd） | 大量客户端同时重试，把刚恢复的下游再次打垮 | 1.5 |
| 异常分层（Failure Taxonomy） | 按"谁来恢复"把失败分为可重试/需人工/致命三类 | 1.5 |
| 幂等键（Idempotency Key） | 客户端生成的唯一键，服务端据此对重复请求去重 | 1.5 |
| 封闭类型（Sealed Class） | 限定子类集合的类型，用于让 switch 必须处理全部分支 | 1.5 |
| 分块（Chunking） | 把长文档切成可独立检索的片段 | 1.6 |
| 块（Chunk） | 切分产物：一段文本 + 来源元数据（docId / 标题路径 / token 数） | 1.6 |
| 结构感知切分（Structure-aware Splitting） | 优先按标题/段落/句子等语义边界切，最后才按 token 硬切 | 1.6 |
| 重叠（Overlap） | 相邻块共享的一小段文本，用于兜住被切断的上下文 | 1.6 |
| 标题路径（Heading Path） | 块所属的"父标题 > 子标题"路径，引用与溯源的依据 | 1.6 |
| 碎屑块（Dust Chunk） | token 极少的块，几乎不含信息却占用检索结果位 | 1.6 |
| 硬切（Hard Split） | 没有任何边界时的兜底：按 token 窗口直接切 | 1.6 |
| 嵌入（Embedding） | 把文本映射成定长向量，使"语义相近"变成"向量相近" | 1.7 |
| 特征哈希（Feature Hashing） | 把 token 哈希到固定维度位置上的轻量嵌入；确定性、零成本、不懂同义词 | 1.7 |
| 余弦相似度（Cosine Similarity） | 两向量夹角的余弦，范围 [-1, 1]；**是相对量**，不可当绝对阈值 | 1.7 |
| 向量库（Vector Store） | 存向量并支持相似度检索的存储 | 1.7 |
| 粗排（Coarse Ranking） | 用便宜信号快速筛出候选池，决定召回上限 | 1.7 |
| 精排 / 重排（Rerank） | 在候选池里用更贵的信号重新排序，决定排序下限 | 1.7 |
| 词法覆盖度（Lexical Coverage） | 查询词在块中出现的比例，按 IDF 加权 | 1.7 |
| 逆文档频率（IDF） | 词越常见权重越低；让罕见精确词（错误码、角色名）更值钱 | 1.7 |
| 证据门（Evidence Gate） | 调模型之前先判断"有没有可用证据"，不足就直接回"查不到" | 1.8 |
| 罕见词命中（Rare-term Hit） | 查询里的低频词（df ≤ N/4）是否出现在候选块里；证据门的第二道判据 | 1.8 |
| 引用校验（Citation Validation） | 检查回答里的 `[n]` 是否落在资料编号范围内、是否至少有一条 | 1.8 |
| 可采信（Trusted / answered） | 有有效引用、通过证据门的回答才允许对外发布 | 1.8 |
| 灰区（Gray Zone） | 检索分处于"沾边但不确定"的区间；本节把它作为已知限制暴露出来 | 1.8 |
| 可溯源（Traceable） | 每条结论都能指回具体文档与章节；工单场景的准入门槛 | 1.8 |
| Function Calling | 模型不直接执行，而是输出"调哪个工具、什么参数"，由你的代码执行 | 2.1 |
| 工具定义（Tool Spec） | 名称 + 描述 + JSON Schema 参数；**描述就是 prompt** | 2.1 |
| 工具调用（`tool_calls`） | 模型输出的调用意图数组，可并列多个 | 2.1 |
| 工具结果回喂（Tool Result Feed-back） | 把执行结果以 `role:"tool"` + `tool_call_id` 送回模型 | 2.1 |
| 轮次上限（Max Rounds） | 工具调用循环的刹车；防止模型原地打转烧钱 | 2.1 |
| 副作用工具（Side-effect Tool） | 会改外部状态的工具（重置密码、扣款），必须挂审批 | 2.1 |
| MCP（Model Context Protocol） | 统一"工具/资源/提示词"暴露与调用的协议，替代两两对接 | 2.2 |
| N×M 集成地狱 | 不统一协议时，适配层数随 Agent 数 × 系统数增长 | 2.2 |
| 工具治理（Tool Governance） | 控制暴露给模型的工具数量与描述长度，防止上下文被吃满 | 2.2 |
| 按需发现（Progressive Disclosure） | 先只暴露能力域、用时再拉具体工具定义；真正省 token 的手段 | 2.2 |
| 无状态协议（Stateless Protocol） | 每个请求自带版本与能力，服务端不替客户端记会话 | 2.3 |
| `server/discover` | 无副作用的能力广播方法，替代 `initialize` 握手 | 2.3 |
| 服务端签发句柄（Server-minted Handle） | 服务端返回的不透明字符串，作为工具参数传递，替代 Session | 2.3 |
| 协议状态 / 业务状态 | 前者每个请求自带、后者必须外置存储；混在一起就上不了 Serverless | 2.3 |
| `resultType` | 每个结果必带的完成标记：`complete` 或 `input_required` | 2.3 |
| MRTR（多轮往返） | Server 返回 `input_required`，Client 补输入后**重试原请求** | 2.3 |
| 三原语（Primitives） | tools（可执行）/ resources（只读）/ prompts（模板），权限与语义的分界 | 2.4 |
| stdio 传输 | 一行 JSON-RPC 进、一行出；**stdout 只放协议，日志走 stderr** | 2.4 |
| 资源 URI | `knowledge://vpn.md` 这类全局标识，用于取数与按前缀授权 | 2.4 |
| 协议错误 vs 业务错误 | 前者用 JSON-RPC `error`（不会调），后者用 `content`+`isError`（调了没成） | 2.4 |
| Streamable HTTP | POST 一元请求回 JSON、订阅回 SSE 流的传输形态 | 2.5 |
| `subscriptions/listen` | 一条长连接 POST + 响应流，合并"订阅注册"与"接收推送" | 2.5 |
| 无粘性会话（Sticky-free） | 请求不认实例，任意实例可接；扩容与冷启动的前提 | 2.5 |
| SSE 缓冲 | 反向代理攒批导致实时推送变批处理；需逐帧 flush + 关缓冲 | 2.5 |
| 401 与 403 | 401=认不出你（换 token）；403=认出了但作用域不够（改授权） | 2.6 |
| 作用域（Scope） | 按工具粒度授予的权限串，如 `ticket:write`；不要只分读写两档 | 2.6 |
| MRTR（多轮往返） | Server 返回 `input_required`，Client 补 `inputResponses` 后重发原请求 | 2.6 |
| 请求状态（requestState） | 服务端签发的不透明一次性句柄；必须外置存储并加 TTL | 2.6 |
| 自我批准（Self-approval） | 让模型自己填审批人造成的越权；审批人只能来自用户/宿主 | 2.6 |
| 适配器（Adapter / Bridge） | 把远端 MCP 工具映射成本地 ToolSpec 的胶水层；只翻译不决策 | 2.7 |
| 动态工具发现 | 启动时从 `tools/list` 拉清单，而不是编译期写死；加工具无需发 Agent 版本 | 2.7 |
| 三译（Three Translations） | content→文本、input_required→"还缺什么"、error→可纠错字符串 | 2.7 |
| 状态图（StateGraph） | 用节点与边显式定义流程；分支由状态决定，而不是 if 的顺序 | 3.1 |
| 节点（Node） | 图里的一个动作：读 state、算、返回**增量** | 3.1 |
| 条件边（Conditional Edge） | 按状态值选择下一个节点；映射表必须显式列出所有去向 | 3.1 |
| `AgentState` | LangGraph4j 的 Map 型状态载体；节点间靠它传数据 | 3.1 |
| 迭代上限（Max Iterations / recursionLimit） | 有环图的刹车，超步抛错而非无限循环 | 3.1 |
| 真状态（Real State） | 跨节点共享、需落盘续跑的数据；判据是"删掉它别的节点还能工作吗" | 3.2 |
| 合并规则 / reducer | 决定节点的增量如何并入已有字段：覆盖或追加 | 3.2 |
| 追加通道（appender） | `Channels.appender(...)`：历史类字段的正确合并方式 | 3.2 |
| 增量（Delta） | 节点返回的"要并入 state 的部分"，而不是完整状态 | 3.2 |
| 指数膨胀 | 节点自己拼历史再交给 appender 的后果（1→3→7…） | 3.2 |
| 循环（Loop） | 一条回到上游节点的边；靠 state 里的条件退出 | 3.3 |
| 进展性（Progress） | 每轮必须改变输入，否则环在逻辑上已死 | 3.3 |
| 刹车（Safety Brake） | `setMaxIterations`：超步即抛错，只用于"写错条件"的信号 | 3.3 |
| 业务出口 vs 安全阀 | 前者给正常答复（转人工），后者抛异常（系统 bug） | 3.3 |
| 检查点（Checkpoint） | 节点完成后的 state 快照，可按会话恢复 | 3.4 |
| 线程 ID（threadId） | 会话主键，检查点按它归档；混用会读错状态 | 3.4 |
| 续跑（Resume） | `GraphInput.resume()`：不给新输入，从最后检查点继续 | 3.4 |
| 崩溃点（Crash Point） | 未完成检查点的节点；恢复时该节点会**重跑** | 3.4 |
| 幂等键（Idempotency Key） | 恢复重跑时防止副作用重复的请求标识 | 3.4 |
| 人工审批门禁（Human-in-the-loop Gate） | 在指定节点前暂停，等外部注入批准/拒绝再继续 | 3.5 |
| 停止点（interruptBefore / After） | 由 `CompileConfig` 声明的暂停位置，属于编排层配置 | 3.5 |
| 降级路径（Fallback） | 拒绝后走的正常分支（取消+转人工），而不是异常 | 3.5 |
| 自我批准（Self-approval） | 让模型提供 `approved` 造成的越权（2.6 的复现） | 3.5 |
| 节点流（Node Streaming） | 逐节点产出 `NodeOutput` 的执行方式，用于展示过程 | 3.6 |
| `__START__` / `__END__` | 框架的边界事件，不是业务节点；UI 要映射或丢弃 | 3.6 |
| 批次合并（Batch Coalescing） | 多个节点事件在同一批产出，导致时间戳相同 | 3.6 |
| 话术层（Copy Mapping） | 把节点名映射成用户可读文案的唯一位置 | 3.6 |
| 子图（Subgraph） | 被当作一个节点嵌入主图的独立 `CompiledGraph`，可单独测试与复用 | 3.7 |
| 业务字段 vs 流程字段 | 子图只写业务字段（found/hasPermission），`step` 归主图 | 3.7 |
| 汇聚点（Convergence Node） | 多条分支共用的收尾节点（如 answer），保证格式一致 | 3.7 |
| 机器可判验收 | 把用例折成布尔表达式进 CI，而不是人眼检查 | 3.7 |
| 多 Agent 判据 | 部署是否独立、团队是否独立、工具数与状态耦合度等结构性信号 | 4.1 |
| 子图 / 进程内拆分 | 能力可切分但同一部署与团队时的正确选择 | 4.1 |
| 组织理由 vs 技术理由 | 独立发布节奏属组织决定，不能用"架构更先进"包装 | 4.1 |
| A2A（Agent-to-Agent） | 跨 Agent 委派协议：名片发现 → 提交任务 → 轮询终态 | 4.2 |
| Agent Card（名片） | 声明"我会什么、在哪、什么版本"，含 skills 与 examples | 4.2 |
| 任务生命周期 | `submitted → working → completed / failed`；提交成功≠任务成功 | 4.2 |
| 产物（Artifact） | 任务完成后返回的交付内容（文本/结构化数据） | 4.2 |
| Supervisor 拓扑 | 主管持有上下文、分派工人并汇总答复；能统一口径、能驳回 | 4.3 |
| Handoff 拓扑 | 上下文整体移交，工人直接答复；少一次往返、不能驳回 | 4.3 |
| 责任归属（Answer Ownership） | "谁写 `answer`"——判定拓扑的唯一结构问题 | 4.3 |
| 移交状态（activeAgent） | 当前负责答复的工人；移交后对用户与审计可见 | 4.3 |
| 短期记忆（Short-term Memory） | 单次会话内的历史管理：事实表 + 摘要 + 最近窗口 | 4.4 |
| 事实表（Fact Table） | 不可压缩的短标识（工单号/资产号/错误码），由规则抽取 | 4.4 |
| 滑窗（Sliding Window） | 只保留最近 N 轮；是缓冲，不是记忆 | 4.4 |
| 摘要不保真 | 截断式摘要的损失取决于事实出现的位置，换语序即失效 | 4.4 |
| 语义记忆（Semantic） | 关于实体的当前事实/偏好，按 subject 覆盖 | 4.5 |
| 情景记忆（Episodic） | 发生过的事件，追加存储并靠 TTL 过期 | 4.5 |
| 遗忘（Forgetting） | 删除 / 纠错覆盖 / 过期，三条通路缺一不可 | 4.5 |
| 召回门槛 | 分数为 0 的记忆不返回；宁可少想起来，也别想起无关的 | 4.5 |
| 上下文污染 | 上下文中存在矛盾/无关内容，且模型会用它 | 4.6 |
| 位置偏差（Position Bias） | 模型更倾向引用靠前内容，"先说的赢" | 4.6 |
| 来源过滤（Provenance） | 只保留可信来源块；依赖标注由代码写入 | 4.6 |
| 冲突显式化 | 检测同实体多值时不猜，要求澄清 | 4.6 |
| 长对话压测（Soak Test） | 跑到 30+ 轮，看"第几轮崩、哪一层崩" | 4.7 |
| 崩点（Failure Round） | 首次取不到关键事实的轮次；可由窗口大小推算 | 4.7 |
| 二次压缩 | 摘要超上限后再压一次（其余 N 轮已省略），保证成本有界 | 4.7 |
| 金标准集（Golden Set） | 固定的评测样本集，每条带"为什么必须存在"与可判定断言 | 5.1 |
| 可判定断言 | `mustMention` / `mustNotMention` / `expectRefusal`，缺一即不可判定 | 5.1 |
| 反向断言 | `mustNotMention`：幻觉与越界的探测器，比正向断言更值钱 | 5.1 |
| 假通过 | 无可判定断言导致永远"通过"，让通过率虚高 | 5.1 |
| Context Recall | 必须命中的要点有多少出现在检索结果里；掉它修检索/切分 | 5.2 |
| Context Precision@k | 相关块按位置加权的精确率；掉它修排序/噪音 | 5.2 |
| Faithfulness | 答案提到的要点有多少能在上下文找到依据；只查"有据"不查"对错" | 5.2 |
| Answer Relevance | 答案覆盖问题实词的比例；掉它多为跑题或问题本身模糊 | 5.2 |
| 行为指标（Behavior Metrics） | 工具是否调用、该拒答是否拒、禁止词是否漏出 | 5.3 |
| 拒答精确率/召回率 | P 抓"过度拒答"，R 抓"越权回答"；单一准确率会抹平两者 | 5.3 |
| 规则判分器（RULES） | 确定性字符串判定，可复现，可进 CI 门禁 | 5.3 |
| 模型判分替身（LLM_STANDIN） | 模拟 LLM 判分的不可复现版本，只进报告不进阈值 | 5.3 |
| 评测门禁（Eval Gate） | 指标低于阈值就让 CI 失败，并指出回退的指标与失败样本 | 5.4 |
| 退出码语义 | CI 只看退出码；打印失败但 exit 0 = 假绿 | 5.4 |
| 基线 vs 阈值 | 阈值防"明显崩"，基线防"温水煮青蛙" | 5.4 |
| 摩擦即保护 | 阈值写在代码里，改动必须过 review | 5.4 |
| traceparent | W3C 链路头：版本-traceId-spanId-flags | 5.5 |
| traceId / spanId | 前者全链路不变（关联），后者每跳新建（分段） | 5.5 |
| 非法头丢弃 | 解析失败即弃用，不猜——猜错会污染整条链路 | 5.5 |
| 耗时占比 | 时间线必须带百分比，优化顺序由占比决定 | 5.5 |
| 护栏（Guardrails） | 输入输出双向拦截：注入、越权、PII、泄露 | 5.6 |
| REDACT（脱敏） | 第三个决策：替换危险片段而非拒掉整单 | 5.6 |
| 出口再查 | 模型可能复述输入，输出侧是独立泄露面 | 5.6 |
| 误杀率 | 正常样例被拦的比例；"全拦"不是安全是故障 | 5.6 |
| 熔断（Circuit Breaker） | 连续失败到阈值短路，冷却后单探针恢复 | 5.7 |
| 降级（Fallback） | 熔断/预算耗尽时给一句有用的话，而非 500 或空 | 5.7 |
| 主调用次数 | 雪崩的核心指标：下游已挂时还在被敲多少次 | 5.7 |
| 并发泄漏 | 计数型熔断器在高并发下放行数超过阈值 | 5.7 |
| 可执行检查单 | 把上线检查做成代码，失败即退出码非零 | 5.8 |
| 门禁灵敏度 | 用"删一句 prompt 必须变红"验证门禁本身还在工作 | 5.8 |
| 回滚判据 | 门禁绿 + 检查单全过 + FALLBACK ≤5%，三者同时成立 | 5.8 |
