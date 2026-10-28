# 导航第22项｜复习为何保存新attempt

> 2026-10-28，建议90分钟。22是全项目导航位置，不表示本人已学完前21项。源码基线 `77a0d3b40e1f02303b2591ea34d0b43f41e03d30`。本课只读源码及离线画图，不生成真实任务、不提交正式或复习回答、不调用模型、不写业务库。分数例子均为教学假设。

## 先从哪里开始

先读[上一课](21-会话提交版本追问与完成报告.md)的状态表，确认正式会话完成后，原回答和评价已经成为基线。再读本课60→75→72的业务例子，按“任务—attempt—比较”顺序看源码，最后才看评分证据和失败表。已有[项目答辩学习包](../../learning-packs/interview-guide/project/java-interview-rag-project-defense.md)第4节提供闭环背景，本课补足实际入口与边界。

前置只需要Java record/List/Stream、null与空列表的区别，以及SQL唯一键。总分的三项均分计算沿上一课复用；若不熟悉不可变快照与乐观并发，先回看上一课基础部分。本课不要求数据库准备、启动服务或按天补交练习。

| 阅读顺序 | 时间 | 目的 |
| --- | --- | --- |
| 起步、业务例子与对象关系 | 10分钟 | 分开原回答、任务状态与作答历史 |
| 基础原理 | 15分钟 | 理解追加记录、序号竞争、证据归属与比较基准 |
| 四个源码方法 | 25分钟 | 生成任务→提交attempt→持久化→重建比较 |
| 正常链、数据与差值手推 | 15分钟 | 看懂两次练习的分差、遗漏和汇总 |
| 失败与设计取舍 | 15分钟 | 分开幂等任务、并发费用、格式验证与语义正确性 |
| 离线动作与五问 | 10分钟 | 自选画关系图及解释，不代答正式会话 |

## 业务例子：原回答60分，练习后75分，再练72分

假设已完成会话S的第0题是“线程池拒绝后怎样恢复任务”，原评价总分60，遗漏为`[恢复条件, 重复执行]`。第1题虽然分数低，但gaps为空；第2题90分却有一个具体遗漏。生成复习任务时，第0和第2题有任务，第1题没有。规则是“有遗漏”，不是“低于某总分”。

第0题对应任务T。第一次练习总分75，相对原回答+15，相对上次为null，因为此前没有复习attempt。第二次72，相对原回答+12，相对第一次-3。最新、最好、相对原回答与相对上次回答，是四个不同问题；这里最好75，最新72。“比原来进步”和“比上次退步”可以同时为真。

任务T仍可以是PENDING。submitAttempt不会自动complete，也不修改原会话的答案、报告、version；手动complete又不要求先有attempt或达到分数门槛。COMPLETED表示任务被标记完成，不能据此认定能力已经掌握；已经标完成的任务也没有在submitAttempt中被禁止继续练习。

## 基础原理：保留历史，才能解释变化

### 三类对象与三种身份

原会话回答是正式基线；复习任务是“要复习哪一道、遗漏什么、计划何时”的工作项；attempt是一次新的回答及其评价。它们用sessionId、questionIndex和reviewTaskId关联，不能用更新原回答来代替保存练习，否则无法解释原分数、历史证据和退步。

任务ID用`sessionId + ":" + questionIndex`的UTF-8字节生成确定性UUID。同一题重复生成仍定位同一任务；attempt.id则每次新建随机UUID，attemptNumber从1开始。任务确定性去重与回答序号冲突是不同机制，也不同于导入任务的attemptId执行权：这里的attempt是学习记录，不是Worker fencing token。

Java record会复制列表并核验分差等内部约束，保证一个对象内部自洽；MySQL唯一键决定两个并发候选能否同时保存。两层验证各有职责，不能拿record构造成功证明数据库插入成功。

### 序号预检查不等于只调用一次模型

Service读取当前attempt列表，以`size+1`计算下一序号并比较expectedAttemptNumber。旧页面可在模型调用前被拒绝，但同时读到相同列表的两个请求仍可都评价。最终唯一键拒绝同一任务的重复序号，保留正式历史，不能撤销已经发生的模型调用或费用。它是冲突检测，没有返回同一结果的逐请求幂等重放契约。

### 比较必须固定基准，证据必须固定来源

“相对原回答”始终用正式评价；“相对上次”用最近一次复习评价。数值相减可由程序确定，但分数本身是模型输出。模型/Rubric/资料发生差异时，数学分差仍能算出来，却不自动代表同一测量条件下的能力变化。

当前回答引文应来自本次回答，历史复习回答仅供比较，知识引文应来自当前题保存的对应资料。能找到引文，只证明有限的文本归属，不能证明评分原因正确，也不能把代理写的示例当成本人的学习证据。

## 四个具体源码方法

下面四方法是本课主线；history、Evaluator、record和SQL为直接支持，按需要读取对应片段。

| 源码方法 | 输入与输出 | 对象职责及边界 |
| --- | --- | --- |
| [InterviewReviewTaskService.generate](../../src/main/java/com/javainterview/rag/interview/review/InterviewReviewTaskService.java#L51) | sessionId → 该会话已有及新建的任务列表 | 仅从已完成会话的非空gaps映射任务，不重新调用模型 |
| [InterviewReviewTaskService.submitAttempt](../../src/main/java/com/javainterview/rag/interview/review/InterviewReviewTaskService.java#L131) | sessionId、taskId、新answer、expectedAttemptNumber → 已保存的新attempt | 校验/加载历史、评价新回答、计算总分差、追加记录，不推进原会话 |
| [MySqlInterviewReviewAttemptStore.create](../../src/main/java/com/javainterview/rag/interview/persistence/MySqlInterviewReviewAttemptStore.java#L31) | attempt → 无返回值；失败抛异常 | JSON序列化并INSERT；数据库完整性异常转换为序号冲突 |
| [InterviewReviewTaskService.compareAttempts](../../src/main/java/com/javainterview/rag/interview/review/InterviewReviewTaskService.java#L227) | 原evaluation、有序attempt列表 → 比较列表 | 纯本地计算三维分差与遗漏集合差，不调用模型或更新任务 |

### 1. generate：遗漏映射为工作项

首先查会话，非COMPLETED直接拒绝。逐个读取答案，gaps为空就跳过；按answer.questionIndex找到原题，toTask保存题面、考察目标、原遗漏、改进建议和知识来源元数据，默认PENDING、plannedReviewDate=null。没有根据报告中最多5条gaps生成任务，而是读每题的完整评价。

[薄弱维度](../../src/main/java/com/javainterview/rag/interview/evaluation/InterviewSkillRubric.java#L33)取Skill Rubric中分数小于80的维度名称；若三项都不低于80，仍取最低分的一维，同分依次偏向技术、完整性、表达。它决定有任务后重点复习什么，不能替代“gaps非空才生成”的入口条件。

toTask保存的是当前RubricCatalog对应Skill的版本和维度，而非从原评价对象反推完整历史Rubric。任务和attempt的[知识来源record](../../src/main/java/com/javainterview/rag/interview/review/InterviewReviewKnowledgeSource.java#L8)只有source/version/chunkOrder/headingPath/similarity，没有完整正文；实际评价时会从会话当前题对象读取knowledgeSources正文，不是拿这份元数据重新查询最新知识。

[任务Store/Mapper](../../src/main/java/com/javainterview/rag/interview/persistence/InterviewReviewTaskMapper.java#L18)使用`ON DUPLICATE KEY UPDATE id=id`，DDL还约束sessionId/questionIndex唯一。重复generate不会重置原任务的状态、日期或快照。循环中途失败时前面创建的任务可能已保留；这个方法没有把整批循环包在一个新事务中。重试依靠逐题createIfAbsent补齐，不保证一开始就全有或全无。

### 2. submitAttempt：新回答与历史比较输入分开

按顺序读131–188行：

1. 检查attemptStore/Evaluator已配置，找到已完成会话；回答非空，strip后String.length不超过10000。这不是Token上限。
2. 按sessionId和taskId找任务，再读取已保存attempt列表；下一序号必须是列表size+1，否则抛冲突。这里没有校验任务必须PENDING，也没有自动改完成状态。
3. 通过task.questionIndex读取原答案和原题。把已有复习attempt的回答/评价全部映射为previousAttempts；首次为空。原正式回答未作为previousAttempts元素加入，只用于Java计算原始分差等基线，画像/题目/Rubric和原遗漏维度另有各自输入。
4. task.weakDimensions为空时使用当前Skill评价入口；非空则传任务保存的rubricVersion和weakDimensions。实际评价器两路都关闭动态追问。
5. 以本次overallScore减原overallScore，得到scoreDeltaFromOriginal；有既有attempt才计算scoreDeltaFromPrevious。生成UUID和创建时间，保存回答、evaluation、来源元数据及Prompt/Rubric/model标签，最后调用attemptStore.create。

[实际evaluateForReview](../../src/main/java/com/javainterview/rag/interview/evaluation/InterviewAnswerEvaluationService.java#L151)按保存版本选择Skill Rubric；[forVersion](../../src/main/java/com/javainterview/rag/interview/evaluation/InterviewSkillRubricCatalog.java#L11)目前只接受`interview-skill-rubric-v1`，不支持的保存版本会在构造Prompt前失败。weakDimensions为空的旧任务则走当前Skill分支，不是同一条历史规则解析路径。

要区分两个版本名：任务保存专项`interview-skill-rubric-v1`；attempt.rubricVersion取Evaluator的`rubricVersion()`，当前为通用标签`interview-answer-rubric-v3`，它不是任务专项版本的直接拷贝。Prompt和模型名称也是调用后由Evaluator getter取得的标签；本方法没有借这些字段先检查所有历史记录是否同契约，再允许计算分差。不要仅凭版本字段存在就宣称测量条件绝对相同。

### 评分证据辅助：格式合法后，仍要核查归属

[结构化评价路径](../../src/main/java/com/javainterview/rag/interview/evaluation/InterviewAnswerEvaluationService.java#L213)先Chat调用并转换draft，再校验回答及知识引文，最后生成evaluation。draft的三维评分为0–100整数，引文最多3条，强制非空文本等是结构约束，不是事实推理证明。

[validateAnswerEvidence](../../src/main/java/com/javainterview/rag/interview/evaluation/InterviewAnswerEvaluationService.java#L319)要求至少一条当前回答引文，strip/连续空白归一后做contains。若某句只在上次练习中出现、本次回答没有，模型拿它当当前证据会被拒绝。若相同句子也在本次出现，则可通过；校验不判断它的语义重要性或评分是否与引文一致。

知识资料非空就要求知识引文，来源编号从1计数，转成0-based定位，超范围或归一后引文不在对应content中就失败；没有资料时不允许伪造知识引文。knowledgeGrounded在这条评价链由题目资料是否非空决定，不能类比[RAG08](RAG-08-来源引用与claim支持的边界.md)的claim锚点/否定算法，不能解释为评分结论全已验证。

buildPrompt会放入本次回答、已有复习历史、当前题资料和Rubric，题库题还带bankContext参考答案/要点。历史目前整批拼接，没有在本次阅读路径按最近条数或Token预算截断；这与上一课会话SSE的最近6条摘要是两条不同路径。每次回答≤10000长度也不能保证不断追加的历史Prompt始终有界。

### 3. create：唯一键负责最后的序号仲裁

Store先把evaluation和来源元数据序列化，再执行[insertAttempt](../../src/main/java/com/javainterview/rag/interview/persistence/InterviewReviewAttemptMapper.java#L14)。[DDL](../../deploy/mysql/init/008_interview_review_attempt.sql#L19)的主键是id，另有`UNIQUE(review_task_id, attempt_number)`；因此即使两个请求各自随机UUID不同，同一任务同一序号仍不能同时保留。

序列化失败发生在SQL之前；DataIntegrityViolationException统一映射为“序号已被占用”，不能据消息倒推底层一定是这个唯一键，其他完整性异常也可能进入该catch。其他SQL异常并不一定转成409。Controller只把明确的InterviewReviewAttemptConflictException映射409，非法参数400，不存在404。

[attempt record](../../src/main/java/com/javainterview/rag/interview/review/InterviewReviewAttempt.java#L29)校验编号≥1、来源标志与元数据是否非空一致、分数范围、相对原/上次分差一致。它不证明记录在数据库，且没有把attemptNumber与前置列表在全局锁中一起检查。SQL列含evaluation_json与各分差，单条插入保存一份快照；本轮只读DDL，没有执行迁移或确认当前数据库索引。

### 4. compareAttempts：差值确定，遗漏比较有限

[findAttemptHistory](../../src/main/java/com/javainterview/rag/interview/review/InterviewReviewTaskService.java#L110)按任务读取历史，toTaskHistory按attemptNumber排序，拿第一/最新/最大分数，再调用compareAttempts。查询Mapper也按attempt_number排序；submitAttempt取最后一项作为“上次”依赖这份Store顺序约定，不以createdAt推断先后。

compareAttempts按三维分别计算相对原回答差值；首个attempt的三维“相对上次”是null，以后用上一attempt。不把第一次相对上次当成0或相对原回答。

遗漏比较先strip、把连续空白压成一个空格、转小写，再做集合包含：originalGapsStillPresent保留本次仍出现的原遗漏，originalGapsNotRepeated是原遗漏中本次没再出现的项，previousGapsNotRepeated是上次有而本次没有的项，newGapsSincePrevious是本次有而上次没有的项。首个attempt的previous基准在内部先设为原评价，因此首个“新增项”实际相对原遗漏；首个previousGapsNotRepeated则显式为空。

这不是语义聚类或修复证明。“重复执行”改写成“没有说明幂等重放”可能被识别成旧项消失、新项出现，尽管指向相同缺口；模型未再提到一项，也不等于本人已经补上它。

## 正常调用链与状态变化

```mermaid
flowchart TD
    S[已完成会话与原回答] --> G[generate 按非空gaps映射]
    G --> T[确定性任务ID createIfAbsent]
    T --> A[本人新回答与预期attempt序号]
    A --> P[读已有attempt并校验size加1]
    P --> E[无追问评价及引文校验]
    E --> N[构造新attempt及分差]
    N --> U[唯一键约束下INSERT]
    U --> H[查询历史 按序号排序]
    H --> C[本地比较 三维差值和遗漏集合]
    T --> M[单独complete或schedule]
```

图是静态业务关系，不是本轮操作记录。Spring storage的[Controller提交入口](../../src/main/java/com/javainterview/rag/interview/web/InterviewReviewTaskController.java#L92)只把路径参数、answer和expectedAttemptNumber交给Service；Java负责关联与状态约束，模型只返回候选评价。

| 步骤 | 原会话/原分数 | 任务状态 | attempt历史 | 相对原/相对上次 |
| --- | --- | --- | --- | --- |
| 会话已完成 | COMPLETED/60 | 尚无T | 无 | 不适用 |
| generate | 不变 | PENDING | 空 | 不适用 |
| 提交第1次，expected=1 | 不变 | 仍PENDING | 1:75 | +15/null |
| 提交第2次，expected=2 | 不变 | 仍PENDING | 1:75，2:72 | +12/-3 |
| 单独complete | 不变 | COMPLETED | 不变 | 不新增评价 |
| 重复generate | 不变 | 保留COMPLETED | 不变 | 不重置任务 |

若这里只有一个任务，history总任务数=1、已练任务数=1、attempt总数=2、improvedTaskCount=1。最后一项只统计“最新总分相对原回答>0”，不是与上次比，也不是全部薄弱点都消失。若另一个任务从未练习，其首次/最新/最好分等是null，不能把未练习当0分。任务完成状态也不是这些计数的判定依据。

离线再推遗漏：原遗漏`[恢复条件, 重复执行]`，第1次`[重复执行, 容量界限]`，第2次`[容量界限]`。第1次原遗漏仍出现=重复执行，原遗漏未再出现=恢复条件，新增=容量界限。第2次原遗漏未再出现为两项，较上次未再出现=重复执行，新增为空。这里描述评价文本集合变化，没有把“未再出现”改名为“已掌握”。

## 失败推演与取舍

下表来自静态可达路径，本轮没有制造故障或验证当前发生频率。

| 场景 | 停在哪一步 | 结果与恢复思路 |
| --- | --- | --- |
| 会话未完成 | generate/submit前置检查 | 不生成任务/不评价；继续本人原会话，不由代理补完 |
| 原评价gaps为空 | generate逐题跳过 | 低分也不自动产生任务；这是实现规则，不代表没有学习缺口 |
| 任务批量生成中断 | 循环内某次Store失败 | 可能已有部分任务；重复generate按稳定键补齐，不重置已有日期/状态 |
| 旧expectedAttemptNumber | 模型之前 | 返回序号冲突；刷新历史，核对是否已提交 |
| 两请求同时以expected=2提交 | 可都评价，最后唯一键拒绝一个 | 不覆盖已有attempt；可能重复费用，不把冲突自动改成expected=3再提交 |
| Rubric版本不支持/维度不属于规则 | Prompt组装 | 可能尚未Chat调用；定位保存任务与规则兼容性，不把所有异常归因模型 |
| 引用上次回答中的独有句子 | 评价返回后的当前回答归属校验 | 本次attempt不插入，远端调用可能已经发生；按实际错误纠正，不能扩大证据范围 |
| 序列化/数据库异常 | create阶段 | 评价成功不等于attempt保存；完整性异常消息可能概括过宽，需定位原因 |
| INSERT可能成功但响应丢失 | SQL/响应附近 | 先查已保存历史、序号与内容，不能凭网络错误判断一定失败并改新序号重发 |
| 同一缺口换了描述 | 本地历史比较 | 可显示旧项消失/新项出现；人工回看原文，不将集合差认定语义进步 |

追加attempt保留原始材料与回退轨迹，代价是存储、序列化、查询和Prompt历史随次数增长。findAttemptHistory按每个任务读取attempt，存在按任务数量增加查询次数的形态；这不是已经测到的性能瓶颈，本课不做压测、分页改造或新缓存。

任务快照维持“当时要复习什么”，再次generate不会更新旧任务；实际评价又用原会话题目资料，而非当前最新发布知识。这样有助保留基线，但不等于自动用新知识重评旧题。规则、模型、资料条件需要单独对照，分差不能孤立用于简历或能力证明。

基础连接：Java record/List/Stream承载快照与集合比较；Spring构造器注入与MVC异常映射组织边界；Q3/Q4连到先读后写的竞争与副作用，Q5连到历史/JSON/Prompt对象增长，Q7连到复合唯一键和单行插入，Q8连到评价日志成功与业务保存成功的差异。Redis在这条attempt序号仲裁里没有充当锁，RAG资料只是评价输入，不能拿缓存或grounded标志代替本人证据。

本轮四方法与直接支持均以静态代码为依据；未验证当前profile/数据库迁移、并发冲突、评分稳定性、真实Prompt长度或模型输出。今天缓存/工具周期复盘另记于[优化复盘](优化复盘.md)，不把本课推演自动变成开发需求。

## 默认离线阅读与画图动作

在纸上画S/Q0→T→attempt1/attempt2的关系图，把原回答60写在会话侧，75与72写在两个新记录侧；在任务上单独写PENDING/COMPLETED和计划日期，不画成“评分升高自动完成”的箭头。

再画两个请求同时读到一条历史、都准备第2次的时序，标出模型调用在唯一键仲裁之前。最后按本课两组遗漏列表做集合差，尝试将同一缺口换一种措辞，解释为什么结果可能变化。动作自选，不需要平台建任务、提交attempt或每天新作业；本人可以继续之前的RAG学习位置。

## 五个闭卷追问

1. 为什么90分且有gaps会生成任务，而低分但gaps为空不生成？重复generate会不会清空日期与完成状态？
2. 原60、第1次75、第2次72，相对原/上次各是什么？latest、best和improvedTaskCount分别代表什么？
3. 两个请求都带expectedAttemptNumber=2，为什么仍可能都花评价费用？数据库怎样避免保存两条第2次？
4. 如果本次没有某句话，模型能否拿上次原句当本次回答证据？引文校验通过又不能证明什么？
5. task COMPLETED、attempt分数上升、遗漏未再出现，分别是否足以证明掌握？任务的Rubric版本和attempt的版本标签是否相同？

<details>
<summary>作答后参考：先独立解释，再展开</summary>

1. generate按每题gaps是否非空筛选，不按总分。weakDimensions只决定已有任务的重点。确定性ID/唯一键及no-op重复写保留已有任务状态、日期与快照，不重置。
2. 第1次+15/null，第2次+12/-3；最新72、最好75。improvedTaskCount按最新相对原>0统计，此例算进步；不意味着比上次进步或全部掌握。
3. size+1预检查与最终INSERT之间没有序号预占，两个请求可都进入评价。DDL的review_task_id/attempt_number唯一键最终拒绝一个；不能靠换新序号自动重放掩盖冲突。
4. 不可以：当前证据必须在本次回答中，空白归一后contains，不在则失败。资料证据还要编号正确并存在于该资料content。文本归属不证明评分语义、技术结论或本人能力。
5. complete是独立标记；分数上升是某评价条件下的结果；未再出现是有限字符串集合差，都不是完整掌握证明。任务专项版本为interview-skill-rubric-v1，attempt取Evaluator通用rubricVersion标签，目前interview-answer-rubric-v3，不能混同。本人掌握仍需真实闭卷解释、画图或操作反馈。

</details>

## 下一课

下一正文为“导航第23项｜缓存如何避免返回过期知识”：从RedisRagAnswerCache.get/put、RagAnswerService.answerCacheKey/readCache切入，讲知识版本/索引契约/Prompt与历史如何构成键、TTL、失败旁路及不能保证的并发回源和配置变更边界。今天只为周期复盘核对这些局部，不将其当完整缓存课交付。固定入口：[学习导航](00-学习导航.md)。
