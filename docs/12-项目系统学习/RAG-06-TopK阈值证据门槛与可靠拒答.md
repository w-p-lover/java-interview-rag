# RAG06：TopK、阈值、证据门槛与可靠拒答

> 2026-10-20，建议80分钟，对应导航第14项。接续[RAG05：Hybrid与RRF](RAG-05-Hybrid与RRF如何融合去重及降级.md)。默认离线阅读、手算和画图，不需要启动服务或调用模型。课程交付与本人掌握分开，不要求当天完成或提交平台练习。

## 从哪里开始，前置知识是什么

本课目标：看到“资料不足”时，能沿真实调用链定位是哪一层没有足够证据；看到来源非空时，能说明为什么仍不能直接认定可以回答。

先读下节的FutureTask业务例子，再打开`SparseQueryEvidencePolicy.hasEnoughEvidence`，最后读`RagAnswerService.answer`。前置只需知道：Dense按向量分数找候选，Sparse按BM25找候选，Hybrid按名次融合，Chunk携带来源与正文。不熟悉时定向回看[RAG03](RAG-03-Chunk到向量相似度与版本过滤.md)、[RAG04](RAG-04-Sparse倒排索引与BM25如何寻找证据.md)对应小节，不要求重读三课。

Java基础在本课实际用到三点：`Set`按相等性去重，因而重复出现同一个术语不会增加锚点数；整数除法可表达向上取整门槛；`List`非空只说明容器有元素，不说明元素与问题存在支持关系。Spring构造器注入决定是否有Hybrid/上下文扩展器等协作者，不会替Service自动建立“候选必然足够”的业务保证。

建议按以下顺序学习：

1. 0–15分钟：读业务例子，区分“相关主题”和“支持所问结论”。
2. 15–30分钟：手算Precision/Recall表，解释增大K和提高阈值各自丢掉什么。
3. 30–55分钟：沿四个主要方法读锚点、路由参数与同步回答分支。
4. 55–70分钟：画候选→上下文→回答的变化图，推演失败表中的三种情况。
5. 70–80分钟：关闭正文回答五问，作答后再展开参考。可先只完成前两步。

## 业务例子：找到了FutureTask，为什么还可能答不了

学习者问：“为什么FutureTask.cancel(true)之后，资料导入仍可能继续写入？”以下是为了阅读而构造的候选，不是本轮检索结果，也不声称这些句子就是库中实际Chunk：

| 候选 | 假设正文 | 对这个问题的作用 |
| --- | --- | --- |
| A | cancel会尝试中断执行线程，执行逻辑需要检查中断并协作退出 | 支持取消与协作中断的基础解释 |
| B | FutureTask可以包装Callable并通过get获取结果 | 主题相关，不能支持取消后继续写入的原因 |
| C | 另一个任务框架的cancel会等待工作线程彻底退出 | 名词相近、机制不同，是Hard Negative |
| D | 某段导入循环未检查中断，已发出的外部写入也不会因Future状态自动回滚 | 假设与本次实现吻合时，支持写入和回滚边界 |
| E | 线程池的创建与参数示例 | 背景噪声 |

这里“支持”要求正文能支撑所问的条件、机制或结论。只出现FutureTask/cancel，或者向量分数很高，都不能替代这一步。D还需要证明它描述的是当前代码，不能因为教学例子合理就声称当前导入路径必然如此。

Hard Negative是看上去接近、却不能支持当前问题的候选，例如同名API的另一框架、不同前提下的行为、过期版本结论。它比完全无关文本更容易被模型拿来拼出貌似合理的答案。本项目的门槛能挡住部分候选，却没有一个“高于某个分数即事实成立”的判断。

读完本课，应能把四个问题分开：检索有没有找到A/D；路内策略有没有保留它们；上下文预算有没有装入它们；最终回答的具体句子有没有得到其支持。

## 基础原理：三个旋钮控制不同事情

### TopK控制数量，相似度阈值控制Dense候选资格

TopK表示本阶段最多保留多少候选，不承诺有K条，也不承诺K条都正确。相似度阈值作用于Dense检索分数，不是模型回答可信度的百分比；0.60不能解释成“这条结论有60%的概率正确”。BM25没有相同的分数量纲，RRF只累计名次贡献，都不能直接拿0.60统一比较。

本项目[回答常量](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:38)为`ANSWER_TOP_K=5`、`ANSWER_SIMILARITY_THRESHOLD=0.60`。[retrieve](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:524)将两者传给Hybrid或Dense；这两个值没有变成最终生成文本的可信度评分。

复用上课已核实的候选扩张：回答TopK=5时，Hybrid向每路要最多20；Dense装有发布过滤器时，底层可申请最多80，复核后向Hybrid交回最多20；Hybrid融合截断为5。Sparse证据门槛作用于其路内候选集合，而非最终融合后的5条。随后可选的邻块扩展可能增加来源数，Prompt预算筛选又可能减少来源数，因此返回来源数不必等于5。这里的20/80是不同阶段的上限，不是一次回答固定命中量。

### Precision与Recall要先固定相关性标注和语料

Precision@K回答“实际返回的片段有多少是相关的”，Recall@K回答“语料中所有已标注相关片段有多少被找回”。本节用“支持本题所需事实”作为教学相关性口径：语料中只有A、D两条相关，固定Dense顺序为A/B/C/D/E，假设分数依次为0.86/0.83/0.79/0.67/0.62，忽略其他过滤与邻块扩展。

本表的Precision分母是实际返回数；不足K时不补空槽。有的评估实现固定除以K，比较前必须统一口径。本节是概念手算，没有核对项目评估器的指标实现，也不是本轮质量测量。

| K / 阈值 | 实际返回 | 支持本题的数量 | Precision | Recall |
| --- | --- | --- | --- | --- |
| 2 / 0.60 | A、B | 1 | 1/2 | 1/2 |
| 3 / 0.60 | A、B、C | 1 | 1/3 | 1/2 |
| 5 / 0.60 | A、B、C、D、E | 2 | 2/5 | 2/2 |
| 5 / 0.80 | A、B | 1 | 1/2 | 1/2 |

增加K能让较后面的D有机会进入，也会带入C/E。提高阈值会丢掉低分的D；相比分数0.60的五条，本例Precision有所提高，Recall下降，但这不是对所有问题都成立的规律。在候选排序固定时，多取一个已标注不相关片段只会降低精度；实际还存在发布过滤、近似搜索、扩展和门槛，不能从单表推断端到端效果必然单调。

对于语料中没有答案的问题，相关片段总数为0，不能直接计算Recall的0/0。应单独看无答案问题是否被错误回答，以及有答案问题是否被错误拒绝。可靠拒答需要兼顾这两类错误：所有问题都拒答虽可能减少编造，却无法帮助学习；所有非空候选都回答会把Hard Negative放大成事实错误。沿用既有[检索与证据资料第2–3节](../../learning-packs/interview-guide/rag-ai/retrieval-evidence-evaluation-and-tools.md)，本轮不新增评估集或题库。

### 词项覆盖是必要线索，不能等价为事实支持

技术锚点可以挡住“问的是FULLTEXT、候选只讲普通索引”之类的近域错误，但匹配到词并不意味着匹配到了前提、否定、版本或结论。集合门槛还允许关键词分散在不同候选里；通过集合检查不代表每个候选可用，更不代表模型拼接后的因果关系成立。

## 四个主要方法与对象职责

静态核对基线：`e9a421a640ec2f33b5e966322d9089f3041744cc`（2026-10-20教材变更前HEAD）。从上轮课程提交到本轮HEAD无新增提交，本课源码无暂存或未暂存变化；唯一既有无关Controller修改未展开或触碰。

| 方法与真实入口 | 输入 → 输出 | 对象职责 |
| --- | --- | --- |
| [hasEnoughEvidence](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/SparseQueryEvidencePolicy.java:19) | query、候选List → boolean | 对Sparse整批候选执行最小词项/特定中文短语门槛 |
| [technicalAnchors](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/SparseQueryEvidencePolicy.java:50) | text → Set<String> | 按正则抽取、统一小写和去重；不执行语义理解 |
| [retrieve](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:524) | 检索问题 → RetrievalOutcome | 使用固定回答参数路由Hybrid/Dense，保存策略及降级信息 |
| [answer](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:213) | 原问题、历史List → RagAnswerResult | 编排缓存、检索、扩展、预算、生成、证据判断和返回分支 |

`MarkdownSearchResult`承载正文与来源身份，不承诺正文支持问题。`RetrievalOutcome`额外保存strategy/degraded/reason，表达检索可用性。`PromptContext`将实际放入Prompt的来源与Prompt绑定，供后续引用使用。[RagAnswerResult](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerResult.java:8)保存answer、grounded、sources、claimEvidence及检索元数据；`grounded`属于当前验证器判断，不等于外部事实证明或整道问题全部回答。

### 1. hasEnoughEvidence：先空，再技术锚点，最后特定中文短语

候选空立即false。非空时，将全部候选的`headingPath + content`拼接后检查；source文件名、version、分数不在这份检查文本里。因此不能靠“文件名包含术语”保证通过，也不是按每条候选的BM25高低决定。

如果query有技术锚点，统计其中多少也出现在整批候选锚点集合，要求：

```text
requiredAnchorCount = (queryAnchors.size() + 1) / 2
1个要求1个；2个要求1个；3个要求2个；4个要求2个
```

Java正整数除法截去小数，`(n+1)/2`在这里等价于ceil(n/2)。返回true只表示覆盖比例满足。例：query为`MySQL FULLTEXT EXPLAIN analyzer`，四个锚点里候选仅含MySQL与EXPLAIN也可通过，即使FULLTEXT/analyzer正是需要回答的内容。匹配可分散在多条候选；程序没有在这里要求任一片段完整回答问题，也没按锚点重要性加权。

如果query没有技术锚点，才检查三个已列中文短语：`定时任务`、`全文索引`、`停顿时间`。query含某个短语而整批候选文本不含它，则false；否则true。`Redis全文索引`包含Redis锚点，会先走锚点分支，候选仅包含Redis就可能通过，不再执行中文短语分支。纯中文但不含这三词的问题，在非空候选下直接通过此最小门槛。这是当前有限规则，不能表述成通用中文语义拒答。

[MarkdownSparseSearchService.search](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownSparseSearchService.java:23)先调用Lucene，再用boolean决定整批返回原列表或空列表。它不逐条删掉噪声，也不向Hybrid返回“具体缺哪个锚点”。false被转换为正常空列表，因而Sparse门槛拒绝本身不会标记基础设施降级。要区分Lucene原本为空与门槛清空，不能只看最终空列表。

### 2. technicalAnchors：术语抽取与集合操作

正则以ASCII字母开头，主体可包含ASCII字母、数字、下划线、美元符，并允许由点或短横线连接的后续段。结果按`Locale.ROOT`转小写，长度至少2才加入`LinkedHashSet`。`FutureTask`与`futuretask`合并；`x`被忽略；`cancel`不会因为出现十次而计十个锚点。

它没有词干还原、同义词、重要性权重或英语停用词过滤。`interrupt`与`interruption`仍是不同锚点，普通英文词也可能参与门槛；不能把它描述成Java语法分析器或只提取API的解析器。`technical_anchor_coverage_v2`是策略代码标识，不是模型置信度。

### 3. retrieve：回答参数传入哪一条路

有Hybrid协作者时调用`searchDetailed(question, 5, 0.60)`，把普通结果及strategy/degraded/reason包装进`RetrievalOutcome`；没有Hybrid时调用Dense的`search(question, 5, 0.60)`，元数据为DENSE_ONLY/false。这里的“没有Hybrid”是对象装配条件，不是运行失败后由这个方法动态改为Dense重试。

Hybrid内部单路异常/双路异常沿用上课结论；本方法本身不再做统一的语义证据门槛。Dense阈值由其[SearchRequest构造](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownSimilaritySearchService.java:51)传给VectorStore，不是对最终融合结果再逐条比较0.60。Sparse被门槛清空也不能阻止仍非空的Dense候选进入后续回答。

### 4. answer：最早能在哪一步停止生成

先校验原问题非空，限制历史，再计算缓存键并读缓存；命中后直接记录并返回已有结果，本次不重新检索。以下主链假设缓存未命中。历史指代可能通过`rewriteQuestion`改写检索问题，而Prompt仍围绕原问题构造；该辅助方法不是本课完整讲解对象。

取回候选后可扩展邻块，然后调用[preparePromptContext](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:625)。`sources`局部变量被替换为实际放入Prompt的来源，此后所有拒答/超时/证据判断使用这份列表。这个替换很关键：检索候选不等于模型实际读到的正文。

必要预算分支如下，完整Prompt/历史组织留待下一课：

- 输入预算为总上下文预算减回复预留；类内默认6000−1200=4800估算Token。构造器允许传值，本轮未读取运行Bean参数，不能认定当前运行实例一定用默认值。
- 指令本身放不下会抛IllegalStateException，落到FAILED并继续抛出；不是正常资料不足。
- 指令能放下但带原问题的无资料Prompt放不下，会返回空来源；之后直接拒答，不调用Chat，也没有在这一步截短原问题以强行生成。
- 资料按顺序尝试整块加入；某块过大就跳过，继续尝试后面的块，不截断该块、不因第一个放不下就break。没有任何资料能放入时同样直接拒答。

选后来源非空才调用Chat。空白结果或原样资料不足回答被归为INSUFFICIENT；其他文本交给证据验证器。验证不通过时，先尝试只返回被判SUPPORTED的部分；存在非空且不是全部的SUPPORTED集合，就返回PARTIAL_ANSWER且grounded=true。无可保留部分时返回资料不足，但来源和claim判断可继续保留。证据验证器的句子解析与支持算法将在第16项展开，本课只核对编排，不宣称其语义判断无误。

## 正常调用链与数据、状态变化

下面以“缓存未命中、Hybrid可用、资料能装入、生成后证据有效”为正常路径：

```mermaid
flowchart TD
    A[answer：原问题和历史] --> B[限定历史与缓存查询：本例未命中]
    B --> C[改写检索问题 → retrieve]
    C --> D[Dense阈值与Sparse集合门槛 → Hybrid Top5]
    D --> E[RetrievalOutcome：候选和检索元数据]
    E --> F[可选邻块扩展 → Prompt预算筛选]
    F --> G{实际Prompt来源非空?}
    G -->|否| H[INSUFFICIENT：无Chat]
    G -->|是| I[Chat生成]
    I --> J[证据验证：本例通过]
    J --> K[grounded=true → 缓存尝试 → ANSWERED日志 → 返回]
```

| 阶段 | 输入数据怎样变化 | 能说明什么 |
| --- | --- | --- |
| 原问题/历史 | 历史先有界化，检索问题可能追加上一问题 | 历史用于理解指代，不会自动成为知识来源 |
| 路内候选 | Dense阈值筛选；Sparse门槛整批通过或清空 | 筛选规则已执行，不等于问题被资料完整覆盖 |
| RetrievalOutcome | 保存融合候选、策略和降级原因 | 可区分单路可用性变化；尚非最终Prompt来源 |
| PromptContext | 可选扩展后，整块选择能容纳的来源，重新编排资料编号 | 返回来源与本次用于生成/验证的选后集合对应 |
| 模型结果 | 字符串→空白/主动拒答/待证据判断文本 | 模型有输出不等于回答成立 |
| RagAnswerResult与日志 | answer、grounded、sources、claimEvidence加检索元数据；记录终态 | 程序本次判定；不能代替人工核对或本人掌握证据 |

正常业务路径可能读写回答缓存和记录日志，这不是“纯函数”；本轮只读源码、写教材，没有执行这条链，也没有写缓存或业务库。这里的状态是回答结果/日志状态，不是知识资料的READY/发布状态，没有因为拒答就回滚或删除索引。

## 失败推演：同一句资料不足可能来自不同层

同步`answer`的返回分支与[日志映射](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:483)如下。sources列指最终响应，不是Lucene最初的候选。

| 场景 | 是否进入本次Chat | sources / grounded | 日志或传播结果 |
| --- | --- | --- | --- |
| 两路正常，但经路内策略后无候选，选后也为空 | 否 | 空 / false | INSUFFICIENT；不能据此断言语料根本没有答案 |
| 有候选，但问题过长或所有整块资料都装不进预算 | 否 | 空 / false | INSUFFICIENT；应检查上下文层 |
| 选后来源非空，模型输出空白或原样拒答 | 是 | 保留 / false | INSUFFICIENT；不代表检索失败 |
| 生成文本部分claim被判支持、其余未通过 | 是 | 保留 / true | PARTIAL_ANSWER，正文只留支持部分；不等于全部问题已回答 |
| 无可保留部分，存在引用无效 | 是 | 保留 / false | CITATION_INVALID；返回资料不足 |
| 无可保留部分，无引用无效但存在冲突 | 是 | 保留 / false | EVIDENCE_CONFLICTING；返回资料不足 |
| 无可保留部分，其他证据不足 | 是 | 保留 / false | EVIDENCE_INSUFFICIENT；返回资料不足 |
| 检索抛KnowledgeRetrievalUnavailableException | 否 | 空 / false | RETRIEVAL_UNAVAILABLE，返回检索暂不可用；不当无答案 |
| 生成抛专用超时异常 | 已进入生成调用路径；实际Provider进展不能从此处确认 | 保留 / false | TIMEOUT，返回超时并保留资料 |
| 生成并发名额或执行器拒绝 | 否，未提交新的Chat工作 | 保留 / false | OVERLOADED，返回繁忙 |
| 指令本身超预算或其他未专门识别的RuntimeException | 按异常位置而定 | 不按正常结果返回 | FAILED后继续抛出；不统一伪装成资料不足 |

证据失败的状态优先级是引用无效→冲突→其他不足，而且发生在未能返回部分回答之后。不能见到claim列表里有问题就认定最终一定是CITATION_INVALID，也不能见到grounded=true就认定覆盖了全部需求。超时/取消是否真正停止底层工作留待第17项，不在本课修JRAG-008或扩大timeout。

手推三个失败变化：

1. Lucene实际返回B/C，但Sparse的技术锚点门槛拒绝；Dense仍返回B。Hybrid结果仍可非空，answer还可能进入Chat，不能说“Sparse拒绝了，所以整次必然拒答”。若要定位，就分别记录思考中的路内候选、路内门槛后候选和最终来源；本轮不新增日志字段。
2. Hybrid里有A/D，A非常大且D较小。预算选择会跳过A，再尝试D；只有D也放不下等情况下，选后集合才可能为空。相同来源为空响应可能来自预算，并不证明阈值太高。不要直接降低阈值把更多正文塞进来。
3. B/C通过锚点且装入Prompt，模型回答“cancel(true)会等到全部外部写入回滚”。是否拒绝取决于后续验证实际判定，不能从锚点通过预先得出结论。若验证器错误放行，规则链仍可能误回答；本轮是静态失败推演，没有复现该错误，也不声称现有验证能必然阻断它。

## 设计理由、代价与验证边界

| 已有设计 | 为什么有用 | 代价或不能保证的事 |
| --- | --- | --- |
| 候选上限与Dense阈值分工 | 限制输入规模，剔除部分低分候选 | 没有通用最优K/阈值，可能错过低分但关键的支持片段 |
| Sparse集合锚点门槛 | 无额外模型调用，规则直接、可离线推演 | 不理解条件/否定/版本，关键术语缺失仍可通过，整批噪声未逐条过滤 |
| 先证据资料、后补历史的预算选择 | 限制模型输入，保留所选正文原貌 | 大块关键证据可整体被跳过；Token估算也不等同Provider精确计费 |
| 空来源提前拒答 | 避免在没有可提供正文时调用生成 | 正常无答案、门槛误拒绝与预算不足可能共用INSUFFICIENT状态 |
| 验证后保留支持部分 | 资料只覆盖一部分时仍能提供有边界内容 | SUPPORTED取决于当前验证器，不代表事实绝对正确或完整回答 |
| 失败保留已选来源并区分异常 | 生成失败时仍可阅读资料，也能区分检索故障 | sources存在仍不能证明答案可靠；通用异常还可能继续向上抛出 |

这里记录已有机制及取舍，不自动把每个局限立项为优化。本课未调整参数、策略或业务实现；没有新的真实失败证据，不重复付费样本、不跑评估追分。集中复盘仍按学习进度在2026-10-21进行。

本轮证据为2026-10-20的定向源码阅读、教学手算及教材链接/结构核对。未运行真实检索、Token预算试验、异常注入或模型生成；未验证当前库/索引内容、部署profile、真实拒答率和语义校验准确率。同步编排已核对，SSE/缓存契约/claim算法完整课程仍待对应单元；不能将本课当作这些模块的运行验收。

## 默认离线动作

先拿纸把候选A–E标成支持/不支持，再用表中的K与阈值算四行Precision/Recall。然后去掉D，假设语料只剩A能支持基础解释：说清“只能部分回答”和“语料完整回答”的差别，不用把缺少资料的部分凭常识补齐。

接着只打开四个主要方法，用三个List方框画出“Lucene原候选→Sparse门槛后候选→Prompt实际来源”。为`MySQL FULLTEXT EXPLAIN analyzer`画四个query锚点，分别把MySQL与EXPLAIN放在两个无关候选标题中，手推为何集合门槛通过。再换成纯中文`全文索引`、含英文的`Redis全文索引`，观察分支顺序。

最后画正常链，并在“预算后来源为空”“模型主动拒答”“证据无可保留部分”三处各画出口，标注是否调用Chat、是否保留来源与日志状态。只做阅读和画图即可，不启动平台、不提交正式会话；今后本人反馈才记录掌握证据。

## 五个闭卷追问与作答后参考

先关掉源码和正文自行解释；参考供作答后核对，不是本人已完成记录。

1. 为什么TopK=5、阈值0.60既不保证返回5条，也不代表60%的回答正确率？教学表中K从3增到5、阈值从0.60升到0.80，各有什么收益和损失？
2. 四个技术锚点只匹配两个为什么能通过？匹配分散在不同候选里、只出现在标题里能否通过？这证明了什么，没证明什么？
3. `全文索引`与`Redis全文索引`在候选不含“全文索引”时，为什么可能走出不同结果？FutureTask/futuretask、单字母x和interrupt/interruption怎样进入集合？
4. 检索候选非空，answer仍可能在不调用Chat时拒答吗？第一个来源过大是否立即停止选资料？指令本身放不下与原问题放不下怎样区别？
5. 模型主动拒答、生成超时、无可保留claim的引用错误、部分claim支持，这四种情形分别保留什么、记录什么状态？grounded=true能否说明全部问题已答好？

<details>
<summary>作答后展开参考</summary>

1. K是某阶段上限，阈值是Dense候选分数门槛，其他筛选也会减量；二者均非答案正确率。固定教学排序下K从3到5找回D，Recall从1/2到1，Precision由1/3到2/5；也带入E。阈值升至0.80只剩A/B，排除C/E也丢掉D，Precision为1/2、Recall为1/2。数值只适用于本例，不能代替固定数据集测量。
2. required=(4+1)/2，Java整数除法得2。候选正文与headingPath合并统计，分散在多块或只在标题中都可能通过。只能说明集合词项覆盖达到规则门槛，不能证明关键术语齐备、每块支持、因果关系成立或整题可回答。
3. 无技术锚点的纯中文问题进入三短语规则，缺少全文索引就拒绝。Redis问题先走技术锚点分支，候选含Redis便可能满足1/1，不再查中文短语。大小写统一，小于2字符的x忽略；interrupt/interruption不是相同字符串，不做词干/同义词合并。
4. 可以。实际Prompt来源还要经过整块预算选择；问题本身过长或所有候选都放不下时sources为空，记录INSUFFICIENT且无Chat。过大的块跳过后继续看下一块；指令本身放不下抛异常，经FAILED继续向上抛出，原问题放不下则返回空来源进入正常拒答。
5. 主动拒答保留来源、grounded=false、INSUFFICIENT；专用生成超时保留来源、false、TIMEOUT；没有可保留部分且引用错误时保留来源与claim信息、false、CITATION_INVALID。非空且非全部的SUPPORTED集合可组成部分正文，保留全部claim判断和来源、true、PARTIAL_ANSWER。grounded只反映本次规则判断，不能保证事实正确、全部覆盖或用户掌握。部分回答优先于后续证据失败分类。

</details>

## 下一课

接续正文已于2026-10-21交付：[RAG07：模型输入、Prompt、历史与预算](RAG-07-模型输入Prompt历史与预算.md)，85分钟，对应导航第15项。沿`RagAnswerService.preparePromptContext/buildPrompt/boundHistory/formatSource`，从追问例子进入全Prompt预算手推、两次历史筛选、来源重编号和指令/事实边界。第16–17项完整引用/claim算法与SSE仍待相应课程。
