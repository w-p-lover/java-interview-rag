# Phase39-会话回答重叠提交保护

> 2026-11-23；维护基线`c2428531368fcb70f7c933d55b266ca3592e2194`。用户要求没有新练习时继续维护代码、查找可优化内容。本轮检查会话并发与评价日志两个模块，只实施一个有确定性复现的修复。

## 问题、影响与进入条件

原`InterviewSessionService.submitAnswer`先读取会话并检查题号/version，再调用评价器，最后才执行带旧version的条件保存。两个重叠请求可同时通过初始检查，各自调用模型，最终才由数据库拒绝迟到保存。因此版本条件可以防覆盖，却不能阻止前面的重复评价、日志及潜在重复费用。

2026-11-23新增CountDownLatch可控用例：暂停第一份评价，同时通过带上下文的另一入口提交同一会话。修复前12项Service测试有1项失败：预期冲突但第二份提交正常返回，证明该重叠入口未被拦截。此为替身复现，没有调用付费模型，不证明发生过真实重复扣费。

绕过方式是避免多标签页/重复请求，但客户端忙碌状态不能保护其他调用方。用户本轮明确授权维护，且问题直接涉及重复模型调用，进入有界修复。收口条件：重叠请求在评价前失败，不阻塞其他会话；成功、校验冲突、评价异常和保存异常后均可继续操作；保留持久version条件，不修改数据库和评分规则。

## 实现

- `InterviewSessionService`增加本实例的并发会话集合。校验并规范化sessionId后原子登记，已有同一会话立即抛出`InterviewSessionConflictException`，提示“当前会话的回答正在处理中，请等待完成后重试”。
- 保护覆盖读取状态、调用评价器及保存全过程；`finally`移除登记。原评价/追问/状态演进/条件保存保持在私有`evaluateAndSaveAnswer`内。
- 同步和流式Controller最终均调用这个Service，带上下文和不带上下文共享保护。同步沿用既有409处理，SSE沿用既有error事件，不增加接口字段。
- 不新增外部锁、SQL、队列、timeout、模型调用或依赖。不同会话使用不同集合键，不通过全局锁串行评价。

## 改动文件

| 文件 | 变化 |
| --- | --- |
| `src/main/java/com/javainterview/rag/interview/session/InterviewSessionService.java` | 规范化会话键、本实例重叠提交保护、finally释放；原主体拆到私有方法 |
| `src/test/java/com/javainterview/rag/interview/session/InterviewSessionServiceTest.java` | 两项新增测试覆盖重叠/跨会话/下一题/迟到请求，以及评价和保存异常/条件冲突后释放 |
| `docs/04-当前进度.md` | 记录最新维护规则、修复与验证边界 |
| `docs/12-项目系统学习/优化复盘.md` | 记录本轮两个模块的证据、修复收口和遗留 |
| `docs/12-项目系统学习/21-会话提交版本追问与完成报告.md` | 添加当前行为变化提示；原基线分析作为历史保留 |

自动化仍为同一个任务/同一绑定对话/每日09:00。本轮将“无反馈仅等待”改为“保留一个学习动作，同时按相关变更和1–2模块轮换做有证据的代码维护；无新发现安静，有实质成果再通知”，没有强制每日改代码或重复测试。

## 验证结果与复现方式

原工作区直接运行定向测试时，在编译阶段被既有未提交文件`InterviewAnswerEvaluationLogController.java:38`阻断：`baselineeCaseId`未定义，声明参数为`baselineCaseId`。本轮没有修改、恢复或纳入提交该文件，也没有把原工作区报告为构建成功。

为验证本次修复，在项目忽略目录`.tmp/session-answer-validation-20261123`用`git archive HEAD pom.xml src`创建副本，仅叠加本轮Service与ServiceTest；原Controller使用已提交版本。副本不包含运行凭据或用户业务数据。使用IDE自带JDK与Maven、项目已有`.m2/repository`离线执行：

```text
mvn -o -Dmaven.repo.local=D:/IdeaProjects/java-interview-rag/.m2/repository -Djava.io.tmpdir=D:/IdeaProjects/java-interview-rag/.tmp -Dtest=InterviewSessionServiceTest,InterviewSessionControllerTest,MySqlInterviewSessionStoreTest,ObservableInterviewAnswerEvaluatorTest,InterviewAnswerEvaluationLogQueryServiceTest test
```

| 验证 | 结果 |
| --- | --- |
| 修复前可控重叠请求回归 | 12项Service测试，1项按预期失败，第二份评价未被拦截 |
| 修复后Service | 12项通过，包括2项新测试 |
| Controller、MySQL Store替身、评价日志观察器/汇总 | 4+9+4+3项通过；无真实数据库或模型 |
| 合计 | 32项，0失败、0错误、0跳过；隔离副本BUILD SUCCESS |
| 差异检查 | `git diff --check`通过；仅限本轮文件提交 |

日志保存在项目忽略目录`.tmp/session-concurrency-before.log`（原工作区编译失败）、`.tmp/session-concurrency-regression-before.log`（修复前回归）、`.tmp/session-concurrency-after.log`（修复后32项）。未启动服务、跑浏览器/真实并发HTTP、访问业务库、运行评分实验或调用Chat/Embedding。本人掌握证据不变。

## 保证范围与后续

这是单个Service实例内的重叠提交防护，不是跨JVM分布式锁，也不是持久请求幂等或恰好一次费用保证。多实例仍依赖数据库条件写防覆盖，但可能各自调用模型；评价已发生后保存失败，再次提交也可能再次调用模型。处理中调用未实际退出前不提前释放保护，不能通过定时清键假装取消成功。

评价日志模块未发现新的独立修复点：日志`SUCCEEDED`表示评价完成，不等于会话条件保存成功；本轮保留这条已记录边界，没有扩表或将成功日志改成业务成功。后续有跨实例重复调用、写后响应丢失等真实证据时，再评估持久请求标识/执行状态，不预先建设。

当前工作区编译仍需处理上述既有Controller拼写问题；它与本轮并发修复分开，原改动保持原样。未合并、推送或部署。
