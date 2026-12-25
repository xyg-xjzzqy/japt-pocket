# 隐式不变量审计与机器验证

范围：认证会话、闪开充电、正方教务、快递/公交、校园水控与业务流程、运行时生命周期。  
结论：保留 **43 个安全关键候选**；其中 2 个获得机器可执行反例，2 个获得锁协议证明，另有有限状态模型证明“三键原子发布”可消除一类可见混合态。**这不是对整个应用所有语义不变量完备性的证明**；没有覆盖的模块仍需单独规约。

本次只读审计未改动应用源码；机器产物在 `formal/`。下面的反例是源码语义推导或机器模型结果，除特别注明外未新增 JVM 运行测试。

## 1. 机器验证结果

### 1.1 TLA+：充电会话多键写入（CHG-07）

`formal/TokenSessionWrites.tla` 对两个并发登录写入者检查安全不变式：

```text
SessionConsistent ==
  (token = NONE) <=> (mobile = NONE)
  AND (token # NONE => mobile = Owner[token])
```

- `AtomicPublish = FALSE` 模拟现行 `loginWithSms` 依次独立写 token、mobile、清 last_record。TLC 在第二个状态找到反例：`token="TA", mobile="NONE"`，已违反会话一致性。继续交错还能让较早写入者用旧手机号覆盖后写入者的 token。
- `AtomicPublish = TRUE` 模拟同一临界区发布三个字段。TLC 穷举有限模型：7 states generated / 5 distinct，**无错误**。
- 边界：这证明的是两写入者、两类 token 的有限抽象模型，不等于对所有 Android 进程终止/磁盘持久化行为的端到端证明。它说明 CHG-07 中“独立三写”的缺陷和加锁快照的修复方向。

运行：

```powershell
java -cp C:\Users\X\AppData\Local\Temp\japt-tla\tla2tools.jar tlc2.TLC -nowarning -config formal\TokenSessionWritesBroken.cfg formal\TokenSessionWrites.tla
java -cp C:\Users\X\AppData\Local\Temp\japt-tla\tla2tools.jar tlc2.TLC -nowarning -config formal\TokenSessionWritesAtomic.cfg formal\TokenSessionWrites.tla
```
第一条应报告 `SessionConsistent is violated`；第二条应报告 `Model checking completed. No error has been found.`

### 1.2 Z3 位向量：课表周次窄化（AS-02）

`formal/verify_bitvectors.py` 将 JVM `Long.toInt()` 建模为低 32 位截断再符号扩展，Z3 证明：

1. 当且仅当原值在 `[-2^31, 2^31-1]` 内，截断无损（越界时不等式的可满足性为 unsat）。
2. 越界存在反例；并检查具体值 `47244640257 = 11*2^32+1` 截断后等于 `1`。

因此 `ScheduleEngine.weekOffset` 对极端年份不满足“返回真实周偏移或空值”；AS-02 的遥远日期被解释为第 1 周是 JVM 语义下的确定结果。脚本依赖 `z3-solver`（本机使用临时目录，可用 `JAPT_Z3_PATH` 指向其路径）。

### 1.3 已成立的证明

- **INV-AUTH-07**：`ZfAuthClient.kt:65-93` 在同一 `stateLock` 中递增 generation、清 Cookie，并在提交前复查 generation；因此旧临时 jar 不可能在失效后覆盖新登录。结论只限该客户端，不外推到控制器版本协议。
- **INV-AUTH-08**：`TokenStore.kt:118-143` 的 `getSecret/putSecret/commitSecretIfToken` 共用 `secretLock`；条件读取-token和写入-密文位于同一临界区。结论只限进程内这些 API，不涵盖跨键事务、异步落盘或其它直接覆盖同键的入口。

## 2. 闪开充电（8）

| ID | 隐式不变量与反例 | 位置 / 状态 |
|---|---|---|
| CHG-01 | **旧会话动作不得影响新账号。** A 启动请求在途；logout 不清 `startingOutletNo`/动作代次；登录 B 不被 `actionBusy` 阻止；放行 A 的 authExpired 会无条件 clearSession，把 B 踢下线；A 成功响应还会写入 B 的反馈并刷新 B。 | `ChargingViewModel.kt:439-475,491-509,536-566,594-621,745-763`；`ChargingScreen.kt:567-579`；确定可达。 |
| CHG-02 | **ID/计费整数必须有限、范围合法且为整数。** `"1e309"` 经 Double→Long 成 `Long.MAX_VALUE`，可被当作当前订单 ID 或计费类型发送；`"1.9"` 被截断为 `1`。 | `ChargingParser.kt:325-338`，转成 `NaNF/Infinity.toLong`；确定。 |
| CHG-03 | **写操作必须明确受理。** `{}`/`{"foo":"bar"}` 被启动、停止、短信发送解析成成功并展示；缺 code/success 不报错。 | `ChargingParser.kt:147-151,216-236,287-303`；确定。 |
| CHG-04 | **成功码也不得掩盖业务失败。** `{"code":"1","msg":"验证码发送失败，请稍后重试"}` 被当成功，清滑块票据并进入 60 秒冷却；停止“停止失败”也展示成功。 | `ChargingParser.kt:147-151,223,234`；`ChargingViewModel.kt:410-423`；确定。 |
| CHG-05 | **短信回调须绑定当前验证码代次。** dismiss/refresh 不失效在途发送；迟到成功会清掉新流程票据；发送成功后迟到 loadCaptcha 可把验证码重新写回。正常 UI 禁用降低可达性。 | `ChargingViewModel.kt:295-317,398-436,646-665`；公共 VM API 可达。 |
| CHG-06 | **新手机号必须先重新收码。** 冷却结束后改 B 号并点重新验证，`smsRequestedMobile` 先改成 B，却只刷新滑块不发短信；旧 `smsMessage` 仍在，canLogin 提前为真并可提交旧码。 | `ChargingInteractive.kt:241-261,483-487`；`ChargingViewModel.kt:388-394,656-665`；正常 UI 可达。 |
| CHG-07 | **三键会话快照原子发布。** 现行 token→mobile→last_record 三次独立写；读者可见新 token/旧 mobile 或空 mobile，失败/并发清 record 还可丢新订单。TLC 已给出反例。 | `ChargingRepository.kt:216-218,65-69`；`TokenStore.kt:123-125,186-191`；机器验证。 |
| CHG-08 | **迟到回写隔离依据是会话代次而非 token 值。** 旧 refresh 读到 T，退出重登仍返回同一 T；旧响应经 `commitSecretIfToken(T, ...)` 通过，覆盖新会话手机号/订单。属性强制 oldToken≠newToken，漏掉 ABA。 | `TokenStore.kt:133-143`；`ChargingRepository.kt:236,277,299`；服务端复用 token 时确定。 |

## 3. 正方教务（8）

| ID | 隐式不变量与反例 | 位置 / 状态 |
|---|---|---|
| AS-01 | **只有已识别的业务容器为空才可覆盖缓存。** `hasAnyArray` 递归任意数组；`{"foo":[],"msg":"会话失效"}` 被成绩/考试/教室解析成 `Data(empty, explicitRows=true)`，而非 Failure。 | `ZfResponseChecks.kt:45-50`；`ZfGradeParser.kt:68-79`；`ZfExamParser.kt:76-85`；`ZfRoomParser.kt:43-59`；确定。 |
| AS-02 | **周偏移不得截断。** 超远星期一把 47244640257 窄化为 1，返回第 1 周课程。Z3 已证，属性只到 0..20 周。 | `ScheduleEngine.kt:82-90,145-157`；机器验证。 |
| AS-03 | **成绩/学分/绩点有限且在业务域。** `"NaN"` 被解析，`Math.round(NaN)=0` 把损坏成绩伪装成平均分 0；Infinity 可产生巨大均值，负绩点产生负 GPA。 | `ZfGradeParser.kt:168-190`；`ZfGradeSyncPolicy.kt:59-83,140-141`；确定。 |
| AS-04 | **失败响应不得匹配成功子串。** `{"success":false,"msg":"该时间段已被占用"}`、`"保存未能成功"` 均 true，提交层当成功返回。 | `ZfClassroomBooking.kt:178-179`；`ZfClient.kt:243-246`；确定。 |
| AS-05 | **请求的每个节次必须原样提交或整单拒绝。** `sections=[1,21]` 通过 any 校验，21 被过滤，只预约第 1 节。 | `ZfClassroomBooking.kt:100-114,165-168`；确定。 |
| AS-06 | **同课程补考/重修只计一次。** 一条带 code、一条缺 code 的同名同等学分记录被分到 `code:` 与 `name:` 两类，重复计分计学分；需先明确“缺 code 与带 code 必为同课”的匹配规则。 | `ZfGradeSyncPolicy.kt:29-46,121-129`；反例确定，业务身份有歧义。 |
| AS-07 | **否定词优先。** `isFree("非空闲")`、`"不空闲"` 先命中“空闲”返回 true，进入空闲教室结果。 | `ZfRoomParser.kt:102-109`；确定。 |
| AS-08 | **空教学周不能展开课程。** `totalWeeks=0/-3` 被 `coerceAtLeast(1)` 变成可教学；第 1 周仍有 session。 | `ScheduleEngine.kt:97-103,119-129`；确定。 |

## 4. 运行时与本地状态（8）

| ID | 隐式不变量与反例 | 位置 / 状态 |
|---|---|---|
| RT-01 | **取件码 TTL 只能从真实数据刷新起算。** 失效平台触发重建时 `needsAttention` 分支用当前 now 重新盖时间，7 小时旧码被续命；`lastRefreshAt=null` 也被当新鲜。 | `ParcelWidgetSnapshots.kt:32`；`ParcelViewModel.kt:117-121`；`WidgetContent.kt:69,79-100`；确定。 |
| RT-02 | **过期必须主动生效。** TTL/下一节课只在 `buildViews` 时比较，桌面 RemoteViews 不自行重算，也没有到期 alarm；休眠/周期刷新可让旧码或旧“下一节”滞留。 | `ParcelWidgetProvider.kt:14-38`；`ScheduleWidgetProvider.kt:15-45`；`ParcelWidgetSync.kt:22-24`；生命周期反例。 |
| RT-03 | **旧闹钟回调不得删新计划。** requestCode 按排序复用；旧 A 的广播在重排 B 后到达，只凭 code=20000 markDelivered，删掉 B 的跟踪；B 之后无法被取消。 | `ClassReminderPlan.kt:45-49`；`ClassReminderReceiver.kt:14-30`；`ClassReminderScheduler.kt:64-68`；确定交错。 |
| RT-04 | **清理承诺具有持久效果。** 先 NonCancellable 清库，再在可取消 viewModelScope 清 APK；离页可只清前者。按钮计数只看加密缓存，0 后禁用，残留 APK 不计数、不自愈。 | `SettingsViewModel.kt:82-86,200-206`；`AuthSessionController.kt:846-852`；`AppUpdateRepository.kt:242-246`；`SettingsScreen.kt:503-508`；确定。 |
| RT-05 | **开启失败不能留下有效授权。** 先写 chat token/userId/nickname，再挂起写 enabled；取消/IO 失败留下有效 token 但开关 false，入口隐藏且未注销服务端。 | `ChatRepository.kt:54-57`；`SettingsViewModel.kt:154-165`；`ToolsScreen.kt:179-187`；确定。 |
| RT-06 | **401 清理必须比较并删除原子化。** 旧 T1 401 通过 `if` 检查后，新 enable 写 T2，旧流程再 clear+disable，注销新会话。现有测试只在请求内部换 token，未卡在 check-clear 之间。 | `ChatRepository.kt:154-159`；`TokenStore.kt:178-184`；确定交错。 |
| RT-07 | **Debug 日志也不得输出 bearer 票据。** CAS 把 TGT 放在 path；Debug 启用 Logcat，SafeLogInterceptor 对文件用了脱敏路径，对 Logcat 却用 encodedPath。 | `CasClient.kt:131-141`；`NetworkClientFactory.kt:112-128,181-184`；确定，限于 Debug。 |
| RT-08 | **SemVer 不可解析不得伪装成 0。** `2.3.2147483648` 的溢出段变 0，于是低于 2.3.2，被判定无更新。 | `AppUpdateModels.kt:295-297,238`；确定。 |

## 5. 认证与会话（8）

| ID | 隐式不变量与反例 | 位置 / 状态 |
|---|---|---|
| INV-AUTH-01 | **显式重登开始即令旧观测失效。** 原未登录不递增版本；挂起的失败登录期间旧 `markZfSessionAlive(V)` 仍置已连接；失败不回滚。CAS 登录也未预先递增版本，旧 lost 可清新 Cookie。 | `AuthSessionController.kt:507-516,601-613,643-648,757-770`；确定。 |
| INV-AUTH-02 | **探活成功只归因于自身提交。** `ensureSession(V)` 忽略 `markZfSessionAlive(V)` 的 false 返回值，把任意 `V+1` 当自己的成功并缓存，之后可能用新账号共享 jar 发请求。 | `ZfClient.kt:487-499`；确定交错。 |
| INV-AUTH-03 | **请求绑定发起时 CAS 代次。** `SwzxAppClient` 只在 ensureSession 内持锁；HTTP 锁外共享 probeHttp/CookieJar，无请求级版本检查；A 请求可在 B 切换后带 B Cookie 读取/写入。 | `SwzxAppClient.kt:81-88,207-293`；确定交错，写路径影响最大。 |
| INV-AUTH-04 | **TLS 宽限只宽身份锚点、不宽有效期。** 内置锚点签发的过期叶证书仍被接受；链时间、BasicConstraints/keyUsage 未检查，还允许提前一天生效。 | `SchoolPinnedTls.kt:23-52,70-73,102-104`；给出过期证书反例，无现成测试。 |
| INV-AUTH-05 | **账号快照来自单一提交。** snapshot 无锁逐字段读，publish 分写 accountInfo/connectedKinds；可发布新 CAS+旧 hint，或两 StateFlow 瞬间不一致。 | `AuthSessionController.kt:854-870`；并发可疑/短暂可见性。 |
| INV-AUTH-06 | **失败登录不改写已提交身份。** 登录 B 失败后 hint 写成 B 但未连接；若 CAS 仍 A，下次登录 A 被误判换号清缓存。可能是在记“最后尝试账号”，需明确合同。 | `AuthSessionController.kt:621-648`；行为确定，语义待确认。 |
| INV-AUTH-07 | **ZfAuthClient 提交/失效线性化。** 同锁递增 generation 并清 jar；提交复查 generation。成立（见 §1.3），不涵盖上层控制器。 | `ZfAuthClient.kt:65-93`；已证成立。 |
| INV-AUTH-08 | **TokenStore 条件密文写原子。** get/put/commit 共用 secretLock，条件检查写同一临界区。成立仅限进程内 API。 | `TokenStore.kt:118-143`；已证成立。 |

## 6. 水控、宿舍电费与校园流程（6）

| ID | 隐式不变量与反例 | 位置 / 状态 |
|---|---|---|
| ELE-ACCT-01 | **电表读数身份属于当前 scope。** CAS 学号缺失时回退无关 zfAccountHint；纯 CAS scope 可用 B 的学号查询并缓存到 A 的键，并写回配置。 | `ElectricityRepository.kt:161-180,888-917,1456-1473`；`AuthSessionController.kt:661-673`；确定跨账号污染。 |
| QZXY-CLOUD-START-01 | **可能已送达的启动先留不可丢的待确认单。** 先 POST，成功才落盘；超时/非JSON/缺success后结束，busy释放可重启，但水阀可能已开。 | `QzxyRepository.kt:515-567,1431-1438`；`QzxyWaterScreen.kt:607-616`；确定协议缺口。 |
| QZXY-BLE-SETTLE-01 | **上传结果不明须锁存非NONE pending。** 启动订单以 blePending=NONE落盘；停止上传异常/UNCERTAIN/缺确认只抛错不写 pending，清表未确认也只抛错；UI 释放 busy 可重传。 | `QzxyRepository.kt:934-957,1188-1248`；`QzxyWaterScreen.kt:652-663`；确定。 |
| LIB-UNCERTAIN-01 | **非幂等借阅结果不明后必须禁止直接再提交。** LibClient 对网络中断返回 Pending 且不自动重试，但 UI 仍给“继续使用”，退出只拦 Submitting；重载成 Ready 后可再次 POST。 | `LibClient.kt:618-639`；`LibraryBorrowScreen.kt:582-612`；`BookDetailScreen.kt:155-291`；确定。 |
| BPM-DAYS-01 | **请假天数与起止区间一致。** days 仅在日期改变时重算；直接改字段为 0/999/abc 仍过校验入载荷，日期校验不消费 days。 | `LeaveScreen.kt:502-549,611-632,2316-2331`；`BpmFormParser.kt:1297-1325`；确定。 |
| QZXY-WALLET-PARTIAL-01 | **部分失败不得替换完整旧快照。** 钱包/校园卡/消费码/两个月账单各自 runCatching 后 getOrNull，再无条件覆盖 KEY_WALLET；缺项新快照可覆盖完整旧缓存。 | `QzxyRepository.kt:310-359`；确定。 |

## 7. 快递与公交（5）

| ID | 隐式不变量与反例 | 位置 / 状态 |
|---|---|---|
| PB-01 | **列表已有的有效取件码不得被重查清空。** SF 短信凭据固定 mimp=1；列表映射 pickupCode；重查对 mimp=1直接 null；仓储包成 Success(null)，VM 把列表缓存码改 null。 | `SfAdapter.kt:113-130,269-289,309`；`ParcelCapabilities.kt:42-48`；`ParcelRepository.kt:122-137`；`ParcelViewModel.kt:716-772`；确定必现。 |
| PB-02 | **能由列表取到的码不得因更小探测上限被判无码。** 淘宝列表翻完所有页，但取件码只探前3页/30条，目标第31条被 null 并走 PB-01 清缓存；SF旧凭据取件码只探前5页/50条且驿站兜底只看这些页，第56条可漏。 | `TaobaoAdapter.kt:264-270,368-393,459-460`；`SfAdapter.kt:251-260,292-335,582-583`；淘宝确定，SF条件确定。 |
| PB-03 | **非法时间返回 null。** `SimpleDateFormat` 默认 lenient 且 parse(String) 不验整串：`2026-02-31 10:00:00` 进位为3月，尾随 `xyz` 仍接受；结果非 null，影响排序。且隐式设备时区（显示同地往返，故只报解析缺陷）。 | `PddAdapter.kt:665-670`；`TaobaoAdapter.kt:329-334`；`ParcelScreen.kt:351-358`；确定低危。 |
| PB-04 | **站点无坐标不得伪装成(0,0)查周边。** 缺/NaN lat/lng 回退0并拼入 nearlines；结果像“该站暂无线路”。上游是否返回缺坐标未实锤。 | `BusParser.kt:84-93`；`BusRepository.kt:47-55`；解析缺陷确定，线上触发待证。 |
| PB-05 | **不同站不得仅因同序号被去重。** 两个 order=1 的不同站名只保留第一条；若上游保证 order 唯一则不是缺陷，未实锤。 | `BusParser.kt:51-58`；逻辑确定，契约待证。 |

## 8. 处置建议

1. **先阻断隐私/跨账号与写操作**：RT-01/02/07、ELE-ACCT-01、INV-AUTH-01/02/03/04、CHG-01/02/03/04/06、QZXY-CLOUD-START-01/QZXY-BLE-SETTLE-01、PB-01/02。
2. **把失败语义从“无异常”改为显式合同**：AS-01/03/04/05/07、CHG-03/04，每项先加负例测试再修复。
3. **并发修复必须落在发布/清理协议上**：CHG-07 的原子快照、CHG-08 的 generation、RT-03/06 的条件删除、INV-AUTH-02 的返回值归属；只加防抖或在 UI 禁按钮不足以构成证明。
4. **先明确歧义合同**：AS-06（缺课程号如何归属）、INV-AUTH-06（失败登录是否保留尝试账号）、PB-04/05（缺坐标和 order 上游保证），否则“修复”可能固化错误假设。
5. 机器证明应进入回归：TLC 的 broken 配置预期失败、atomic 配置必须通过；Z3 脚本必须通过。后续若实现原子 TokenStore 快照，应把 `AtomicPublish = TRUE` 对应的真实实现与 TLA 模型逐项对应，再用并发单测覆盖进程边界/失败回滚。

## 9. 阶段 3–4 闭环进展与新增机器证明（2026-12-24）

### 9.1 新增 TLA+ 模型检测（`formal/`）

- **`formal/Chat401ClearRace.tla`**（对应 `RT-06`）：
  - `Chat401ClearRaceBroken.cfg`（`AtomicCAS = FALSE`）：TLC 在 8 个状态内给出确定反例 `Invariant ActiveSessionPreserved is violated`，复现旧 T1 401 误清已提交新会话 T2。
  - `Chat401ClearRaceFixed.cfg`（`AtomicCAS = TRUE`，对应 `ChatRepository.invalidateIfCurrent` 在 `sessionMutex + localStateLock` 下原子检查并清理）：TLC 穷举 6 states / 4 distinct，**无错误**。
- **`formal/ChatCacheCoherency.tla`**（新增 `CHAT-CACHE-01`，对应 `server/chat/chat_server.py` 阶段 1 版本化只读缓存）：
  - 建模 `ChatStore` 写事务（递增 `pathSeq` + `fileSig` + 清缓存）、拉黑操作以及绕过 `ChatStore` 的外部裸 `sqlite3` 写入（仅改变 `fileSig`）。
  - `ChatCacheCoherency.cfg`（`MaxSeq = 3`）：TLC 穷举 239 states / 112 distinct，**`CacheMatchesTruth` 与 `BlacklistNeverBypassed` 均无错误**。

### 9.2 已修复并纳入回归/属性测试的反例闭环

- **前序已闭环（12 项 + 既有已修项）**：`AS-01/02/03/04/05/07/08`、`CHG-02/03/04/07/08`、`RT-06/07/08`、`INV-AUTH-02/04/07/08`、`ELE-ACCT-01`、`QZXY-WALLET-PARTIAL-01`、`PB-01`。
- **本轮新增修复并闭环（4 项）**：
  - `AS-07` 深化反例（阶段 3 属性测试 `seed=298298418847484161` 发现 `"已占用，空闲时可借"` 返回 `true`）：已调整 `ZfRoomParser.isFree` 将「已占用/被占用/上课/有课/已借/维修/停用/禁用」前置至正面关键词之前。
  - `PB-03`：`PddAdapter` 与 `TaobaoAdapter` 改为 `ResolverStyle.STRICT` 的 `DateTimeFormatter`，拒绝 `2026-02-31` 进位与尾随脏字符。
  - `BPM-DAYS-01`：`BpmFormParser.auditSubmission` 增加请假天数数值域审计（拒绝 `<= 0`、`> 365`、非数字与非有限值）。
  - `PB-04`：`BusRepository.loadStationLines` 在发请求前拒绝缺失 `(0.0, 0.0)` / 非有限 / 越界坐标。
- **保留待产品确认的业务歧义项**：`AS-06`（缺课程号与带课程号同名记录是否必为同课）、`INV-AUTH-06`（失败登录是否保留最后尝试学号提示）、`PB-05`（公交上游是否保证站点 `order` 唯一）。
