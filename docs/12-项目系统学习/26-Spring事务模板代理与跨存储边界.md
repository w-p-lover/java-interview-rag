# 导航第26项｜Spring事务在哪生效

> 2026-11-01，建议90分钟。26是全项目导航位置，不表示本人已学完前25项。源码基线 `8604f11b26c2bd1393ba5d05d5fe545808f94c65`。只静态读代码、画事务框与失败时序，不连接业务库、上传文件、建会话、启动异步任务或运行锁实验。简历R1/V1/V2与版本号均为纸上符号。

目标：能从真实入口指出“哪一段SQL受哪个事务边界管理”，解释模板与声明式代理的差异，并在抛错、返回false、重复上传和文件已保存时判断什么能撤销、什么需要另外核实。

## 起步顺序与前置（90分钟）

先读业务例子，再看四方法。前置仅需Java方法/异常、SQL INSERT/UPDATE、版本号与Hash；简历业务复用[第19项](19-简历版本证据审计与岗位匹配.md)，Provider锁复用[第25项](25-模型Provider路由锁与索引契约.md)。本课不重新讲PDF解析、模型评价或全部数据库锁。

| 顺序 | 时间 | 动作 |
| --- | --- | --- |
| 业务与事务原理 | 15分钟 | 把对象文件、简历版本、当前指针画成三个状态 |
| 四方法与装配 | 25分钟 | 找execute回调、Mapper调用、catch与模板外操作 |
| 正常链与失败 | 20分钟 | 推演新简历/新版本/切换与插入后失败 |
| 代理/传播/异步边界 | 15分钟 | 对照实际@Transactional入口与显式模板，解释外层事务条件 |
| 离线画图与闭卷 | 15分钟 | 圈出事务框、选择失败点，作答后再看折叠参考 |

## 业务例子：文件已保存，简历新版本插入失败

R1当前指向V1，记录乐观版本为5。用户上传不同内容，选择保存完整正文，系统希望生成V2并把currentVersionId改为V2。应保证“V2记录插入”和“当前指针推进”成对成功，避免数据库里留下一份本次未成功采用的半成品。

实际[ResumeCenterService.save](../../src/main/java/com/javainterview/rag/interview/resume/ResumeCenterService.java#L60)先检查/解析文件，必要时调用files.store，之后才进入store.saveVersion。于是可能存在：对象存储成功、文件元数据READY→简历事务内插入V2→指针条件更新失败→简历SQL回滚。回滚V2不等于删除之前保存的对象文件，也不等于把文件READY撤销。

这不是本轮制造的故障，而是调用顺序揭示的边界。没有业务成功证据时先核实文件资产、简历记录/版本与返回位置，不能看见异常就说“所有数据都没写”。

## 基础原理：事务控制资源，锁控制竞争

数据库事务让同一受管理资源中的一组操作按提交/回滚收束。以本课MyBatis/JDBC为例，前提是Mapper使用与事务管理器对应、能参与事务的DataSource/连接。事务中的SQL执行成功只是阶段结果，提交成功后才算该边界完成；commit本身也可能失败。返回一个Java对象不代表所有外部资源都已原子完成。

Spring的PlatformTransactionManager负责取得/结束事务，TransactionTemplate把这套控制包成execute(callback)：获取或加入事务→执行回调→正常结束时尝试提交，回调抛出RuntimeException/Error时按模板处理回滚并传播。模板也允许status.setRollbackOnly；本课四方法没有主动使用它。false/null只是返回值，本身不是“要求回滚”的指令，框架或参与资源已标记rollback-only则是另一回事。

JDBC事务资源通常绑定当前线程，MyBatis-Spring可以在同一事务内复用连接。Java ReentrantReadWriteLock只决定哪些线程能进入临界区，不控制commit/rollback。多个线程同步进入某方法、数据库原子提交、跨存储恢复是三类问题，不能用一个“加锁了”统一解释。

## 四个主要方法：输入输出与对象职责（25分钟）

| 方法 | 输入→输出 | 本课读法 |
| --- | --- | --- |
| [MySqlModelProviderStore.initialize](../../src/main/java/com/javainterview/rag/modelprovider/MySqlModelProviderStore.java#L37) | Provider/defaults对象→void或异常 | executeWithoutResult内读/可选插Provider/插defaults，明确初始化SQL事务 |
| [ModelProviderRegistry.mutate](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderRegistry.java#L129) | Supplier变更→结果或异常 | 写锁内mutation.get后reload；没有由此建立数据库事务 |
| [MySqlResumeCenterStore.saveVersion](../../src/main/java/com/javainterview/rag/interview/persistence/MySqlResumeCenterStore.java#L53) | SaveVersionRequest→record/version/duplicate | 外层查重→模板内保存→模板外DuplicateKey恢复 |
| [MySqlResumeCenterStore.switchCurrent](../../src/main/java/com/javainterview/rag/interview/persistence/MySqlResumeCenterStore.java#L104) | resumeId/versionId/expectedVersion/time→boolean | 模板内锁记录/查目标/条件更新；false分支没写入 |

### 装配：new对象不等于脱离Spring，也不等于自动有事务

[ResumeCenterConfiguration](../../src/main/java/com/javainterview/rag/interview/web/ResumeCenterConfiguration.java#L23)在@Bean方法中new MySqlResumeCenterStore(mapper, transactions)，返回值作为容器Bean；模板通过参数注入。Provider[配置](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderConfiguration.java#L25)则以注入的PlatformTransactionManager显式new TransactionTemplate。这两种写法都把可用事务能力交给Store，但只有执行模板的方法体才在这里明确开启或加入事务。

本课核对的模板没有显式改传播/隔离：标准默认为REQUIRED、ISOLATION_DEFAULT。简历模板来自注入，其最终运行配置仍可能受容器配置影响；本轮未启动容器或读数据库默认隔离级别，不能把模板存在直接当“已验证当前连接是RR”。@Configuration(proxyBeanMethods=false)控制配置类@Bean方法互调增强，不是关闭整个应用的事务AOP。

### initialize与mutate：同一组件的不同方法也有不同边界

initialize回调先findAll，空时insert Provider，随后insertDefaults；在没有既有外层事务的通常路径中，两次写入在一个模板事务完成。第二次SQL异常逃出回调时，第一条尚未提交的插入也随事务撤销。[insertDefaults SQL](../../src/main/java/com/javainterview/rag/modelprovider/ModelProviderMapper.java#L32)使用INSERT IGNORE，忽略并正常返回不等同抛出异常，不能为未抛的冲突虚构回滚路径。

同Store的updateDefaults却只是单条条件UPDATE，没有使用这个模板。第25项已核实Registry.mutate=写锁→mutation→reload；把“Store有TransactionTemplate字段”推广成“所有方法都由同一事务包住”会误判SQL成功后reload失败的状态。回滚管理的是参加事务的数据库修改，不是解密、Map.clear、volatile快照赋值或整个JVM状态。

### saveVersion：查重优化、事务保存、冲突恢复分三段

方法先在模板外按contentHash找已有版本，命中直接duplicate(existing)。没命中才执行transactions.execute，回调进入[private saveInTransaction](../../src/main/java/com/javainterview/rag/interview/persistence/MySqlResumeCenterStore.java#L67)，再查一次Hash，减少已可见重复。第一次查询不保证第二个并发请求不会插入，最终仍依赖唯一约束。

新建简历时生成recordId/versionId，先insertRecord再insertVersion；两步在模板回调内。给已有简历加版本时先[lockRecord FOR UPDATE](../../src/main/java/com/javainterview/rag/interview/persistence/ResumeCenterMapper.java#L25)，再算MAX(version_number)+1、插版本、用记录version条件更新current指针。若找不到记录或UPDATE返回数不为1，抛RuntimeException（冲突类继承RuntimeException），让本回调的插入随事务失败撤销。

[DDL](../../deploy/mysql/init/032_resume_center.sql)把content_hash设为全局唯一，把(resume_id,version_number)设为记录内唯一；并非每份简历各自允许一份同Hash文件。行锁用于同记录版本号计算/推进，条件version表达写入前提，唯一键仲裁并发重复。事务让这些SQL成组收束，但不会让所有查询都变成锁定查询，也不证明任意隔离级别下MAX普通读与并发序号都永不冲突；具体快照/当前读和冲突处理留到下一课。

若insertVersion等抛DuplicateKeyException，它先越过execute回调，由模板处理失败；saveVersion在execute外catch，然后重新按Hash找winner，找到则返回duplicate(winner)，找不到就重抛原异常。不是所有唯一冲突都能解释成重复内容：例如记录内版本号冲突且该Hash没有winner，不会伪装成重复成功。

正常HTTP调用、没有外层事务且Mapper参加同一模板资源时，execute失败后该新事务已回滚，catch查询才是恢复读取。若未来外层有REQUIRED事务，模板可能加入同一物理事务，异常可把它标为rollback-only；catch不保证“已经开启一笔干净新事务”，读winner也受可见性影响。不能拿此catch当REQUIRES_NEW、自动重试次数或无条件成功保证。

### switchCurrent：false是业务判断，不是回滚口令

模板回调锁R1，读目标版本，检查current存在、expectedVersion相等、目标版本属于R1。不满足就return false，这条分支此前只读取/加锁，没有插入，因此正常结束也没有需要撤销的新版本。满足才条件updateCurrentVersion并返回影响数==1。

[上层Service.switchCurrent](../../src/main/java/com/javainterview/rag/interview/resume/ResumeCenterService.java#L99)也有归属预检；Store仍在锁内再次检查，保护判断与保存间的变化。Store返回false后Service才抛冲突，抛错位置在模板execute之外，不能倒过来声称“Service异常使刚才模板自动回滚”。当前false路径没有成功写入，所以不需要靠这个误解解释安全性。

若成功路径请求仍指向当前同一versionId，只要expectedVersion匹配，SQL没有“新旧指针不同”的额外条件，仍执行version=version+1；切换状态相同也可能推进记录版本。这个version与简历内容version_number不同；更新对象名称与岗位采用锁定记录里的值，不是页面任意传入的新名称。

## 正常调用链与状态变化（20分钟）

```mermaid
sequenceDiagram
    participant H as 简历Service
    participant F as 文件资产/对象存储
    participant S as 简历Store
    participant T as TransactionTemplate
    participant D as 事务内Mapper/MySQL
    H->>F: 可选store原文件（先完成）
    H->>S: saveVersion(文件ID、Hash、正文等)
    S->>S: 模板外按Hash查重
    S->>T: execute(callback)
    T->>D: 获取/加入数据库事务
    T->>S: 执行saveInTransaction
    S->>D: 查重→锁R1→算序号→插V2→条件推进指针
    S-->>T: 本地SaveVersionResult
    T->>D: 尝试提交（或异常回滚）
    T-->>S: execute返回（加入外层时不保证物理已提交）
    S-->>H: result
    H->>S: detail重新查询
```

图是已有记录、非重复内容路径。新建记录没有lockRecord分支；saveFullText=false时前面没有保存对象的调用；加入既有外层事务时最终物理提交由外层决定。

| 时点 | R1指针/记录version | 新版本V2 | 文件资产 | 能证明什么 |
| --- | --- | --- | --- | --- |
| 初始 | V1/5 | 无 | 可无 | 旧数据库状态 |
| files.store已返回 | V1/5 | 无 | 可已READY且有对象 | 文件阶段完成，不是简历保存完成 |
| 回调内insertVersion后 | 本事务尚未推进/5 | 本事务已插入 | 不由简历模板管理 | SQL执行中，未证明提交 |
| 条件UPDATE成功 | 本事务V2/6 | 本事务存在 | 保持 | 回调形成结果，不等于外层HTTP成功 |
| 新模板事务提交成功 | V2/6 | 已提交 | 保持 | 该数据库边界完成 |
| 若指针更新抛错并回滚 | 恢复V1/5 | 本次插入撤销 | 之前成功文件仍可能存在 | 数据库回滚非跨存储撤销 |

以上不声称其他连接在中间一定读到什么；可见性还取决于隔离级别、读取类型和提交时刻。返回detail发生在store保存之后，多条查询不自动组成与刚才写入同一快照，响应失败也可能发生在写入已完成后。

## 代理、自调用与传播：用实际项目对照（15分钟）

### 为什么private辅助调用这里仍在事务内

声明式@Transactional通常靠代理拦截外部调用，按元数据进入/加入事务，方法返回/抛错后决定完成。直接this.inner不会再次经过代理，因而不能仅靠inner注解重新开启传播行为。JDK代理与类代理还有可见性/覆写能力区别，不能背“所有非public必然失效”。

本课saveInTransaction是private并且直接调用，但事务已由外层execute建立。它不需要再次拦截就能让本线程、同资源的Mapper参加当前事务；“自调用不能新增代理语义”不等于“内部SQL自动脱离已有事务”。不需要为这个合法模板模式加自注入或拆空Bean。

真实声明式对照是[QuestionBankService.startSession](../../src/main/java/com/javainterview/rag/interview/bank/QuestionBankService.java#L180)：public方法标@Transactional，[Controller.start](../../src/main/java/com/javainterview/rag/interview/web/QuestionBankController.java#L117)经注入的bank调用，[配置](../../src/main/java/com/javainterview/rag/interview/web/QuestionBankConfiguration.java#L103)注册Service。正常启用事务AOP时，这是容器可以增强的外部入口；本轮没启动容器检查实际代理类型。

注解边界覆盖整个startSession：requestId查重、资料/题目校验与会话创建/usage都在方法体中。不要把“没有Chat调用”说成“所有本地查询校验都在事务外”。[末尾](../../src/main/java/com/javainterview/rag/interview/bank/QuestionBankService.java#L274)调用sessionService.start再recordUsage；属于同管理器资源的数据库修改可参加该事务，HTTP返回、内存对象或远端工作不会因此成为可回滚资源。已有题库业务规则沿第20项，本课不建正式会话验证。

### REQUIRED与异常被捕获后怎么办

REQUIRED有事务就加入，没有才新建；execute返回不能普遍当作物理commit完成。若参与外层事务的内层失败使共享事务rollback-only，外层catch后继续返回仍可能在最终提交时报UnexpectedRollbackException。catch只影响Java控制流，不清除事务失败标记。

REQUIRES_NEW会暂停外层并使用独立事务，可能另外占连接，内层提交不随外层回滚；NESTED依赖保存点支持，仍受外层最终提交制约。本课入口没有显式设置这两种传播，不把它们写成已有恢复措施。也不因为出现重复冲突就顺手改传播或隔离。

默认声明式规则通常对RuntimeException/Error回滚，受检异常需结合rollbackFor等规则；模板的callback不声明受检异常，本课实际失败类均是运行时异常。不要把代理注解的全部异常规则不加区别套到每段普通Java代码。异常吞掉后正常返回通常导致尝试提交，但数据库或参与事务已标记rollback-only时仍可能失败；只有看catch位置和状态才知道。

## 文件、异步、模型与锁的边界

[FileAssetService.store](../../src/main/java/com/javainterview/rag/file/FileAssetService.java#L23)有UPLOADING→对象put→READY的独立状态过程，异常时markFailed再抛出；它不是简历Template的回调。保存对象成功后简历事务失败，本Service.save没有在这个catch里统一删除文件的补偿分支。文件可能被后续同Hash复用或待一致性核实，不能未经引用核实直接删除；纯学习不操作它。

知识任务[submit](../../src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskService.java#L52)写任务后schedule，[FutureTask](../../src/main/java/com/javainterview/rag/knowledge/task/KnowledgeDocumentTaskService.java#L90)交executor。调用方线程的JDBC事务不会自动传给Worker；本课仅核对提交/线程切换，不宣称Worker所有方法都非事务。若未来在外层加事务后提交线程池，Worker还可能先于提交读取任务，不能把“executor接收成功”当afterCommit保证。

MySQL本地事务不能撤回已执行HTTP/Chat/Embedding费用、Qdrant/Lucene写入或对象文件；补偿/条件状态/attempt和恢复是另外的工程机制。不要把模型调用移进长事务来追求不存在的全局原子性：等待模型期间占用连接/锁，会增加池等待和重复成本。第21/22项评价已发生后保存冲突的费用边界仍成立。

## 失败推演、设计理由与验证范围

| 失败点 | 代码边界中的结果 | 不能推出的结论 |
| --- | --- | --- |
| 新建record后insertVersion异常 | 异常越过模板，通常新事务回滚两步 | record已插过就一定永久留下 |
| 旧record插V2后指针UPDATE为0 | 抛ResumeCenterConflictException，撤销本次事务写 | 只回滚最后一条SQL |
| 同Hash并发唯一冲突 | 模板处理失败后外层按Hash找winner；无winner重抛 | 任意DuplicateKey都等于重复内容成功 |
| switchCurrent校验不通过 | callback返回false，无先前写入 | false自动要求rollback |
| files.store成功、简历模板失败 | 文件阶段可能已完成，简历SQL回滚 | 文件已自动删、费用已退 |
| Provider SQL成功、reload失败 | mutate只有写锁，沿第25项可DB新值/旧快照 | Java finally释放锁会撤销SQL |
| 模板提交成功、detail/HTTP失败 | 可能已保存，需要查当前记录版本 | 再次盲重试一定是第一次执行 |
| 内层REQUIRED失败被外层catch | 共享事务可能rollback-only | catch之后一定能正常commit |

短模板把需要一起变更的数据库行放在一个清晰回调内；唯一键处理查重竞争，锁/条件更新处理记录推进；文件与慢处理放在前面避免长期占用简历事务。这让边界可审查，也保留跨资源残留、后续读取失败、冲突恢复与事务可见性的代价。不是一课能证明所有部署、连接池或锁场景正确。

复用[既有事务学习包](../../learning-packs/interview-guide/spring/transactions-and-failures.md)的一至六节基础，本课按真实代码补足模板与private调用、saveVersion无页面expectedVersion入参、startSession校验也在注解方法内等细节。保存新版本的条件版本取锁定记录；切换当前版本才显式接受页面expectedVersion，不把两条路径混用。既有八股资料只读，不批量出题。

技术连接：Spring IOC通过@Bean与构造器提供Mapper/模板，AOP只是声明式入口的一种实现；Java lambda/private调用与RuntimeException决定本地控制流；MySQL事务/锁/唯一键/条件version分别保护不同状态。Q3/Q4连到线程切换和失败恢复，Q5连到线程绑定连接与连接池占用而非堆对象一起回滚，Q7连到快照/当前读与锁，Q8连到“SQL阶段/commit/返回/文件状态”的证据层次。Redis/RAG/模型不参加这笔简历JDBC事务。

本轮只读四方法、直接装配/Mapper/DDL、Service文件顺序和声明式/线程支持局部。未启动容器核对实际事务管理器/代理/隔离，未查连接/运行SQL、上传文件、建会话或测试回滚/并发；DDL是仓库声明，不是当前库已迁移证据。全部失败为静态推演，不是新运行事故或自动开发候选；复盘仍11-04。

## 默认离线动作

在纸上画Service.save→files.store→Store.saveVersion→execute→private保存→detail。只把回调内SQL圈进事务框，文件和detail留在框外；在insertVersion后、UPDATE后、execute返回后各打一个失败点。分别写出record、version、文件对象和HTTP可能保留什么。

再画同一对象private调用与Controller→事务代理→startSession两条线，解释前者不需要代理也已有模板事务、后者何处才经过拦截。最后给saveVersion添一个假设的外层REQUIRED框，标出execute返回后尚未物理提交，DuplicateKey catch为何不一定获得新事务。仅推演，不向真实代码加注解或启动任务。

## 五个闭卷追问

1. 四个主要方法中，哪些显式使用事务模板，哪个只有Java锁？同一个Store有模板字段，能否推出其全部方法都在事务内？
2. private saveInTransaction是直接调用，为什么这里的Mapper仍可处于事务中？和@Transactional同类自调用不能触发新传播行为有什么区别？
3. saveVersion从外部查重到catch恢复的顺序是什么？新建/已有简历两分支分别怎样写，哪种唯一冲突才可返回duplicate？
4. switchCurrent返回false为什么不能泛化成回滚？同一当前versionId重复切换会不会推进record.version？保存新版本与切换接口的expectedVersion来源有何不同？
5. 文件已READY、SQL回滚、Provider刷新失败、异步线程、外层REQUIRED各有什么边界？为什么execute返回、方法正常返回和HTTP成功不能统一当作全业务提交成功？

<details>
<summary>作答后参考：先闭卷解释，再展开</summary>

1. initialize、saveVersion、switchCurrent执行模板，Registry.mutate只写锁并reload。updateDefaults直接Mapper条件SQL，不因同Store有字段而自动加入初始化事务。
2. execute先建立/加入本线程事务，private辅助只沿现有事务继续调用Mapper，无需重新过代理。自调用的问题是不能凭内部注解新增代理拦截语义，不是自动离开已有事务。
3. 模板外查Hash→execute回调再查→新建时插record/version，已有时锁record算序号/插version/条件推进→execute完成；DuplicateKey外catch按Hash找winner，无winner重抛。通常无外层时模板失败后已回滚；外层REQUIRED条件下不能声称是新事务恢复。
4. false只返回值，当前false分支之前未写。成功SQL即使同指针也version+1；saveVersion取锁定记录version更新，switchCurrent接收页面expectedVersion并重检归属。返回false后上层抛错发生在模板外，不是这次SQL的回滚触发点。
5. 文件不在简历模板中，Provider锁不包DB/reload事务；线程池不继承调用线程JDBC事务；REQUIRED可共享物理事务与rollback-only。execute成功返回可能只是加入外层，HTTP/后续detail还可失败，数据库事务也不能撤销外部模型费用和文件。需按资源和时点核实。

</details>

## 下一课

接续正文[导航第27项｜MySQL现场如何解释](27-MySQL快照当前读版本条件与锁等待.md)已交付：从ResumeCenterMapper.lockRecord/updateCurrentVersion、MySqlResumeCenterStore.saveInTransaction、InterviewSessionMapper.updateState四方法解释快照/当前读、索引/唯一键与锁等待，补锁后普通MAX旧快照和会话条件写的离线推演。复用既有RR历史记录，不自动运行脚本/SQL或改隔离；本人实际操作以后另记证据。固定入口：[学习导航](00-学习导航.md)。
