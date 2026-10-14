# RAG 01：从文档到回答的基础原理

> 2026-10-14。本人明确反馈 RAG 原理和底层是薄弱点；RAG 调整为当前学习主线。本文是已交付的第一课正文，建议 60–90 分钟，可自行分次阅读。零付费、零服务启动、零业务库写入；不需要先完成并发、MySQL 或 Spring 网课。

## 从哪里开始

先读本文“RAG 到底做了什么”与“两条链”，再看 [黑马 Spring AI 中文网课第21集：向量模型](https://www.bilibili.com/video/BV1MtZnYtEB3/?p=21)。接着读本课指定的 blog 四个方法。其他Java基础只在当前代码或原理卡住时补。

网课后续按 22 → 23 → 24 看，不要求当天全部完成：22是向量数据库和PDF处理，23在页面中叫“SpringAI-ChatGPT-读取PDF和向量搜索”，24叫“SpringAI-ChatGPT-实现ChatGPT应用”。页面原题如此，学习时关注知识库问答的数据链。每次只选一个环节；网课版本/API与自己的项目可能不同，不照抄依赖或部署配置。

## RAG 到底做了什么

RAG 是 Retrieval-Augmented Generation，即检索增强生成。用户提出问题后，应用先从自己的资料中找到相关内容，再把这些内容与问题一起交给大模型，让模型据此组织回答。

例如用户问：“你们项目的资料任务超时后，会怎样处理？”通用大模型可能知道一般做法，但没有天然读过当前项目的源码和约定。应用检索出项目关于取消、任务终态和恢复的资料，把它们放进本次请求的上下文，模型才有机会按项目事实作答。

RAG通常不修改回答模型的参数；新增资料主要更新检索侧的数据。它解决的是“把相关外部知识带入这一次回答”，不是证明模型永远不会编造，也不是把整份知识库长期写进模型记忆。

仅把问题发送给 ChatClient，是模型问答。先根据问题查资料，再把查到的内容加入模型输入，才形成基本的 RAG 闭环。数据库里的文章存在，不代表它已经完成向量索引或可被检索。

## 两条链：准备知识和使用知识

```mermaid
flowchart LR
  D[文章或文档] --> C[切成文本片段 Chunk]
  C --> E[Embedding 模型]
  E --> V[向量索引]
  C --> T[原文与元数据]
  Q[用户问题] --> QE[同一兼容检索空间中的查询向量]
  QE --> R[向量检索]
  V --> R
  R --> S[候选片段及其原文]
  T --> S
  S --> P[问题加上下文组成 Prompt]
  P --> L[回答模型]
  L --> A[回答与来源]
```

准备知识链一般在导入/文章处理时执行，可能需要多次外部调用。使用知识链在提问时执行。代码可能由 VectorStore 封装 Embedding 和搜索的调用，因此业务层未出现手写 embed 方法也不代表没有做向量化。

## 第一步：为什么切片

模型的输入长度、检索粒度和查询成本都有限制。把很长的文章整体作为一个检索单元，一处相关内容可能被其他主题稀释；检索回来整篇文章，又会占用大量上下文。

Chunk 是可以独立索引、召回的文本片段。太大可能主题混杂，太小可能失去定义、条件和结论。Overlap 是相邻片段共享一部分文本，主要减少边界切断带来的信息丢失，但会增加片段数、重复上下文和索引成本。

在 blog 中，buildChunkedDocuments 调用 splitContent，配置 CHUNK_SIZE=1200、CHUNK_OVERLAP=150。splitContent 使用 String.length()/substring，所以这里是 Java UTF-16 code unit 的长度，不是 1200 Token，也不能严谨地称为1200个中文字符。step=1050。以普通BMP文字构成的2200长度示例，窗口可写成 [0,1200)、[1050,2200)，第二块与第一块重叠150；这是说明切分机制的人工例子，不是运行结果。

每块除正文外还有 articleId、title、url、chunkIndex、chunkTotal。metadata帮助过滤、定位来源和关联原文章；如果只存向量而无法取回原文与来源，问答就缺少可读上下文和追溯依据。

## 第二步：Embedding 到底是什么

Embedding 模型把一段文本转换成固定维度的数值向量。向量坐标不是可以逐项翻译的关键词列表，也不是文章摘要；它是模型学习出的表示，使某些语义关系在向量空间中可比较。

“怎样防止缓存击穿”和“热点缓存失效时如何减少并发回源”，字面不同，却可能在合适模型的表示下比较接近。相反，编号、版本号、错误码或精确类名，有时更适合词项检索。

回答模型用于根据输入生成文本，Embedding 模型用于将输入表示成向量；它们在系统中承担不同职责。相同模型家族也不能因此认为两种接口可以互换。

文档向量与问题向量必须处于兼容的检索空间。只看维度相同不够，还要考虑模型/版本、预处理和检索度量契约。更换 Embedding 模型通常需要评估并重建文档索引；更换回答模型未必需要重建文档向量。

理解到这里就能开始读检索链，不要求先推导 Transformer、反向传播或训练一个 Embedding 模型。

## 第三步：向量库与相似度搜索

向量索引接收查询向量，寻找相近的已索引向量，返回对应文本和 metadata。Qdrant 是项目所用向量存储的技术选择；具体索引结构、过滤和距离配置要在后续课程读项目配置后说明。

余弦相似度是常见度量之一：cos(q,d)=(q·d)/(||q|| ||d||)。方向越相近，余弦值通常越大。点积、欧氏距离也是常见选择，分数方向与归一化方式不同，不能把所有搜索结果分数都当成同一概率。

举一个纯数学例子：q=(1,0)，d1=(1,0)，d2=(0,1)，余弦相似度分别为1和0。这只是解释度量的二维例子，真实模型维度和语义不能据此简化。

TopK=5 表示本次搜索最多取5个候选，并不表示五个都与问题相关，也不表示检索成功就有正确答案。Threshold表示接收/拒绝候选的某种阈值规则，具体规则取决于检索实现，不能不看配置就假设存在。

## 第四步：模型到底看到了什么

通常至少包括指令、用户问题和检索上下文。模型不是通过一个“向量数据库连接”自行浏览整个知识库；应用取出相关原文，并把它们组织到本次模型输入里。

blog 当前将检索结果的 text 用换行拼接，然后构造 Prompt：要求根据上下文回答，缺少答案就返回兜底，并注明文章标题。Prompt 是行为引导，仍需考虑检索错位、遗漏、矛盾、噪声和模型生成错误。

Token是模型分词后的计量单元，与字符数不同。上下文窗口需要同时容纳指令、历史、问题、资料以及模型/接口所需的输出预算；一味增大TopK可能引入噪声、重复和更高延迟，不是免费提高质量。

## 第五步：来源为什么不等于证据正确

blog buildSources 根据 title/url去重，形成展示来源。它说明哪些检索文档被返回到应用，不单独证明模型每句话都得到这些文档支持。

至少区分三个事实：来源是否存在；引用编号/格式是否有效；具体结论是否被该来源支持。你的 RAG 项目后续需要深入的是检索拒答、引用与claim校验等增强机制，而不只是在回答下面放几条链接。

## 四个真实源码入口

| 顺序 | 方法 | 先看什么 | 对应本课概念 |
| --- | --- | --- | --- |
| 1 | [AiArticleServiceImpl.buildChunkedDocuments](D:/IdeaProjects/blog/blog-springboot/src/main/java/com/ican/service/impl/AiArticleServiceImpl.java:114) | 正文如何切片；每个Document存哪些metadata | 文档、Chunk、来源 |
| 2 | [AiArticleServiceImpl.splitContent](D:/IdeaProjects/blog/blog-springboot/src/main/java/com/ican/service/impl/AiArticleServiceImpl.java:135) | 长度、overlap、step、substring窗口 | 粒度与边界 |
| 3 | [AiArticleServiceImpl.addDocumentsInBatches](D:/IdeaProjects/blog/blog-springboot/src/main/java/com/ican/service/impl/AiArticleServiceImpl.java:104) | 每批最多10个Document，交给VectorStore.add | 索引链封装边界 |
| 4 | [AiRagServiceImpl.chat](D:/IdeaProjects/blog/blog-springboot/src/main/java/com/ican/service/impl/AiRagServiceImpl.java:34) | TopK5检索、空结果、拼context、Prompt、生成、来源 | 使用知识链 |

当前 processArticle 会先生成摘要/标签并更新文章，再准备原文章内容的Document并add。这条方法里前面的摘要/标签是其他AI能力，不是Embedding；实际索引Document来自原content。本文不要求展开整个AI任务/MQ链。

VectorStore内部Embedding提供者、Qdrant配置和响应元数据仍需下一课定向核对；没有静态分析依据时，不声称当前采用某个特定向量模型、维度或HNSW参数。也不据add调用证明真实入库成功、重建无重复或旧向量已清理。

## 一个失败场景：最相近的内容仍然没有答案

假设问题是“新版服务的超时阈值是多少”，资料库只有旧版相关内容。检索仍可能返回相近片段。即使它们很相关，也未必能够回答新版阈值；模型若从旧值生成确定结论，就是有检索、有来源但答案不受当前事实支持。

blog当前显式处理检索异常、空结果、无文本和生成空字符串；这个方法里没有对“TopK候选虽非空但缺少答案”做程序化判定，也没有catch生成调用的异常。完整全局异常处理尚未核对，不能据此断言整个接口没有处理异常。

处理这个问题要分别考虑资料版本、过滤、召回质量、拒答规则、证据校验和生成行为；“多取几块”或“换个更强模型”不能保证修复。相关课程后面按单一问题展开。

## 本课讨论入口

围绕本文已有解释，可以自行讲四个问题，不要求立即提交正式面试回答：

- 入库时和提问时，Embedding分别作用在哪些文本上？
- Chunk、向量、metadata和模型上下文是同一种数据吗？它们怎样关联？
- 检索返回5个片段为什么仍然可能答不了问题？
- 更换回答模型与更换Embedding模型，对索引有何不同影响？

这里只提供学习讨论，不填写本人正式面试、不评分、不认定已掌握。

## 明确的外部学习入口

| 用途 | 入口 | 具体读/看什么 |
| --- | --- | --- |
| 中文视频主课 | [黑马 Spring AI + DeepSeek](https://www.bilibili.com/video/BV1MtZnYtEB3/) | 02认识大模型、06调用模型、10Chat快速入门按需；RAG主段21–24，15提示词工程只补概念 |
| 文档与切分 | [Spring AI ETL Pipeline](https://docs.spring.io/spring-ai/reference/api/etl-pipeline.html) | Document、Reader/Transformer/Writer与切分；再对照自己的parser/chunker |
| 向量表示 | [Spring AI Embeddings](https://docs.spring.io/spring-ai/reference/api/embeddings.html) | 文本→向量、接口职责；实现配置下一课核对 |
| 向量存储 | [Spring AI Vector Databases](https://docs.spring.io/spring-ai/reference/api/vectordbs.html) | add、similaritySearch、SearchRequest、metadata过滤 |
| 检索增强生成 | [Spring AI RAG](https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html) | 检索、上下文增强、生成的组件角色；暂不直接按最新Advisor示例重构项目 |
| 可选英语体系课 | [DeepLearning.AI：LangChain Chat with Your Data](https://www.deeplearning.ai/courses/langchain-chat-with-your-data) | 用于补文档加载/切分、向量与检索、问答流程；它是Python/LangChain路线，概念可迁移，不要求重学Python或搬到主项目 |

2026-10-14已核对中文视频官方账号页面与26集目录；官方文档页面均返回200且标题匹配。英文课只确认页面可访问与课程标题，本次未逐课核验内容、字幕、免费/订阅政策或账号要求。中文媒体完整播放与登录限制未验收。不承诺永久免费，不因当前学习调用模型或购买服务。

## 后续学习顺序与内容状态

| RAG学习单元 | 解决的问题 | 主要实现桥梁 | 状态 |
| --- | --- | --- | --- |
| 01 | RAG两条链，Chunk/Embedding/检索/生成如何连接 | blog上述四方法 | 本文已交付 |
| 02 | 文档结构、Token与切分为什么影响回答 | blog简单窗口 → RAG parser/chunker | 待编写；仅定向核对相关方法 |
| 03 | Embedding、相似度、模型维度、ANN/HNSW原理与过滤 | VectorStore配置/查询 → 项目Qdrant适配 | 待编写 |
| 04 | Dense、倒排/BM25、Hybrid、RRF为什么互补 | MarkdownHybridSearchService相关方法 | 待编写 |
| 05 | TopK、阈值、无答案、噪声与Hard Negative | 项目拒答/检索日志 | 待编写 |
| 06 | 上下文、Prompt、SSE、超时、来源与claim | RagAnswerService及证据校验 | 待编写；JRAG-008仍仅符合条件才开发 |
| 07 | 文件版本、任务attempt和索引generation | importer/indexer/TaskService | 已有入门材料，RAG视角正文待深化 |
| 08 | 怎样证明检索、回答、证据和延迟改善 | 实验/评估与DEV/HOLDOUT | 待编写，不安排付费跑分 |

这是知识依赖与教材建设规划，不是8天日程。本人可在具体环节停留或跳到关心的主题；无本人反馈不提升掌握级别，后续教材仍持续建设。Java/Spring/MySQL/Redis/JVM作为RAG相关解释的支撑，不再先安排完整后端课阻挡进入RAG。
