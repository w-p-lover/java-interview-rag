# RAG10：评估实验与采用、暂缓及回退决策

> 2026-10-24，建议90分钟；对应[导航](00-学习导航.md)第18项。基线为 `9ab2294f5342815fa83f4cb748c3cf39ffc35362`。本课只做静态源码阅读和合成数据手推，不运行检索、模型、实验接口或SQL。材料交付不代表本人已掌握。

## 先从哪里开始

先读下一节的线程池检索例子，再算一行指标，随后依次读检索evaluateCase、compare、decide，最后看回答evaluateCase。前置是[RAG05](RAG-05-Hybrid与RRF如何融合去重及降级.md)的候选排名、[RAG06](RAG-06-TopK阈值证据门槛与可靠拒答.md)的拒答和[RAG08](RAG-08-来源引用与claim支持的边界.md)的claim支持；缺哪一段回看哪一段。无需先启动服务或补完全部数学。

| 顺序 | 用时 | 要留下的理解 |
| --- | --- | --- |
| 1：业务例子和指标基础 | 20分钟 | 为什么命中文档与找对Chunk会分离 |
| 2：检索与回答两个evaluateCase | 20分钟 | 输入、期望、结果、指标的职责 |
| 3：运行契约、DEV/HOLDOUT和compare | 20分钟 | 哪些结果有资格比较 |
| 4：decide、恢复和失败推演 | 15分钟 | 记录决定与执行切换的边界 |
| 5：离线画图和闭卷追问 | 15分钟 | 不靠分数也能解释采用理由 |

复用既有[检索与证据学习包](../../learning-packs/interview-guide/rag-ai/retrieval-evidence-evaluation-and-tools.md)第4节的“检索与答案分开评估”。本课将它落到本仓库具体分母、契约与保存路径，不新增题库或代理答卷。

## 业务例子：来源命中了，为什么还可能不能采用

问题是“线程池取消任务后，为什么工作可能继续？”标注规定资料A是相关文档，真正的证据在A的Chunk 2、3；A的Chunk 9只讲队列长度。假设一次检索仅返回三条，顺序为 `X#0、A#9、A#2`。X是无关资料。这是自拟教学输入，不是项目现有评估样本或实测结果。

项目可以同时给出这些看似矛盾的结果：来源命中为真，来源Recall为1，第一相关来源在第2位，Chunk Recall只有1/2，Precision只有1/3。文档级指标认得A，但不自动区分A里哪一段回答了这个问题。若直接拿来源命中宣布生成可靠，就跨过了资料选择、模型生成和引用支持三道边界。

再假设候选让可回答题来源命中从0.90升到0.95，却让无答案题拒答准确率从1降到0.80。它可能只是更愿意返回内容，必须检查新增错误，不能把“多返回”直接当“更可靠”。

## 基础原理：指标其实是有分母的观察

### Hit、Recall与MRR分别观察什么

Hit是“至少命中一个期望对象”的布尔值；Hit@1只看第一位。Recall是“找到了多少种应该找回的对象/应该找回的对象总数”。MRR是各题首个相关结果排名倒数的平均：第1名贡献1，第2名贡献1/2，没有命中贡献0。排名前移会提高MRR，但它不要求多个证据都齐全。

本项目[findFirstRelevantRank](../../src/main/java/com/javainterview/rag/knowledge/evaluation/RagRetrievalEvaluationService.java#L582)按expectedSources匹配来源，MRR与Hit@1仍是来源级；[isRelevant](../../src/main/java/com/javainterview/rag/knowledge/evaluation/RagRetrievalEvaluationService.java#L534)在有expectedChunks时按source和chunkOrder判断Precision/nDCG，否则退回来源级。不能用一套“相关”的直觉代替两处实现。

### Precision、Chunk Recall和nDCG

[buildCaseResult](../../src/main/java/com/javainterview/rag/knowledge/evaluation/RagRetrievalEvaluationService.java#L355)中的Precision@5分母是 `min(5,实际返回条数)`，不是固定5。空返回时Precision与噪声率都为0；因此噪声低也可能只是没返回。Chunk Recall比较去重后的期望source/chunkOrder，检查前五条是否包含它，不校验正文语义。

nDCG奖励把相关对象靠前排。这里用二值相关性：第r位相关对象贡献 `1/log2(r+1)`；同一相关身份只累计一次。理想排序的贡献之和作为分母，理想相关数取“实际返回数与期望相关数的较小值”，最多5。没有返回时为0。这套归一化可能让只返回一个正确对象的nDCG为1，仍须结合Recall看漏掉了多少。

沿业务例子手算：

| 指标 | 计算 | 结果 |
| --- | --- | --- |
| 来源命中/来源Recall | 找到A；期望来源只有A | true / 1 |
| Hit@1 / reciprocalRank | 第1条是X；首个A在第2条 | false / 0.5 |
| Precision@5 / 噪声率 | 只有A#2属于期望Chunk；返回3条 | 1/3 / 2/3 |
| Chunk Recall@5 | A#2命中，A#3缺失 | 1/2 |
| nDCG@5 | DCG=1/log2(4)=0.5；IDCG=1+1/log2(3) | 约0.307 |

Precision逐返回条计数，而nDCG按身份去重，不要据此假设所有指标都能自动抵抗重复候选。Hard Negative避开率是“1减去命中的已标注坏Chunk占比”，不是对所有未知噪声的证明；报告只在有相应标注的可回答题子集上平均。

### 平均、P95与有限样本

来源命中率、Hit@1、MRR等在可回答题上汇总；拒答准确率只在NO_ANSWER题上统计；Chunk Recall只在有Chunk标注的可回答题上平均。子集不同，百分比不能混成一个总分。没有分母的指标返回0，不表示已经观察到零风险。

[percentile95](../../src/main/java/com/javainterview/rag/knowledge/evaluation/RagRetrievalEvaluationService.java#L573)排序后取 `ceil(n×0.95)-1` 下标；20个样本取第19个值。它描述这批有限观察，不是线上尾延迟保证。计时从retriever调用前开始，到结果转换完成后结束，不包含后续currentDocuments查询、评估计算、回答生成或完整HTTP请求；报告P95包含这次结果中的无答案题。Q8观测与Q5线程/JVM诊断可解释慢在哪里，但不能从本指标直接推断GC或Provider故障。

## 四个主要源码方法与对象职责

| 方法 | 输入 | 输出及职责 |
| --- | --- | --- |
| [RagRetrievalEvaluationService.evaluateCase](../../src/main/java/com/javainterview/rag/knowledge/evaluation/RagRetrievalEvaluationService.java#L90) | RagEvaluationCase、检索Function、拒答策略 | RagRetrievalEvaluationCaseResult；调用检索、计时、对比标注，不生成回答 |
| [RagRetrievalExperimentService.compare](../../src/main/java/com/javainterview/rag/knowledge/experiment/RagRetrievalExperimentService.java#L98) | 基线和候选runId | Comparison；校验完成态/可比性，返回8项差值与4项护栏判断 |
| [RagRetrievalExperimentService.decide](../../src/main/java/com/javainterview/rag/knowledge/experiment/RagRetrievalExperimentService.java#L118) | 候选/基线runId、决定、说明 | RunView；验证可比较并保存决定，不执行检索策略切换 |
| [RagAnswerEvaluationService.evaluateCase](../../src/main/java/com/javainterview/rag/knowledge/evaluation/RagAnswerEvaluationService.java#L50) | 单个RagEvaluationCase | 私有方法返回回答及其要点/证据诊断；会调用真实answer，不是纯函数 |

RagEvaluationCase是标注对象，包含期望来源、标题、结构、回答要点、正例Chunk和Hard Negative；构造时复制列表，要求回答要点非空、正负Chunk不能相同。RagRetrievalExperimentRun保存运行契约、状态、逐题结果、报告、决定和时间。Comparison是只读比较结果，不是执行授权；Store负责持久事实，MySQL Mapper执行实际更新。Java的record、List.copyOf和Function把“输入契约、不可变快照、可替换检索”分开，但不自动保证跨服务原子性或标注正确。

## 检索evaluateCase：先获取候选，再按策略判拒答

主方法以System.nanoTime计时，经retriever取得列表并转成RagRetrievalSource，再取当前文档快照交给私有重载计算。来源存在、章节命中、结构命中和Chunk命中分别统计；失败层可指向语料缺失、解析无Chunk、索引未就绪、未召回、排序靠后或拒答过滤。它们是基于登记与结果的规则诊断，不是现场故障的最终根因。

必要支持[RagRetrievalExperimentEvaluator](../../src/main/java/com/javainterview/rag/knowledge/experiment/RagRetrievalExperimentEvaluator.java#L52)为各策略注入不同函数：Dense与Hybrid候选threshold为0、topK为5，使用COSINE_THRESHOLD；Sparse取5条，使用CANDIDATE_PRESENCE。前者以是否存在非null similarity≥0.60判断拒答，后者以列表是否为空判断。拒答策略在这里产生判定字段，不把actualSources重新过滤成生成服务最终使用的sources。

因此检索实验与RAG06的实际回答路径不同：实际回答的retrieve使用0.60并经过预算选择，这里候选阈值为0。Hybrid保留的similarity也不等于RRF分数（见RAG05）；实验按实现解释字段，不能把策略名或“cosine”枚举名当通用置信概率。Q3并发/Q4中断影响能否完成一次调用，本指标不会验证它们。

## DEV/HOLDOUT与运行契约：先保证比较对象没换

[Evaluator.cases](../../src/main/java/com/javainterview/rag/knowledge/experiment/RagRetrievalExperimentEvaluator.java#L42)按固定列表顺序将前20题作为DEV，其余作为HOLDOUT；总数不足21题直接失败，不做随机抽样或自动分层。DEV用来定位和调整；HOLDOUT应留给选定候选的独立检查。若反复看HOLDOUT再微调，它就成为事实上的开发集，代码中的枚举不会阻止这种泄漏。

[ContractProvider.current](../../src/main/java/com/javainterview/rag/knowledge/experiment/RagRetrievalExperimentContractProvider.java#L30)按source排序，将 `source@version` 拼接后计算corpusHash；indexContract取索引版本对象字符串。contractHash进一步纳入数据集版本、split、strategy、corpusHash、indexContract、注入gitSha。它帮助识别同一运行条件，不等于每次实际查询都被一个数据库事务锁在相同语料快照里；数据集版本也是维护的版本字符串，不是本方法逐题算内容hash。

这里有两种不同的校验：

| 场景 | 源码实际校验 | 含义 |
| --- | --- | --- |
| compare两个已完成运行 | runId不同，datasetVersion/split/corpusHash/indexContract相同 | 允许比较不同strategy；未要求gitSha或contractHash相等 |
| resume/recover某个运行 | 当前contractHash与totalCaseCount一致 | 延续本次运行时避免换契约；gitSha参与hash，变更也可能阻止续跑 |

所以DEV基线和HOLDOUT候选不能直接compare；应各自有同split配对的基线与候选。compare只校验双方记录，不强制它们仍等于当前现场契约；跨Git版本比较需要人确认差异确实是计划中的候选变量，而不是把历史成功报告当当前运行事实。

## compare与decide：能比较、护栏通过、决定保存是三件事

compare先要求两个run都是SUCCEEDED且report非null，再检查可比条件。返回8项候选减基线的差值：来源命中、Hit@1、MRR、拒答准确率、Precision@5、Chunk Recall@5、噪声率和P95。higherIsBetter表示方向，P95和噪声越低越好；差值为正不总是改善。虽然report包含nDCG，它没有列入这8项差值。

自动护栏仅检查来源命中率不降、MRR不降、拒答准确率不降、噪声率不升，采用严格数值比较，无置信区间、容差或最小改善要求。持平也会通过；P95、Precision、Chunk Recall、nDCG和成本并未全部成为自动阻断项。小样本波动需要结合逐题变化解释。

| 合成指标 | 基线 | 候选 | compare的含义 |
| --- | --- | --- | --- |
| 来源命中率 | 0.90 | 0.95 | 通过该护栏 |
| MRR | 0.80 | 0.82 | 通过该护栏 |
| 拒答准确率 | 1.00 | 0.80 | 拒答准确率下降 |
| 噪声率 | 0.20 | 0.25 | 上下文噪声率上升 |
| P95毫秒 | 100 | 200 | 显示+100且越低越好，但无此自动护栏 |

本例safeguardsPassed=false，合理的人工选择是暂缓，先定位坏题；这不是本轮真实实验结论。更关键的是，decide调用compare后没有读取safeguardsPassed：只要可比较，决定非null，说明strip后不超过500字符，就继续saveDecision。因此不能说后端强制禁止护栏失败时ADOPTED。

[Decision枚举](../../src/main/java/com/javainterview/rag/knowledge/experiment/RagRetrievalExperimentDecision.java#L3)只有ADOPTED和REJECTED；“暂缓”是尚未保存采用决定的工作判断，不是第三个枚举状态。“回退”也是工程动作概念，不是此接口已实现的生产回滚按钮。

[MySql Store.saveDecision](../../src/main/java/com/javainterview/rag/knowledge/persistence/MySqlRagRetrievalExperimentStore.java#L81)委派Mapper并检查影响行数。[Mapper更新](../../src/main/java/com/javainterview/rag/knowledge/persistence/RagRetrievalExperimentRunMapper.java#L53)按candidate runId保存baselineRunId、decision、note和时间；没有更新线上检索配置或切换索引。不能把保存ADOPTED当策略已生效，也不能把REJECTED当已恢复旧版本。这里未见compare与保存之间的状态版本条件，静态理解应保留并发改写边界，不在学习轮自动开发。

## 回答evaluateCase：覆盖关键词不等于支持完整答案

它调用answerService.answer(question)，因此可能走缓存、检索、模型和日志路径；不能因为方法名含Evaluation就当作离线无费用。它把返回的sources与期望source比较，NO_ANSWER的expectedSourceMatched仅按来源为空判定，单个字段不证明完整拒答行为正确。

回答要点匹配方法是normalized-literal-containment-v1：保留Unicode字母数字、转小写，再做contains。大小写和标点差异可被消除，同义改写仍可能漏算；关键词出现在否定句里也可能被字面匹配算中。所有点匹配不等于意思正确。

若answer已有claimEvidence便复用；为空且grounded=true时重新跑证据验证，否则用空证据。SUPPORTED仍沿用RAG08的锚点/否定规则，不引入新的语义裁判。citedExpectedAnswerPointCount要求匹配到的点又出现在SUPPORTED claim文本中。指标为：

- citationPrecision：SUPPORTED claim数/带编号claim数。
- citationRecall：受支持且覆盖到的期望要点数/期望要点数。
- unsupportedStatementRate：非SUPPORTED claim数/全部claim数。
- evidenceConflictRate：冲突claim数/全部claim数。

分母为0时这些比率为0；不能用无claim时unsupported=0证明回答可靠。总报告按累计计数计算这些比率，回答要点覆盖也是总匹配点/总期望点，不是简单平均每题百分比。诊断会区分字面且有支持引用、存在但缺支持引用、改写候选、已取回未使用、检索证据缺失等；PARAPHRASE_CANDIDATE只是定位线索，未证明语义等价。

检索报告观察证据能否进候选，回答报告观察生成与引用规则，面试评分报告观察评价流程；三者都不能证明本人掌握Q3/Q4/Q5/Q7/Q8。本人只有实际解释和操作才能留下能力证据。

## 正常调用链与数据状态

```mermaid
flowchart TD
    A[人工选定strategy和split] --> B[start获取契约并创建或复用run]
    B --> C[QUEUED到RUNNING]
    C --> D[逐题retriever和evaluateCase]
    D --> E[saveProgress保存逐题结果]
    E --> F[汇总report并SUCCEEDED]
    F --> G[compare基线和候选]
    G --> H[人工看护栏与逐题差异]
    H --> I[decide保存ADOPTED或REJECTED]
    H --> J[暂缓：继续保留证据]
    I --> K[记录更新；本接口不切线上策略]
```

这张图是源码正常链，不是本轮执行记录。start通过Store创建/复用运行，executor异步执行；Service内scheduledRuns只防止同一实例重复安排同run，不是跨进程锁。execute按caseId复用成功结果、逐题保存；遇一题RuntimeException保存FAILED条目及PARTIAL_FAILED并停下，不继续用剩下题做成功报告。恢复先检查契约，成功题跳过、失败题可重试；无新预算不能据此自动重跑付费样本。

| 对象/状态 | 改变什么 | 不自动证明什么 |
| --- | --- | --- |
| RagEvaluationCase | 作为只读期望传入 | 标注天然无误 |
| caseResults | 每题执行结果逐步持久化 | 部分结果足以代表完整分布 |
| RUNNING→SUCCEEDED | 全循环结束并保存report | 策略效果优于基线 |
| RUNNING→PARTIAL_FAILED | 保存失败位置和已成功结果 | 远端工作或费用已经全部停止 |
| Comparison | 产生差值与护栏信息 | 自动审批或线上部署 |
| decision字段 | 记录基线、选择、说明与时间 | 用户已学会或配置已切换 |

## 失败推演与设计代价

1. 基线DEV、候选HOLDOUT：compare直接拒绝，因为不是同一组题；先分别配对。仅比较两个百分比会掩盖题目难度差异。
2. 基线与候选source版本不同：corpusHash不同，不能把新资料收益归因于检索算法；应恢复可比实验条件。contract校验不能代替备份或跨存储发布协议。
3. 第7题失败：运行是PARTIAL_FAILED，不能比较；成功前6题保留有助恢复，但只看这些题的平均数会产生幸存者偏差。契约变化后续跑被拒，需人工决定新运行与费用。
4. 所有自动护栏通过但P95翻倍：compare仍可能通过；是否采用要补明确的延迟预算、业务影响和失败样本解释，不能宣称现有后端已自动执行这些要求。
5. 护栏失败仍传ADOPTED：按当前方法仍可能保存。正确的学习结论是认识记录与执行边界，而不是为演示边界调用写接口或本轮扩成治理开发。
6. 字面覆盖增加、claim支持变差：先分辨检索、生成和证据层，保留每题来源/输出/契约；不靠放宽验证或反复跑同题追分消除问题。

固定题集、字面匹配和规则护栏容易复现、解释和定位，代价是标注维护成本、顺序切分偏差及语义盲区。运行契约能减少不可比实验，但无法保证样本代表性、单变量变化或现场语料不变；这些需要实验纪律和独立证据。

## 默认离线动作与验证边界

拿一张纸完成三个动作即可，可分次做，不必向平台提交：按业务例子的三条候选算来源/Chunk两套指标；画出run→caseResults→report→Comparison→decision；在合成比较表旁写出暂缓原因及“若将来采用，什么条件触发回退”。回退条件可以是无答案误答增多或延迟超过约定预算，但须标明这是拟定标准，不是当前已配置规则。

沿上面四个方法逐个标记输入、返回和可能副作用；尤其不要执行第四个方法或start/resume/decide。Q7连接点是持久化、条件更新和事务边界；本课只核对保存SQL，未证明数据库隔离级别、锁等待或并发写行为。Redis缓存、Spring事务与Provider选择会影响真实实验，完整机制留给对应课，不在此处补造当前环境结论。

本轮核实四主要入口及其必要汇总/匹配辅助、Evaluator、ContractProvider、Store/Mapper局部和标注record；只检查文档链接、源码定位、结构和diff。未运行检索/回答评估、模型或tokenizer、SQL、服务、浏览器、导入、正式会话及代码测试。所有数值都是合成手算；未更新旧付费成绩、未判JRAG-008关闭，也没有升级本人能力。

## 五个闭卷追问

1. 为什么业务例子中MRR为0.5，Precision只有1/3？“相关”在哪两处使用了不同粒度？
2. 项目只返回一条正确Chunk时，Precision和nDCG可能都是1；还需要哪个指标防止误判完整召回？
3. compare与resume对契约检查有什么不同？为什么两个不同策略的contractHash可以不同却仍允许compare？
4. 护栏失败后调用decide会发生什么？ADOPTED、暂缓、线上回退分别在哪一层？
5. 字面要点全部匹配、claim为空且unsupported率为0，为什么仍不能宣布答案可靠，更不能证明本人掌握？

<details>
<summary>作答后再展开：对照源码的参考</summary>

1. 首个期望来源A在第2位，reciprocalRank=1/2；Precision按有标注的Chunk身份判断，三条只有A#2命中，因此1/3。MRR走expectedSources，Precision走isRelevant中的expectedChunks分支。
2. Chunk Recall会显示漏掉的其他期望Chunk；还应看多题分布、拒答和噪声。nDCG理想相关数受实际返回数约束，不能单独证明找全。
3. compare要求双方已成功、ID不同及数据集版本/split/语料hash/索引契约相同，不要求策略、Git或contractHash相同。resume将某次运行与当前同策略/split契约及题数比较，防止接着在另一条件下续跑。
4. decide调用compare验证资格，但没有读取其护栏布尔值，仍可能保存ADOPTED。枚举只有ADOPTED/REJECTED；暂缓是人工尚未采用，线上回退需要另有配置/发布动作，此方法未做。
5. contains只验证归一化字面包含；无claim分母为0时返回0，缺少证据不能转成零错误证明。需回看生成、支持和拒答等层；本人能力仍要求真实闭卷解释或操作。

</details>

## 下一课

按导航第19项进入“简历信息属于哪条生命周期”，不继续堆检索指标。拟定向读ResumeCenterService.save/switchCurrent、ResumeEvidenceAuditService.audit、ResumeJobMatchService.match，解释简历原文/版本、审计引文、JD用途及与知识文件的隔离；必要Store和DTO当课再核对。本轮仅定位声明，未读取这些方法正文。固定入口仍是[学习导航](00-学习导航.md)，材料进度与本人学习位置继续分开。
