# RAG04：Sparse 倒排索引与 BM25 如何寻找证据

> 2026-10-18，建议80分钟。对应导航第12项，接续[RAG03：向量与版本过滤](RAG-03-Chunk到向量相似度与版本过滤.md)。本课基于当前项目源码独立编写，不引用其他项目或搬运外部课程。课程交付不代表本人已经掌握；默认离线阅读，不需要启动服务、导入文档或调用模型。

## 先打开哪里，怎样学完这一课

先确认两个前置概念：Chunk是带正文、标题、顺序的资料片段；generation表示一次索引构建，发布指针决定哪一代可被查询。忘记时只回看[RAG02的Chunk解释](RAG-02-Token与结构切分如何影响召回与证据.md)和RAG03的版本表，不必重读整套教材。

按以下顺序推进，今天也可以只完成前两步：

1. 0–15分钟：读下面的业务例子和倒排图，在纸上给三个Chunk建立词项到块编号的映射。
2. 15–30分钟：理解Analyzer、TF/IDF、长度归一化与字段权重，手算简化的词频饱和项。
3. 30–55分钟：按`toLuceneDocument → buildGeneration → search → publishedQuery`读四个方法，在源码旁标出“写什么、何时可见、如何评分”。方法表给出真实路径。
4. 55–70分钟：推演未发布新代、OR弱匹配和查询语法错误，画一条完整查询链。
5. 70–80分钟：闭卷回答文末五问，再展开参考。无需向平台提交，不强加当天作业。

本课只要求能读懂Java对象、列表、Map与异常。Spring的Bean在这里负责把Directory、版本元数据、StateStore和deadline装配给索引/服务；倒排与BM25本身不由Spring实现。

## 业务例子：同样在问超时，为何需要另一条检索路

假设知识库有三个教学Chunk，编号只用于本文：

| Chunk | 标题与正文摘要 | 能解决什么问题 |
| --- | --- | --- |
| A | 标题“任务取消”；正文含`FutureTask`、`cancel`、`interrupt`与协作中断 | 解释本项目取消机制 |
| B | 标题“线程池”；正文含`ThreadPoolExecutor`、队列、拒绝 | 解释提交与满载 |
| C | 标题“网络请求”；正文讲连接超时和读取超时 | 解释HTTP等待 |

用户问“FutureTask cancel 后为什么还可能继续执行”。Dense可以用语义表示寻找相关段落；Sparse可利用明确出现的技术词定位A。但用户若改问“我已经取消，为什么后台还在跑”，与正文使用的词不同，Sparse可能失去部分优势。反过来，Dense返回泛泛的“请求超时”段落，也不保证包含`FutureTask`的实际条件。

因此两路提供不同候选信号。Sparse不等于“只要字相同就能回答”，Dense也不等于“能自动理解全部条件”。本课只解释Sparse如何取得、排序和筛选候选；两路如何融合留给下一课。

## 从正排到倒排：为什么不用逐个扫描正文

正排是“Chunk A有哪些词”；倒排是“词项futuretask出现在哪些Chunk”。Analyzer先把文本变成用于索引的词项，Lucene再维护词项对应的文档编号、出现频次和位置等索引信息。逻辑示意如下，省略字段和频次：

```text
futuretask        → [A]
cancel            → [A]
threadpoolexecutor → [B]
超时相关词项       → [C，以及被Analyzer分出对应词项的其他块]
```

查询先找词项的候选集合，再计算分数，不必把每一块正文都交给大模型。这条本地Sparse路径不需要Embedding或Chat调用，但仍有分词、磁盘/内存索引、状态读取和CPU开销。“Sparse”表示特征空间很大而每个块只有少量非零词项；本项目使用Lucene倒排实现，没有把每个块显式存成一个与Dense同维度的float数组。

Java中的`Document`在这里是Lucene的多字段文档，不是RAG03的Spring AI `Document`。同名类型承担不同存储适配职责，不能把metadata、payload与Lucene字段当作完全相同的数据结构。

## Analyzer：索引和查询必须使用能对应的词项

本项目构造器明确创建`new StandardAnalyzer()`，writer与查询parser复用这个Analyzer；没有按字段另配KeywordAnalyzer或专门的中文词典分词器。Analyzer决定词边界、大小写等规范化，而BM25只对分析之后的词项计算相关性。若词项不对应，调高分数字段权重也补不出该词的命中。

因此阅读源码时要区分三件事：原始字符串中有没有某个方法名；正则是否提取了它；Analyzer最终为它生成了什么词项。驼峰、下划线、点号、混合中英文的行为由实际Analyzer规则决定，不能根据字段名猜测。StandardAnalyzer也不等于面向中文业务含义的词典切词；不保证把“全文索引”等短语作为一个完整业务词，更不会自动理解同义词。

本轮没有运行分词样本，本文不列伪造的实际token输出，也不承诺某个带点全限定名能进行字节级精确匹配。理解原理时可手工指定教学词项；诊断真实失败时再有边界地观测实际token。此边界不构成本轮开发任务。

## BM25：稀有词、重复次数和长度怎样影响排序

若一个词出现在所有资料中，它区分候选的作用较弱；若`FutureTask`只出现在少数相关资料中，它往往更能帮助定位。这是逆文档频率IDF的作用。一个Chunk内出现查询词更多次，通常更相关，这是词频TF的作用，但重复100次不能意味着相关性是出现1次的100倍，所以需要饱和。

文档长度也会影响公平性：长块自然更容易出现更多词。BM25用块长度与字段平均长度的关系调整词频贡献，减少长块仅凭篇幅获利。这里Lucene的一个“文档”主要对应一个Chunk，字段统计按索引中的相应字段计算，不是按整份原始PDF长度计算。

下面是用于理解的常见BM25形式，并非本项目线上得分的复算工具：

```text
单词贡献 ≈ IDF(t) × tf×(k1+1) / [tf + k1×(1-b+b×dl/avgdl)]
多词查询的分数由各匹配项贡献组合，再受字段权重和查询结构影响。
```

`k1`控制词频饱和，`b`控制长度归一化程度，`dl`是当前字段长度，`avgdl`是该字段平均长度。只为手算设`k1=1、b=0.5、dl=avgdl`，忽略IDF与权重，则tf=1的贡献为1，tf=3的贡献为1.5；若tf=1但`dl=3×avgdl`，贡献降为2/3。参数是教学设定，不是仓库配置值。

源码writer与searcher都使用无参`new BM25Similarity()`，本类没有显式调k1/b。本轮未展开Lucene默认值实现，不能把教学参数写成实际运行参数。实际排名还受词项、字段统计、字段boost和多词查询结构影响，不能仅凭“标题权重2”推断标题命中一定排第一。

BM25分数不是0–1的答案正确概率；不能套用Dense的相似度阈值，也不能直接把两个不同量纲的分数相加。下一课用排名融合解释这一点。切分策略改变字段长度、词频和块数量，既可能改变Dense表示，也会改变Sparse统计，因而RAG02与本课是同一条因果链。

## 四个主要源码方法

静态核对基线：`ffde1f7ef7230f6fb8412e4e609aaffd1124f7ea`。从上轮到本轮HEAD没有新增提交；本课文件无暂存或未暂存改动。配置、证据策略和直接辅助方法只为解释主链，不另开一套阅读任务。

| 方法与真实入口 | 输入 → 输出/作用 | 对象职责 |
| --- | --- | --- |
| [toLuceneDocument](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/LuceneMarkdownChunkIndex.java:335) | MarkdownDocument、Chunk、可空build → Lucene Document | 把正文、结构、身份与契约转换成不同类型的字段 |
| [buildGeneration](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/LuceneMarkdownChunkIndex.java:121) | 文档、Chunk列表、build → void，写入并commit或抛异常 | 构建带generation的新代，不负责切换业务发布指针 |
| [search](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/LuceneMarkdownChunkIndex.java:224) | query、topK → 不可修改的结果列表 | 参数/语法检查、评分查询、读取stored字段并映射DTO |
| [publishedQuery](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/LuceneMarkdownChunkIndex.java:423) | 内容Query → 带业务可见性约束的Query | 由StateStore发布记录组装source/version/generation条件 |

### 1. toLuceneDocument：索引与回显是两个开关

| 字段组 | 实际字段/类型 | 查询与回显意义 |
| --- | --- | --- |
| 内容检索 | content为TextField且Store.YES | 被Analyzer处理并参与文本查询；保留原正文供结果返回 |
| 标题检索/回显 | heading_text为TextField且不存原文；heading_path为StoredField | 标题路径连接后参与查询；另以分隔符保留层级供回显 |
| 代码检索 | code为TextField且不存原文 | 仅CODE块放正文，其他块为空；content仍有同一正文 |
| 标识符检索 | java_identifier为TextField且不存原文 | 正则从标题+正文提取拉丁标识符样式，再交Analyzer；不是AST解析或精确键 |
| 精确身份 | id/source/document_version/index_generation为StringField，generation仅build非空时存在 | 不经文本分词，用Term约束身份；id包含source/version/generation/order组合 |
| 结构回显 | section_order/heading_level/heading_path/page_number/block_type等stored字段 | 还原来源位置；仅存储不表示能直接按该字段做全文匹配 |
| 数值与契约 | chunk_order为存储的IntField；embedding_dimensions为IntField；模型、parser、chunk policy、schema用StringField | 供数值定位或契约核对；Sparse保存Embedding信息是共享索引契约，不表示自己调用Embedding |

`TextField`负责分析索引；`StringField`把整值作为词项；`StoredField`负责取回原值。是否indexed与是否stored必须分别判断：能搜到的字段可能不能原样取回，能回显的字段也未必可用于全文查询。

字段boost在类顶部写死为`content=1.0、heading_text=2.0、code=2.5、java_identifier=3.0`。一个CODE块的标识符可能在多个字段出现并贡献分数；这只是检索倾向，不保证某字段命中后绝对优先，也不提供方法存在性或可调用性验证。

### 2. buildGeneration：commit不等于业务发布

方法用`synchronized`保护这个索引对象的写入；逐Chunk按确定性id执行`writer.updateDocument`，然后`writer.commit()`。同一个source/version/generation/order会被更新，不同generation可以并存。同一正文重建时不必先删除已发布旧代。

commit完成表示Lucene层的写入提交，不表示外层任务成功、Dense/Sparse一致或MySQL发布指针切换。`verifyGeneration`的直接支持路径按source/version/generation计数与预期Chunk数比较；它不验证语义质量。外层构建、两路核对、条件发布、清理沿用此前导入课事实，不在本轮重读全部恢复流程。

IOException包装成“写入BM25临时代际失败”。本方法没有逐Chunk中断检查，也没有自行回滚全部已写文档，不能把“外层超时”理解成所有写入已停止。synchronized只串行化同一对象上的方法，不是跨MySQL/Qdrant的锁或分布式事务。

### 3. search：OR多字段候选与结果映射

空问题抛参数错误；topK只能1–20。方法通过`DirectoryReader.open(writer)`打开近实时reader，创建IndexSearcher，设置BM25；MultiFieldQueryParser在四个检索字段上应用前述boost，默认操作符为OR。因此输入多个词时，候选不必包含全部词；更不表示满足问题中的所有业务条件。

查询字符串直接交给`parser.parse(query)`，这里没有先进行全文转义。引号、冒号、括号等可能影响Lucene查询语法；解析异常包装成“检索问题包含无法解析的关键词”。需要区分“合法查询没有结果”与“语法失败”，也不能把任意用户字符串都当成必然按普通文本搜索。

组装发布过滤后，直接取topK个Lucene命中，再从stored字段恢复content/source/version/order/headingPath/score/page/blockType。与RAG03的Dense四倍候选及返回复核不同，此处不做那种二次过滤；不能把Dense策略照搬到Sparse源码描述中。缺必需元数据或数字元数据会失败，不是保证逐条跳过脏结果。

搜索方法也为`synchronized`，与构建/计数等共享同一对象监视器；源码能推出同对象上这些调用会串行竞争，不能据此给出实际吞吐或P95结论。近实时reader可看writer当前可见数据，因此不能用“还没commit”充当业务隔离策略；发布过滤承担业务可见性。

### 4. publishedQuery：FILTER限制身份，不替代相关性

注入StateStore时，取`findPublished()`；为空返回MatchNoDocsQuery。每条发布记录形成source+document_version的AND分支，普通代际再要求generation精确相等；legacy用MUST_NOT通配generation字段存在的方式排除带generation文档。各发布分支以SHOULD连接成可见集合，最终与内容Query组合：内容MUST，发布集合FILTER。

FILTER决定哪些块允许命中，不给发布身份增加相关性分。构造器允许StateStore为null，此时返回内容Query、不加发布约束；实际[Spring配置](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/web/MarkdownSparseSearchConfiguration.java:40)注入StateStore，不能拿简化构造器行为替代应用Bean。

这里按发布记录检查身份，并未在此逐项比较五项生成契约。Lucene查询快照与StateStore读取也不是跨存储原子快照；不能承诺响应时最新一代或跨库强一致。

## 正常链、证据门槛与数据状态

```mermaid
flowchart TD
    A[Chunk与build] --> B[toLuceneDocument: 字段与身份]
    B --> C[buildGeneration: updateDocument与commit]
    C --> D[外层两路核对后条件发布]
    Q[用户query] --> S[MarkdownSparseSearchService: deadline包装]
    S --> P[Lucene search: 分析与多字段OR查询]
    D --> F[publishedQuery: 发布集合FILTER]
    P --> F
    F --> T[BM25取topK并还原DTO]
    T --> E[SparseQueryEvidencePolicy: 最小证据判断]
    E --> R[返回全部候选或空列表]
```

[MarkdownSparseSearchService.search](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownSparseSearchService.java:23)是应用入口支持代码：在可选deadline中执行index.search，再由[SparseQueryEvidencePolicy](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/SparseQueryEvidencePolicy.java:19)判断是否保留结果。它不按固定BM25分数阈值拒答。

策略提取查询里的技术锚点，转小写、去重，只保留长度至少2的匹配；若存在锚点，要求候选标题+正文的集合覆盖至少`ceil(锚点数/2)`。例如查询有futuretask、cancel、interrupt三个锚点，至少覆盖两个；覆盖可以来自不同候选，不要求同一块同时包含。通过时返回整个候选列表，不逐块裁掉弱证据。

没有技术锚点时，仅对“定时任务、全文索引、停顿时间”三个已列入的中文短语做特定检查；查询包含而候选集合不包含相同短语则拒绝，否则非空候选可通过。这不是一般中文语义判定器，也不证明每条候选支持最终结论。包含技术锚点时走前一分支，不再执行该中文短语分支。更完整的可靠拒答留到导航第14项。

| 时点/状态 | 索引与状态变化 | 用户可见性 |
| --- | --- | --- |
| g1已发布 | Lucene有g1，StateStore发布指针为g1 | 只查匹配g1的块 |
| g2构建中 | g2块陆续写入；发布仍为g1 | reader即使看见g2，发布FILTER也排除它 |
| g2构建提交 | Lucene commit返回，外层仍待核对/发布 | 不因commit自行放行g2 |
| 条件发布g2 | 指针切换，旧代可能尚在 | 后续查询按读到的发布集合筛选 |
| 查询完成 | 构造DTO并做最小证据判断 | 不改任务/会话状态，不生成答案、不新增索引 |

storage配置用FSDirectory，路径默认`.tmp/sparse-index`、可被配置覆盖；非storage用ByteBuffersDirectory。前者提供文件索引，后者是内存目录，不等于两者都具有相同重启持久性。本轮只读装配与默认值，未检查实际进程profile或磁盘索引内容。

## 三个失败推演：先判定发生在哪一层

1. g2写了一部分就失败。`buildGeneration`不提供整批跨库回滚；不能以“writer里看到了新块”证明发布成功。先看旧发布指针与旧代是否保留、新代是否被过滤、外层核对/清理结果。本文推演不宣布本次真实发生故障，也不新增恢复候选。
2. 用户问三个技术锚点，OR查询返回了只含一个锚点的高分块。Lucene命中不等于服务最终返回；集合覆盖门槛可能把全部候选置空。反之，两个不同块合起来覆盖足够锚点，也不证明同一证据链成立。先检查四字段词项和内容，再看候选集合与策略分支，最后才进入生成排查。
3. 用户输入未闭合引号，或正文用中文描述而查询只有某个API名。前者可能是解析异常，后者可能合法但无对应词项；发布集合为空还会直接MatchNoDocs。它们都可能被前端理解为“没搜到”，却需要完全不同的解释。不能统一归因于Embedding或资料没入库。

对中文弱匹配，不先下调阈值：此服务并没有通用BM25阈值开关。先区分Analyzer词项、OR命中范围、字段加权、发布范围、最小证据门槛与最终回答校验，避免改错层。

## 设计理由、代价与验证边界

| 选择 | 解决的问题 | 代价与限制 |
| --- | --- | --- |
| Lucene本地倒排 | 技术词与显式文本检索，不依赖Embedding调用 | 需要维护索引；同义表达和中文业务词仍有边界 |
| 标题/代码/标识符字段加权 | 给技术资料的结构和显式符号更多检索信号 | 多字段重复贡献、局部统计影响排名；不保证精确匹配 |
| OR召回+集合证据门槛 | 保留部分词命中机会，拦截部分近域噪声 | 覆盖不等于蕴含；通过后整批返回，不逐块验证 |
| generation与发布FILTER | 构建时保留旧代、隔离新代半成品 | 额外空间与发布/清理协调成本，不是跨库存储事务 |
| 同对象synchronized+每次reader | 简化writer访问与读取生命周期 | 调用竞争与reader开销；实际性能需单独测量 |

本课只有当前源码、配置和文档静态核对，没有运行Analyzer/BM25样本、测试、服务、业务SQL、索引导入、模型调用或评估；费用为零。教学候选、公式和失败场景都不是运行记录；历史验收不在本轮复跑。未修改Java、前端、索引参数或既有证据策略，未处理JRAG-008。

本课为Q3的技术方案/检索取舍、Q4的证据链提供解释；generation与串行访问为Q5留下并发边界，发布指针为Q7的条件更新留下接口，异常与空结果区分为Q8留下观测口径。这里不宣称这些题已掌握，也不把本课当它们的完整专课。

## 默认离线动作

先选三个自写Chunk，手工声明教学Analyzer输出的词项，画“词项→Chunk”的倒排表。不要把手工词项标为StandardAnalyzer实测。分别设计一个含明确API名的问题和一个同义中文问题，说出Sparse可能帮助和可能遗漏的原因。

再画一个Lucene Document，把content、heading_text、heading_path、java_identifier、source、generation放入indexed/stored两列；指出哪些用于评分、哪些用于身份、哪些只用于回显。随后画g1/g2状态表，用笔模拟“已写入、已commit、已发布”三个时刻。

最后设查询有3个技术锚点，准备两个候选各覆盖一个不同锚点，另加一个没有锚点的候选；按策略判断整批是否返回，再说明为什么这仍不能证明第三块支持答案。保留自己的图即可，愿意反馈时再据此诊断，不要求提交正式会话。

## 五个闭卷追问

1. 倒排索引与Embedding向量分别存什么信号？为什么换一个同义问法可能改变Sparse结果？
2. `java_identifier`权重3.0，能否保证`com.example.Task.run`精确命中且永远排第一？indexed与stored有什么区别？
3. 为什么重复查询词10次不应得到10倍分数？长Chunk和短Chunk如何受影响？BM25能否直接与Dense分数相加？
4. g2已经commit，为什么还可能只能查到g1？legacy与普通generation在发布过滤中有什么区别？
5. Lucene返回了3个候选，Sparse服务为什么可能返回空列表？即使门槛通过，能否证明每块都支撑答案？

<details>
<summary>作答后参考：先讲自己的因果链，再核对这些边界</summary>

1. 倒排由分析后的词项指向含词的Chunk，词频/长度等支持排序；向量表示语义空间中的位置。同义文字若没有对应词项，Sparse不会自动补齐同义映射；Dense也不保证语义候选包含实际答案条件。
2. 字段仍是TextField并走StandardAnalyzer；正则提取不是Keyword精确索引，更不是Java AST解析。boost只调整贡献，实际排名还依赖词项、统计与其他字段。indexed决定能否按索引查询，stored决定能否取回原值，两个开关独立。
3. BM25用词频饱和限制重复收益，用字段长度相对平均长度的归一化减少长块的天然优势。实际公式和统计不能只看词次数；BM25不是0–1概率，与Dense不同量纲，不能直接套阈值或简单相加。
4. commit是Lucene提交，发布依赖外层两路核对与StateStore条件切换。普通分支要求source/version/generation同时匹配；legacy排除带generation的文档。发布记录为空则MatchNoDocs；应用Bean注入StateStore，简化构造器不代表实际装配。
5. 应用在index.search之后按候选集合执行技术锚点覆盖或特定中文短语检查；有技术锚点时至少覆盖ceil(n/2)，未通过返回空列表。覆盖可分散于不同块，通过后返回整批，不是逐块蕴含判断，更不是最终回答校验。

</details>

## 下一课

接续正文已交付：[RAG05：Hybrid/RRF、去重与降级](RAG-05-Hybrid与RRF如何融合去重及降级.md)（2026-10-19，80分钟）。先手算两路候选，再沿`MarkdownHybridSearchService.searchDetailed`、`ChunkIdentity.from`、`Candidate.rrfScore/toHit`四方法读身份合并、稳定排序与异常降级。相关源码分支以RAG05当课核对为准；本RAG04未追加运行验收。

返回[学习导航](00-学习导航.md)或[项目总纲](面试项目学习总纲.md)。基础仍从本项目当前链补，不另开每日题库或代理训练。
