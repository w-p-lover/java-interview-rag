# RAG08：来源、引用与claim支持的边界

> 2026-10-22，建议85分钟，对应导航第16项。接续[RAG07：模型输入、Prompt、历史与预算](RAG-07-模型输入Prompt历史与预算.md)。默认离线阅读、画图和集合手算，不需要启动服务、调用模型或提交正式会话。材料发布与本人掌握分开，可分次学习。

## 先学哪里，前置知识是什么

本课目标：看到一句带来源编号的回答，能分开判断“编号指向哪里”“这一句有没有合法引用”“正文是否按当前规则支持它”，并说明SUPPORTED不能证明什么。

先读下节的两份资料和三句话，再读四方法中的`RagAnswerCitationValidator.validate`，最后进入`evaluateClaim`。前置只需知道：RAG07选出的最终sources决定本轮1..n编号；模型输出只是待验证字符串；引用和支持失败可能触发拒答或部分回答。不熟悉时回看RAG07的资料编号、[RAG06的回答出口](RAG-06-TopK阈值证据门槛与可靠拒答.md)，不必重读整个检索课程。

建议顺序：

1. 0–15分钟：业务例子与三个层次，区分事实、引用、支持与完整回答。
2. 15–30分钟：手推句后编号归属、集合覆盖率及否定例子。
3. 30–60分钟：沿四方法看引用状态→证据状态→部分正文，打开必要record对照字段。
4. 60–75分钟：画正常链和混合失败链，对照设计代价与验证边界。
5. 75–85分钟：关闭正文回答五问，再展开参考；不要求当天完成或在平台交作业。

## 业务例子：同样有引用，结果为什么不同

假设本轮最终sources只有两项，内容如下。它们是教学输入，不是本轮真实检索或模型生成记录：

| 编号 | 假设正文 | 用途 |
| --- | --- | --- |
| 资料1 | 取消只请求中断，工作线程需要协作退出。 | 解释取消与实际工作停止的区别 |
| 资料2 | 不能删除数据。 | 用极短语句演示否定冲突，不代表实际系统删除策略 |

模型给出三句：

```text
取消只请求中断，工作线程需要协作退出。[资料 1]
删除数据。[资料 2]
取消可以替代事务回滚。[资料 3]
```

第一句复制资料1正文，引用合法，正文锚点完全覆盖且本例无否定冲突，可按当前规则得到SUPPORTED。第二句编号存在，引用层通过，但删掉了资料2的“不能”，支持层会判为EVIDENCE_CONFLICTING。第三句编号3超出两份sources的范围，先判引用无效，不会拿它的正文去做支持比较。

若三句一起进入同步回答路径，`partialAnswer`可保留第一句，返回`grounded=true`的部分正文；第二、三句仍保留在claimEvidence里，sources仍是两份实际输入资料。这里的grounded表示本次保留内容通过当前规则，不表示三个要点都答好了。

## 基础原理：三个层次和一种覆盖缺口

| 层次 | 实际要问什么 | 当前实现能看到什么 |
| --- | --- | --- |
| 来源存在 | 本次生成输入到底给了哪些资料？ | 预算后的List<MarkdownSearchResult>，来源编号按位置生成 |
| 引用合法 | 每个被解析出的claim是否含范围内的编号？ | 生成字符串、分句正则、本轮sourceCount |
| claim支持 | 引用正文与这句话是否达到当前支持规则？ | 被引用来源content的单句或同块相邻两句、锚点、否定短语 |
| 整题完整 | 问题要求的定义、条件、异常和例外是否都覆盖？ | 这两个验证器没有把问题作为入参，不直接计算问题要点覆盖率 |

claim可以理解为一个可核对的事实断言。理想情况下，每句只表达一个原子结论，才能把证据明确归给那个结论；但本项目的claim是按字符规则切出的文本段，并不是模型已经完成的语义断言拆分。逗号连接的多个事实仍可能落在同一个段里。

“文本相关”比“逻辑支持”弱。例如“取消”“回滚”“删除”都出现在同段，不代表资料证明了三者之间的替代关系。真正的支持还依赖主体、条件、因果、范围与否定；词项覆盖只能近似捕捉其中一部分。用词面规则的优势是便宜、确定、可定位，不需要第二次模型裁判；代价是可能误接收相近错误句，也可能拒绝正确同义改写。

Java中的`Set`在这里表示“出现过哪些不同锚点”，重复出现同一个词不会累计覆盖率。交集用于统计共同锚点，`List`则保留引用次序和解析出的claim次序。`allMatch`在空集合上也会为true，所以引用验证还要求`!claims.isEmpty()`；不能仅凭“没有发现错误”就认定空答案通过。

`record`把判断结果表达成固定字段，内部列表用`List.copyOf`复制，避免调用方随意增删判断项。`RagAnswerEvidenceValidator`由Service直接new，引用验证器也由它直接new；这条链是本地Java计算，没有额外模型、数据库事务或远程证据服务参与。Spring负责外部Service装配，但不会自动证明这些启发式判断正确。

## 四个主要源码入口

核对基线：`b47864c927028456ceef7f1037652525edbed240`。本轮相关源码没有新增提交、暂存或工作区差异，仅定向读取本课方法及直接辅助逻辑。

| 方法 | 输入 → 输出 | 对象职责 |
| --- | --- | --- |
| [RagAnswerCitationValidator.validate](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerCitationValidator.java:18) | answer、sourceCount → RagAnswerCitationValidation | 切文本段，抽编号，给每段引用状态 |
| [RagAnswerEvidenceValidator.validate](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerEvidenceValidator.java:29) | answer、最终sources → RagAnswerEvidenceValidation | 串联引用层和逐claim支持层，形成总判断 |
| [RagAnswerEvidenceValidator.evaluateClaim](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerEvidenceValidator.java:39) | 一个claim及其编号、sources → RagAnswerClaimEvidence | 只查引用正文，选最高覆盖的句/相邻句，分类不足或冲突 |
| [RagAnswerService.partialAnswer](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:507) | 原回答、sources、判断、检索信息 → 部分结果或null | 只拼接SUPPORTED句，保留全部判断与资料 |

### 1. 引用validate：编号属于哪一句

引用格式匹配`[资料`、可选空白、十进制数字、`]`，例如`[资料 1]`或`[资料1]`。它不通过source文件名、标题或向量分数识别引用。合法范围是`1 <= n <= sourceCount`，随后正文才能用`sources.get(n-1)`取到对应来源。

CLAIM正则以中文句号、问号、感叹号、中英文分号和换行等为分界；英文句点`.`、逗号不是这条规则的断句符。句号后的同一行连续引用可跟随紧邻事实句，例如：

```text
取消只请求中断。[资料 1] 后续工作需要协作退出。
```

前一句带资料1，后一句没有引用，不能把前一句的引用自动借给后一句。若把资料1放到下一行，独立引用段会在去掉引用后变空而被跳过，不能跨行倒补前句的引用。换行和句后引用的区别也解释了为什么SSE必须等片段完整后再处理，具体缓冲逻辑留到下一课。

每个保留段得到一种引用状态：

| 条件 | 引用状态 | 下一层怎样处理 |
| --- | --- | --- |
| 没有任何匹配编号 | MISSING_CITATION | 映射成证据层CITATION_INVALID |
| 有编号，但至少一个超范围 | INVALID_CITATION | 映射成证据层CITATION_INVALID，覆盖率0 |
| 至少一个编号，且全部在范围内 | VALID_CITATION | 再比较正文支持 |

编号0会无效；数字大到无法parseInt时用Integer.MAX_VALUE作为无效值处理。一个claim内的重复引用保留为List，整个回答的已引/无效编号汇总用LinkedHashSet去重并保留首次出现次序。引用过两份资料不表示这两份都支持，只表示后续可以依次检查它们。

`hasClaimText`会忽略纯编号、空白、部分Markdown结构、固定不足句和以冒号结尾的段。它是文本过滤，不是“该段一定无事实”的证明。例如`取消无需协作：`会因末尾冒号不进入claim列表。若其余段都支持，同步成功路径返回的仍是原回答，不能声称原文每一个字符都经过了事实校验。这里只说明解析边界，不把合成句当作本轮已复现故障。

总引用valid还要求至少一个claim、无越界编号、所有claim状态均合法。只有编号或只有标题的回答，不会因为allMatch空集合为true而通过。

### 2. 证据validate：总通过需要两层都通过

它先调用引用validate，再为每个claim调用evaluateClaim，最后计算：

```text
evidence.valid = citationValidation.valid
                 且所有解析出的claim.status都是SUPPORTED
```

引用层的MISSING_CITATION和INVALID_CITATION到了证据层都合并成CITATION_INVALID；需要细分时应回到引用解析结果，而不是把它们当作相同成因。

RagAnswerClaimEvidence包含claim原段、sourceNumbers、status和anchorCoverage。当前结果没有返回最佳正文句的位置/原文，也没有逐字引文的独立字段；因此不应把本RAG验证器描述成“必须提供逐字引文并对照原文完全匹配”。其他业务评分或简历审计可能有不同引文契约，不能混用。

### 3. evaluateClaim：比较哪些正文，怎样算支持

先检查引用状态。合法才去除引用标签、抽取claim锚点，然后依次遍历被引用的每个来源content；不拿未引用的其他来源、标题路径、source文件名或历史问答补证据。

[anchors辅助方法](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerEvidenceValidator.java:132)对Latin标识符/数字先转小写，再按正则抽取；中文连续段取相邻二字组合，单个汉字也可成为锚点，部分常见二字词如“可以”“需要”“因为”被排除。它不是中文语义分词，也没有同义词模型；二字窗口还能跨词边界。例如“删除数据”得到“删除”“除数”“数据”，并不意味着“除数”在业务上真是这个句子的术语。

[sourceSentences](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerEvidenceValidator.java:84)按类似分界取正文段。每份被引来源里比较所有单段，以及每两个相邻段拼成的候选；不会把两个不同来源的句子拼成一个候选，也不会任意拼接三段。

覆盖率定义是：

```text
coverage = claim锚点与正文候选锚点的交集大小 / claim锚点数
```

claim无锚点时覆盖率为0。只以claim为分母，不是双方集合并集，也不是语义相似度或模型置信度。当前门槛是0.5，等于0.5可以通过覆盖阶段。

每个候选同时计算否定冲突，但[betterCandidate](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerEvidenceValidator.java:80)只按coverage严格更高才替换。相同覆盖时保留最先出现的候选，不会自动优先保留“无冲突”者，也不会聚合多份资料作一致性投票。

最终分类先后顺序：

1. 没有正文候选或最高coverage低于0.5 → EVIDENCE_INSUFFICIENT。
2. 最高coverage达标，但该候选检测出否定冲突 → EVIDENCE_CONFLICTING。
3. 最高coverage达标且未检测出冲突 → SUPPORTED。

注意支持层的“最高覆盖”与检索层的相似度、RRF名次不是同一指标。RRF只决定候选位置，coverage只衡量本次文字重合；二者都不能解释为答案正确概率。

### 用两个手算把门槛讲透

假设某claim锚点为`{alpha, beta, gamma, delta}`，候选正文只含`{alpha, beta}`：覆盖率2/4=0.5。如果没有检测出否定冲突，当前规则可给SUPPORTED，即使缺失的两个锚点实际上对应关键条件。这个集合是算法教学模型，不是本轮提取器运行结果。

再把claim改成六个不同锚点。资料1只有前两个，资料2只有接下来两个，即使同时引用两份，各自最佳候选仍只有2/6；算法不把跨来源四个锚点并成4/6。相反，若四个锚点来自同一块的两句相邻正文，就有机会通过两句组合达到4/6。引用多不等于证据自动可联合推理。

否定例子可直接按中文窗口推：claim“删除数据”锚点为`{删除, 除数, 数据}`；正文“不能删除数据”还包含`不能/能删`，但前三个全在，所以coverage=1。仅看覆盖会误判。[conflictingPolarity](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerEvidenceValidator.java:96)抽到否定后的短语“删除数据”，其锚点与claim重合达标，才把结果判为冲突。

这不是通用逻辑引擎：否定匹配只识别一组词（如不能、无法、没有、不会等）及其后1–24字符；双方否定短语只要有一对重合比例达1/3，就先认为否定对齐、返回无冲突。否则检查某方否定短语是否与对方整体锚点达到1/3。双重否定、否定作用域和多个不同条件可能超出规则能力；未检测到冲突不等于语义相容。

### 4. partialAnswer：删去什么，保留什么

同步answer拿到evidence.valid=false时，先尝试partialAnswer，再决定是否整段拒答。它收集所有SUPPORTED的原claim段；如果一个都没有，或者所有claim都SUPPORTED，就返回null。后者保护“无需过滤的集合”，不能把这个辅助方法当作任意回答归一化器。

真正混合状态下，SUPPORTED段以换行拼接，返回grounded=true，保留全部sources和全部claimEvidence，而非只保留参与正文的来源和成功判断。它不重新调用模型补写，不修正错误结论，不填补被删除的回答要点，也不自行重排来源编号。

这解释了业务例子的结果：正文只剩第一句；客户端仍能看见第二句冲突、第三句引用错误，来源2也仍在。显示“有依据”时必须理解这是当前规则下保留内容的状态，不能视为整题完整或绝对正确。

## 正常调用链与数据/状态变化

以下描述同步、缓存未命中且有有效来源的路径。检索和输入预算复用前课，不在本课重讲。

```mermaid
flowchart TD
  S[预算后sources和生成answer] --> C[Citation.validate: 分段及编号]
  C --> E[Evidence.validate: 逐claim调用evaluateClaim]
  E --> A{总valid?}
  A -->|是| OK[原回答 + sources + claimEvidence; grounded=true]
  OK --> CACHE[经cacheAndReturn并记录ANSWERED]
  A -->|否| P{有非空且非全部的SUPPORTED集合?}
  P -->|是| PART[拼接支持段; grounded=true; PARTIAL_ANSWER]
  P -->|否| FAIL[固定不足句; grounded=false]
  FAIL --> LOG[引用错误优先于冲突再到证据不足]
```

| 阶段 | 对象/状态变化 | 不能误解的地方 |
| --- | --- | --- |
| 引用解析 | answer → List<RagAnswerClaimCitation>，带引用状态/编号汇总 | 句子切分不保证原子事实拆分 |
| 正文比较 | 引用claim → List<RagAnswerClaimEvidence>，带coverage及四种证据状态 | 判断是本地规则，不是外部模型评分 |
| 全部通过 | 总valid=true → 原answer及全部判断，grounded=true | 验证器未接收question，不证明整题覆盖 |
| 部分通过 | mixed → 仅SUPPORTED正文，但保留全部判断/资料 | 本同步分支直接record后返回，未走cacheAndReturn |
| 没有可保留部分 | 返回固定不足句，grounded=false，仍保留来源/判断 | 日志按CITATION_INVALID→EVIDENCE_CONFLICTING→EVIDENCE_INSUFFICIENT分类 |

完整成功会走缓存写入辅助方法；当前同步部分回答分支在日志后直接返回，不能因为grounded=true就断言本路径一定缓存。SSE可能有自己的收口路径，下一课定向读取，不从同步逻辑推断全部接口相同。

验证对象的生成是内存计算；实际运行answer还会调用模型、读写缓存及记录召回日志。本轮没有执行answer，只对照源码画链，不做任何会话或业务库写入。

## 失败推演与设计取舍

| 场景 | 按当前源码推演 | 理由与代价 |
| --- | --- | --- |
| 有两份来源却引用资料3 | 引用无效，正文不做支持比较 | 先保证下标范围；无法替模型猜它原本想引用谁 |
| 句号前后分两句，只有一句带编号 | 无编号句失败，已有编号不向后传播 | 防止借用上句证据；格式变化可能使正确内容被拒绝 |
| 同义改写、数字条件变化或因果拼接 | 词面规则可能误拒或误接收，需实际样本判断 | 零额外模型费用、可解释；不具备完整语义蕴含能力 |
| 多份资料共同支持一个复杂结论 | 当前逐来源单/双句候选不能任意联合推导 | 有界比较便于定位；容易漏掉跨来源组合证明 |
| 两个最高覆盖候选并列，一个冲突一个不冲突 | 保留先遇到者，结果可能受正文/引用顺序影响 | 只按coverage排序，不做冲突优先级仲裁 |
| claim本身全都合法且支持，但少答了问题一半 | evidence.valid仍可能为true | 两个验证器没有question输入，不构成问答完整度评估 |
| 有支持/冲突/越界的混合结果 | 先保留支持部分，再返回PARTIAL_ANSWER | 继续提供可读内容；整体grounded不可替代逐项判断 |

这些局限用于理解现有设计，不自动变成每日优化清单，也不因此放宽门槛或更换校验器。对真实失败应先分层：是资料选错、编号解析错、支持规则误判，还是问题完整度缺口；之后才决定有边界的修复。今天不是每七天复盘日，不重列旧候选或跑JRAG-008付费样本。

本课也衔接Q4/Q5的表达：即使一句“取消会停止工作”带有资料引用，也要核对它究竟说的是Future状态、协作中断、外部IO还是实际副作用。规则可能没分清这些主体，人的源码解释不能把它们合并。理解本文不等于本人已掌握线程/JVM排查，仍需实际解释或操作反馈。

## 实现与验证边界

2026-10-22静态核实了四方法、句后编号规则、文本过滤、锚点/否定辅助方法、结果record与同步分支。没有模型裁判，没有本RAG路径的强制逐字引文校验，也没有对问题要点逐项完成度的验证。本课将既有[检索与证据学习包第三节](../../learning-packs/interview-guide/rag-ai/retrieval-evidence-evaluation-and-tools.md)展开为实际代码，并修正该节把本RAG规则概括成“逐字引文校验”的表述；没有引入外部素材或重新导入旧包。

本轮只做源码阅读、集合/中文窗口手推和文档链接/结构核对。示例是合成教学输入，未运行正则/支持测试、检索、异常注入或Chat/Embedding调用；没有真实误答率、通过率或性能测量。未查当前业务库/索引/正式会话、未启动服务，不把本课当作部署、浏览器或业务验收。算法启发式通过也不作为本人能力证据。

## 默认离线动作

先把业务例子三句话各圈出claim和编号，给资料列表画1/2两个格，再标第三句为什么不能访问第三格。将第一句引用移到下一行，预测状态变化；用源码的hasClaimText检查自己的理由。

然后在纸上画两个集合，手算2/4=0.5和各2/6的区别。把“删除数据”的三枚二字锚点列出，给正文前加“不能”，解释为何覆盖率仍为1而冲突判断改变。最后把三句话的判断送进partialAnswer，用不同颜色画出“最终正文”“全部claimEvidence”“全部sources”，说明三者为什么不再一一相同。

只需阅读、手推和画图，不创建题库、不自动导入、不提交本人正式会话。可任选一问口述作为今后反馈入口，不要求按课程发布节奏赶进度。

## 五个闭卷追问与作答后参考

先关掉正文和源码自行回答，再核对参考；这里没有替本人提交任何答案。

1. 来源存在、引用合法、claim支持与整题完整分别判断什么？为什么两个validate都通过仍不能证明整题答全？
2. `事实句。[资料 1] 下一句。`的编号属于谁？把引用移到下一行、只给纯引用或冒号结尾段，解析结果可能怎样变化？
3. coverage用哪个集合做分母，等于0.5能否过？两份来源分别命中2/6为什么不会自动合成4/6，同块相邻两句又有什么不同？
4. “不能删除数据”与“删除数据”为什么可能coverage=1却判冲突？最高coverage并列时会优先选无冲突者吗？这能代替语义推理吗？
5. 业务例子三句进入partialAnswer后，正文、sources、claimEvidence与grounded分别是什么？这条同步分支会因grounded=true自动写缓存吗？

<details>
<summary>作答后展开参考</summary>

1. 来源是本轮实际可见资料；引用层只确认被解析段有范围内编号；支持层比较被引正文的锚点与否定规则；完整度还需对照问题要点。两个验证器没有question入参，不能证明少答、答偏或遗漏例外都被发现。SUPPORTED是规则判断，不是事实真理。
2. 同行句后引用归紧邻的前句，不传给后句。引用独立到下一行时，纯编号段去除引用后为空被忽略，前句仍缺引用。纯编号/冒号结尾段可能不进入claim列表；没有任何claim的答案总valid为false。过滤文本不意味着其中绝无事实。
3. 分母是claim锚点数，交集2/4达到0.5可过覆盖门槛，仍要检查冲突。不同source分别比较，最高仍2/6，不合并其证据集合；同一source内允许相邻两句拼接，可能达到4/6。覆盖率不是概率、RRF或逐字匹配率。
4. claim的删除/除数/数据全在否定正文里，所以coverage=1；否定短语的相关锚点重合使它被判冲突。betterCandidate只接受严格更高coverage，相同则保留先遇到者，不优先无冲突。有限否定词与短语重合不能处理任意逻辑或语义作用域。
5. 只拼第一句，grounded=true，仍返回两份sources和三项claimEvidence（支持、冲突、引用无效），日志PARTIAL_ANSWER。这是混合集合中保留的部分内容；同步answer直接记录返回，未走cacheAndReturn，因此不能从grounded推断一定缓存。

</details>

## 下一课

接续正文已于2026-10-23交付：[RAG09：流式、同步、终态、截止与取消](RAG-09-流式同步终态截止与取消.md)，90分钟，对应导航第17项。沿`RagAnswerService.streamAnswer/callWithTimeout`、`RagAnswerController.stream`、`frontend/src/api/knowledge.ts`的`streamKnowledgeQuestion`，讲sources/delta/complete、句后引用分片等待、固定截止、取消及失败后来源保留；区分本地终止与远端停工，不把JRAG-008历史验收当当前运行结果。
