# 导航第25项｜Provider切换为何影响索引

> 2026-10-31，建议90分钟。25为全项目导航位置，不表示本人已学完前24项。源码基线 `0e02a9c93394541b73a093231708b220629a2384`。只静态读代码、纸上画图，不创建/切换Provider、测试连接、查询或写业务库，不调用Chat/Embedding。示例A/B/C与版本号均为符号，不代表本地已有这些配置。

目标：能说明Chat/Embedding为什么分别选默认Provider，配置保存如何到达实际调用，Java读写锁、数据库version与索引契约各保护什么，以及为什么“切换接口成功”不等于新模型可用、向量语义相同或整个业务流程只用一个Provider。

## 起步顺序与前置（90分钟）

先读业务例子，再按下表走。前置只需Java接口委派、方法异常、MySQL条件UPDATE；向量原理复用[RAG03](RAG-03-Chunk到向量相似度与版本过滤.md)，流式固定模型与取消复用[RAG09](RAG-09-流式同步终态截止与取消.md)，缓存复用[第23项](23-回答缓存版本键TTL与故障旁路.md)。无需先读全部配置或重做索引实验。

| 顺序 | 用时 | 要完成的理解 |
| --- | --- | --- |
| 业务与原理 | 15分钟 | Chat生成文字，Embedding建立坐标；同维度不等于同空间 |
| 四方法 | 25分钟 | updateDefaults→exclusiveMutation；Chat/Embedding路由的输入输出 |
| 正常调用与状态 | 15分钟 | version SQL→reload→snapshot→惰性客户端；不是重建Spring容器 |
| 锁、失败与代价 | 20分钟 | 同步/流式锁时长、任务计数范围、写后加载失败/同名模型风险 |
| 离线画图与闭卷 | 15分钟 | 手推三类版本、两个请求与一次失败，不操作真实实例 |

## 业务例子：只换回答模型，为什么还要看Embedding配置

假设默认表是Chat=A、Embedding=A、defaults.version=7。A能提供两种能力；B只提供另一个Chat模型；C提供Embedding。当前知识索引契约为模型名M、维度d，旧文档向量由该契约构建。

想把回答模型换成B，纸上提交的是“chat=B、embedding=A、version=7”。请求同时给出两个默认ID：不是传一个模型字符串就替换整套RAG。已有文档向量不因Chat变化自动重算；生成风格与评分可能改变，缓存和评估口径也要分别考虑。即便只改Chat，本入口仍会校验Embedding是否满足当前索引契约，有指定任务活跃时也会拒绝真正的默认切换。

若进一步选择C，C的模型名/维度须恰好等于M/d。C如果只同维度、模型名不同，本入口拒绝；如果名/维度都相同但端点实现实际不同，配置比较仍可能通过。这里不是在承诺C与A返回相同向量，也没有自动迁移全部旧向量。

## 基础原理：三种版本、两类模型、两种并发约束

### Chat变化与Embedding变化为什么不对称

Chat输入Prompt，输出文本/工具调用等；Embedding把文本映射为长度d的数值向量。Dense相似度比较要求查询与文档在兼容空间。长度相等只保证能按坐标做运算，不证明每个坐标含义相同。

纸上用二维简化：旧文档v=(1,0)，旧查询q=(1,0)，cosine=1；若另一个模型把相同问题编码为q'=(0,1)，cosine=0。两者都是二维也会失去原相似关系。真实模型维度与数值不从这个例子推断；例子只解释“检查维度必要但不充分”。

[KnowledgeIndexVersionMetadata](../../src/main/java/com/javainterview/rag/knowledge/document/KnowledgeIndexVersionMetadata.java#L6)记录embeddingModel、embeddingDimensions、chunkPolicyVersion、parserVersion、indexSchemaVersion；[Bean装配](../../src/main/java/com/javainterview/rag/knowledge/web/MarkdownImportConfiguration.java#L46)默认模型text-embedding-v3、维度1024，且可被配置覆盖。本轮没有查当前运行值。[向量metadata写入](../../src/main/java/com/javainterview/rag/knowledge/vector/QdrantMarkdownChunkIndexer.java#L174)沿同一契约标记模型/维度等；Provider设置接口不会重写这些元数据或重新发布generation。

| 标识 | 例子 | 负责什么 | 不代表什么 |
| --- | --- | --- | --- |
| Provider行version | B.version=3 | 该行条件更新；客户端缓存键B#3 | 默认表版本、模型语义质量 |
| defaults行version | 7→8 | 谁成功改了Chat/Embedding默认指针 | 任意Provider行都加了版本 |
| 索引契约及文档generation | M/d/切分/解析/schema；某次构建代 | 文档向量生成兼容性与发布身份 | 切换默认值会自动迁移旧向量 |

[chatContract](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRuntimeConfig.java#L13)为id/chatModel#providerVersion。单改默认指针不会给目标Provider行加版本；如果目标本来就是B#3，切回B仍得到相同该行契约。更新Provider的地址/密钥等可使行version增长，即使Chat模型名字不变，契约字符串也随之变化。它用于标识配置，不能据此宣称已验证结果质量或所有缓存都使用该字符串。

### DI提供稳定入口，路由在每次调用时选择客户端

[storage装配](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderConfiguration.java#L75)把RoutingChatModel/RoutingEmbeddingModel标为@Primary。依赖ChatModel/EmbeddingModel的Bean通常得到这两个稳定代理对象，再由Registry根据快照默认ID选择具体客户端；不是每次切换都重新创建整个Spring容器，也不是环境变量在每个请求中重新读一遍。

Registry构造时从Store加载；仅Store的Provider列表为空时才以LegacyProviderSeed初始化，已有数据库配置不会因为改了旧环境值就被这里强制覆盖。客户端由[Factory](../../src/main/java/com/javainterview/rag/modelprovider/OpenAiCompatibleModelProviderClientFactory.java#L31)惰性创建，配置OpenAI兼容API、模型选项、密钥/客户端与重试组件。兼容API形状不代表所有端点都有同样的工具、流式或Embedding行为。

### 读写锁与version条件不是一回事

ReentrantReadWriteLock(true)是本Registry实例内的公平读写锁：同步模型调用持读锁，配置mutation持写锁。多个读者可并行，一个写者要等既有读者释放；finally释放避免异常后永久占有。这里lock()没有额外的获取超时，也不是一个跨JVM分布式锁；公平不保证固定等待时长或消灭远端慢请求。

数据库version是另一个约束：[Mapper.updateDefaults](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderMapper.java#L48)用WHERE id=1 AND version=expected，成功后version+1。它能防旧请求覆盖新默认表值，但不会把已发出的网络调用改到新模型，也不会广播其他实例的内存快照。volatile发布完整snapshot引用使本实例读取方看见新快照；ConcurrentHashMap保护客户端缓存操作，均不能取代数据库条件或远端一致性。

## 四个主要方法：输入、输出与职责（25分钟）

| 方法 | 输入→输出 | 责任与关键分支 |
| --- | --- | --- |
| [ModelProviderService.updateDefaults](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderService.java#L158) | 两个Provider ID+expected version → 脱敏overview或异常 | 校验版本/能力/Embedding契约/活跃任务，条件更新默认表 |
| [Registry.exclusiveMutation](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L137) | Supplier动作 → 动作结果或异常 | 写锁内执行并finally释放；它自己不承诺事务或reload |
| [RoutingChatModel.call](../../src/main/java/com/javainterview/rag/modelprovider/RoutingChatModel.java#L17) | Prompt → ChatResponse | 委派Registry.callChat，用当前默认Chat客户端同步调用 |
| [RoutingEmbeddingModel.call](../../src/main/java/com/javainterview/rag/modelprovider/RoutingEmbeddingModel.java#L16) | EmbeddingRequest → EmbeddingResponse | 委派Registry.callEmbedding，用当前默认Embedding客户端调用 |

### updateDefaults：先检查，再真正改变默认指针

请求非null；ID被strip且只能小写字母/数字/连字符，长度≤32；version非负。进入registry.mutate后先读existing，版本不相等直接冲突；读取目标两行并校验启用/能力，再核对目标Embedding模型名和维度与本Service的indexVersion相等。

之后判断两个ID是否真变了。完全相同时返回null，不检查活跃任务、不更新defaults版本；但外层mutate仍执行reload，最后仍返回overview。因此“同值提交”不是函数完全无副作用：仍有读库、解密和清客户端缓存，甚至可在reload阶段失败。版本/能力/契约不对时也不会因为同值而跳过前面校验。

若ID改变，[activeModelTaskCount SQL](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderMapper.java#L54)相加三类：知识文档任务QUEUED/RUNNING、知识题库生成任务QUEUED/PROCESSING、简历审计评估run QUEUED/RUNNING。计数>0拒绝；不是全系统模型调用数，也不只统计“会用到要改的那个Provider”的任务。

计数为0才把两ID写入默认表，使用原expectedVersion做条件UPDATE。Service先比较是便于提前报错，SQL条件是保存时的仲裁，两次检查不重复等价。失败抛ModelProviderConflictException；[Controller](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderController.java#L74)转交请求，并把该类冲突映射为409，本课不发送HTTP。

### exclusiveMutation：reload来自mutate，数据库事务不会由Java锁产生

实际链是updateDefaults→[Registry.mutate](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L129)→exclusiveMutation，mutation.get先执行Service lambda中的数据库工作，成功后reloadUnlocked。exclusiveMutation自己只包装锁和Supplier；不能看方法名就推断它会刷新、回滚SQL或让旧客户端终止。

[reloadUnlocked](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L162)读取全部启用Provider、解密API Key，读取defaults并确认两种默认能力，再一次替换volatile snapshot，清空chatModels/embeddingModels。构造或解密出错发生在snapshot赋值前，旧快照可能继续保留；已完成的SQL并不因此自动撤销。[Store.updateDefaults](../../src/main/java/com/javainterview/rag/modelprovider/MySqlModelProviderStore.java#L62)直接调用Mapper，这条切换链没有包住“UPDATE+reload”的统一数据库事务。

Store确实持有TransactionTemplate，但[initialize](../../src/main/java/com/javainterview/rag/modelprovider/MySqlModelProviderStore.java#L37)才在此文件中用它包装初始化；有这个字段不等于每个方法都自动事务化。下课再沿真实事务与代理讲，这里先守住锁与事务的区别。

### 两个路由：同步锁覆盖调用，流式只固定选择

[callChat](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L79)读锁内选默认ID、取/建客户端，再执行invocation直到同步返回/抛错；[callEmbedding](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L111)相同。客户端缓存键为Provider id#version，computeIfAbsent惰性创建。RoutingEmbeddingModel另有embed(Document)/dimensions直接委派；只读其中call不能推出所有Java默认重载都被路由同一种批量策略替换，批量内容边界沿RAG03既有事实。

Chat流式走[Registry.streamChat](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L97)：Flux.defer让选择发生在订阅时，短暂持读锁取得selectedModel，解锁后才调用其stream。锁不横跨整个Flux生命周期，避免线程切换后由另一线程错误解锁；同一订阅继续用选定实例，即使默认指针后来改变也不半途替换。新的订阅会重新选择，不宣称所有订阅共用第一次构造Flux时的Provider。

这是两条不同保证：同步调用期间写锁等待；旧流还在出字时切换可能已完成，新流选新Provider，旧流继续旧实例。不能把“存在流式请求”自动算进三表活跃任务，也不能把旧流仍有引用理解为clear()已取消它。路由没有在失败时自动换到另一个Provider的分支。

## 正常调用与状态变化（15分钟）

```mermaid
sequenceDiagram
    participant C as 配置请求
    participant S as Provider Service
    participant R as 本实例Registry
    participant D as MySQL Store/Mapper
    participant U as 后续业务调用
    C->>S: Chat=B, Embedding=A, expectedVersion=7
    S->>R: mutate（写锁）
    R->>D: 读取版本/目标能力/三表活跃任务
    D-->>R: 满足契约且计数0
    R->>D: 条件UPDATE默认指针，version 7→8
    R->>D: reload读取Provider和defaults
    R->>R: 解密/校验→发布snapshot→清客户端缓存
    R-->>S: 释放写锁
    S->>D: overview重新读配置
    S-->>C: 脱敏配置视图
    U->>R: RoutingChatModel.call（读锁）
    R->>R: 惰性取/建B客户端
    R-->>U: 实际Chat响应或失败
```

图中“满足契约”是静态配置比较，未执行连通测试；最后远端调用是业务链的说明，不是本轮操作。

| 对象/状态 | 切换前 | 成功路径后 | 不会自动变化 |
| --- | --- | --- | --- |
| defaults行 | A/A，version7 | B/A，version8 | B自身Provider行version |
| 本Registry snapshot | 旧配置 | 新默认值与启用Provider运行配置 | 其他JVM快照 |
| 客户端Map | 可能有A实例 | 两个Map均clear，后续惰性创建 | 已持有引用的旧流实例 |
| 向量与索引契约Bean | M/d及旧向量/generation | 保持原契约、原向量 | 无自动向量迁移或新代发布 |
| answer Redis缓存 | 已有回答 | 此切换链未显式清缓存 | 不能认定Chat变化必定cache miss |

最后一项复用第23项：RAG回答键没有独立当前Chat契约字段。不同组件是否记录currentChatContract与缓存是否隔离是两个问题；本课不重复缓存实验，不因Provider变了就默认旧回答全失效。

## 失败与并发：锁住一段不等于冻结整个项目（20分钟）

| 场景 | 现有代码可定位的行为 | 不能据此承诺 |
| --- | --- | --- |
| expectedVersion过期 | Service前置或SQL条件冲突 | 静默覆盖别人已保存的默认值 |
| Embedding维度相同但模型名不同 | 契约比较拒绝 | 任意同维模型可复用索引 |
| 名与维度相同、端点语义不同 | 配置门槛可通过 | 向量语义兼容或检索质量不下降 |
| 某三表任务活跃 | 真切换默认值被拒绝 | 所有HTTP/流式/评估调用都已排空 |
| 同步调用很慢 | 本实例写锁等读锁释放 | 配置切换一定在固定秒数内返回 |
| SQL成功但reload解密/校验失败 | 可出现DB新值、本实例旧snapshot、接口异常 | 请求失败必定未保存/自动回滚 |
| 新端点不可达 | 保存路径不自动test；后续真实调用可失败 | overview成功证明远端可用 |
| 其他实例仍有旧snapshot | 这里只有本Registry reload | SQL成功已广播全部实例 |

### 三表计数是检查时刻，不是新的全局任务栅栏

[知识任务submit](../../src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskService.java#L52)先create再schedule，没有取得这个Registry写锁。可纸上安排：切换线程读active=0→另一个线程新建QUEUED任务→切换继续保存并reload。单次COUNT和本地写锁没有把“提交新任务”纳入同一临界区。这不否定计数能挡已观察到的任务，而是限制其可宣称范围。

多次模型调用组成的业务也没有因此成为一个Provider快照：单次调用读锁结束后，下一次调用前可能发生切换；流式旧实例与新请求更可并存。不要推导“同一份RAG问答从检索到生成”或“一整次工具循环”始终绑定某个Provider，仅这四方法没有提供这种业务级契约。

### SQL版本与本地锁各自覆盖的失败点

A/B配置请求都提交version7。本实例写锁串行化两次mutation；A成功把版本改为8，B再读就冲突。如果来自不同JVM，本地锁不互斥，但最终条件UPDATE仍可拒绝迟到的旧版本写。它不保护目标Provider行从检查到使用期间永不被另一个实例修改，也不是事务性网络配置发布。

成功写库后若新密文无法用本实例主密钥解开，reload会失败。本例讨论状态，不去制造坏密钥：后续应先核实数据库默认版本、本实例加载情况和错误位置，再决定恢复；不能因前端收到失败就无条件重复切换。overview是在锁外重新读Store，也不等价于检查了所有客户端实例或网络连通。

### 不同的“保存、测试、采用”

保存只做配置/并发/任务规则；testChat使用固定无用户数据Prompt检查MODEL_OK结构，testEmbedding用固定文本检查实际维度。测试入口能产生外部模型调用，默认离线不运行。即使测试通过，也不证明检索空间等价、Tool Calling稳定、真实业务质量或费用满足目标；采用质量应沿RAG10固定契约/样本边界判断，不重复旧付费追分。

## 密钥与工程取舍：加密存储仍需要运行时明文

[ProviderApiKeyCipher.encrypt/decrypt](../../src/main/java/com/javainterview/rag/modelprovider/ProviderApiKeyCipher.java#L24)用AES/GCM/NoPadding、随机12字节nonce、128 bit tag，nonce和密文Base64后保存；Base64只是编码，安全性不来自Base64。主密钥由配置注入，Base64解成32字节时直接使用，否则SHA-256派生成256 bit；Hash派生不增加弱口令本身的熵。这里不检查真实密钥，也不打印配置值。

reload需解密得到RuntimeConfig.apiKey，创建客户端需使用它，所以“库中密文”不等于“JVM里没有明文”或“日志/堆转储必定不会泄露”。[overview投影](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderService.java#L236)不给API Key；配置已存在/视图标记不等于网络验证通过。更新Provider时API Key留空会保留旧nonce/ciphertext，并按Provider.version条件保存；默认Provider不能禁用/移除对应能力，默认Embedding也不能更新成另一索引模型名/维度，当前默认Provider不能直接删除。这些支持分支只在本课关联范围核对，不扩展成密钥轮换平台。

设计选择是稳定DI入口+动态快照，避免重建所有业务Bean；本地读写锁保护关键调用与加载顺序；SQL版本防旧配置覆盖；Embedding严格配置门槛避免明显不兼容；客户端惰性加载把创建放到真正使用时。代价是写锁可等慢同步网络，整份reload清两类缓存，同值请求也加载，流式与多次调用不能自动形成全局切换边界，数据库与内存加载也不是同一原子事务。

技术连接：Java Function/Supplier把“调用/变更动作”交给锁包装，volatile/不可变snapshot与ConcurrentHashMap分别处理可见性与客户端共享；Spring @Primary决定路由入口，不等于事务代理。Q3/Q4连接等待/取消/恢复及每次调用边界；Q5连接旧流仍持客户端与内存密钥生命周期；Q7连接version条件SQL/提交与reload的分界；Q8连接配置视图、固定test、真实业务指标三层证据。Redis缓存与RAG索引各有独立契约，不能靠换默认指针替代它们的失效或迁移。

本轮静态核对四入口及直接Store/Mapper、装配/Factory/密钥、索引metadata和任务submit局部；未执行密钥算法样本、SQL、服务、HTTP、Provider测试、模型或并发实验，不证明当前部署已切换或任何第二Provider已验收。以上失败边界用于解释实现，不是新运行故障，不自动进入优化开发；集中复盘仍2026-11-04。

## 默认离线动作

先画三个盒子：数据库defaults/Provider行、本Registry snapshot与客户端Map、旧向量契约。把A/A/v7→B/A/v8的箭头只连前两个盒子，旧向量盒子不画迁移。标注目标Provider自己的version没加1，重新读chatContract如何取值。

再画两张时序：同步调用持读锁直到返回，切换在旁等待；流式订阅只在选择时读锁，解锁后旧流继续，切换后新订阅选B。最后在UPDATE成功和snapshot赋值之间放一个“解密失败”，分别填写DB、本实例、其他实例、HTTP可能是什么状态。所有数据写纸上，不操作真实配置。

## 五个闭卷追问

1. 为什么同维度不保证Embedding兼容？当前默认切换具体检查哪些索引字段，是否会迁移向量或发布generation？
2. defaults.version、Provider.version、索引契约/构建代各指什么？只改默认ID时，目标Provider行版本和客户端缓存如何变化？
3. updateDefaults的顺序是什么？同值提交会不会检查active任务、是否更新默认版本、是否reload？exclusiveMutation与mutate有何区别？
4. 同步调用、流式订阅各持读锁到什么时候？三表active计数能否证明没有任何模型调用、任务新提交或其他实例旧配置？
5. UPDATE成功后reload失败，为什么接口异常不能证明未保存？配置视图、固定test与真实业务验收各能证明什么，库中密文是否说明内存无明文？

<details>
<summary>作答后参考：先闭卷解释，再展开</summary>

1. 向量维度只定义长度，不保证坐标语义。入口比较目标Embedding模型名/维度与indexVersion相等；契约Bean还包含切分/解析/schema。切换默认指针不修改这些Bean/旧向量或自动发布新代，端点同名同维也未证明语义相同。
2. Provider行版本对应其配置更新与id#version客户端键；默认表版本仲裁两个默认指针；索引契约和generation管理向量生成/发布。只换默认不加目标行版本，但mutate reload清两类Map，后续惰性建客户端；已有旧流引用可继续存在。
3. 参数→写锁→existing/version→目标能力→Embedding契约→是否变化→若真变则三表active→条件SQL→reload→解锁→overview。同值不查active/不加defaults版本，但仍reload。exclusive只执行写锁动作，mutate另在动作成功后加载。
4. 同步Chat/Embedding锁覆盖invocation；流式在订阅选择实例时短锁，释放后继续该模型流。active只数三表指定状态，不是全局活动请求，任务新提交未纳入此锁；本地锁/快照也不广播其他JVM，更不把整场多调用业务固定到一个Provider。
5. SQL与reload未统一事务，解密/校验失败可留下DB新指针与旧本地snapshot。overview是数据库投影，test检查固定样本的结构/维度，真实业务与质量另证；本轮都未执行。客户端需要API Key明文，AES-GCM保护库中表示不代表JVM无明文。

</details>

## 下一课

下一正文[导航第26项｜Spring事务在哪生效](26-Spring事务模板代理与跨存储边界.md)（90分钟）：以MySqlModelProviderStore.initialize、Registry.mutate、MySqlResumeCenterStore.saveVersion/switchCurrent四入口，核对显式TransactionTemplate、Bean/代理边界、异常与数据库/文件/异步分界；下一轮定向补读事务体与必要Mapper/配置，不凭类名推断@Transactional。默认离线，不写库或做本人现场实验。固定入口：[学习导航](00-学习导航.md)。
