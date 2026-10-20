# RAG05：Hybrid 与 RRF 如何融合、去重及降级

> 2026-10-19，建议80分钟，对应导航第13项。接续[RAG03：Dense](RAG-03-Chunk到向量相似度与版本过滤.md)与[RAG04：Sparse](RAG-04-Sparse倒排索引与BM25如何寻找证据.md)。默认离线阅读、手算和画图，不需要启动服务或调用模型。教材交付与本人掌握分开，本课不代答正式会话。

## 从哪里开始，前置知识是什么

先确认三个概念：Chunk带有来源、文档版本和顺序；Dense在本路使用相似度阈值；Sparse在本路使用BM25排序并经过集合证据门槛。不熟悉时只回看前两课对应小节，无需先学完整套课程。

本课需要的Java基础是List保留顺序、Map按键合并对象、record按字段生成相等性与hashCode、RuntimeException可以被catch，以及Comparator可以串接排序条件。下面会解释这些机制怎样共同决定业务结果。Spring只把两个检索服务装配进Hybrid服务，不替它执行并发，也不自动保证跨存储一致性。

按以下顺序阅读，也可以先只完成前两步：

1. 0–15分钟：读业务例子，区分原始分数、路内名次与融合分数。
2. 15–30分钟：手算A/B/C/D四个候选的RRF，预测Top3。
3. 30–55分钟：按`searchDetailed → ChunkIdentity.from → Candidate.rrfScore → Candidate.toHit`读四个方法，标出候选数量、合并键、计分和返回字段。
4. 55–70分钟：画正常链，手推空结果、单路异常、双路异常和完全平分四种变化。
5. 70–80分钟：闭卷回答文末五问，再展开参考。无需向平台提交，不要求当天追上材料进度。

## 业务例子：两路各自有道理，为什么还需要融合

学习者问：“为什么FutureTask.cancel(true)之后，资料导入还可能继续写入？”假设本次有四个教学候选：

| 候选 | 正文作用 | Dense名次/分数 | Sparse名次/分数 |
| --- | --- | --- | --- |
| A | 用自然语言解释取消请求与协作中断，术语较少 | 1 / 0.91 | 未命中 |
| B | 解释FutureTask.cancel、interrupt和导入检查点 | 2 / 0.86 | 1 / 12.4 |
| C | 解释超时后旧Worker迟到与attempt条件写 | 3 / 0.80 | 2 / 8.7 |
| D | 另一个任务框架的cancel方法，只解决部分问题 | 未命中 | 3 / 7.1 |

这些分数、候选内容与排名都是教学输入，不是当前知识库实测。Sparse的12.4不是“比0.91可靠十多倍”：BM25受词项统计与字段权重影响；Dense分数属于向量度量。即使把两路都缩到0–1，数值也不自动变成可比较的答案正确概率。

Hybrid要利用“语义改写”和“技术词项”两种互补信号，让同一片段被两路支持时有机会前移。它不能让未进入任何候选列表的资料凭空出现，也不能证明排第一的片段已经覆盖问题的全部条件。

已有[检索与证据学习包](../../learning-packs/interview-guide/rag-ai/retrieval-evidence-evaluation-and-tools.md)第二节可用来回顾两路差异；本课在此基础上展开当前项目的四个方法，不重复引入外部资料。

## RRF的基础原理：只累加名次贡献

RRF是Reciprocal Rank Fusion。当前实现把名次从1开始编号，常数固定为60；某一路没出现该身份，则该路贡献为0：

```text
RRF(chunk) = Dense存在时的 1/(60 + denseRank)
           + Sparse存在时的 1/(60 + sparseRank)
```

名次越小，倒数越大；同一片段出现在两路，就累计两份贡献。这里的60是排名平滑常数，不是超时、相似度阈值或候选数量。它降低相邻名次的差距；常数更小时靠前名次的相对优势会变大。当前代码没有开放动态权重或调参入口。

对上表手算，最终按未四舍五入的double值比较：

| 候选 | 计算 | 近似RRF | 最终名次 |
| --- | --- | --- | --- |
| B | 1/62 + 1/61 | 0.032522 | 1 |
| C | 1/63 + 1/62 | 0.032002 | 2 |
| A | 1/61 | 0.016393 | 3 |
| D | 1/63 | 0.015873 | 4 |

因此Top3是B、C、A，Dense第一名A被两路共同命中的B/C超过。原始0.86与12.4没有参与相加。即使把Dense分数改成0.99、0.98、0.60，只要过滤后名次和候选身份不变，RRF仍相同。

代价也来自这里：RRF丢弃了原始分数间距，第一与第二差得很远或非常接近，在公式里仍只是相邻名次。当前两路等权，也可能把“两路都被相同噪声误导”排到前面。它属于候选融合，不是阅读query与正文后重新判断相关性的模型rerank，更不是生成后的引用支持校验。

## 四个主要方法与对象职责

静态核对基线：`2ef41ad0d957a629b64422769ffaaa497ab2e8a6`。从上轮课程提交到本轮HEAD无新增提交；本课源码无暂存或未暂存变化。以下四个方法都在同一服务内，避免为了凑方法数扩读全项目。

| 方法与真实入口 | 输入 → 输出/作用 | 对象职责 |
| --- | --- | --- |
| [searchDetailed](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownHybridSearchService.java:29) | query、topK、denseSimilarityThreshold → MarkdownHybridSearchResult | 校验、顺序调用两路、异常归类、身份归并、排序和截断 |
| [ChunkIdentity.from](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownHybridSearchService.java:150) | MarkdownSearchResult → source/version/order键 | 定义哪些返回对象表示同一逻辑片段 |
| [Candidate.rrfScore](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownHybridSearchService.java:181) | Candidate已保存的可空名次 → double | 只使用名次计算融合贡献，不读原始分数 |
| [Candidate.toHit](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownHybridSearchService.java:196) | Candidate → MarkdownHybridSearchHit | 保留首个结果和两路名次、原始分数、RRF，供详细结果解释 |

### 1. searchDetailed：候选量、执行顺序和排序

方法先检查query非空白、topK在1–20、Dense阈值为有限的0–1数值。校验发生在两路try之前；非法输入直接抛IllegalArgumentException，不会被包装成某一路降级。

随后计算每一路的候选目标数量：

```text
candidateTopK = min(20, max(topK, topK * 4))
topK=1 → 每路最多4；topK=3 → 每路最多12；topK=5或20 → 每路最多20
```

这是Hybrid向两路服务要的数量，最终融合只取topK。两路返回各自最多candidateTopK，未合并前的并集最多40个；阈值、证据门槛和可见性过滤都可能让实际数量更少。不能把这个20与Dense内部的发布过滤候选扩张混淆：[Dense.search](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownSimilaritySearchService.java:49)在有发布过滤器时，还会向VectorStore申请最多`min(candidateTopK×4,80)`，复核后只返回candidateTopK。

实际执行次序是Dense完成或抛RuntimeException后，才调用Sparse。这个方法没有Future、并发提交或共享的总截止控制；子服务可以各自使用deadline。总耗时包含两路顺序等待和本地融合，不应直接写成两路耗时的最大值，也不能仅从此方法推断底层取消或超时后的工作已停止。

两路列表先Dense后Sparse遍历，每条记录以`index+1`保存路内名次。`LinkedHashMap.computeIfAbsent`查找相同身份：已有则更新该Candidate，没有才创建。随后按RRF降序、`firstSeenOrder`升序，取前topK。

这里的`firstSeenOrder`实际是该身份两路名次的最小值，由[acceptDense/acceptSparse](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownHybridSearchService.java:169)更新，不是整个遍历过程的全局序号。两项排序条件都相同才依赖有序流的稳定排序，保留LinkedHashMap插入顺序：Dense先插入，Sparse只追加新身份。

例如Dense只返回A第1、Sparse只返回D第1，两者RRF与最小名次相同，最终A在D前。反过来交换两路内容，D会在前。这是当前顺序规则，不是额外的业务相关性判断，也不是按source字母顺序排。

### 2. ChunkIdentity.from：去重的是身份，正文相同不够

合并键是`(source, documentVersion, chunkOrder)`。record根据这些字段提供相等性与hashCode，因此两个不同Java对象，只要三项相等就进入同一个Candidate；同一文件的不同块不会被错误合成一条。

| 两个返回结果的差别 | 当前是否合并 | 原因 |
| --- | --- | --- |
| 两路分数不同，其余身份相同 | 是 | 分数是证据通道的属性，不是Chunk身份 |
| 正文完全一样，但source不同 | 否 | 不是按正文hash去重 |
| source/order相同，文档版本不同 | 否 | 旧版与新版保留不同身份 |
| source/version相同，order不同 | 否 | 同文档中的不同片段 |
| 仅标题、页码、块类型或generation不同 | 三项身份相同则合并 | 这些字段没有进入ChunkIdentity；MarkdownSearchResult本身也不携带generation |

最后一行是实现边界：Hybrid依赖两路上游的发布过滤，不会在此重新核验generation，也没有先取一份共享发布快照再传给两路。发布恰好发生在两路读取之间时，不能仅凭这个Map宣称两路原子一致。不同documentVersion不会相互合并，但当前方法也没有单独剔除跨版本组合。这里是静态边界解释，未运行发布竞态，不据此开启优化或开发。

`firstResult`创建后不替换，因此通常保留Dense先遇到的那个对象；Sparse独有身份保留Sparse对象。同身份字段意外不一致时，本方法没有正文冲突仲裁。对同一路重复身份，accept方法直接覆盖该路rank/score，后出现的记录会覆盖先前记录；它不是“自动取本路最好名次”的通用去重器。正常教学例子假设每路一个身份出现一次。

### 3. Candidate.rrfScore：null代表未出现在这一路

Candidate用可空Integer保存两路名次，可空Double保存原始分数。Dense独有片段的sparseRank/sparseScore为空，计算时只加Dense贡献，不会用名次0给一个不存在的Sparse命中加分。

Candidate是一次调用中的可变聚合对象，accept方法填名次和分数；rrfScore每次从这些字段计算结果，不把0.91、12.4当作同一尺度。局部Map和Candidate不写MySQL、Redis或索引，也不共享给其他请求。不能把这个局部状态的变化误说成文档发布状态的变化。

### 4. Candidate.toHit：解释信息怎样留下，又怎样丢失

详细命中包含`result、denseRank、sparseRank、denseScore、sparseScore、rrfScore`。`result`就是firstResult，其`similarity`仍属于首条返回记录的原始评分；不会被RRF覆盖。双路命中通常保留Dense similarity，Sparse独有片段则保留BM25分数，因此混合列表中的similarity不能统一当作向量分数来比较。

外层MarkdownHybridSearchResult保存query、请求topK、两路候选数、hits、elapsedMillis、实际strategy、degraded和degradationReason；两路计数是上游列表大小，不是去重后的大小，也不是底层扫描文档数。构造器复制hits列表并要求策略/降级标志一致，防止详细结果随外部列表修改而变化。

[results()](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/MarkdownHybridSearchService.java:128)只提取hit.result，仍保留融合后的顺序，却舍弃两路排名与RRF解释字段。简单`search()`也通过这条转换返回普通列表。[RagAnswerService.retrieve](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:524)使用详细结果，再把普通列表和strategy/degraded/reason转为RetrievalOutcome；并没有把每个hit的RRF字段继续放进该对象。

## 正常调用链与数据变化

以未命中回答缓存、启用了Hybrid的同步回答为边界。当前调用方源码固定ANSWER_TOP_K=5、Dense阈值0.60；这只是该调用点常量，不能解释为接口所有调用都固定取5，也不能把0.60应用于BM25或RRF。

```mermaid
flowchart TD
    A[学习者问题：取消后为何仍可能写入] --> B[RagAnswerService.retrieve]
    B --> C[Hybrid.searchDetailed：校验/每路最多20]
    C --> D[Dense.search：阈值/发布过滤/复核]
    D --> E[Sparse.search：Lucene与集合证据门槛]
    E --> F[按source/version/order合并Candidate]
    F --> G[RRF降序/最小名次/稳定顺序/Top5]
    G --> H[详细hits与strategy/degraded/reason]
    H --> I[results普通列表进入上下文链]
```

箭头表示当前顺序，不表示Sparse输入是Dense结果；两路都接收同一个query，Sparse不依赖Dense候选。Dense异常时也会尝试Sparse，这种分支没有在正常图中展开。RagAnswerService还可能先改写问题，后续也可能扩展与裁剪上下文；这些步骤不属于RRF。

| 时点 | 本次内存对象的变化 | 持久数据/业务事实 |
| --- | --- | --- |
| 方法开始 | query/参数通过检查，启动单调时钟计时 | 没有发布或写入文档 |
| 两路返回 | denseResults/sparseResults有各自有序列表，异常单独保存 | 上游只读检索，发布过滤复用RAG03/04事实 |
| 合并B | 首次建Candidate保留Dense B，Sparse B填另一组rank/score | B只占一份融合候选，不改原文 |
| 排序截断 | Map并集转成按RRF排列的最多topK个hits | 排第一不等于已证明支持答案 |
| 返回调用方 | 复制hits并保存策略；results转换为来源列表 | Hybrid本身不写日志/缓存/任务终态；下游行为另有边界 |

## 失败推演：先判断不可用，再判断有没有候选

| Dense结果 | Sparse结果 | 本方法结果 | 业务上应怎样解释 |
| --- | --- | --- | --- |
| 正常非空 | 正常非空 | HYBRID，degraded=false | 两路成功执行，不保证每一条都双路命中 |
| 正常空 | 正常非空 | HYBRID，degraded=false | 可能Dense阈值或可见性没有留下结果；不是服务故障 |
| 正常非空 | 证据门槛后空 | HYBRID，degraded=false | Sparse没有提供可用候选，不等于Lucene停机 |
| 正常空 | 正常空 | HYBRID，degraded=false，hits空 | 没有候选；不能谎报基础设施双路不可用 |
| RuntimeException | 正常返回，包括空 | SPARSE_ONLY，degraded=true | 只依赖Sparse，reason记录Dense异常类简单名 |
| 正常返回，包括空 | RuntimeException | DENSE_ONLY，degraded=true | 只依赖Dense，reason记录Sparse异常类简单名 |
| RuntimeException | RuntimeException | 抛KnowledgeRetrievalUnavailableException | cause保留Sparse异常，suppressed保留Dense异常，不返回正常详细结果 |

第一种失败场景：向量存储或其超时包装抛出RuntimeException，Sparse仍能提供B/D。服务返回SPARSE_ONLY及相应异常类名；每个片段只按Sparse名次计分，不对剩余通道放宽阈值、不重试Dense，也不假装两路都健康。如果Sparse正常但返回空，则返回降级的空列表，仍不能当作双路异常。

第二种场景：Sparse解析查询语法失败，而Dense正常。捕获Sparse RuntimeException后返回DENSE_ONLY；下游可以保留正常来源。degradationReason只给异常类简单名，不是详细错误栈，也不能据名字直接归因网络。catch覆盖RuntimeException，不覆盖所有Throwable；非法参数校验则发生在两路调用之前。

第三种场景：两路都正常，却只找到“另一个框架cancel”的片段D。只要它通过路内门槛，RRF仍可以把它排进结果；没有额外的答案可支持性证明。后续要分清“候选非空、上下文可用、生成claim有支持”三层。本轮只核对调用方[来源为空时拒答的分支](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:235)，没有把完整拒答或claim验证算作本课已交付。

## 为什么这样设计，付出了什么代价

| 设计选择 | 解决的实际问题 | 代价和边界 |
| --- | --- | --- |
| 路内筛选后按排名等权融合 | 避免直接相加BM25与向量分数，保留互补命中 | 丢掉原始分数间距；双路共识仍可能是噪声 |
| 每路候选扩张、融合后TopK | 给最终选择留余地，避免各路过早只留少量结果 | 仍有20的路内上限；扩大候选可能增加查询/排序和后续噪声，不能保证召回 |
| source/version/order合并 | 同一知识片段不会因两路命中占两席 | 非正文去重、非跨generation仲裁，不验证上游身份正确性 |
| 顺序执行、局部聚合 | 控制流直接，单路失败仍能继续另一条路 | 可能累加两路等待；没有本方法内的并发或统一截止保证 |
| 显式降级元数据 | 区分可用性故障与正常无匹配 | 调用方若只取results，会失去详细解释；候选存在不等于回答可靠 |
| 可解释的稳定排序 | 相同候选输入顺序下，平分结果可推演 | 完全平分受先插入顺序影响；下游两路输入顺序变化仍可能改变结果 |

这些是源码机制与代价，不是本轮新立项的优化建议。未调整常量、超时、权重、并发或任何业务实现；没有新失败证据，不为本课跑付费评估或重复旧样本。

本轮证据仅为2026-10-19的源码阅读、教材结构/链接核对和教学手算。没有运行检索、测延迟、复现异常、验证发布竞态或证明排序效果提升；没有调用Chat/Embedding、写业务库、提交正式会话、启动或停止服务。旧验收分数不能当成本轮运行结论，更不能当作本人能力证据。

## 默认离线动作

先遮住手算表最后两列，用公式算出B/C/A/D的顺序；再把Sparse B删掉，预测排名如何变化。然后把Dense整路改为RuntimeException，写出strategy、degraded、reason与剩余片段的计分方式，不需要真的断开向量库。

第二步只画四种数据对象：两路有序List、ChunkIdentity键、Candidate聚合字段、最终Hit。将B在两路的记录连向同一个键，将不同version的B连向两个键；在箭头上标明哪一步只更新内存、哪一步没有业务库写入。

最后对照源码标出两处容易混淆的数字：Hybrid每路最多20，Dense发布过滤时底层最多80；再圈出`firstResult`没有替换和`results()`丢弃RRF解释信息。做到能解释即可，不必当天提交练习或运行平台。

## 五个闭卷追问与作答后参考

先关掉源码和上文再作答；参考用于自行核对，不是本人已完成的证据。

1. 为什么不能直接把0.86和12.4相加？本项目RRF用了哪些输入，丢弃了哪些信息？
2. topK=3与topK=5时，Hybrid每路最多索取多少个结果？为什么VectorStore层又可能出现48或80，最终为什么仍只取3或5？
3. 两路同source/version/order但similarity不同，会产生几条结果？相同正文不同source呢？返回result.similarity是不是RRF？
4. Dense空而Sparse非空、Dense异常而Sparse空、两路异常，这三种情形分别怎样返回？
5. Dense A第1、Sparse D第1时谁在前，依赖什么Java机制？为什么既不能声称并行，也不能声称融合后就能可靠回答？

<details>
<summary>作答后展开参考</summary>

1. 两路原始分数的量纲与统计含义不同。RRF仅在身份出现的通道上累计`1/(60+rank)`，使用从1开始的名次；原始分数间距被丢弃。60是平滑常数，不是阈值或概率。
2. Hybrid分别向每路请求12、20。若Dense装配了发布过滤器，会向底层再申请最多48、80，返回前复核并限制为12、20；融合再截断到3、5。Sparse不因此也有同样的内部扩张。没有发布过滤器时Dense不做这次四倍扩张。
3. 同三项身份合并成一个Candidate，保存两路名次与分数；不同source不合并。result通常保留先插入的Dense对象，similarity仍是其原始分数；RRF另在详细Hit字段中，转换results后不再有该解释字段。generation不在这个身份/DTO内，不能据此声称完成发布一致性仲裁。
4. 第一种是HYBRID/false，空不算异常。第二种是SPARSE_ONLY/true且hits空，reason为Dense异常类简单名。第三种抛KnowledgeRetrievalUnavailableException，Sparse为cause、Dense为suppressed，不返回正常结果。不要将“无资料”和“基础设施不可用”混成一类。
5. 两者RRF相同、最小路内名次相同；LinkedHashMap保留先插入的Dense A，有序流稳定排序让A保持在前。实际先调用Dense后调用Sparse；本方法未提交并发任务。融合只解决候选排序，无法证明正文包含条件和结论，仍需后续上下文、拒答与生成证据校验。

</details>

## 下一课

接续正文已交付：[RAG06：TopK、阈值、证据门槛与可靠拒答](RAG-06-TopK阈值证据门槛与可靠拒答.md)（2026-10-20，80分钟），覆盖导航第14项。区分未召回、候选被路内门槛过滤、预算后来源不足与生成后证据判断；用Hard Negative说明Precision/Recall的取舍。

四个主要方法为`SparseQueryEvidencePolicy.hasEnoughEvidence/technicalAnchors`与`RagAnswerService.retrieve/answer`，另核对预算导致空来源、部分回答及异常返回的直接支持分支。第15–17项完整Prompt/claim/SSE仍留待对应课程，不因读过调用位置而计为完成。
