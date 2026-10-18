# RAG 03：Chunk 到向量、相似度与版本过滤

> 2026-10-17。建议 80 分钟，可拆成两次阅读。接续 [RAG02](RAG-02-Token与结构切分如何影响召回与证据.md)，覆盖导航第 11 项，借用第 06/10/25 项的版本与模型契约作必要背景，不宣称这些课已全部交付。默认离线读代码、画图、手算；不导入、不调用模型、不写业务库。教材完成与本人掌握分别记录。

## 起步顺序与前置知识（80 分钟）

本课要解释：同一段文字怎样成为向量候选，为什么文字相似仍可能不能作为当前证据，以及为什么换一个同维度模型也可能需要重建索引。

前置只需掌握：Chunk 是切分后的文本单元；标题路径与正文分开；知识准备与查询是两条链。若这三点不清楚，回看 RAG02 的“数据对象”与 RAG01 的“两条链”。无需先学矩阵运算、训练神经网络或数据库内部全部实现。

| 时间 | 先做什么 | 读完能解释什么 |
| --- | --- | --- |
| 0–15 分钟 | 读业务例子和向量基础，手算二维例子 | 向量不是原文；相似度不是回答正确概率 |
| 15–30 分钟 | 打开 `toVectorDocument`，再读 `write` | 文本、payload、ID 与分批写入各负责什么 |
| 30–45 分钟 | 读“真正送给 Embedding 的内容”与模型契约 | 当前批量路径为何不能仅按 `MetadataMode.EMBED` 推断输入 |
| 45–65 分钟 | 读 `search`、`Snapshot.isPublished` 与状态链 | 发布快照、前置过滤、返回复核和 TopK 上限 |
| 65–80 分钟 | 纸画一条正常链、一条失败链，选题闭卷说明 | 将相似、已写入、已发布、支持结论分开 |

只有 30 分钟时先完成前两行；后续从实际向量输入继续。不要求今天跟完，也不把读完教材当掌握证据。

## 业务例子：找到“超时”为什么还不够

沿用上一课的教学来源 `lessons/task-timeout.md`，假设它有两个版本。旧版 vA 的 Chunk 写着“超时后任务标记失败”；新版 vB 补充“失败状态不保证底层 Worker 或远端计算立即停止”。用户问：“任务已经超时，能保证不再消耗模型费用吗？”这些版本与状态都是教学设定，不是当前数据库记录。

问题与“任务超时”段落存在语义联系，Dense 检索有机会找出没有逐字匹配问题的文字。但即使 vA 得分更高，也不能在 vB 已发布后把 vA 作为当前知识；vB 只构建一半时，也不能提前使用它的半成品。即便 vB 被正确召回，仍需要检查是否包含关于远端费用的充分证据，不能由“任务失败”推导“供应商停止计费”。

这串问题分别由表示、检索、可见性和后续证据判断负责。本课讲到候选可见性；生成、引用与 claim 支持留给后续课。

## 基础原理：向量、度量与近似搜索

### Embedding 把文本变成什么

Embedding 模型把一段文本变成固定长度的数字数组，可以写为 `float[d]`。训练使某些语义相关文本在这个空间里接近；通常不能把某一维直接解释为“并发程度”或“Java 熟练度”。向量也不携带可直接读出的原文、来源和页码，所以检索系统还要保存正文及元数据。

准备知识时，对各 Chunk 生成向量；提问时，对问题生成查询向量。两者必须遵守兼容的模型和输入约定。模型 A 的 1024 维与模型 B 的 1024 维只有数组长度一致，并不表示坐标含义一致。即使模型名相同，服务版本、输入前缀或配置改变也可能影响兼容性，不能只靠维度判断。

Chat 模型负责根据上下文生成文字，Embedding 模型负责表示文本。检索过程可能调用远端 Embedding，即使不调用 Chat 也可能有网络延迟和费用；本轮只静态阅读，没有实际发送请求。

### 相似度怎样计算，阈值怎样理解

余弦相似度比较方向：`cos(q, x) = (q · x) / (||q|| × ||x||)`。点积是对应坐标乘积之和；欧氏距离衡量两点相隔多远。余弦与点积在向量都归一化时关系紧密，但不能不看归一化和 collection 度量就说两者总是等价。

用不含业务语义的二维玩具向量演示：

| 查询 q=(1,0) 与候选 | 点积 | 余弦相似度（约） | 能说明什么 |
| --- | --- | --- | --- |
| A=(0.9,0.1) | 0.9 | 0.994 | 方向接近 |
| B=(0,1) | 0 | 0 | 方向正交 |
| C=(-1,0) | -1 | -1 | 方向相反 |

这里的数值不是本项目向量实测。余弦的数学范围为 -1 到 1；本项目 `search` 的入参阈值限定 0 到 1，这是应用 API 约束，不能反过来证明底层所有分数都处于这个范围。当前适配器会把阈值传给 Qdrant 的 score threshold，结果分数来自检索返回；运行 collection 的具体距离度量本轮未查。

TopK 限制最多取多少候选，阈值限制接受怎样的分数。提高阈值可能滤掉相关片段，降低阈值可能带来噪声；放大 TopK 可能增加覆盖，也会增加上下文处理成本。0.8 不表示“80% 正确”或“80% 支持这个结论”。阈值还依赖模型、度量、资料与问题分布，需要独立评估，不能从这个玩具例子挑生产参数。

### 精确扫描、ANN 和 HNSW 的代价

精确扫描把查询与范围内每个向量比较，维度 d、候选数 N 增长时，计算量大致随 `N × d` 增长。ANN 通过索引减少需要访问的候选，以更低延迟和资源代价换取可能漏掉真正近邻的风险。

HNSW 是常见 ANN 方法：把向量组织成多层近邻图，先在较稀疏上层快速接近目标区域，再下到较密底层细找。更多图连接通常消耗更多内存与构建成本；更大的搜索候选范围通常增加延迟，也可能改善召回。它不意味着每次保证返回数学上最相近的 K 个。

这是原理说明。本轮只核对仓库配置与直接调用契约，没有访问 Qdrant collection；不声称运行环境启用了某组 HNSW 参数、精确检索模式、量化或某个距离度量。小 collection 还可能走不同执行路径，不能由“使用 Qdrant”推断每次查询必经 HNSW。

## 四个主要源码方法与对象职责

本轮源码基线为 `5037b5886209092b0711c3526f14ba78412d71bb`。以下四个方法是主阅读入口，配置、record、Store 和框架契约只作为解释必要分支的支持材料。

| 方法与入口 | 输入 → 输出/作用 | 对象职责与阅读重点 |
| --- | --- | --- |
| [QdrantMarkdownChunkIndexer.toVectorDocument](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/QdrantMarkdownChunkIndexer.java:161) | `MarkdownDocument + MarkdownChunk + 可空 build` → Spring AI `Document` | 组装正文、ID、metadata；尚未生成 `float[]` |
| [QdrantMarkdownChunkIndexer.write](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/QdrantMarkdownChunkIndexer.java:60) | 文档、Chunk 列表、可空 build → `void`，写入或抛异常 | 先转 Document，再按最多 10 个一组调用 `VectorStore.add` |
| [MarkdownSimilaritySearchService.search](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownSimilaritySearchService.java:37) | `query, topK, similarityThreshold` → `List<MarkdownSearchResult>` | 校验、发布快照、查询、返回过滤、映射和截断 |
| [PublishedMarkdownIndexFilter.Snapshot.isPublished](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/PublishedMarkdownIndexFilter.java:57) | 一个候选 `Document` → `boolean` | 用同次快照核对 source、内容版本和 generation；不计算语义分数 |

### 1. `toVectorDocument`：保留定位信息，不在这里算向量

`MarkdownChunk` 保存内容、顺序、标题、页码和类型；`MarkdownDocument` 提供文档 source 与正文版本；`MarkdownIndexBuild` 提供本次 generation。方法设置 `.text(chunk.content())`，并把信息放入 metadata：

| 字段组 | 具体字段 | 用途与边界 |
| --- | --- | --- |
| 内容身份 | source、document_version、chunk_order | 区分来源、正文版本和块的位置 |
| 结构定位 | section_order、heading_level、heading_path、block_type | 回显与后续处理；不是 Java 方法名或表主键 |
| 可选页面 | page_number、document_format | 优先 Chunk 页码，否则从“第 N 页”标题识别；不等于文件格式鉴定器 |
| 生成契约 | embedding_model、embedding_dimensions、chunk_policy_version、parser_version、index_schema_version | 记录如何生成索引；字段存在不代表每次查询都逐项校验 |
| 构建代际 | index_generation、index_temporary | build 存在才写入，用来区分本次临时构建；可见性由发布指针判定 |

ID 使用 `source + document.version + generation或legacy + chunk.order` 的组合，经 UTF-8 编码生成确定性 UUID。同一身份组合可以指向同一个 point；不同 generation 的同一文本可以并存。这个 UUID 是索引身份，不是内容向量，也不承诺跨业务事务或全链费用幂等。

注意 `index_temporary=true` 在本方法中写入，但本课所读过滤器不以它为最终开关。不能把“flag 仍为 true”直接判断为不可检索，也不能假设发布一定要逐条修改所有 point 的 flag。

### 2. `write`：批处理减少单次规模，不提供全批原子性

空 Chunk 列表直接返回；非空时先把所有 Chunk 转成 `List<Document>`，再每组最多 10 个交给 `vectorStore.add`。因此这里仍会持有整份 Document 列表，不能声称它按文件流式、恒定内存写入。

应用每组 10 个也不等于供应商一定收到且只收到一次 HTTP 请求。框架内部的 batching strategy、供应商限制和重试都可能影响真实请求次数，本轮没有运行观测。

`add` 返回后检查线程中断标志；若已中断，抛出“知识资料索引任务已超时，停止后续向量写入”。检查在当前组写入后，所以不能证明这一组没写入，也不能保证底层 HTTP 已被取消或供应商停止计费。异常没有在 `write` 里做整个文档的数据库回滚，清理与发布由外层生命周期负责。

### 真正送给 Embedding 的内容：沿实际批量路径判断

这是支持上述两个方法的必要核对，不要求再通读模型中心。storage 下 [ModelProviderConfiguration](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/modelprovider/ModelProviderConfiguration.java:81) 将 `RoutingEmbeddingModel` 标为 Primary；该类转发 `call`、单文档 `embed` 和 `dimensions`，没有覆写 `getEmbeddingContent` 或批量 `embed`。

2026-10-17 对本机 Maven 缓存的 Spring AI 1.1.8 JAR 做了只读 `javap` 契约检查，没有反编译整个应用或执行模型调用。直接相关路径是：

```text
QdrantVectorStore.doAdd(List<Document>)
  → EmbeddingModel.embed(documents, options, batchingStrategy)
  → 对各 Document 调用 getEmbeddingContent
  → RoutingEmbeddingModel 继承的默认实现返回 Document.getText()
  → EmbeddingRequest(texts, options)
  → RoutingEmbeddingModel.call → registry → 实际 Provider
  → 返回向量 → Qdrant upsert
```

所以当前这条批量路径以 Chunk 正文作为向量文本，标题路径存在 payload 中，不能自动当作已拼进模型输入。查询路径则由 Qdrant 适配器对 query 字符串做 Embedding，再发送向量、过滤条件、limit 与 score threshold。

[OpenAiCompatibleModelProviderClientFactory](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/modelprovider/OpenAiCompatibleModelProviderClientFactory.java:46) 确实给内部 OpenAI 客户端设置 `MetadataMode.EMBED`。但当前批量格式化先发生在外层 Routing 模型，不能仅凭内部客户端选项推断标题必然进入这条写入请求。直接调用单文档 `embed(Document)` 是不同入口，不能把两个入口混为一谈。这是静态调用契约结论；本轮没有抓取部署请求体，不能外推其他版本或自定义 VectorStore。

### 3. `search`：先限定可见范围，再取回应用候选

拒绝空问题；`topK` 必须 1–20；阈值必须是 0–1 内的有限数，NaN 和无穷值也不允许。storage 的 [MarkdownSearchConfiguration](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/web/MarkdownSearchConfiguration.java:23) 注入 deadline 和发布过滤器。类的简化构造器允许无过滤器，但不能拿简化路径代替这个 storage Bean 的行为。

方法只取一次 `publication = publishedFilter.snapshot()`。该快照从 StateStore 取得发布记录；storage 的 MySQL Store/Mapper 读取 `published_generation IS NOT NULL` 的行，而非简单要求所有记录 `status=READY`。这使新构建进行时仍有机会按保留的旧发布指针服务，具体发布与清理的完整竞争留在生命周期课。

有快照时，请求候选量为 `min(topK × 4, 80)`，附 `publication.allPublished()` 过滤；没有过滤器时只请求 topK。随后通过可选 deadline 调用 `similaritySearch`，使用同一快照再次过滤，映射结果，最后 `.limit(topK)`。例如 topK=5 时最多先请求 20 个，最终最多返回 5 个；阈值、可见性和实际候选数都可能使返回更少。

返回 DTO 包含正文、source、documentVersion、chunkOrder、headingPath、score、可选页码和 blockType。它没有在本方法里增加模型生成文字。正文和必需 metadata 缺失、数字字段类型不符等会抛异常；不能假设脏候选会被逐个静默跳过。

### 4. `Snapshot.isPublished`：语义分数无法替代身份核对

对普通 generation，必须有同一条发布记录同时匹配 source、document_version 和 index_generation。它不是分别在三个集合中各命中一个值。legacy 发布要求候选没有 `index_generation`；这处理历史索引没有 generation metadata 的情况。

查询前的表达式把各发布记录的匹配分支 OR 起来，单分支内部 AND 身份字段。legacy 分支的前置条件较宽：没有 building generation 时只有 source/version；有 building generation 时再排除它。返回端仍要求 legacy 候选 generation 为空，所以二次核对有实际意义。4 倍候选补偿可能被滤掉的结果，但不能保证最终凑满 K 个。

没有发布记录时，前置表达式使用 source=`__no_published_index__` 作为无发布占位条件，返回复核也不允许任何候选通过。它不会退化成“全 collection 任意查”。

两次过滤使用同一个快照，能避免本方法前后读到不同发布指针的自相矛盾；这不是 MySQL 与 Qdrant 的跨库事务。查询期间如果另一线程切换指针并删除旧 point，候选仍可能变少，不能声称无锁快照保证始终读满或始终返回响应时最新一代。

## 模型、正文版本与 generation 的区别

| 标识 | 回答哪个问题 | 教学例子 |
| --- | --- | --- |
| source | 哪份逻辑资料 | lessons/task-timeout.md |
| document_version | 哪份正文快照 | vA、vB；实际由文档内容版本规则生成 |
| index_generation | 哪一次索引构建 | 同一正文重建可由 g1 换成 g2 |
| 索引生成契约 | 用什么模型/维度/解析与切分规则生成 | 相同正文换模型也可能需要重建 |
| point UUID | 哪一个构建中的哪一个 Chunk | source/version/generation/order 的确定性组合 |

[KnowledgeIndexVersionMetadata](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/document/KnowledgeIndexVersionMetadata.java:6) 的 record 校验非空文本与正数维度，不在构造器里调用模型验证语义空间。[应用配置](D:/IdeaProjects/java-interview-rag/src/main/resources/application.yml:58) 当前默认模型 `text-embedding-v3`、维度 1024；Bean 从配置注入，Provider 默认种子使用该模型和维度，实际客户端再把所选 Provider 的模型/维度放入 Embedding options。

这些都是仓库默认与静态装配证据，不是当前数据库激活 Provider 或远端响应的现场证明。`toVectorDocument` 写入的 metadata 来自 indexVersion；`search` 所读发布过滤器只核对 source/version/generation，没有在这里逐项比较五项契约，也没有先验证远端 collection 维度。

[storage 配置](D:/IdeaProjects/java-interview-rag/src/main/resources/application-storage.yml:62) 默认 collection 为 `java-interview-rag-chunks`，`initialize-schema=false`，可通过环境覆盖。本轮没有读取私密环境、Provider 表或 collection 信息，因此不宣布运行集合就是 1024 维、使用某种距离、或已经通过切换验收。Provider 的切换准入与兼容保护在第 25 项专课核对，不凭这一个过滤器推断整个项目没有保护。

## 正常调用链与状态变化

下面外层构建/发布顺序复用已核实导入课事实，本轮没有重读全部恢复方法。本课新核对的是方括号中的 Dense 适配和查询路径。

```mermaid
flowchart TD
    A[正文与 Chunk] --> B[外层登记 building generation]
    B --> C[write 调用 toVectorDocument]
    C --> D[VectorStore.add: 正文 Embedding 与 Qdrant upsert]
    D --> E[Dense 与 Sparse 构建及计数核对]
    E --> F[条件发布 generation 指针]
    F --> G[用户 query]
    G --> H[search 获取一次发布快照]
    H --> I[query Embedding 与带过滤的向量检索]
    I --> J[同快照 isPublished 复核]
    J --> K[映射并限制为最多 topK 个候选]
```

| 时刻（教学设定） | point/状态表变化 | 查询可以读什么 |
| --- | --- | --- |
| 已发布 g1 | 旧 point 在库，发布指针=g1 | g1 对应候选 |
| 开始重建 g2 | building=g2；写入带 g2 metadata 的新 point；发布仍 g1 | 仍按 g1，不把 g2 当当前证据 |
| 两路验证后成功发布 | 发布指针切到 g2；后续清理旧代 | 新快照接受 g2 |
| 查询完成 | 只返回 DTO，本方法未写任务状态 | 结果多少仍受分数/过滤/并发删除影响 |

同一正文的 g1/g2 与正文 vA/vB 不是一回事。多正文版本、失败补偿和迟到 Worker 的完整状态迁移需沿导入/发布课继续核对，不能由这张简表推断任意失败都能全量回滚。

## 三个失败推演与排查次序

1. 第二组写入失败。假设 23 个 Chunk，第一组 10 个已写入 g2，第二组抛异常。`write` 不会执行第三组，也不保证第一组自动撤销。应先区分 building 与 published 指针、两路构建与清理结果；旧代仍保留且指针没被切走时继续读旧代。不要把“发现 g2 point”直接等同发布成功，也不要默认重试无重复 Embedding 费用。
2. 查询或写入换了模型。维度不匹配可能被外部服务拒绝；维度相同但语义空间不兼容也可能产生看似正常、实际不相关的排名。先核对生效 Provider、模型/维度、索引生成契约和 collection，而不是直接降低阈值。这里只是离线推演，没有改变配置或触发重建。
3. 标题出现“超时”，正文只有“该规则适用此情况”。当前批量链只取正文，标题 payload 不能自动补足这段语义。先看 Chunk 实际 content 和 query，再查有效发布候选、模型输入与分数，最后才看生成；不能因标题回显正确就证明 Embedding 看到了标题。这个例子用于解释表示边界，不作为本轮新增缺陷或自动开发任务。

若实际观察是“没有返回候选”，还应分清空发布快照、过滤无匹配、阈值淘汰、外部检索异常和 DTO 元数据异常。前几项可能得到空列表，异常路径则可能直接失败，不能全部称为“资料没入库”。

## 设计理由、代价和实现边界

| 选择 | 解决什么 | 代价/不能保证什么 |
| --- | --- | --- |
| 正文向量与 metadata 分开保存 | 语义表示与来源/版本定位分工 | 当前批量路径标题不自动进入语义表示 |
| 分代构建后切换发布指针 | 避免把半成品当新知识 | 构建期间占额外空间；仍有外层清理与恢复问题 |
| 查询前过滤 + 同快照返回复核 | 限定候选范围，处理 legacy 分支差异 | 状态读取、过滤表达式与复核开销；不是跨存储事务 |
| 最多四倍候选再截断 | 补偿二次过滤的候选损耗 | 更多候选开销，不能保证返回 K 个或召回正确 |
| 每组最多 10 个 | 控制应用侧单次 add 的规模 | 不等于 HTTP 次数、整体原子性或无重复付费 |

本课验证的是源码/配置与直接框架契约，不是运行验收。本轮未启动服务、查询业务库、连接 Qdrant、请求 Embedding/Chat 或跑检索评估；未测向量维度响应、距离/HNSW 参数、真实召回、P95 和模型切换。教学相似度和状态表均不是历史验收记录。与 Q3/Q4 的检索及证据表达、Q5 的外部等待边界相连，但不更新这些问题的本人证据等级；Q7/Q8 后续分别讲数据库并发和观测。

## 默认离线动作：只需纸、本文和源码

先用纸写三个对象：一个含 `content/headingPath` 的 Chunk、一个含 `text/metadata/id` 的 Document、一个含 `content/source/version/score` 的结果。把 vB、g2 和 chunkOrder=0 填进去，用箭头标出“此时仍无向量”“在框架里生成向量”“从已发布候选返回”。

再列 4 个候选：`(source S,vB,g1)`、`(S,vB,g2)`、`(S,vA,g2)`、`(S,vB,无generation)`。设发布快照为非 legacy 的 `(S,vB,g2)`，逐个判断可见性；改为 legacy 快照后再判断。不要调用接口，只按 `isPublished` 的条件手推。

最后把 topK=5 写在纸上，标出请求最多 20、最终最多 5，给出只有 2 个满足阈值和过滤的例子。另画第二组失败时“已有 point、未发布 g2”的状态；用两句话说明为什么不能自动判断远端费用停止。

愿意反馈时保留自己的图和解释即可；不要求今天提交。下一课材料仍继续准备，掌握状态只由本人反馈确认。

## 五个闭卷追问（先答再展开）

1. 一个 Chunk 进入 `toVectorDocument` 后发生了什么？向量何时生成？标题路径为什么不能自动等同模型输入？
2. 两个模型都输出 1024 维，旧资料向量能否直接与新查询向量比较？余弦分数 0.8 能否证明答案正确？
3. topK=5 且有发布过滤器，为什么向量查询请求 20 个，最终仍可能只返回 2 个？
4. 同一正文 g1 已发布、g2 写入一半失败时，哪些事实能证明仍可读 g1？`index_temporary=true` 能否独立判断可见性？
5. 快照过滤了正确版本，为什么还不能说这是跨 MySQL/Qdrant 的强一致事务，或保证返回的文字支持最终答案？

<details>
<summary>作答后参考：核对机制与边界，不把参考当本人答案</summary>

1. 生成带稳定 UUID、正文和 metadata 的 Spring AI Document；本地转换方法不产出 float 数组。`write → VectorStore.add → Qdrant doAdd → Embedding` 才得到向量。当前 Primary Routing 模型的批量默认 `getEmbeddingContent` 取 text；标题保存在 payload，内部 OpenAI 客户端的 EMBED 选项不能替代实际批量路径判断。
2. 维度只保证数组长度条件，不保证模型空间语义兼容；需要核对生效模型与索引契约、必要时重建。余弦衡量方向，不是答案支持概率；即便相关文本高分，也可能缺条件、过期或不足以回答。
3. `min(5×4,80)=20` 是前置候选上限；阈值、实际数量、legacy 二次过滤和并发清理都可能减少候选，最后 limit 只设上限，不补齐不足。
4. 需要旧发布指针仍指向 g1、旧 point 仍存在且查询快照接受 g1；g2 部分写入不等于发布。temporary flag 不是这里的可见性判断，普通代际按 source/version/generation 与发布快照一致决定。批次失败和中断不能证明远端从未接收或没有计费。
5. 快照只是本次方法内复用的发布列表；外部指针切换和 point 删除仍可并发发生。过滤只判断候选身份，不判断句子能否推出结论，更不原子覆盖两个存储。还需要后续上下文、生成与证据校验。

</details>

## 下一课与按需补充

接续正文[RAG04：Sparse倒排索引与BM25](RAG-04-Sparse倒排索引与BM25如何寻找证据.md)已于2026-10-18交付：讲词项怎样进入倒排索引、词频与长度如何影响排名、中文/标识符边界，以及Lucene命中与Sparse证据门槛的区别。主入口为`toLuceneDocument/buildGeneration/search/publishedQuery`；随后再讲Hybrid/RRF、去重和降级。RAG03当日仅定位方法，具体核对证据以RAG04为准。

基础补课沿用 [网课清单](面试项目网课补课清单.md) 中的向量/Embedding/检索章节；只补当前疑问。Spring 注入、Java 接口默认方法与批处理边界已在本课结合实际路径解释，无需为继续学习先观看整套课程。
