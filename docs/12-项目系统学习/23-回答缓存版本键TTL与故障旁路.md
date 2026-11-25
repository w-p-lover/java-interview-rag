# 导航第23项｜缓存如何避免返回过期知识

> 2026-10-29，建议90分钟。23是全项目导航位置，不表示本人已学完22项。源码基线 `cfe99e61375bd320bd4ab86c116f57b942cb8a23`。本课只静态阅读与纸上推演，不连接Redis、查询业务库、调用模型或运行评估；默认值不是当前运行配置，示例时间不是实测延迟。

> 2026-11-25实现更新：现已在RagAnswerService内按现有完整缓存键合并同实例的在途请求，覆盖同步/流式；等待者仅收到最终结果，首个流式连接保留增量。等待者取消/超时不取消首个请求；发起连接取消则本次共享失败，登记释放后可重试。执行日志/缓存结果计数按实际工作记一次。下文“没有single-flight、相同键并发各自生成”的段落保留为2026-10-29基线；当前行为及验证见[优化复盘11-25](优化复盘.md)。不同措辞仍不按语义合并；多实例、未知版本摘要及重试费用保证未增加。

## 先学哪里与前置知识（10分钟）

先读[RAG07的模型输入](RAG-07-模型输入Prompt历史与预算.md)和[RAG08的证据边界](RAG-08-来源引用与claim支持的边界.md)中“实际上下文”和“完整/部分回答”的相关段落，知道缓存保存的是哪个阶段的结果。再从下面A/B资料例子进入四方法表，最后看并发时序和失败表；不需要先装Redis、启动Spring或重读全部RAG课。

前置知识是Java String/List/Optional、JSON序列化及“读取一个键/写一个带期限的键”的概念。已有[Redis学习包](../../learning-packs/interview-guide/redis/cache-consistency-and-resilience.md)第一至四节解释Cache Aside、一致性、击穿/雪崩与回源，本课围绕真实实现展开；分布式锁原理不等于本项目已经用锁合并生成。

| 顺序 | 时间 | 要形成的理解 |
| --- | --- | --- |
| 起步与业务例子 | 10分钟 | 缓存存完整结果，更新资料后换键 |
| 原理与对象职责 | 15分钟 | TTL、命名空间、Hash、回源的不同作用 |
| 四个源码方法 | 25分钟 | key→readCache→get→put及实际调用边界 |
| 正常链、时间与变更手推 | 15分钟 | 命中、失效、并发重建与状态变化 |
| 失败和设计取舍 | 15分钟 | 区分可用性保护、费用、观测及一致性保证 |
| 离线动作与五问 | 10分钟 | 纸上推演，不安排平台作业 |

## 业务例子：只更新一篇不相关资料，为什么另一问也不命中

假设知识登记中当前资料是`A.md=v1、B.md=v4`，问题是“FutureTask取消后为什么任务还可能执行”，历史为空。第一次请求未命中，经检索、预算和模型生成，最终完整回答通过证据校验后，缓存一份结果R1。R1包含回答、sources、claimEvidence、retrievalStrategy、degraded和原因，不只是回答字符串。

第二次相同输入、相同配置和知识摘要，可直接读R1，跳过本请求的重新检索与生成。后来只把B.md更新为v5，即使这个问题只引用A.md，整个知识摘要仍改变，缓存键也跟着变，下一次请求重新检索生成。旧R1未必被删除，它留在旧键下等待到期；全目录摘要以更粗的失效换取简单性，不跟踪每个回答究竟依赖哪几份资料。

反过来，如果只是更换当前Chat Provider，而知识摘要、索引契约字符串、Prompt、预算、问题和有界历史都不变，这个缓存键函数没有相应字段来强制改变结果。命中返回的是以前算好的R1；“当前默认模型已变”不证明本次答案由新模型生成。

## 基础原理：缓存契约先于Redis命令（15分钟）

### 缓存是可丢弃的计算结果，事实分散在其他对象中

MySQL知识登记提供当前文档版本，Dense/Sparse发布过滤决定可检索证据，模型与校验器产生结果；Redis复用先前结果，以减少重复检索、生成和等待。丢缓存不等于丢知识，但全部回源仍可能增加数据库查询、检索、模型耗时和费用。业务可用性、费用与诊断能力要分别判断。

对象职责也不同：RagAnswerService决定键和哪些结果进入缓存；RedisRagAnswerCache实现字符串/JSON读写；RagAnswerResult保存内容及来源快照；RagAnswerCacheObserver提供命中/未命中/旁路计数；RagAnswerConfiguration用Spring注入版本摘要supplier、预算和适配器。这些组件不能单靠“用了Redis”推出强一致性。

### TTL与版本命名空间解决不同问题

TTL从成功SET时开始，限定这个键的值能继续被读取多久。普通GET没有续期；重新SET同一键会覆盖值并重新设置TTL。默认10分钟只是仓库配置，不是“每次业务更新后最多等10分钟就全局一致”的承诺。

版本键的思路是把输入契约一起编码进键：变化后读另一个命名空间。这样不用遍历删除旧回答，但旧值会占空间直到TTL到期或被Redis按实际策略回收。缓存查找看到的知识摘要、实际检索看到的发布代及生成完成时间不是一个跨存储事务，所以版本键不等于每个时刻都读到最新发布内容。

### Hash让键固定长度，不负责理解内容

把Prompt/版本/问题/历史拼成raw，再对UTF-8字节算SHA-256并转十六进制，键长度与问题长度解耦。Hash不是语义相似：同义问法不会自动共享缓存；它也不补充raw中遗漏的字段。分隔拼接与长度前缀不是同一种编码，不能只凭Hash宣称所有任意字符串输入都可无歧义区分。

Hash键不包含可直接阅读的完整问句，但Redis值仍保存回答和来源正文等内容。不能因键被Hash就称整个缓存已加密或不含业务文本；本课不读取实例数据、密钥或缓存内容。

### 击穿、雪崩与“只调一次模型”

单个热键过期时，多请求同时回源是击穿；许多键集中失效或Redis整体故障带来广泛回源是雪崩。当前实现没有按缓存键共享Future或锁住重建，所以同题可重复生成。回答Semaphore限制本服务实例正在生成的数量，不做相同问题去重，也不是跨实例总并发限制。

## 四个具体源码方法（25分钟）

主线选择以下四方法；answer/streamAnswer、cacheAndReturn、配置/Store是必要直接支持。

| 方法入口 | 输入与输出 | 职责及边界 |
| --- | --- | --- |
| [RagAnswerService.answerCacheKey](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L571) | question、有界history → Redis key字符串 | 读知识摘要，拼契约并Hash；不是资料检索或语义归一 |
| [RagAnswerService.readCache](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L556) | key → Optional结果 | Cache接口调用及HIT/MISS/BYPASS计数，不在命中后重做证据校验 |
| [RedisRagAnswerCache.get](../../src/main/java/com/javainterview/rag/knowledge/persistence/RedisRagAnswerCache.java#L25) | key → Optional结果 | GET并反序列化；空键/读取异常/坏JSON均可表现为空 |
| [RedisRagAnswerCache.put](../../src/main/java/com/javainterview/rag/knowledge/persistence/RedisRagAnswerCache.java#L36) | key、RagAnswerResult → void | JSON序列化后SET+TTL；失败吞掉，不让缓存写失败替换已算结果 |

### 1. answerCacheKey：先看真实包含项

把方法的raw拼接读成下面的教学表达，转义表示控制字符，不是真的把反斜杠字面串写入键：

```text
PROMPT_VERSION | contextTokenBudget | responseTokenReserve
| indexVersionKey | knowledgeVersionKey | question
| history(question + U+0000 + answer，轮次间U+0001)
    ↓ UTF-8 / SHA-256 / 64个十六进制字符
java-interview-rag:answer:<hex>
```

SHA-256为256 bit，转为64个十六进制字符。当前Prompt标签为rag-answer-v8。预算字段与索引字符串在Service构造时保存，知识摘要则通过supplier在每次准备键时读取。问题使用方法入参的原字符串，入口只拒绝null/blank，没有先strip或做同义改写；前后多一个空格也可形成另一键。

history使用boundHistory结果，最多4轮/800文本估算预算的处理沿RAG07已核实事实复用。键是在preparePromptContext最终筛选历史之前产生，因此键里可能保留最后未进入生成Prompt的历史；反过来，原始历史差异若已被boundHistory裁掉，也不会自动体现在键中。不能从UI显示相同最新问题推断缓存键相同。

[knowledgeVersionKey](../../src/main/java/com/javainterview/rag/knowledge/web/RagAnswerConfiguration.java#L137)读取全部findCurrentDocuments，每条拼source、U+0000、version，排序后用U+0001连接。排序消除目录返回顺序的影响；不同内容版本/来源集合导致摘要变化。空目录可以得到空字符串，不会因其为空而直接跳过整个缓存逻辑。

[MySQL Registry](../../src/main/java/com/javainterview/rag/knowledge/persistence/MySqlMarkdownImportRegistry.java#L77)委派[selectCurrentVersions](../../src/main/java/com/javainterview/rag/knowledge/persistence/KnowledgeDocumentVersionMapper.java#L56)，按source的activated_at及id选当前登记版本；这段SQL没有联结索引发布状态，也不是publishedGeneration查询。于是命中前仍有数据库工作，不能称“命中完全不读MySQL”或“键严格绑定本次实际召回代”。

[索引契约record](../../src/main/java/com/javainterview/rag/knowledge/document/KnowledgeIndexVersionMetadata.java#L6)包含Embedding模型名/维度、切分策略、解析器和schema版本；[装配](../../src/main/java/com/javainterview/rag/knowledge/web/RagAnswerConfiguration.java#L131)把它的toString固定传给Service。它不是当前Chat Provider契约，也不含每次构建generation。动态Chat调用委派[RoutingChatModel](../../src/main/java/com/javainterview/rag/modelprovider/RoutingChatModel.java#L17)，本键方法未读取Registry.currentChatContract。

知识摘要读取异常或null时，key里放`unavailable:`加System.nanoTime，目的在于避开旧版本命名空间。它没有让方法直接return“不使用缓存”：仍会GET，合格结果也仍可PUT到这个临时键。不能把时间片段理解成严格全局唯一token或持久化版本号。

### 2. readCache：命中后不重新检索或验真

Cache接口返回非空Optional记HIT，空记MISS；接口向外抛RuntimeException才记BYPASS并返回空。具体Redis实现内部已吞掉读取异常，所以那条路径返回空后记MISS。昨天[周期复盘](优化复盘.md)已记录此观测边界，本课复用，不再次立项或自动修复。

[同步answer命中分支](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L221)使用缓存结果的sources记录日志并原样返回，不重新retrieve/preparePromptContext/evidenceValidator。缓存记录是过去校验过的快照，不是当前再验一次。RagAnswerResult构造器校验列表、必要字段和降级原因等形状，不能当成对正文的重新事实检验。

[流式命中分支](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L337)返回一个complete事件，没有为了“流式接口”再生成delta。同步/流式共享同一个键函数和结果类型，key不包含传输模式。

HIT是缓存层结果，不是模型调用或业务全链成功标志：后续recordAndReturn仍要记录检索日志。它把grounded结果记ANSWERED，不另设此方法内的缓存命中日志状态；缓存计数承担另一层观测。不能把模型请求减少量直接等同HIT数，或把所有日志写入保证归给Redis适配器。

### 3. get：JSON可读取不等于业务仍新鲜

GET拿到null返回空，否则ObjectMapper构造RagAnswerResult；反序列化异常也返回空，不自动删除坏值。同一坏值在过期/覆盖前可能多次触发读取失败。如果后续回源生成合格结果且SET成功，它可覆盖坏值；没有成功回填则不能假设已修好。

GET只读取键，没有expire续期，没有先读来源当前状态再检查缓存sources，也没有校验所有claim是否仍符合当前校验规则。入库可信边界主要由写入调用方建立；RedisRagAnswerCache.put本身没有完整证据过滤。

### 4. put：期限绑定一次写入，可靠性门槛在调用方

put把整个结果序列化成JSON，使用opsForValue().set(key,value,ttl)，一条带期限写入，没有本课代码里的NX条件、按版本比较覆盖或随机TTL。序列化/Redis写入异常被吞掉，方法void也没有通知调用方“缓存成功”。写缓存失败仍可把已算好的答案返回，这保护的是结果交付，不保证下一次能命中。

[cacheAndReturn](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L545)局部只判断grounded且答案非空；“完整且通过证据校验”还依赖其调用位置。[同步](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L247)仅完整证据通过后调用，mixed partial直接返回；[流式终态](../../src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java#L422)仅最终完整grounded分支写，部分结果绕开。因此不能拿partial可能grounded=true推出它也被缓存。

空来源、主动不足、超时/过载/检索异常等不在本路径作为负结果缓存。代价是重复无答案问题仍可能反复检索/生成；这是实际策略，不能套用学习包的“短TTL空值缓存”作为已实现功能。

## 正常链与数据/状态变化（15分钟）

```mermaid
sequenceDiagram
    participant U as 请求
    participant S as RagAnswerService
    participant D as 知识版本Registry
    participant R as Redis
    participant G as 检索与生成校验
    U->>S: question/history
    S->>S: boundHistory
    S->>D: 读当前登记版本集合
    D-->>S: source/version摘要
    S->>S: 拼契约与输入 Hash为key
    S->>R: GET key
    alt 命中且JSON可读取
        R-->>S: 既有结果快照
        S-->>U: 记录日志后返回；流式只complete
    else 空键或被适配器转空的异常
        S->>G: retrieve/预算/Chat/证据校验
        G-->>S: 完整合格结果
        S->>R: SET key JSON TTL
        S-->>U: 返回结果；缓存写失败也可返回
    end
```

图描述storage静态链，不是运行轨迹；没有有效资料/部分/失败分支详见前课，不强制每次未命中都调用模型。

| 纸上时间/动作 | 当前命名空间 | Redis内容 | 下次同输入可能怎样 |
| --- | --- | --- | --- |
| t=0，合格R1 SET，假设TTL=600秒 | A1/B4→K1 | K1=R1，到期t=600 | 可命中K1 |
| t=100，GET K1 | 仍K1 | 不续期，仍t=600 | 命中不会把到期改成700 |
| t=200，B登记变v5 | A1/B5→K2 | K1仍在，K2未有 | 新请求查K2，未命中回源 |
| t=250，完整R2 SET K2 | K2 | K2到期t=850 | 期限从写入起，非请求开始起 |
| t=300，单换Chat默认值 | 字段不变仍K2 | R2保留 | 可以返回先前模型结果 |
| t=400，相同键又有完整结果SET | 仍K2 | 覆盖值，到期t=1000 | TTL由最后一次SET重置 |

这只是顺序推演。真实并发中，A/B都GET空K1，分别检索和生成R_A/R_B；A先SET，B后SET时覆盖它，没有语义质量比较或每键胜者版本。若两者都是完整合格结果，二者均可能交付，不能宣称同题只调用一次或“先到者永远保留”。

资料登记/索引发布与GET也可能交错：请求先取摘要V，随后资料改变，仍可能读取V下缓存；摘要已变而发布未就绪时，实际检索是否见旧代取决于既有发布过滤链。本键方法不锁这段跨存储过程，也不在生成完成后重读摘要再决定回填。版本化能隔离后续读取的已知命名空间，不能把整个RAG链变成线性一致读取。

## 失败推演、理由和实现/验证边界（15分钟）

| 场景 | 当前代码行为 | 能保证什么、不能保证什么 |
| --- | --- | --- |
| 知识摘要读取失败 | 生成unavailable时间片段键，继续查缓存/后续链 | 避开正常旧版本键；不是自动跳过所有Redis写，也不是全局唯一序号 |
| Redis不可达/坏JSON | get返回空，readCache记MISS | 可继续回源；不能靠BYPASS识别全部Redis故障 |
| 缓存写失败 | 吞异常，返回已算结果 | 不因写缓存丢答案；不证明缓存有值或下一次免调用 |
| 同热键过期，大量并发 | 多次未命中可各自检索，生成阶段争许可 | 单实例有限生成并发；没有按键single-flight或全局费用上限 |
| Redis整体不可用 | 广泛回源，部分生成受过载限制 | 回源可用性依赖知识/模型等链；许可不是对摘要SQL和检索全阶段的总限流 |
| 资料正文版本更新 | 全目录摘要变，新键 | 后续读到新摘要的请求不查原命名空间；非原子发布/读取保证 |
| 仅同版本索引重建/发布代改变 | generation不在本键内 | 不能据重建动作断言旧回答自动失效；需对照实际契约字段 |
| 仅Chat默认切换或检索/验证算法变化但未改版本标签 | 键无对应独立字段 | 不能宣称新调用语义自动区分；命中不证明使用新模型/算法 |
| 部分回答虽grounded=true | 现有调用路径跳过cacheAndReturn | 不复用部分答案；每次仍可能重新承担生成成本 |
| 命中后日志失败 | 返回链仍包含日志写入 | Redis适配器容错不等于整个命中请求无故障 |

默认缓存TTL10分钟、Redis客户端超时500ms来自配置及可覆盖环境项，不是当前实例测量；它们与回答生成默认60秒范围不同。生成Semaphore在检索/Prompt之后取得，所以“4并发”不能解释成最多4个请求读数据库或运行检索。同步取消/流式本地取消的边界沿RAG09复用，不据此保证远端停工/停费。

设计取舍有三个层次。全目录版本失效易于实现，却让一篇无关资料更新也影响其他问题的命中；每次读完整目录、排序、拼接和Hash让命中路径仍有成本，实际SELECT还选取正文/sections等字段，不能假设只传几个短版本号。JSON保存完整sources/claims便于恢复来源显示，也增加网络字节和反序列化分配；本课未测JVM分配、Redis空间或P95。

版本键避免对所有旧键做同步删除，但Hash不是内容正确性验证。Redis回源设计保护读流程，却没有统一的“同键一次执行”协议。固定TTL不含随机抖动，启动预热、逻辑过期和分布式锁都只在基础包作为可选方案，不在本课凭空补成既有能力。

技术连接：Java String/UTF-8/MessageDigest与record组成键和值，Spring DI把静态契约与动态摘要supplier组织在一起；Q3/Q4连到并发重建/取消而非自动互斥，Q5连到JSON和正文对象分配，Q7连到MySQL版本查询及其与索引发布的事务边界，Q8连到HIT/MISS/BYPASS与业务日志的证据层次；Redis加速复用，RAG证据链建立写入条件。没有本人实际回答，以上资料不更新docs/10能力证据。

本课只核对四方法及必要配置/Store/Mapper/结果/调用局部。没有运行缓存实验、GET/SET、资料更新、并发样本、模型或性能测试；未宣称真实命中率、延迟节省、费用降低或Provider切换运行结果。普通学习日不新增优化候选、不重复昨天周复盘，下一次集中复盘仍11-04。

## 默认离线动作（自选）

画两个大框“Redis旧命名空间K1/K2”和“知识登记/索引发布”，按t=0/100/200/250的表手推，把TTL写在SET箭头旁边，GET箭头不续期。无需计算真实Hash，把输入相同记为同键、一个字段变化记为另一键即可。

再分别画同键双请求与Chat单独切换：标出摘要查询、缓存GET、检索、生成许可、Chat、最终SET。说明哪一步节省模型调用，哪一步仍有MySQL/检索成本。可继续本人原学习位置，不要求今天完成，也不通过正式会话代做。

## 五个闭卷追问

1. 更新与当前问题无关的B资料，为什么也会换键？旧回答是否立即被删？TTL从什么时候计时，命中是否续期？
2. 键包括哪些字段？仅换Chat Provider、仅改变generation、只换问题空格，各自是否一定换键？
3. 相同问题两个请求都MISS，是否只会调用一次模型？4个生成许可限制了哪一段，没限制什么？
4. 为什么partial可能grounded=true却不缓存？Redis适配器put能否独立证明传入值通过证据校验？
5. Redis读异常、知识摘要失败、缓存写失败各走哪条路径？HIT/MISS/BYPASS能否代表当前技术正确性与全部故障？

<details>
<summary>作答后参考：先闭卷解释，再展开</summary>

1. 摘要包含全部当前source/version，不按单回答依赖裁剪；B变导致新键。旧键未扫描删除，仍等TTL。TTL从成功SET起，普通GET不续期，后续SET同键会覆盖并重置期限。
2. Prompt、两预算、索引契约字符串、知识摘要、原问题和有界历史。Chat契约/generation无独立字段，单改它们不能从本键函数推出失效；原问题空格参与Hash，正常可形成新键。Hash不补充缺失契约。
3. 没有按键合并，两者可分别检索和生成，后SET覆盖先SET。许可约束本实例生成阶段，不限整个目录查询/检索流程，不保证同题一次或跨实例全局上限。
4. partial在现有调用链直接返回，只有完整通过终态门槛的结果进入cacheAndReturn。该helper只查grounded/非空，适配器put只序列化SET，不能把局部字段检查等同完整证据验证。
5. Redis get吞异常转空，实际记MISS；摘要失败换unavailable时间片段键但仍可GET/PUT；写失败保留已算结果。HIT只证明读到可构造结果，不重新验真，之后仍有日志链；计数不证明语义、本人能力或全部故障分型。昨天观测候选已记录，本课不自动开发。

</details>

## 下一课

下一正文[导航第24项｜模型建议为何不是工具授权](24-模型工具参数请求作用域与改期确认.md)（90分钟）：InterviewReviewAssistantService.respond、InterviewReviewTools.scheduleReviewTask、InterviewAssistantRequestContext.requireSessionScope/requireScheduleConfirmation，解释工具参数、请求作用域、结构化确认、重试与副作用，复用已读局部并补完整业务链。默认离线，不调用真实工具或改期。固定入口：[学习导航](00-学习导航.md)。
