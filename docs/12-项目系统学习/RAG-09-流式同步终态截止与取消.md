# RAG09：流式、同步、终态、截止与取消

> 2026-10-23，建议90分钟，对应导航第17项。接续[RAG08：来源、引用与claim支持](RAG-08-来源引用与claim支持的边界.md)。默认离线阅读、片段手推和画时序图，不启动服务、不调用模型、不提交正式会话。可以分次学习，课程发布不等于本人已完成。

2026-11-26代码接续：同步入口也通过模型流累积正文；同步/SSE把回答预留传为maxTokens，超时仅保留完整且通过原证据校验的句子，并保留超时提示与TIMEOUT日志，不缓存部分结果。下面有关生成和超时的段落已同步；旧课程日期的运行边界仍属于当时记录。

## 先从哪里开始

本课目标：能解释“来源已返回、文字已出现、收到complete、HTTP连接结束、模型工作真正停止”各是什么事实，沿当前源码定位超时与取消发生在哪一层。

先读下一节的问答时序，再打开`RagAnswerService.streamAnswer`，随后看前端`streamKnowledgeQuestion`如何拆网络帧。前置只需知道：RAG07决定最终sources；RAG08按句子及其引用检查支持；Future取消和线程退出是不同事实。不熟悉时只回看对应小节，不必重读导入、索引和全部检索课程。

建议顺序：

1. 0–15分钟：读业务例子与SSE/订阅/网络片段基础，区分五种“结束”。
2. 15–35分钟：手推句后引用被拆成三片时，pending和delta怎样变化。
3. 35–60分钟：沿四方法看流式主链、同步Future、Controller和前端拆帧。
4. 60–80分钟：画截止/取消/错误时序，对照页面状态与失败出口。
5. 80–90分钟：关闭正文回答五问，再展开参考。默认只需纸笔，不要求运行付费样本。

## 业务例子：为什么来源出来了，还要继续等

学习者问“本项目取消任务后，为什么仍需检查实际工作是否退出？”。以下时间与片段是教学假设，不是本轮真实模型或浏览器记录：

| 时刻 | 假设发生的动作 | 能确认的事实 |
| --- | --- | --- |
| t0 | 页面提交问题，建立fetch流式读取 | 本次客户端请求开始，页面75秒计时器启动 |
| t1 | 后端检索、预算选择完成，发sources | 已选资料可供阅读；尚未证明模型生成成功 |
| t2 | 模型给出句子和半个引用 | 后端积累原始回答及pending；不必立即发delta |
| t3 | 引用完整，下一句开始，前一句验证通过 | 可发一段delta；页面显示临时正文，grounded仍false |
| t4 | 模型正常结束，后端验证完整原回答 | 发complete，可能是完整回答、部分回答或资料不足 |
| t5 | 前端读到流结束 | reader完成；需要区别此前是否收到业务complete |

另一条路径是生成达到服务器截止：后端发含超时提示的complete，保留sources但grounded=false。页面用终态提示替换之前的delta正文；超时不被伪装成成功，也不是把已收到的几句自动拼成部分答案。完整生成结束的partialAnswer与超时处理是不同出口。

## 基础原理：同一请求中的几种边界

### SSE与网络片段不是一个层次

SSE是服务端向客户端持续发送文本事件的一种HTTP响应格式，通常用空行分隔事件，`event:`给事件名，`data:`携带内容。本项目端点是POST，前端使用fetch发送JSON请求并读取响应body，没有在这里使用浏览器EventSource对象。它也不是WebSocket双向连接。

一个事件可以跨多次reader.read；一次read也可能包含多个事件。UTF-8汉字的字节也可能跨read，所以前端用带stream选项的TextDecoder保留未解完字节，再用字符串buffer拼完整帧。模型输出的content chunk、后端的claim、SSE事件和TCP/HTTP读取片段，没有一一对应关系。

例如一段资料引用可能被模型流切成`[资`、`料 1]`，网络又把SSE JSON拆成另一组字节片段。后端pending解决的是“句子/引用何时可校验”，前端buffer解决的是“网络帧何时可JSON.parse”，两个缓冲区职责不同。

### Flux、延迟执行与背压

Flux表示可产生零到多个元素、随后完成或失败的发布者。`Flux.defer`把内部状态和执行放到订阅时建立，所以构造返回值不等于已经完成检索；本方法内的answer、pending和streamBlocked按这次订阅创建，不是全局会话记录。

`handle`对一个上游元素最多发一个下游元素，本实现把同一chunk里通过的多个文本段先合并，再调用一次sink.next。`concatWith`只在前段正常完成后接上最终验证与complete；上游报错时不会自动走这段正常收口。

背压描述下游需求如何约束上游发送，不能由返回类型是Flux就推断整个系统内存或外部Provider生产速度都受严格控制。这里仍累积完整answer和pending，没有在该方法设独立的字节容量上限；流式也不自动把检索、校验或阻塞调用移到另一个线程。本课不据此声称当前服务线程模型或生产容量已验收。

### 并发限制、取消与超时各负责什么

Semaphore限制同时进入生成的请求，超额时tryAcquire立即失败；它不等于HTTP排队器或Provider限流策略。同步生成把调用交给FutureTask与Executor，再用get限定等待。cancel(true)请求中断，并不强制停止第三方IO或撤销已发生费用；只有协作者响应取消，工作才会真正结束。

流式取消是响应式订阅的取消信号，客户端abort先影响fetch；它能否及时穿过服务器、HTTP客户端与Provider，是端到端行为，不能仅凭一个abort或doOnCancel就保证远端不再生成/计费。当前RoutingChatModel.stream只委派给Registry；本课不展开Provider内部或把历史取消修复当成本轮运行证明。

## 四个主要源码入口

原课程基线：`40753951282abc33e6196e75d23aede95510b7c0`。2026-11-26按当前源码接续；精确请求合并入口调用streamAnswerOnce，方法位置已变化，以方法名检索为准。

| 方法 | 输入 → 输出 | 主要职责 |
| --- | --- | --- |
| [RagAnswerService.streamAnswer](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java:333) | 问题、历史 → Flux<RagAnswerStreamEvent> | 检索和输入准备、句子缓冲、终态验证、生成截止与取消日志 |
| [RagAnswerService.callWithTimeout](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/rag/RagAnswerService.java) | 完整prompt → GenerationResult(content,timedOut)，或异常 | 同步读取模型流、Future等待、取消和并发名额释放 |
| [RagAnswerController.stream](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/knowledge/web/RagAnswerController.java:42) | JSON请求 → Flux<ServerSentEvent<...>> | POST SSE边界，将业务event.type映射为事件名 |
| [streamKnowledgeQuestion](D:/IdeaProjects/java-interview-rag/frontend/src/api/knowledge.ts:446) | 问题、回调、历史、AbortSignal → Promise<void> | fetch、HTTP错误、UTF-8解码、拆帧并调用onEvent |

必要支持为`RagAnswerStreamEvent`及页面状态容器`useKnowledgeAnswer`；只读它们决定理解的字段和回调，不要求另外展开完整页面或组件。

## streamAnswer：先看早退，再看生成

空问题在方法入口抛参数错误。订阅后先限制历史、查缓存、改写检索问题、检索并做预算选择，接续前课事实。四种早退都只返回complete，不保证先发sources或delta：

| 早退条件 | 事件内容与生成行为 |
| --- | --- |
| 缓存命中 | 记录并返回缓存结果complete，不再检索或Chat |
| 指定的检索不可用异常 | complete带不可用提示和UNAVAILABLE策略，无Chat |
| 最终sources为空 | complete带资料不足，无Chat |
| 无生成并发名额 | complete带繁忙提示，保留已选sources，无Chat |

只有走到持有名额的正常生成分支，才在外层startWith发sources，随后接Chat流。sources已在本地检索和预算选择之后，不能当作请求刚到就必然立即送达的事件。

### 三个状态对象分别保存什么

| 对象 | 内容/变化 | 作用 |
| --- | --- | --- |
| answer StringBuffer | doOnNext追加所有收到的原始content chunk | 正常终态重验完整原回答，超时时快照检查完整句 |
| pending AtomicReference<String> | 拼接尚未消费的句子与引用片段 | 避免切片把引用拆开后过早判缺引用 |
| streamBlocked AtomicBoolean | 一旦某个可判断段存在claim且校验失败，置true | 停止继续输出delta；不在这里取消上游生成 |

AtomicReference和AtomicBoolean表达可更新状态，不意味着整条流任意并行都安全。StringBuffer只保证正文追加与超时快照的同步；本链没有主动parallel/publishOn等并发分流，实际调度边界不能靠名字猜。

### 手推三片引用：什么时候发delta

假设第一句在资料中有支持，且下面文本均为教学片段：

```text
chunk1 = 取消只请求中断。[资
chunk2 = 料 1]
chunk3 = 工作线程需要协作退出。
```

1. chunk1进入answer/pending。CLAIM找到前句，但后面的remainder以`[`开头，循环break，等待引用补齐，不发第一句delta。
2. chunk2补齐编号。前句连同编号到字符串末尾，remainder为空，仍等下一句或整流结束，不急着提交。
3. chunk3让前句后出现真正的后续文字；第一句可验证。通过后加入verified，并把consumed推进至该段结尾；新的最后一句仍因remainder为空留在pending。
4. 若上游随后正常完成，concatWith对answer中的完整原文验证并发complete。最后一句即使从未作为delta单独发出，也能出现在终态正文中。

因此“每收到一个模型Token就立即上屏”不是本项目行为；先等引用边界和校验，换来更明确的证据边界，也增加首段可见延迟。验证器允许忽略某些非claim结构段，handle会把没有claim的非空段也并入verified；不能把每个delta字符都称为已获语义支持，文本过滤局限见RAG08。

如果第二个可判断claim失败，streamBlocked只阻止后续delta处理；前面的doOnNext仍追加新chunk，Provider可能继续产生内容。正常结束时再验证完整answer，仍可从后续原文挑出SUPPORTED段形成部分终态。不能把streamBlocked理解成“模型取消成功”或“坏句后内容一定全丢弃”。

### 正常终态比增量更权威

生成正常结束后，完整answer再次经过证据验证。全部通过且没有streamBlocked时，构造grounded=true结果并尝试缓存；否则尝试partialAnswer，仍无可保留内容就返回固定不足句。日志区分完整、部分和证据失败，规则复用RAG08。

最终事件是`type=complete`，携带完整终态content、grounded、sources、claimEvidence及检索策略。complete表示业务收口事件，不是“回答一定正确”的同义词；超时、拒答、繁忙同样可以用complete表达。

## 三个计时范围与同步Future

| 计时位置 | 源码默认/起点 | 不覆盖或不保证什么 |
| --- | --- | --- |
| 同步callWithTimeout | answerTimeout默认由配置注入60s；提交Future后get等待 | 不覆盖此前检索/预算；不是整条请求总时长上限 |
| 流式生成timeout | 取得生成名额后建立generationDeadline；初次等待Mono.delay(answerTimeout)，每个业务事件后用剩余deadline | 不覆盖此前缓存/检索/预算；不能因持续出字无限续期 |
| 页面useKnowledgeAnswer | submit创建AbortController后设置75_000ms计时器 | 包含客户端等待；abort不证明服务器/远端工作已经退出 |

这些是代码默认及局部语义，不是当前运行参数或本轮计时。同步API封装另有Axios 60_000ms等待设置；本页面主链使用fetch流式及75秒计时，不能混为一个相同的timeout。

流式timeout放在内容/终态链上，捕获TimeoutException后通过timeoutAnswer重验完整句：只返回SUPPORTED句子并附超时提示，有可靠内容时grounded=true；没有则grounded=false、保留来源。未结束句、未补齐引用和冲突句不会提升为答案，日志仍是TIMEOUT/SERVER_TIMEOUT，部分结果不写缓存。其他运行异常一般走错误信号和FAILED日志，不自动变成complete；连接已开始后也不能保证异常仍能被包装成普通JSON错误响应。

同步callWithTimeout先tryAcquire，再构造FutureTask，交Executor执行；Worker通过modelStream读取片段并累积。Executor拒绝会归还名额并转繁忙；get超时则cancel(true)，返回正文快照及timedOut标记，外层answer复用timeoutAnswer收口。等待线程被中断时也cancel，并恢复Thread.currentThread().interrupt()后抛异常，避免吞掉调用线程的中断状态。ExecutionException会尽量还原RuntimeException原因。

同步名额放在覆写的FutureTask.run的finally里释放，目的是让实际run退出再归还；get超时本身不直接释放名额。对于已经开始、又不响应中断的外部调用，可能先返回超时而名额继续占用。取消发生在尚未run时，仍由执行器后续执行该FutureTask包装的run负责finally；本轮没有测试执行器关闭等特殊生命周期。

流式分支用doFinally在完成、错误或取消信号后释放名额，并以doOnCancel记录CLIENT_DISCONNECT。它度量的是本地流的生命周期，不能直接证明Provider端真实算力/连接和计费同时结束。两条路径的释放点不同，不应套用同一个“取消立即停工”的说法。

## Controller与前端：事件怎样变成页面状态

Controller的`/api/knowledge/answer/stream`接受POST并声明text/event-stream，把每个业务对象包装为ServerSentEvent，event名取自type。前端API函数实际只抽取`data:`行并JSON.parse，回调按JSON对象的type分支；没有在这里消费SSE event名来派发，也没有断线自动重连、event id或续传逻辑。

streamKnowledgeQuestion先检查response.ok，失败时尝试读取JSON.message；有body才创建reader。每次read先decode，按`\n\n`切帧，把最后不完整的字符串留下；帧内所有data行去前缀后用换行拼接，再JSON.parse。这里实现的是适配当前输出的轻量解析，不是完整通用SSE客户端：未显式规范化CRLF分隔，EOF后未形成完整空行帧的残留也不会单独解析。这是静态协议边界，未作为浏览器故障复现。

[useKnowledgeAnswer中的回调](D:/IdeaProjects/java-interview-rag/frontend/src/composables/useKnowledgeAnswer.ts:55)怎样处理事件：

| 事件/动作 | 页面数据变化 |
| --- | --- |
| sources | 保留当前正文，更新来源与检索策略/降级字段 |
| delta | 在answer后追加content，grounded=false，claimEvidence清空，保留已有来源 |
| complete | 用事件content完整替换answer，接收grounded/sources/claimEvidence和检索信息 |
| fetch/解析异常或abort | 写error，默认保留现有result供继续阅读；finally清计时器和loading/streaming |
| cancel | 调用activeController.abort，不主动清空result |
| clear | abort并清问题、结果、历史及错误；与保留来源的cancel不同 |

正常返回后，只有answer非空且grounded=true才追加历史，最多保留最近四轮；部分终态也可能满足该条件。前端不是收到delta就把它当可信历史。

还要区分EOF与业务complete：API读取函数在done时直接结束Promise，没有另设“必须收到complete”的断言；页面也没有单独的completed标志。如果网络以正常EOF结束却没有业务终态，不能从Promise正常结束推断生成成功。只收sources/delta时grounded仍false，不会因此追加历史。本轮没有制造断流或修改该行为。

## 正常链与状态图

```mermaid
sequenceDiagram
  participant UI as 页面状态
  participant API as fetch与拆帧
  participant WEB as Controller
  participant RAG as streamAnswer
  participant LLM as Chat流
  UI->>API: question/history/AbortSignal
  API->>WEB: POST JSON 接受SSE
  WEB->>RAG: 订阅Flux
  RAG->>RAG: 缓存未命中 检索与预算 取得名额
  RAG-->>API: sources
  API-->>UI: 更新来源
  RAG->>LLM: 开始生成
  LLM-->>RAG: 多个content chunk
  RAG->>RAG: 累积原文 等待引用 校验可判断段
  RAG-->>UI: delta经Controller与API转交
  LLM-->>RAG: 正常完成
  RAG->>RAG: 完整验证 完整/部分/不足收口
  RAG-->>UI: complete替换临时正文
  RAG->>RAG: 流终止 doFinally释放名额
```

真实链中事件均经Controller与API转交，图中后两条合并箭头仅为节省重复。这个正常序列不是所有分支必经：缓存命中、无资料和过载可以只有complete。

| 状态事实 | 可以确认 | 不能推出 |
| --- | --- | --- |
| 已有sources | 本轮已选资料可读 | Chat成功、答案支持或资料完整 |
| 已有delta | 部分文本已发出，包含校验/过滤策略 | 全回答支持、末句已发出或任务完成 |
| 收到complete | 服务端给出本次业务终态内容 | 必然grounded、全部问题回答完整 |
| reader done/连接结束 | 本地读取结束 | 一定有业务complete，远端一定正常结束 |
| 本地取消/名额释放 | 本地生命周期发生变化 | Provider立刻停工、不再计费或所有副作用回滚 |

## 失败推演与取舍

1. 只有一个带引用的支持句，之后迟迟无下一句：pending可能一直等待，正常整流结束才通过complete出现；若先超时，完整且通过验证的句子可连同超时提示保留。引用未结束则只保留来源。等待避免引用被拆开的误拒，代价是较慢的首段展示。
2. 先有支持delta，后有不支持句：阻止后续delta，继续累积原文；正常结束可挑支持部分形成complete，页面以终态替换增量。不能把阻断展示当终止模型。
3. 模型持续输出但始终未完整结束：截止不会因每次出字重新获得完整60秒；生成超时出口仍保留来源。此前检索花了多少时间需单独看，不把60秒当端到端SLA。
4. 用户点cancel或页面75秒abort：前端保留result并显示取消/超时错误；服务器若收到取消信号记录CANCELLED并释放流名额。取消传播与Provider停工需要实际运行证据，本轮没有做端到端证明。
5. JSON帧解析失败或非超时上游错误：Promise/流进入错误出口，不保证收到complete。已有来源可供阅读，未完成正文不得自动当可信历史；本实现没有自动重试付费生成。

局部恢复的重点是资料仍可读、失败不冒充成功，而不是让所有错误都静默重试。重试可能重复费用和改变回答，必须有新的真实方案与固定预算才能验证。历史JRAG-008仍只作为“召回成功和生成失败可分离”的背景；本课未重跑旧样本，也没有确认Provider慢因、当前成功率或历史问题已关闭。

与Q4/Q5衔接时，先画“等待方超时→取消请求→本地流/工作退出→远端实际停止”四个位置，再说明需要哪些线程栈、调用日志或Provider行为证据。读懂Future/SSE不自动证明本人完成JVM排查；只有本人解释或操作反馈才更新掌握记录。

## 实现与验证边界

本轮静态核实四主要方法、页面回调/计时/取消及事件record，必要配置默认线程池为4/4/32、默认answerTimeout为60s；这些不是当前进程配置或容量实测。RoutingChatModel仅看直接委派，没有审查整个Provider模块。复用RAG07输入与RAG08证据规则，没有新增外部课程素材或改写业务实现。

本轮只读源码、手推片段与时序，检查教材链接/结构和diff；未启动服务、浏览器或Provider，未做网络切片/取消/线程池实验，未运行代码测试、SQL、导入或付费评估。没有实际SSE首字时间、取消耗时、内存曲线或背压效果数据，不把源码路径当真实浏览器验收。

## 默认离线动作

拿三张纸分别表示模型chunk、后端事件、网络read，把三片引用例子放在第一张；在第二张记录什么时候出现sources、delta、complete，在第三张任意拆开一次JSON和汉字字节，说明为什么需要TextDecoder与buffer。

再画一条生成时间轴：开始、若干delta、固定deadline；把deadline画在检索/预算之后。另画页面75秒轴从submit开始，观察两个截止为何不是同一起点。最后用不同颜色画“取消fetch”“doOnCancel”“Future.cancel”“实际工作退出”，不要用一根箭头把它们视为同一个动作。

这些都是阅读/画图动作，不启动平台、不创建会话；可任选一个闭卷问题口述，等本人真实反馈后再补讲。

## 五个闭卷追问与作答后参考

1. sources、delta、complete、reader done各说明什么？缓存命中是否必须先发sources？为什么complete可能替换为超时提示？
2. 三片句后引用例子中，前两片为何不能马上发delta？最后一句没有单独delta，正常终态还能出现它吗？
3. streamBlocked置true是否终止模型？answer与pending各保存什么，为什么正常结束还能保留失败句之后的支持内容？
4. 服务端生成60秒、同步get等待、页面75秒各从哪里开始？同步cancel(true)后为什么名额可能仍被占用，流式doFinally又能证明什么？
5. 模型chunk、SSE帧与reader.read为何不能一一对应？当前前端怎样解码/拆帧/更新历史，EOF但没有complete能否当成功？

<details>
<summary>作答后展开参考</summary>

1. sources说明已选资料，delta是临时展示，complete携带业务终态，done只说明读取结束。缓存/无资料/检索不可用/过载可仅complete。超时捕获返回grounded=false的提示和来源，前端complete分支完整替换正文，不把之前delta自动转成支持结果。
2. 第一片remainder以`[`开头，第二片到结尾仍无后续文字，代码等待引用归属明确。第三片出现下一句后可校验前句。最后一句可等整流完成后随完整验证的complete送达，不要求每句都有delta。
3. 不终止。streamBlocked只让handle不再继续输出delta；doOnNext仍把原始chunk加入answer。pending保存未消费片段，answer保存完整原文。正常收口重新验证全部原文，partialAnswer可保留其中SUPPORTED段，包括较晚出现的支持句；超时出口则不做同样的partial收口。
4. 同步get在提交Future后等待；流式deadline在生成前建立，不覆盖检索/预算；页面75秒从submit启动计时器。取消请求不强停第三方调用，同步run的finally等实际执行退出后释放，流式doFinally只证明本地订阅终止与名额释放，不能据此保证远端计费停止。
5. UTF-8字节、帧和content片段边界不同，所以流式TextDecoder保留字节状态，字符串buffer按空行保留不完整帧；解析data JSON后回调按type处理。delta不进可信历史，正常读取结束后answer非空且grounded才追加。当前未单独断言收到complete；done不等于业务成功，只有临时事件时grounded仍false。

</details>

## 下一课

接续正文已交付：[RAG10：评估实验与采用、回退决策](RAG-10-评估实验与采用回退决策.md)（90分钟，导航第18项）。先算来源与Chunk两套指标，再读检索/回答evaluateCase、compare/decide，区分可比条件、DEV/HOLDOUT、护栏提示和决定保存；默认离线，不执行真实或付费评估。
