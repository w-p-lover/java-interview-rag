# 导航第27项｜MySQL现场如何解释：快照、当前读、版本条件与锁等待

> 2026-11-02，90分钟，可分次阅读。课程位置是全项目导航第27项，不是本人已完成27课；RAG09/10分别对应导航17/18。本文只读源码、仓库DDL和历史实验记录，没有连接数据库或执行并发实验，也不新增本人掌握证据。

## 从哪里开始，先具备什么

先读[第26课](26-Spring事务模板代理与跨存储边界.md)的简历事务链，能区分“文件已保存”“事务内SQL”“回调返回”“HTTP成功”即可。会话业务不熟时，只补[第21课](21-会话提交版本追问与完成报告.md)的提交与条件保存段落。无需先背完MySQL锁分类。

按下面顺序使用90分钟，不要求今天全部完成：

1. 0–10分钟：画本课两张业务表，分清内容版本号、记录version和当前指针。
2. 10–30分钟：读B+树、MVCC与锁的基础解释，再读四方法及正常链。
3. 30–55分钟：手推简历保存的快照时序、会话的两个旧版本提交，标注读取值和SQL结果。
4. 55–75分钟：只读[既有RR实验材料](../../learning-packs/interview-guide/project/mysql-rr-lock-investigation-lab.md)第三至七节，对比历史观察与本课静态推演，整理计划/等待两条证据链。
5. 75–90分钟：完成纸面图和五个闭卷追问，答过再展开参考。默认不运行材料里的脚本、建表或提交正式会话。

前置概念只有三个：事务提交后才对其他事务持久可见；`WHERE`决定更新哪些行，返回行数是业务判断的输入；Java对象里的值与数据库此刻的值可以不同。传播行为和外层事务复用第26课，本课重点放在数据库读取与竞争。

## 业务例子：为什么“先查一下”和“已经加锁”都不够

简历R有一条主记录，`current_version_id=V1`、`version=5`；版本表有`V1/version_number=1/hash=H1`。用户上传不同文件HA，期望形成V2、序号2，主记录当前指针指向V2且version变6。另一请求HB可能同时保存。业务希望不产生同一简历的两个“第2版”，也不能把HA误当HB的重复文件。

另一个场景是面试会话S：当前`version=8`、`status=IN_PROGRESS`。两个标签页都提交expectedVersion=8，并各自得到一份评价和候选新会话。数据库应最多接受其中一份状态推进；这不代表评价只执行一次。

| 数据 | 代表什么 | 谁维护/约束 | 不能替代什么 |
| --- | --- | --- | --- |
| `t_resume_version.id` | 某份版本的身份 | UUID与主键 | 不表达第几版或当前版本 |
| `version_number` | 同一简历的内容序号 | 代码算MAX+1，联合唯一键仲裁 | 不是主记录乐观锁 |
| `content_hash` | 原始文件内容的去重键 | 全表唯一键 | 不是按resume_id隔离的去重，也不是已解析成功证明 |
| `t_resume_record.version` | 主记录修改代数 | 条件UPDATE中自增 | 不是文件内容序号；切换旧版也可增加 |
| `current_version_id` | 当前选中版本 | 主记录条件更新 | 不等于版本表最新创建的一行 |
| `t_interview_session.version` | 会话状态修改代数 | 领域对象给出新值，SQL校验旧值 | 不保证评价请求或费用只发生一次 |

约束来自[简历DDL](D:/IdeaProjects/java-interview-rag/deploy/mysql/init/032_resume_center.sql:1)、[会话DDL](D:/IdeaProjects/java-interview-rag/deploy/mysql/init/004_interview_session.sql:1)及[request_id迁移](D:/IdeaProjects/java-interview-rag/deploy/mysql/init/029_interview_session_request_id.sql:1)。仓库声明使用InnoDB，未查询当前库是否已执行这些DDL。

## 基础原理：索引、可见性和排队是三个问题

### B+树为什么能找得快，为什么还可能等得久

InnoDB把聚簇索引的叶子组织成主键顺序的数据记录；树的中间节点帮助缩小查找范围，叶子间有序连接适合范围扫描。这里`WHERE id=?`可以沿主键定位；不需要先扫描每份简历正文。树高低只解释定位成本的一部分，缓存命中、I/O、返回字段大小和并发都会影响耗时。

二级索引叶子保存索引列与主键，查询需要不在索引中的列时，通常再按主键回表。因此按Hash查版本虽然有唯一索引，但Mapper返回正文等列，不能仅因`content_hash`有索引就断言是覆盖索引。主键为CHAR(36)也会进入二级索引记录，占用空间；本课不据静态DDL断言已出现容量瓶颈或要求改主键。

联合索引`(resume_id,version_number)`先按简历、再按序号排序。同一resume_id的版本聚在一个索引区间，左前缀能支持按简历定位，适合讨论MAX/排序；只按version_number全局查询不具备相同前缀条件。实际是否采用该索引、MAX如何优化，要看目标SQL和实际计划，不能把“有适合的索引”写成“运行时一定这样执行”。增加索引还会增加写入维护和存储成本。

定位到行之后，写入仍可能等待其他事务释放锁。即使EXPLAIN显示主键命中、估算rows=1，也可能因为另一事务长时间未提交而等很多秒。“扫描很少”与“响应很快”不是同一个结论。

### MVCC怎样让普通读看到旧值

普通一致性SELECT通常不为读取的每条业务记录申请排他行锁，而是通过版本信息、undo历史与ReadView判断哪些已提交版本对当前读取可见。ReadView可理解为一次可见性判定范围，结果按需从版本链还原，并非把整张表复制到Java内存，也不是MyBatis缓存。

在假设InnoDB RR、没有显式提前创建一致性快照等额外操作时，首次一致性读建立ReadView，之后的一致性读通常复用它；不是一执行BEGIN就必然固定快照。RC通常每次一致性读取得新的ReadView。自己的写入又有“读到自己修改”的规则，因此RR也不能简化成“事务内永远看到同一张绝对不变的表”。

`SELECT ... FOR UPDATE`是锁定读，本课按当前读解释：为后续修改读取当前可锁定的记录，必要时等待未提交竞争。UPDATE/DELETE也不能只按旧快照盲写，必须进行当前状态的条件判断及加锁。当前读不等于脏读，不能任意读取别人的未提交结果；它也不等于把事务中所有普通SELECT的ReadView刷新为最新。

MyBatis可能另有会话查询缓存；仓库[相关配置](D:/IdeaProjects/java-interview-rag/src/main/resources/application-storage.yml:69)只显式给出下划线映射，未在此配置段指定隔离级别或localCacheScope。本课关于MVCC的推演假定相应SQL到达数据库，不靠未核实的运行缓存行为下结论。实际隔离/事务连接/缓存都未查询。

### Record、Gap和Next-key保护什么

记录锁保护索引记录，间隙锁约束某个索引间隙的插入，Next-key把记录与相邻间隙组合起来。它们作用于实际索引访问，并非简单按Java对象数量加锁。RR下，对完整唯一键等值、且命中已存在记录的锁定查询，通常只需要记录锁；范围扫描、非唯一条件或查不到记录不能直接套用这个结论。RC减少常见搜索的间隙保护，但仍有记录锁，也存在唯一性/外键检查等锁例外，不能说RC“无锁”。

`lockRecord`的完整主键等值只串行化同一主记录的竞争；它没有直接把版本表所有行和未来序号变成当前读。版本INSERT还需检查Hash和联合唯一键，冲突检查可能等待另一个未提交插入。唯一键保证不接受两个相同键，不承诺所有请求立即返回、没有死锁或自动成为幂等成功。

## 四个主要源码方法：按职责读，不扩大到全仓

源码基线为`91167960958696f66aeb489b156c73f1d8afd384`加当前工作区；本课相关Java/DDL无改动。以下四个是主方法，其余只作为直接支持。

| 方法入口 | 输入→输出 | 对象职责和实际行为 | 验证边界 |
| --- | --- | --- | --- |
| [ResumeCenterMapper.lockRecord](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/ResumeCenterMapper.java:26) | id→实体或null | `WHERE id=? FOR UPDATE`，已有简历保存/切换时锁住主记录；实体带当前指针和记录version | 需结合调用事务持锁，不是所有读取的全局屏障 |
| [MySqlResumeCenterStore.saveInTransaction](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/MySqlResumeCenterStore.java:67) | SaveVersionRequest→记录/版本/duplicate标记 | 先普通Hash查重；新简历插主记录/首版；已有简历锁主记录→普通MAX+1→插版本→条件推进 | 由外部TransactionTemplate调用；方法名本身不建立事务；普通MAX仍有快照语义 |
| [ResumeCenterMapper.updateCurrentVersion](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/ResumeCenterMapper.java:59) | id/名称/岗位/指针/expectedVersion/时间→int | `WHERE id=? AND version=?`，成功时SQL内`version=version+1`并更新指针 | 保存取锁定记录的version；切换取页面expectedVersion；两种来源不能混说 |
| [InterviewSessionMapper.updateState](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/InterviewSessionMapper.java:20) | 新实体/expectedVersion→int | 按id/旧version/`IN_PROGRESS`写整份问题、回答、报告、下标、新状态及实体version | SQL不自行算version+1；返回0无法独自区分不存在、旧版本或已结束 |

直接支持：Hash普通读位于[Mapper第36行](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/ResumeCenterMapper.java:36)，MAX普通读位于[第39行](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/ResumeCenterMapper.java:39)；外层[saveVersion](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/MySqlResumeCenterStore.java:53)执行模板并在模板外catch DuplicateKeyException。会话[answer](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/session/InterviewSession.java:147)构造version+1的新对象，[Store.update](D:/IdeaProjects/java-interview-rag/src/main/java/com/javainterview/rag/interview/persistence/MySqlInterviewSessionStore.java:133)将`updateState==1`转换成boolean。无需为理解锁重读评价Prompt或建题流程。

## 正常链：不同的“版本”怎样变化

```mermaid
sequenceDiagram
    participant C as 调用方
    participant S as 简历Store
    participant T as TransactionTemplate
    participant D as InnoDB
    C->>S: saveVersion(R, HA)
    S->>D: 普通Hash查重（模板外）
    S->>T: execute
    T->>D: 回调先普通Hash查重
    T->>D: 主记录 FOR UPDATE
    D-->>T: 指针V1，record.version=5
    T->>D: 普通MAX(version_number)=1
    T->>D: INSERT V2，序号2，Hash=HA
    T->>D: UPDATE指针V2 WHERE version=5，SQL内自增
    D-->>T: 更新1行
    T-->>S: SaveVersionResult
    S-->>C: 新记录version=6，duplicate=false
```

图假定没有并发写、Hash不存在、约束满足，且模板拥有本次物理事务。execute成功完成后提交，其他事务才看到新状态；若加入外层REQUIRED，提交边界在外层，复用第26课。新建简历则不走已有主记录锁/MAX分支，直接UUID、主记录version=0、首个内容version_number=1。

| 时点 | 主记录R | 版本表 | 本请求结果 |
| --- | --- | --- | --- |
| 事务开始前 | V1 / record.version=5 | V1/序号1/H1 | 模板外查HA不存在 |
| 锁主记录后 | 本事务持有R锁 | 暂无新版本 | 读当前实体并算下一序号 |
| 插入V2后 | 指针尚未更新 | 本事务有未提交V2/2/HA | 外部事务不能当作已提交版本使用 |
| 条件UPDATE成功后 | 本事务看到V2 / version=6 | 本事务看到V2 | 不等于HTTP已成功 |
| 拥有事务的模板提交后 | 已提交V2 / version=6 | 已提交V2/2/HA | 后续读取可按其隔离规则观察 |

旧Hash重复时可在模板外或回调内提前返回duplicate，不推进当前指针。切换已有版本是独立路径：锁R→校验页面版本和版本归属→条件更新；不是“再插一个内容版本”。文件对象/后续detail读取不在这张SQL原子性表中。

## 失败推演一：已锁主记录，MAX为什么仍可能是旧值

这是条件明确的静态推演，未在当前环境复现。假定InnoDB RR、同一回调事务、普通SELECT到达数据库并按一致性读执行、没有提前结束事务或特殊缓存结果；HA与HB不同且初始都不存在，初始最大内容序号1、record.version=5。

| 顺序 | 请求A（HA） | 请求B（HB） | 要辨认的事实 |
| --- | --- | --- | --- |
| 1 | 已进入回调，锁住R，尚未提交 | — | A持有主记录锁 |
| 2 | — | 回调内Hash(HB)普通读为空，建立早期ReadView | B的快照早于A提交 |
| 3 | — | lockRecord(R)请求锁并等待 | 普通读不等于已经持有R锁 |
| 4 | 普通MAX得1，插入V2/2/HA，指针推进至V2、version6，提交 | 等待结束 | A提交了新内容版本 |
| 5 | — | FOR UPDATE得到当前R/version6 | 当前读看到了新主记录 |
| 6 | — | 随后普通MAX仍可能按旧ReadView得1 | 主记录当前值与版本表快照可以新旧混合 |
| 7 | — | 尝试插入VB/2/HB | 唯一性检查不是只看B的旧快照，联合唯一键拒绝重复序号 |

所以“同一R的锁申请依次通过”与“锁后所有SELECT都读到最新版本”是两回事。Hash与MAX属于不同查询，先前的FOR UPDATE没有把MAX自动改写成当前读。在这个时序中唯一键保住了数据约束，代价是B不能完成此次保存。

DuplicateKey外catch只能按**本请求HB**查winner；A保存的是HA，查不到HB就重抛原异常。不能把所有唯一冲突都解释成“同文件重复上传，返回已有版本”。通常模板独占事务时失败先回滚；若加入外层事务，恢复查重还受rollback-only和可见性影响，不保证获得新事务。

RC下一次普通MAX的ReadView通常更晚；若RR首次一致性读确实发生在A提交之后，结果也不同。但本回调锁之前已经有Hash读，不能省掉它直接论证RR安全。这些是解释条件，不是把全库改RC或给MAX加某个后缀的开发结论。是否出现真实阻塞、怎样统一编号读取/写入方式，需要隔离配置、完整事务时序和受控复现再判断；今天保留为离线推演，不开启修复。

## 失败推演二：乐观UPDATE为什么仍会等待

会话更新的核心条件可离线写成：

```sql
UPDATE t_interview_session
SET answers_json = ?, status = ?, version = ?
WHERE id = ? AND version = ? AND status = 'IN_PROGRESS';
```

这是教学缩写，实际SQL还写问题/报告/下标/时间。S原来version8，两请求都基于旧对象形成新version9。先到者锁定目标记录、条件通过并写入；如果其事务尚未提交，后到者可能等待。先到者提交后，后到者依据当前记录重新判断旧version8条件，结果0，不会再把另一份旧对象覆盖上去。若先到者回滚，后到者则可能通过，不能机械认定“第二个必失败”。

“乐观”指应用使用版本条件而非提前长时间独占业务流程，不代表InnoDB写入无锁。默认链还会在条件保存前做评价；两个请求都可能消耗模型调用，SQL只仲裁状态写入。返回0后应结合当前状态、异常映射及请求上下文区分冲突原因，不能只根据这一个整数宣称数据库死锁。

创建幂等的`request_id`唯一键与更新的version条件也不同：前者约束重复创建身份，后者约束旧状态推进；均不能自动变成所有外部模型调用的幂等键。整份JSON写入简单，但并发冲突粒度是整个会话，不是某个JSON字段；负载和历史增大时还有序列化/传输/写入成本，本课没有量测。

## 失败推演三：重复Hash、1205和1213如何恢复

两请求即使先查同一Hash都为空，后续INSERT也只能有一个相同Hash通过。后到者的唯一检查可能先等对方提交：对方提交后可能得到DuplicateKey，对方回滚后则可能插入成功。事前查重减少常见重复工作，数据库约束才是最终仲裁，二者并不冲突。Hash在这里是全表唯一，换resume_id不会自动绕开去重规则。

| 现象 | 可以推断 | 不可以直接推断 | 应怎样解释恢复 |
| --- | --- | --- | --- |
| 条件更新0行 | 本次谓词未命中 | 一定死锁、一定版本错误、一定从未评价 | 读取业务当前状态，避免盲重放评价 |
| DuplicateKey | 某个唯一约束冲突 | 一定是本Hash已有winner | 区分键；现代码只在查到本Hash时返回duplicate |
| 1205锁等待超时 | 等锁超过本次配置预算 | 已检测等待环，或整事务必已回滚 | MySQL通常先回滚超时语句，其他已完成语句/锁可能仍在，需看设置和事务边界 |
| 1213死锁受害者 | 检测到死锁并选择该事务回滚 | 任意重试都无成本，或历史实验已证明此路径 | 以整个业务事务/副作用为单位评估有界重试，不只重放最后SQL |
| SQL提交后HTTP失败 | 客户端没收到成功 | 数据一定未保存 | 先查状态，区分安全重读与重复写入/费用 |

Spring若把相关失败翻译为运行时异常并让它逃出拥有事务的模板回调，模板通常会回滚整事务；这与“MySQL服务器遇到1205通常怎样处理当前语句”属于不同层次。吞掉异常继续提交、外层REQUIRED或其他设置会改变结果，不能省略条件。回滚也不能撤销已经调用的模型或文件存储。

短事务、统一锁顺序、减少持锁期间的外部等待能降低竞争概率；版本条件/唯一键维持正确性。它们各有职责，不承诺不存在死锁。发生等待时不默认调大timeout、KILL会话、改全局隔离或新增索引；先取得对应证据。

## 怎样复用既有实验，并解释现场证据

既有[RR材料第三至七节](../../learning-packs/interview-guide/project/mysql-rr-lock-investigation-lab.md)记录2026-10-12开发环境MySQL5.7.36的一次历史实验。它不是当前库现场，也不是本人操作证据。原文第一人称回答模板不能直接当作本人经历。

| 历史观察 | 能解释的机制 | 保留的条件/限制 |
| --- | --- | --- |
| A普通读100→B改101并提交→A普通读100→FOR UPDATE读101 | RR一致性读与当前读可见性不同 | 未验证本课简历MAX时序，不证明当前运行隔离 |
| 锁完整主键`(run_id,20)`且已存在，B插15可执行、改20等到1205 | 此等值命中保护记录，同一记录写竞争 | 不能扩展成所有等值/空结果/联合键部分条件都无间隙 |
| RR范围`[10,30)`时插15被阻塞；RC同样本允许插15 | 隔离与范围锁影响插入 | 竞争现象不是完整锁清单，也未穷举每个边界点 |
| 完整主键计划const/PRIMARY/rows1；无索引balance条件ALL/rows3 | 访问路径与扫描估算不同 | 三行样本、rows为估计，没有生产性能提升数据 |
| 制造1205并显式回滚双方后恢复 | 超时后要收口事务 | 没制造1213，也没收集生产死锁图 |

默认只读上述记录，**不执行**[旧脚本](../../evaluation/run_mysql_lock_lesson.py)。该脚本会连接开发库`java_interview_rag`、创建教学表/三行，并提交一次更新保留记录；不是只读查询，使用的配置文件位置也不代表可以写参考项目库。原材料的运行/正式练习路线不是今天的操作要求。

现场诊断分两条证据链：

1. **为什么访问这些记录**：先留完整SQL、参数、时间窗口、数据规模和索引定义，再看匹配环境的EXPLAIN。关注type/key/rows/Extra、过滤与排序；rows不是实测耗时。当前简历MAX和Hash查询没有运行EXPLAIN，不能填造计划。执行计划不能告诉你此刻谁持锁。
2. **为什么拿不到锁**：对齐等待者/持有者、事务开始时间、当前及未提交操作、锁对象与获取顺序。历史5.7可参考INNODB_TRX/INNODB_LOCK_WAITS/INNODB_LOCKS和PROCESSLIST，死锁看SHOW ENGINE INNODB STATUS；这些证据在旧实验中未采集，不声称已得到完整等待图。其他版本的视图需按环境选择，本课不为此巡检版本。

主键命中但慢时，先问是等待锁、I/O还是应用/连接池排队；HTTP超时本身不能定位为数据库锁。后续监控课再区分HTTP、业务失败、任务状态与证据不足；JVM课再解释线程栈/GC，不把所有慢请求归到MySQL。

## 设计理由、代价和当前验证边界

已有简历通过主记录锁集中保护指针/记录版本，用联合唯一键保证内容序号不重复，用Hash唯一键约束重复内容，再用version条件阻止不满足旧状态的更新。这比仅凭Java查重可靠，也让同简历写入排队；锁只在同一数据库事务中有效，不是Redis锁或跨文件/向量库的分布式事务。

会话把耗时评价放在最终条件保存之前，避免为整个模型等待长期持有会话行锁；代价是并发旧请求可能都评价但只保存一个，整份JSON状态也意味着较大的冲突粒度。不能为了“避免冲突”把锁扩大到整个模型调用，更不能根据静态阅读声称已有可观的吞吐提升。

本课核实SQL/对象、仓库约束及旧实验记录。没有查询运行隔离、实际索引/数据量、执行计划、等待图、连接事务参与、MyBatis运行缓存，也没有验证MAX竞态、费用、吞吐或生产恢复。因此可以讲“这些代码在给定条件下怎样竞争”，不能讲“已修复生产丢更新”“本人已独立定位死锁”或“当前库必然是RR”。今天不变更代码、隔离、索引或timeout。

对应面试准备：Q7用本课解释索引/隔离/锁与证据；Q3/Q4接Java并发、Spring模板和条件保存，JVM中的对象锁不代替数据库事务；Q5留给线程/内存诊断；Q8接下一课监控。Redis缓存即使命中，也不能代替MySQL对业务写入的唯一约束与版本仲裁。这里串联的是本项目保证边界，不新增一套通用题库。

## 默认离线动作：在纸上留下两种视角

先画R与V1/V2，箭头标current_version_id，分别写record.version和version_number，避免画成同一个数。再画A/B两条泳道，把B的Hash普通读圈为ReadView建立点、R锁画为排队点、MAX标为普通读、INSERT标唯一仲裁点。写出“当前R=6，但快照MAX=1”为什么允许出现，以及最终哪项约束拒绝B。

另画会话S的两份version8快照、两次评价、两个候选version9，最后只画一条条件UPDATE成功；给先到者添“提交/回滚”两个分支，解释后到者的不同结果。最后对照历史100→100→101，只标“历史记录”；本课MAX图标“条件静态推演”。不运行脚本、不向正式会话提交答案、不要求当天追赶课程。

## 五个闭卷追问

1. version_number、record.version、current_version_id、content_hash和会话request_id各约束什么？为什么既要查重还要唯一键？
2. RR普通读何时通常建立快照，FOR UPDATE与UPDATE怎样读取？完整唯一键已存在等值与范围扫描的锁边界为什么不能混说？
3. 按本课A/B顺序，B已读到当前主记录version6，MAX为什么仍可能是1？联合唯一键和外层Hash恢复各会怎样处理HB？哪些前提改变会影响这个结论？
4. 会话updateState的version+1在哪产生？两个expectedVersion8为什么可能都评价、仍最多保存一份状态？后到UPDATE一定立即返回0吗？
5. 主键命中却很慢时要分别取什么证据？1205/1213/MySQL语句回滚/Spring模板回滚怎样区分？旧实验支持什么，哪些仍未验证？

<details>
<summary>作答后参考：先解释自己的推理，再展开</summary>

1. 内容序号用于同简历排序，record.version用于主记录旧状态条件，指针选当前版，Hash全表去重，request_id约束正式创建身份。事前SELECT与INSERT之间有竞争窗口，唯一检查才最终拒绝同键；不同唯一冲突不能统一当作重复内容成功。
2. 假定标准InnoDB RR，通常首次一致性读建立ReadView；RC通常逐次建立。锁定读/写按当前状态判断、可能等待，不读取别人的任意未提交值，也不刷新所有普通读。完整唯一键命中已存在记录通常是记录锁；范围/非唯一/未命中及RC的唯一外键例外需分开分析。
3. B先Hash普通读得到早期ReadView，A提交后B的锁定读可拿到新R，但普通MAX可沿旧快照得1；唯一检查拒绝已提交序号2，HB又不同于HA，所以catch按HB查不到winner会重抛。实际隔离、快照建立时点、SQL是否到库、是否外层事务等条件都需核实。只是条件推演，未证明当前运行故障。
4. answer构造新对象时version+1，SQL设置实体version并检查数据库旧version/状态。先到者持锁未提交时后到者可能等；先到提交后后到条件不满足为0，先到回滚则后到可能成功。两次评价在保存前发生，数据库仲裁不能撤销已发生费用。
5. EXPLAIN解释访问路径，事务/等待关系解释持锁与排队，还需排除连接池/应用等待。1205非等待环证明，通常语句回滚不保证整事务结束；1213受害者事务回滚。异常若逃出拥有事务的模板，应用层可再触发整事务回滚，外层/吞异常需另看。旧实验只有指定环境的快照/等值/范围/计划及1205恢复，不含当前库配置、简历MAX复现、生产死锁图、性能收益或本人实验能力。

</details>

## 下一课

接续正文[导航第28项｜监控如何判断真实失败](28-HTTP业务终态指标口径与日志关联.md)已交付：从BusinessRequestMetricsFilter.doFilterInternal、BusinessObservabilityService.overview、KnowledgeDocumentTaskMetrics.failed、MicrometerRagAnswerCacheObserver.miss四入口，区分HTTP/业务/证据、累计/窗口、任务计数/实际active、缓存MISS/故障旁路及MDC线程边界。默认离线，不启动服务或重跑旧样本；固定入口：[学习导航](00-学习导航.md)。
