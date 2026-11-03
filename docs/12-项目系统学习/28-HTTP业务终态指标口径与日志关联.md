# 导航第28项｜监控如何判断真实失败：HTTP、业务终态、指标口径与日志关联

> 2026-11-03，90分钟，可分次阅读。第28项是全项目教材位置，不代表本人已完成28课。本文沿源码讲解并离线手算；没有启动服务、请求监控接口、查询业务库或采集运行指标，不新增本人掌握证据。

## 先从哪里学，前置知识到什么程度

先读下面的三条业务现象，再看“基础原理”和四方法；不要先背Actuator、Micrometer、MDC的名词。若不熟悉资料任务，复用[知识导入第01课](01-项目全貌与知识导入.md)的提交→排队→执行→终态；若不熟悉RAG兜底，只补[RAG09](RAG-09-流式同步终态截止与取消.md)的complete/超时段；缓存读取边界复用[第23课](23-回答缓存版本键TTL与故障旁路.md)，无需重复读全课。

前置只要求知道HTTP响应码、Java方法返回与异常、异步任务会在入口返回后继续运行。数据库事务与version/attempt条件保护复用[第26课](26-Spring事务模板代理与跨存储边界.md)和[第27课](27-MySQL快照当前读版本条件与锁等待.md)：原子写入解决业务状态一致性，观测数字负责解释状态变化，两者不能互相代替。

建议顺序：0–10分钟区分三层结果；10–30分钟学习Counter/Timer/标签并手算窗口；30–50分钟读四方法、正常链与状态表；50–70分钟推演HTTP200、任务超时和缓存故障；70–80分钟画证据图与MDC线程边界；80–90分钟闭卷回答五问，再展开参考。默认只读和画图，不要求今天全部学完或提交正式练习。

## 同一个“成功”，为什么会有三种答案

用户上传资料后拿到202，页面能查询到taskId，但任务稍后因解析或下游问题变FAILED。另一位用户问FutureTask取消，接口返回200且有正文，结果却是TIMEOUT、grounded=false、保留命中来源。管理员打开观测页，发现请求失败率不高，任务running为0，缓存BYPASS也为0。

这些数字不矛盾。入口202证明请求被接收，不证明导入完成；HTTP200证明响应按该HTTP协议完成，不证明回答可靠；逻辑running为0不证明线程都已释放；BYPASS为0也不证明Redis始终健康。

| 层次 | 要回答的问题 | 本项目可查的对象/信号 | 不能直接推出 |
| --- | --- | --- | --- |
| HTTP请求 | 请求怎样结束、何时结束 | 路由/outcome计数、请求Timer、X-Request-Id | 异步任务最终成功、模型回答可信 |
| 业务状态 | 任务/会话是否完成、为何失败 | taskId/attemptId/status/errorType，RAG结果和日志状态 | 数据持久化一定与指标同步，线程已退出 |
| 回答证据 | 返回文本是否受资料支持 | grounded、来源、引用/claim校验、PARTIAL/TIMEOUT | 全部原始陈述可信、用户已经学会 |
| 容量与依赖 | 是否还能接新工作、下游是否拖慢 | 实际active/queue、拒绝/超时、下游与线程证据 | 单靠HTTP均值即可判断根因 |

这是Q8的主线：先定义观察对象和成功，再选择指标和证据。Q3/Q4接线程、条件终态与Spring回调；Q7接SQL当前状态；Q5将在下一课解释线程栈/GC。缓存和RAG统计不替代MySQL约束，也不替代本人作答。

## 基础原理：计数、时间和标签各自怎样工作

### Counter是累计事件，Gauge是当前量

Counter适合记录“请求完成一次”“缓存MISS一次”等事件，在同一运行序列中单调累加；进程重启或Registry更换会改变计数基线。累计300次不能直接叫300QPS。观察60秒窗口应先取两次读数之差，再除以60；跨重启直接相减可能为负，需识别重置。

排队数、执行中数量可增可减，语义更像Gauge。但本项目任务指标是AtomicLong字段和snapshot DTO，并非这些字段都已注册成Micrometer Gauge。Java原子变量保证单次增减/读取安全，不保证七个字段一起形成事务快照，也不使它们成为数据库持久状态。

累计事件不能全部相加：一个超时任务同时属于failed和timedOut，一个提交失败可能同时记rejected和failed。它们是交叉分类，而非互斥的订单状态桶；`failed+timedOut`不是唯一失败任务数。

### Timer记录完成耗时，平均值看不到所有慢请求

Timer记录次数、总耗时等统计，Timer.Sample在入口起计时、终结时stop。额外Counter在这里负责分outcome，不能再与Timer次数相加为总请求量。仍在处理、尚未stop的请求不会贡献已完成耗时，因此系统卡住时“完成样本均值稳定”不证明用户没有持续等待。

假设100个已完成请求中，95个100ms、5个10秒：总耗时59,500ms，平均595ms。平均不到一秒仍可有5%的用户等十秒。分位数描述有序延迟分布，P95/P99需要足够样本及明确窗口/算法；不能由平均值和max反推出。不同实例的P99也不能简单平均为全局P99。

当前概览按`Timer.totalTime / request Counter总数`算均值，不是直接用Timer.count；正常每次终结两者各记一次才有对应关系，更新/读取并发时可有短暂差异。Timer.max应按具体实现的时间窗口最大值理解，不承诺进程历史最慢；窗口过期可能归零。本项目没有在这四方法中配置/返回P95、P99或直方图，不能把max当P99。

### 低基数标签保留可聚合维度，日志保留个体线索

每个指标名与标签组合形成一组时间序列。若20个路由×3种outcome×2实例，单个请求Counter已有至多120组组合；再把每次随机requestId加进去，序列数量会随请求数增长，内存、存储与查询成本也增长。Timer及其导出样本还会有自身组合，不能只看一个数字估全部成本。

本项目用`GET /api/.../{id}`这种路由模板作operation，不用真实UUID；outcome只有SUCCESS/CLIENT_ERROR/SERVER_ERROR。requestId、taskId、问题全文更适合必要且脱敏的日志/事件上下文，不能随手加入指标标签。问题正文、简历正文、密钥和完整认证对象也不能为排障而批量复制进日志。

### SLI要定义分母，SLO不是一个现成失败率字段

SLI是对用户体验的测量规则，如“某窗口内，在预算内返回可靠结果的合格请求比例”；SLO是对此规则的目标，SLA是对外约定。应先定义合格请求、成功、时间窗口及正确拒答/部分回答/容量拒绝怎样处理。业务没有资料时正确拒答不应机械等同程序故障；无请求是无样本，不是可用性100%的证据。

概览当前把4xx与5xx都算failure，适合观察接口结果分布，却不能直接作为排除正常参数错误后的服务可用性。仅有开发静态代码，没有生产样本、采集窗口与告警验证，不能据此承诺99.9%、生产错误预算或自动熔断。

## 四个主要方法：输入、输出和真实统计对象

核对基线`10346cc1992c42efeb37d36f92a36dcff46c2568`及当前工作区；相关Java/配置无新增修改。只以这四入口为主，任务Service、结果record和配置是直接支持。

| 主要方法 | 输入→输出 | 职责与数据变化 | 解释边界 |
| --- | --- | --- | --- |
| [BusinessRequestMetricsFilter.doFilterInternal](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/observability/BusinessRequestMetricsFilter.java:44) | request/response/filterChain→继续过滤链、可能抛异常 | 生成UUID写X-Request-Id/MDC，开始Sample；同步直接终结，异步注册监听器 | 只过滤/api/；HTTP终结不等于异步业务成功或证据成立 |
| [BusinessObservabilityService.overview](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/observability/BusinessObservabilityService.java:43) | 无显式参数，读注入的Registry/任务/检索/反馈Store→Overview | 按operation累计请求/失败，配耗时，组合缓存、任务、Dense/Sparse及最近反馈摘要 | 当前实例的混合摘要，非跨实例/跨库一致性快照或固定时间窗口报告 |
| [KnowledgeDocumentTaskMetrics.failed](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskMetrics.java:27) | 无参数→void | running正数减1、failed加1；由调用方决定何时调用 | 无taskId/attemptId，无法自己判断哪个任务结束，非SQL状态机 |
| [MicrometerRagAnswerCacheObserver.miss](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/persistence/MicrometerRagAnswerCacheObserver.java:32) | 无参数→void | 增加`java.interview.rag.answer.cache{outcome=MISS}` | 只记调用者判定的MISS，不探测Redis，也不推断原因 |

## 正常调用链与状态变化：何时才记一次

### HTTP入口与终结

Filter先写响应头、设置当前线程MDC并开始Timer。同步过滤链正常返回后调用[RequestCompletion.complete](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/observability/BusinessRequestMetricsFilter.java:80)。它用AtomicBoolean CAS保证**这个completion对象**第一次终结才写指标；不是业务请求幂等或数据库唯一键。

没有failure参数时按response.getStatus分类：>=500为SERVER_ERROR，>=400为CLIENT_ERROR，其余为SUCCESS，因而202/3xx也进入SUCCESS。过滤链向外抛IOException/ServletException/RuntimeException时，本方法传failure，指标分类取500；这是**指标使用的状态**，不是在这里显式把响应码改写成500。已由Controller/Advice处理为400/409的返回走正常链，再按实际响应状态分类。

Counter按operation+outcome加1，Timer只按operation记录耗时。operation取HandlerMapping最佳匹配模板，没有模板用固定`METHOD /api/unmatched`。不是任意原始URL，也不是只看Controller方法名。

```mermaid
sequenceDiagram
    participant U as 调用方
    participant F as 请求Filter
    participant B as Controller与业务
    participant M as 当前实例指标
    U->>F: /api/请求
    F->>F: 新requestId、MDC、Timer.Sample
    F->>B: filterChain
    B-->>F: 响应，或开启Servlet异步
    alt 同步
        F->>F: complete，CAS首个终结
    else 异步
        F->>F: 注册AsyncListener，等完成/超时/错误
        F->>F: 首个回调complete，CAS首个终结
    end
    F->>M: Counter+1，Timer.stop
    F-->>U: X-Request-Id与响应
```

图表达代码意图和常见单次异步生命周期，不是当前容器运行验收。onTimeout先调用complete时，后来的onComplete不能覆盖计数；错误/超时回调到来前的在途请求仍未入完成统计。onStartAsync为空，没有实现新一轮异步周期的监听器重注册；不能外推为所有Servlet多轮异步都覆盖完整。

### 一条资料任务怎样从接收到FAILED

直接支持：[KnowledgeDocumentTaskService.execute](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskService.java:145)、[timeout](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskService.java:185)及[failSubmission](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskService.java:208)。复用已核task/attempt条件写，不重读Importer全部分支。

| 时点 | 持久状态/控制 | 本实例指标变化 | 与HTTP的关系 |
| --- | --- | --- | --- |
| 新提交并登记 | 创建task/attempt，安排超时与FutureTask | submitted使queued+1 | 提交入口可能很快返回202 |
| Worker成功markRunning | 条件写RUNNING，旧attempt不应推进 | started使queued正数减1、running+1 | 提交请求可能早已结束 |
| 处理抛RuntimeException | 先争取completion guard，再markFailed成功 | failed使running正数减1、failed+1 | 不会回头把已返回202改成500 |
| 正常完成且markSucceeded成功 | 保存成功终态 | running正数减1、succeeded+1 | 不等于每个HTTP读任务请求都“完成一次任务” |
| 超时争取终态成功 | markFailed(TASK_TIMEOUT)，cancel(true)、尝试移队列 | timeoutTask使queued/running分别正数减1，failed+1、timedOut+1 | 逻辑终态先于物理线程退出也可能发生 |
| 提交异常且markFailed成功 | failSubmission归档失败 | rejected再failed，两类都加1 | 不是两个不同失败任务 |

CAS guard与SQL条件写负责终态竞争；failed自身没有这些条件。一个异常如果没赢guard或没更新持久状态，不应从此路径再加failed。反过来，恢复扫描中某些markFailed分支没有相应metrics.failed调用；因此累计failed不是运行库所有FAILED任务的COUNT。

还要看实现粒度：这些数不按taskId归属维护。timeoutTask同时尝试减queued和running，提交失败的failed也会尝试减running；如果同时有其他任务，不能证明每次被减掉的都是本任务对应的槽位。正数截断只能避免负数，不能校准真实数量。恢复schedule也没有统一重放submitted，重启后字段从零开始。因此这组queued/running应作为逻辑计数线索，不能等同数据库状态清点或真实池占用；本课解释现状，不修改指标实现。

## 概览怎样算数，哪些数不能混在一起

[overview Controller](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/observability/BusinessObservabilityController.java:21)暴露`GET /api/observability/overview`。Service遍历请求Counter，按operation合并所有outcome；非SUCCESS都加failure。之后找Timer填总耗时/max，按operation排序返回请求数、失败数、失败率、均值、max。

假设某operation读到100个完成请求，其中6个CLIENT_ERROR、2个SERVER_ERROR，总耗时59,500ms；本次概览为requestCount100、failureCount8、failureRate0.08、average595ms。max取Timer当时的窗口值，不一定仍保留前面那五个10秒样本。

60秒后同一实例、未重置的Counter变成请求130、失败11，则窗口流量`(130-100)/60=0.5次/秒`，窗口失败率`(11-8)/(130-100)=10%`。概览累计失败率却是`11/130≈8.46%`。这些数字回答不同问题，不能把累计比例标成“最近一分钟失败率”。窗口无增量时分母0，只能说明没有完成样本。

| 概览字段 | 从哪里来 | 口径与限制 |
| --- | --- | --- |
| requests/failures/average | 当前Registry的Counter与Timer | 非固定滚动窗口；重启/Registry变化需重建基线，4xx也计失败 |
| maxLatencyMillis | Timer.max | 具体实现的窗口最大，不是P99或进程历史最慢 |
| cache.hit/miss/bypass | 缓存Observer三个Counter读取 | 当前计数不代表Redis服务健康，也不是单次回答完整成本 |
| tasks | AtomicLong snapshot | 多字段逐个读，逻辑而非持久/物理池快照 |
| retrieval.dense/sparse | 两个Deadline.snapshot | active/queue来自相应ThreadPoolExecutor，completed不是可靠回答数 |
| feedback | findRecent(100,null,null)再分组 | 最近至多100条样本，不是总反馈量、固定时间窗口或全体用户满意度 |

检索直接支持：[KnowledgeRetrievalDeadline.snapshot](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/vector/KnowledgeRetrievalDeadline.java:74)。没有ThreadPoolExecutor可用时容量/active等返回0；不能一律解释成“无压力”。有池时active和completedTaskCount也是执行器统计：任务执行器完成一次可能是FutureTask内部捕获异常或已取消任务的run结束，不等于成功生成答案，timedOut/rejected也不是互斥终态分桶。

反馈支持：[Mapper.findRecent](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/persistence/RagAnswerFeedbackMapper.java:19)按id倒序LIMIT。若反馈库当前不可读，概览这个方法没有局部catch把它改成空样本；可能整个概览请求失败。它是内存指标与Store读取的组合，不是“只读内存所以永不依赖数据库”。本课没有实际请求接口或查询反馈。

各Counter、Timer、任务、检索和反馈先后读取，generatedAt也不赋予它们同一数据库快照；Counter记录与Timer.stop也不是原子一组。在并发流量下，比例/均值只能按当前近似快照解释。当前固定标签下通常每operation一组Timer；Service若遇到额外标签拆出多个同operation Timer，其total/max赋值是覆盖，非跨维度求和/取最大。不能把此代码说成已实现任意标签、跨实例聚合器。

观测接口本身也在/api/范围内；本次overview先读取数字，之后Filter才给这个请求记完成，因而不能拿返回的totalRequests要求“必须已经包含本次自己”。周期轮询也会贡献观测接口流量，需按operation解释。

## 三个失败推演：数字正常，业务为什么仍可能有问题

### 一：HTTP200、TIMEOUT与证据不足

假设RAG请求以HTTP200正常返回TIMEOUT、grounded=false及可读来源。Filter只见200，无异常传入complete，就记SUCCESS；业务结果仍表示生成未按预算完成。部分回答即使有grounded=true，也只表示保留内容满足相应校验，不能把丢弃的原始claim或完整回答算作全部可靠。

沿[RAG09](RAG-09-流式同步终态截止与取消.md)已有结果/终态读日志：[RagRetrievalLog](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagRetrievalLog.java:7)包含status、grounded、sources、elapsedMillis、errorType和Prompt版本，但没有HTTP requestId字段，也不是检索/生成/校验每段耗时的完整trace。它能缩小业务失败层次，不能仅凭时间接近就把两条记录确认成同一请求；也不要假定每个失败一定成功落日志。

既有[观测学习包第六节](../../learning-packs/interview-guide/project/observability-error-governance-defense.md)记录2026-10-10一次历史TIMEOUT和PARTIAL案例，只能当历史现象，不当当前服务结果、生产事故或本人经历。材料中的浏览器、题库/会话与代理演示路线不在今天默认动作里。

### 二：failed/timedOut增加，running下降，线程仍可能满

任务超时后逻辑状态可FAILED；FutureTask.cancel(true)只是请求中断。若外部I/O不及时响应，Worker仍可能持有线程和连接，不能看到逻辑running=0就继续大量提交。应对齐真实池active/queue与连续线程栈、下游耗时；不能把Dense/Sparse池的active直接当作knowledge-task池active，它们是不同池。

本课没有采集线程栈；下一课再从[资料执行器配置](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskExecutorConfiguration.java:11)与任务schedule/timeout解释实际线程、Future和内存保留。源码默认2线程/队列8只是配置事实，不宣称当前运行容量或压测吞吐。

### 三：Redis故障后回源，MISS增加而BYPASS不增加

复用10-28复盘和[缓存课](23-回答缓存版本键TTL与故障旁路.md)事实：上层[readCache](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:556)拿到Optional.empty就调miss，只有RuntimeException逃到它才调bypass。而[RedisRagAnswerCache.get](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/persistence/RedisRagAnswerCache.java:25)已把读取/反序列化Exception吞成empty。故空键与这类故障都可能表现为MISS，上层恢复检索/生成，BYPASS为0不证明Redis无故障。

Observer.miss只是Counter.increment，没有错误类型或Redis探测逻辑。命中率`HIT/(HIT+MISS)`要讲清是否只针对实际查缓存的样本，BYPASS怎么处理、哪些请求没进入读缓存；也不包含PUT成功率。缓存读取故障与模型失败/证据不足是不同层级，不能按MISS大就重试昂贵模型。沿用既有候选，不新增开发或重复做优化复盘。

## MDC为什么不是全链路追踪或幂等键

MDC给当前线程的日志上下文附加键值；日志输出是否实际包含该字段，还取决于日志配置。Filter为每次入口生成UUID，不读取客户端幂等键；`X-Request-Id`只是诊断线索，不是session request_id，也不自动防重复写或重复费用。

同步路径在complete和finally清requestId。异步入口若isAsyncStarted仍为true，finally不清；回调complete清的是**执行该回调线程**的MDC。入口线程与回调线程可以不同，所以不能据此证明入口池线程已清理，或任意Worker自动有该requestId。onStartAsync空实现也不补传播。CAS只防计数重复，不能解决ThreadLocal跨线程的传播与清理。

Java线程池复用线程，跨线程关联通常需要提交时复制必要上下文，执行前保存原值/设置，finally恢复原值；CallerRuns可能复用调用者线程，单纯clear会丢掉调用者原上下文。这里只解释机制，现执行器没有据此实现完整传播。复制MDC也不能把JDBC事务带进Worker，更不是trace/span或可信权限主体。

业务日志表各有自己的request/task标识；不能因为都叫requestId就假设与HTTP头一一相同。排查时先确认字段来源、关联方式和时间窗口，缺少关联则明确“尚未证实同一请求”。不采集正文/认证对象来弥补关联缺口。

## 设计取舍、排查顺序与实现边界

路由模板+有限outcome控制序列数量，代价是个体错误细节留给日志；统一HTTP终结便于统计，但吞异常兜底和异步业务需要另看终态。CAS可防一个请求完成对象被超时/完成回调重复计数，代价是首个事件之后不能靠第二回调改写口径。内存快照便宜，但重启、多实例和并发读取会限制解释范围。

正常排查先固定operation、实例、时间窗口、样本数及用户实际现象，区分4xx、容量拒绝、5xx、业务TIMEOUT、证据不足，再对齐请求量/完成耗时/在途、任务终态、真实池与下游。需要SQL锁证据时用第27课的计划/等待两条线，需要线程/GC证据时用下一课。不能只改timeout、加线程、重试模型来制造“恢复”。必要恢复应有明确预算、可观察收口条件；今天不执行恢复动作。

[application.yml](D:/IdeaProjects/java-interview-rag/src/main/resources/application.yml:67)仓库配置暴露health/info/metrics，health细节never，application固定标签。它不证明Prometheus/Grafana已部署、分位数已抓取、告警已生效或完整分布式追踪已接通，也不自动解决权限/外网暴露。这里不检查环境、不改配置。

本课证据只有当前源码/配置、既有历史记录和离线算例。未验证Servlet容器异步回调/日志格式、运行Registry实现/重置、生产SLO、真实计数一致性、Redis故障、线程泄留或吞吐。它教会按口径解释现状，不是生产监控验收或本人能力认证。

## 默认离线动作：把一条失败连成证据图

在纸上画四列：HTTP、业务状态、物理资源、证据。以“提交202→任务超时FAILED→running下降但Worker仍可能占用”为例，分别写requestId/taskId/attemptId，标出哪些字段没有自动关联。把数据库条件终态圈起来，把进程内计数另画一圈，不能用同一个原子框包住它们。

再为“200+TIMEOUT”标Filter SUCCESS、RAG status/grounded及来源；为“Redis读错→empty”标MISS，不把BYPASS填1。手算100/8到130/11的60秒窗口，旁边写0.5次/秒、10%窗口失败率、8.46%累计失败率，并写出这些比例仍非业务可用性SLO的原因。

最后画入口线程A与回调线程B各自的MDC格子，标put发生在A、remove可能在B，解释为什么CAS不能替代传播/清理。不启动服务、不轮询监控、不导入/建题、不代答本人会话。

## 五个闭卷追问

1. 资料提交202、RAG返回200、任务成功和grounded各证明什么？怎样定义一个有分母和窗口的业务SLI，为什么当前failureRate不能直接承诺99.9%？
2. Counter与Timer怎样合作？100/8到130/11的60秒窗口，QPS和失败率各是多少？平均595ms、max归零、无完成样本为什么都不能证明没有慢请求？
3. Filter什么时候记一次、operation从哪里来、异常参数怎样影响分类？异步超时后完成、观测接口自己计数及MDC跨线程有什么边界？
4. failed方法怎样改字段，谁负责task/attempt终态条件？为什么failed/timedOut/rejected不能简单相加，逻辑running、数据库RUNNING和实际active也不能当一个数？
5. Redis读取故障为什么可能计MISS？概览的反馈样本、检索completed、额外Timer标签及requestId日志关联各有哪些限制？排障时还缺什么运行证据？

<details>
<summary>作答后参考：先说清自己的判断，再展开</summary>

1. 202是接收、200是HTTP结果；任务终态说明对应attempt业务处理结果，grounded说明相应资料支持校验结果，均非本人掌握。SLI先定义合格请求、可靠/及时/拒答策略和窗口；当前failure混4xx/5xx且累计，无固定窗口/生产样本，不能直接当正式可用性。
2. Counter按事件累积，Timer提供完成耗时；不把两者次数相加。增量30/60=0.5次/秒，失败增量3/30=10%，累计11/130约8.46%。平均掩盖长尾，max有窗口，无完成数据也可能是全部卡住；P95/P99需真实采集和窗口，不能猜。
3. 同步结束或异步首个回调经CAS记一次；operation用MVC模板，缺失固定unmatched。failure非空按指标500，否则读响应分类，4xx/5xx都入概览失败，其他入SUCCESS。首个超时后完成不重复；overview先读后自己终结记数。MDC是线程局部，回调清理不能证明入口线程清理或跨Worker传播，CAS不保证多轮异步/业务幂等。
4. failed让running正数减1、failed加1，无taskId，不校验终态；Service guard和Store条件写负责。超时同时加failed/timedOut，提交失败加rejected/failed；指标不记录任务归属，某些恢复状态不回填指标、重启清零、多个字段非原子快照。逻辑计数既非库内COUNT也非真实池占用；cancel(true)不保证I/O已退出。
5. Redis适配器吞Exception成empty，上层调miss，异常逃到readCache才bypass。反馈仅最近100，检索completed非回答成功，同operation多个Timer在当前实现被覆盖而非通用聚合；RAG日志无HTTP requestId字段，MDC不等于trace。需对齐实例/窗口/字段来源，再取实际终态、线程/队列/下游/日志和必要SQL证据；今天均未采集，不能补造运行结论。

</details>

## 下一课

导航第29项“JVM如何定位卡住与内存问题”：从KnowledgeDocumentTaskExecutorConfiguration.knowledgeDocumentTaskExecutor、KnowledgeDocumentTaskService.schedule/timeout与KnowledgeRetrievalDeadline.snapshot四入口，解释有界线程池、Future中断与物理释放、线程栈/GC后存活堆/RSS、ThreadLocal和诊断成本。复用既有执行器/JVM材料，默认离线读栈/画保留链，不运行jcmd/JFR/heap dump、不制造OOM或启停服务。固定入口：[学习导航](00-学习导航.md)。
