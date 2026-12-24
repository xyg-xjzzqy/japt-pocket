# 回归属性测试

这组测试把此前真实修复过的缺陷概括为可重复生成输入的**性质（property）**，而不是只保留单个报告样例。实现位于 `app/src/test/java/com/japt/pocket/v2/property/`，使用 JUnit 4 执行，不启动真实网络、不读写真实账号数据、不依赖设备时钟或 `sleep`。

## 运行方式

```powershell
# 只跑属性测试
.\gradlew.bat :app:testDebugUnitTest --tests "com.japt.pocket.v2.property.*" --console=plain

# 精确重放失败输出的随机种子（PowerShell；同一份代码与配置可重复）
$env:JAPT_PROPERTY_SEED = '-6676376515780137052'
.\gradlew.bat :app:testDebugUnitTest `
  --tests "com.japt.pocket.v2.property.AuthSessionPropertiesTest" `
  --console=plain
Remove-Item Env:JAPT_PROPERTY_SEED

# 定向检查某组规则（示例）
.\gradlew.bat :app:testDebugUnitTest `
  --tests "com.japt.pocket.v2.property.ChargingPropertiesTest" `
  --tests "com.japt.pocket.v2.property.QzxyElectricityPropertiesTest" `
  --console=plain
```

测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`。每次调用默认显式使用随机 64 位 seed；设置 `JAPT_PROPERTY_SEED` 可精确重放。属性断言抛错时会额外给出 `Property invariant failed (seed=…, input=…, cause=…)`，避免 Kotest 把断言错误计为 assumption 后只报告 `passed 299 times`。修规则时优先保留反例为显式回归断言，再用生成器扩大覆盖。

## 生成器和基础设施

- 依赖：Kotest Property `5.9.1`（`gradle/libs.versions.toml`、`app/build.gradle.kts`）。
- `PropertySupport.kt`：统一 `PROPERTY_ATTEMPTS = 300`，每次显式传入 `seed`、`iterations = 300`、`minSuccess = 300`、`maxFailure = 1`，提供 1–4 个生成器的 `forAll`，内部 `runBlocking { checkAll(...) }`。丢弃任意一次迭代都不能再以“299 次通过”收尾；回调失败由 `InvariantFailureRecorder` 保留首个输入和 cause，统一还原为测试失败。
- 生成器由各测试文件内的 `Arb.int/long/boolean/choice/map/filter` 构造，字符串域名优先从任意原始文本生成，再由规则决定是否满足前置条件；`PropertyHarnessSmokeTest` 仅验证生成器和挂载。
- 当前共 **9 个领域/回归文件、156 条业务性质**，另有 **2 条基础设施烟测**（恒等往返、故意违反不变量时必须暴露 seed/输入/cause），合计 **158 条 @Test**。

## 领域与性质映射

### CoreSafetyPropertiesTest — 9 条

诊断文本有界单行且脱敏幂等、诊断路径去查询/片段、环形日志按时间保留容量；外部 URL scheme 安全与幂等、镜像 APK URL 不重复加前缀、更新文件名防目录穿越、语义版本全预序（预发布低于正式）；下拉刷新增量有界、旧刷新任务不能关闭新任务。反例 `"?\n\r/.apk"` 暴露了 URL 正规化会接受带协议但含 CR/LF 的字符串，已生产修复。

### AuthSessionPropertiesTest — 16 条

覆盖条件密钥写入、空值清除、槽位隔离与 generation 永久失效（不因 ABA 复用）、身份规范化、仅最新门户请求可提交、门户缓存 owner+epoch、短信最新序号/TTL 及清票、CAS 成功结果不得覆盖新登录、关闭自动续登后的显式/静默成功、同号保留服务会话/换号清理、旧 401/alive 不终止新会话、旧 chat 401/成功不回写新 token。

### AcademicSchedulePropertiesTest — 23 条

覆盖四类教务响应的“空结果 vs 失败”、正方课表往返/去重、单双周与非连续周无损往返、周位码、课程周次/星期/节次日历一致性、时间日期格式、校园时区恒定、重修取最高有效成绩、缺失/负学分/等级制加权、学期缓存归一和全量规划、缓存提交失败回滚、新学期不抢 active、目标学期优先级、账号 owner 哈希隔离、教室预约字段/危险输入、稳定提醒码与排序、空闲状态否定词、首页空卡/滑动隐藏状态机、昼夜权重与单调过渡、课程文字仅插入 U+2060。

### ParcelPropertiesTest — 11 条

覆盖取件码清洗幂等与误判、拼多多秒/毫秒阈值、多包裹文本拆分互斥、状态合并上界、去重与脱敏、归并顺序、每页 20 条与跨页去重、不泄旧账号掩码、owner 在 token 轮换/跨平台 cookie 碰撞时仍隔离、倒计时单调整秒推进。

### QzxyElectricityPropertiesTest — 22 条

覆盖趣智 BLE 帧往返/任意单 bit 翻转拒绝、上传白名单/显式拒绝、云观测三态、未确认 ACK 与回复门/连接 generation、账号可见性隔离、电费 scope/key、读数历史上限、日均过滤非有限/负值、纯水表不伪造电量、混合表优先电表、金额按分及非有限值拒绝；另覆盖云缴费科学计数法与溢出。

### ChargingPropertiesTest — 24 条

覆盖任意响应只产生正常模型或 `ChargingPayloadException`、非允许错误信封不成功、畸形 token 拒绝、负码/业务失败不产 token、六种合法信封往返、插座可用性保守判定、脏遥测丢弃、默认计费不伪造 ID、滑块载荷转义/相对时间、敏感字段不进入模型 `toString`、手机号脱敏/金额格式、验证码刷新策略、发码成功/失败票据与滑块状态、输入规范化、启停单飞且失败不重放、隐藏弹层不丢结果、旧响应代次隔离、条件密钥写与清会话、仓库层请求守卫。

### AppServicesPropertiesTest — 17 条

覆盖公交站点排序/去重/搜索/切城旧响应隔离；聊天合并幂等、仅唯一 Sending 可匹配、失败重试同 clientId、换号旧写隔离；快递小组件账号合法性与脱敏；相对时间/下一分钟提醒正延迟和虚拟时钟推进；`WeeksSpec` 往返；组件校园时区；稳定提醒无碰撞；消息中心失败保留旧分片且未读数一致；周计算边界。

### BpmLeavePropertiesTest — 12 条

覆盖设计器与 YDXG 多种空附件表示放行、重复字段首项优先、附件规范化、必填只读清空覆盖与审计、save-all 字段/选码映射且不写 DTO、跨 Tab 草稿隔离/只读变更、请假日期时长边界、提交单飞、未确认结果锁存且不自动重放、换号后旧加载不回填、旧写结果不污染新账号。

### CampusInformationPropertiesTest — 22 条

覆盖短信 pending 单调票据/TTL、卡片缓存 key、流转分页去重、学期写入回滚、续借不自动重试、关键字注释不误判、畸形 HTML、预约字段、预借配送模式、日期规范化、续借拒绝优先、消息空壳去重、事务计数、部分刷新保留旧数据、公告缓存条件与已读集合、金额非有限值拒绝、余额候选回退、借阅数量缺失和损坏区分。

## 本轮性质测试发现并修复的缺陷

1. **更新下载 URL 接受控制字符**：`AppUpdateModels.normalizeHttpUrl` 之前只检查空格；带 `http://` 的字符串仍可能包含 `\n`/`\r`。现在先拒绝任意空白或 ISO 控制字符。
2. **云缴费读数误读科学计数法**：`ElectricityRepository.parseCloudRoomState` 以前用白名单删除所有非数字/点/负号字符，导致 `1.2e2` 被读成 `1.22`，`1e309` 被读成有限的 `1309`。现在按完整数值 token 解析，支持小数、指数、带单位文本与千分位，非有限结果仍拒绝。
3. **充电登录未知错误码可被 `success=true` 洗白**：`ChargingParser.parseLoginFields` 以前对 `code="500",success=true` 且 data 含 token 的畸形/错误响应会接受会话；现在服务端提供 code 时只接受归一化后的 `0/1/200`（包括官方前导零形式 `"00000"`），未知码一律按失败保留服务端原因。
4. **属性测试自身生成了“未来代次”并被误称为旧观测**：`AuthSessionPropertiesTest` 的旧 ZF 会话属性原先只避开登录代次 `1`，但恢复种子 `-6676376515780137052` 精确生成输入 `2`；退出登录后控制器合法地产生代次 `2`，`markZfSessionAlive(2)` 恢复同代会话是生产设计，不是漏洞。属性现已同时避开当前代次与退出将产生的代次，保留“旧 401 不清新登录、旧 alive 不复活已退出登录”的原不变量。该缺陷也催生了上面的失败记录器与故意失败烟测：最初它被静默计成 assumption，最后只给出含糊的 299/300。

## 覆盖边界

这些性质针对纯逻辑层（解析器、策略、状态机、数学规则、ViewModel 虚拟时钟等），不是设备性能测试或端到端 UI 测试。真实网络、Room 事务、AlarmManager、BLE 硬件、Compose 渲染和站点风控仍由现有定向测试与真机检查负责。`parseOutletStatus` 对未知 `iState` 的保守/兼容取舍依赖官方计费字段，目前未把未知值一概当作可启动；仓库层仍会发送服务端安全守卫。
