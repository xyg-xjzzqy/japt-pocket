# 架构与依赖约束

吉职口袋目前是单 `:app` 模块，运行形态为**进程内微内核**：内核只管理插件生命周期、能力契约和事件；业务实现以插件接入，宿主负责 Hilt 装配、Compose 导航与 Android 平台适配。虚拟机内的插件仍是第一方可信代码，不把进程内接口当作安全隔离边界，也不引入反射式动态加载。

## 微内核

```text
宿主（JaptPocketApp / MainActivity / Navigation / Hilt）
  └── 启动并拥有 MicroKernel
        ├── 能力注册表：CapabilityKey<T> → 领域端口实例
        ├── 事件总线：EventTopic<T> → 订阅者（故障隔离）
        └── 插件：充电 / 聊天 / 公交 / 火车票
              └── install → 发布领域端口；start / stop / uninstall 成对清理
```

- `core/kernel` 是纯 Kotlin 内核，不依赖 Android、Hilt 或任何业务包；`CapabilityKey`、`EventTopic` 是唯一跨插件契约。
- 插件位于 `plugins/`，只依赖 `core.kernel` 及向内层的 `domain` / `data` 实现。它们不认识页面 ViewModel、导航或 `di/`。
- `di/KernelBindings.kt` 是宿主装配表：将插件加入集合，Hilt 创建并启动唯一 `MicroKernel`，再按能力键提供 `ChargingGateway`、`ChatGateway`、`BusQueryGateway`、`TrainQueryGateway`。页面构造注入不变，仍只看到领域接口。
- `boot()` 先按依赖拓扑安装全部插件，再启动；重复调用幂等。缺依赖、循环依赖在安装前拒绝；安装或启动失败会停止并卸载已完成插件，撤销它们发布的能力与事件订阅。
- `shutdown()` 按启动逆序停止、卸载并释放插件资源。插件使用 `context.subscribe` 订阅事件，内核在卸载时负责关闭，不让订阅泄漏到下一生命周期。
- 不把 Hilt 的 `@Inject` 对象直接注入别的插件；需要协作时发布/消费能力或事件。插件内的具体仓库仍由 Hilt 构造并注入。
- 当前迁移范围是四个已有领域端口的业务实现：充电、聊天、公交、火车查询。其余页面仓库仍在宿主中按既有分层直接装配，迁移时先定义领域端口再新增插件，不推倒现有功能。

## 依赖方向

```text
MainActivity / JaptPocketApp / DI / navigation shell（app 根包：负责组装）
  │
  ├──► feature/*（Compose 页面 + ViewModel）
  │       │
  │       ├──► domain/*（纯业务模型与规则，只依赖本层）
  │       ├──► data/*（官方接口、解析、持久化、仓库及输出端口）──► domain/*
  │       └──► core/*
  │
  ├──► widgets/*（桌面组件、系统通知与闹钟的平台适配器）
  │       │
  │       ├──► data/*（读取仓库、脱敏快照与实现 data 层输出端口）
  │       └──► core/*
  │
  └──► core/*（网络、会话、数据库、安全、通用 UI）

data/* 还会依赖 core/*；domain/* 不依赖 core 或 data。
```

补充约束：

- `core` 与 `domain` 只依赖本层以及外部库（生成类 `BuildConfig` 除外）。
- `data` 只能依赖 `core` / `domain` / `data`，不能反向引用 `feature` 或装配根。
- 功能包之间不直接 `import`。共享能力放到 `core`、`domain` 或 `data`。
- 功能包不依赖 `widgets` 或 app 根包，不直接刷新 AppWidget、不引用 `MainActivity`。
- 充电、聊天、公交和火车票已建立 `domain` 端口与纯模型；对应 `feature` 只引用 `domain`，由 `di` 将 `data` 适配器注入。页面不再引用这些模块的 `data` 仓库、客户端或数据模型。
- `widgets` 是平台适配层，只依赖 `data` / `domain` / `core` 与 Android SDK；不反向引用 `feature`、DI 或根入口。
- `data` 只定义端口与快照模型，不依赖 Android 组件实现；例如快递业务通过 `data.widget.ParcelWidgetPublisher` 发布快照，由 `DI` 将 `widgets.ParcelWidgetSync` 注入为适配器。
- 后勤照片上传的 Android 位图解码、缩放与 Base64 编码属于平台实现：`domain/logistics/AttachmentEncoder.kt` 只声明 `AttachmentEncoder` 端口与 `EncodedAttachment` 值对象，`data/media/AndroidImageAttachmentEncoder.kt` 在 IO 线程实现编码，`di/MediaModule.kt` 完成绑定。`LogisticsViewModel` 只接收图片 URI 字符串并调用领域端口，不再接触 `Context`、`Uri`、`BitmapFactory` 或 Android Base64。
- 课表快照、课前提醒时间与请求码由 `data/widget` 的纯逻辑规划，`widgets` 只负责 AlarmManager、通知与 AppWidget 平台调用；校园时间统一使用 `core/time/CampusTime`。
- 桌面组件、通知与 `MainActivity` 共用打开应用的入口时，通过 `PackageManager` 查询 launcher intent，不能在平台层 import 根入口。
- 只有 `feature/navigation` 导航壳认识全部页面；页面跳转统一写路由。
- `di/` 是唯一同时认识基础设施和业务实现的地方，属于 app 根包，不再藏在 `core/di`；全局装配在 `di/AppModules.kt`，快递模块装配在 `di/ParcelModule.kt`。
- `data` 各子包以及嵌套在功能模块中的 `data` 包（如 `feature/parcel/data`）之间为无环图，由自动化测试检查。
- 快递的纯能力矩阵、策略与结果类型统一位于 `domain/parcel`；`feature/parcel` 根包只保留旧名 `typealias` 兼容，新代码直接引用 `domain/parcel`，仓库不得反向 import UI 包。
- `com.aggapp.core.model.*` 是可被各层复用的纯共享模型；`com.aggapp.platform.*`（含端口与厂商适配器）只允许 `data` 层与 `di` 层依赖。`feature`/`domain`/`core`/`widgets` 不得直接依赖平台适配器或存储实现。
- `com.aggapp.core` 只能依赖自身 `core` 包，不得依赖 `platform` 或 `com.japt`；`com.aggapp.platform` 只能依赖 `com.aggapp.core` / `com.aggapp.platform`，不得反向依赖业务代码。
- `@Module` / `@InstallIn` 只允许出现在 `di/` 下；业务仓库、会话与平台适配器通过构造注入暴露，不自行声明 Hilt 模块。

## core：无业务归属的基础设施

| 包 | 职责 |
| --- | --- |
| `core/network` | OkHttp 客户端、Cookie 身份、门户协议 helper、CAS/校园 URL 策略、IPv4 优先 DNS |
| `core/auth` | 通用认证身份模型与登录流程协议 |
| `core/security` | 加密存储、请求来源校验、账号代次保护 |
| `core/crypto` | 完美校园等业务共用的加密算法实现 |
| `core/database` | Room 数据库与通用持久化 |
| `core/datastore` | DataStore 基础封装 |
| `core/time` | 校园时区 `CampusTime.ZONE`（Asia/Shanghai），避免课表与提醒随设备时区漂移 |
| `core/designsystem` | Material 主题、配色方案、主题枚举 `ThemePreferences`、图标与通用组件 |
| `core/navigation` | 路由定义 `AppDestination`、底栏内容避让 `LocalBottomBarOverlayPadding` |
| `core/util` / `core/ui` / `core/diagnostics` | 日期、格式化、通用 Compose 工具、脱敏日志 |

本轮移除了以下反向依赖：

- 主题枚举从 `data/prefs` 移到 `core/designsystem/ThemePreferences.kt`，由偏好设置引用。
- `AppDestination` 与底栏避让从 `feature/navigation` 移到 `core/navigation`，页面只引用路由，不再引用导航壳。
- `AppDestination.loginFor(AuthKind)` 被移除；认证类型到路由的映射收回导航壳。
- 通用 `AccountEpochGuard` / `RequestOriginPolicy` 下沉到 `core/security`。
- `PortalWire` 与 CAS 地址解析下沉到 `core/network`；`WanxiaoCrypto` 下沉到 `core/crypto`。
- `core/di` 的装配职责移到 `di/AppModules.kt`。

## feature：彼此独立的功能切片

除 `feature/navigation` 外，每个功能包只认识 `core` / `domain` / `data`。例如 `feature/home` 不能引用 `feature/library` 的 ViewModel；需要图书数据时调用 `data.library` 暴露的仓库。

跨页面跳转使用 `AppDestination` 路由，由 `AppNavHost` 统一组装。通用页面骨架、图标、主题、底栏避让均位于 `core`，不需要功能包互相引用。

## data：按官方服务边界拆包

当前子包依赖（同级或更底层）：

| 子包 | 内部依赖 |
| --- | --- |
| `auth` | `db` |
| `chat` | `auth`, `prefs` |
| `prefs` | `core` |
| `update` | `auth`, `db`, `core` |
| `qzxy` | `auth`, `db`, `portal`, `wanxiao` |
| `qiekj` | `auth`, `db`, `portal` |
| `widget` | 仅 `domain.schedule` 与通用序列化，不依赖其他业务子包 |
| `portal` | `auth`, `bpm`, `db` |
| `bpm` | `auth`, `db` |
| `swzx` | `auth`, `portal` |
| `hall` | `auth`, `db`, `portal`, `swzx` |
| `message` | `auth`, `db`, `hall`, `portal` |
| `volunteer` | `auth`, `db`, `swzx` |
| `logistics` | `auth`, `db` |
| `library` | `auth`, `db`, `portal` |
| `wanxiao` | `auth`, `db`, `portal` |
| `electricity` | `auth`, `db`, `wanxiao` |
| 其余业务包 | `auth`, `db` 及各自协议层，不得反向依赖 `feature` / `widgets` / `DI` |

已拆掉的环：

- **门户 ↔ Swzx**：Swzx 依赖门户认证；门户不再依赖 Swzx。原 Swzx URL 规则移到 `core/network/CampusUrlPolicy.kt`。
- **门户 ↔ BPM**：BPM 使用门户维护的事务中心会话，但客户端只依赖通用 URL 策略，不再引用门户 Swzx 客户端。
- **图书馆 → 物流**：物流原来借用图书馆的忽略证书客户端，现使用通用客户端/安全策略，不再依赖 `data.library`。

`bpm`、`swzx` 等客户端里保留的少量 `companion` 同名方法只是为已有调用方和测试提供兼容转发，具体策略在 `core/network`；新代码应直接使用共享策略。

### 快递（parcel）分层

```text
feature/parcel（UI / ViewModel / 页面状态机）
  ├── feature/parcel/ui, feature/parcel/auth
  │       └──► feature/parcel/data（ParcelRepository / SessionRepository / ParcelLoginGateway / PlatformRegistry）
  │                   ├──► domain/parcel（ParcelCapabilities / ParcelErrorPolicy / ParcelMergePolicy / ParcelPickupPolicy / ParcelResult 等）
  │                   └──► com.aggapp.platform.api（平台适配器端口）
  └── di/ParcelModule.kt（Hilt @Module/@InstallIn，提供 PddAntiContent）
```

- 能力矩阵与纯策略/结果类型在 `domain/parcel`，只依赖 `com.aggapp.core.model`，不依赖 `data`、`feature` 或 Android。
- `feature/parcel/data` 的仓库与登录网关负责适配 `com.aggapp.platform.*`，`feature/parcel/auth` 的 ViewModel/UI 只使用 data 层定义的结果类型，不直接 import `com.aggapp.platform.*`。
- 旧名兼容集中在 `feature/parcel/ParcelLegacyAliases.kt`，仅用于保持源码级名称兼容；不得在兼容文件里新增实现或反向依赖。
- `feature/parcel/data/ParcelModule.kt` 只保留 `PlatformRegistry`、`SessionRepository` 等业务类；Hilt 框架装配已迁到 `di/ParcelModule.kt`。

## 自动化约束

`app/src/test/java/com/japt/pocket/v2/architecture/ArchitectureDependencyTest.kt` 扫描源码 import，持续检查：

1. `core` / `domain` 不向 `data` / `feature` / 装配根反向依赖；
2. `data` 不依赖 `feature` / `di`；
3. 功能包之间只有导航壳可以交叉引用；
4. `feature` 不依赖 `widgets`、平台入口或装配根；
5. `widgets` 只依赖 `core` / `domain` / `data` / `widgets` 与 Android SDK；
6. 所有含 `data` 段的包（顶层 `data/<子包>` 与嵌套的 `feature/*/data` 等）依赖图无环；
7. 装配根不回到 `core/di`。
8. `com.aggapp.*` 跨层依赖受控：仅 `data` / `di` 可依赖 `com.aggapp.platform.*` 与 `com.aggapp.core.storage.*`，其余业务层只能依赖 `com.aggapp.core.model.*`；`com.aggapp.core` 与 `com.aggapp.platform` 保持向内依赖且不依赖 `com.japt`。
9. 除 `di/` 外禁止出现 `@Module` / `@InstallIn` 注解（扫描时忽略注释与字符串，避免文档误报）。
10. `feature/charging`、`feature/chat`、`feature/bus`、`feature/train` 不得重新依赖迁移后的 `data.charging` / `data.chat` / `data.bus` / `data.train`，须通过 `domain` 端口协作。
11. `core/kernel` 只能依赖自身与 Kotlin/JVM 标准库；`plugins` 不得依赖 `feature`、`di`、`widgets` 或根入口。`MicroKernelArchitectureTest` 与 `MicroKernelTest` 分别持续检查边界和生命周期/回滚/事件隔离。
12. `feature/logistics/LogisticsViewModel.kt` 不得重新 import Android 图片编解码 API 或直接进行 Base64 上传，必须经 `domain.logistics.AttachmentEncoder` 协作；领域端口保持平台无关，Android 实现与 Hilt 绑定分别位于 `data/media` 与 `di/MediaModule.kt`。

新增依赖时先判断归属：通用算法放 `core`，业务规则放 `domain`，官方协议/数据实现放 `data`，页面状态与交互留 `feature`。如果测试报错，优先移动共享能力，不要扩大白名单。

## 本轮审计后的依赖加固

以下边界已落地并由现有架构/回归测试保护：

- **聚合层内部协议不反向依赖业务**：`ExpressListBatch` 与 `BatchExpressListSource` 定义在 `com.aggapp.core.model`，拼多多适配器实现该可选能力；`domain/parcel/ParcelListBatch.kt` 仅保留同名 `typealias` 供旧调用方平滑迁移，`PddAdapter` 不再 import 任何 `com.japt` 类型。
- **平台无关输出端口**：桌面快照、充放电状态、交通领域模型不携带 Android/页面状态；`widgets` 的账号守卫由 `data/widget/WidgetAccountGuard.kt` 纯策略与 `widgets/AndroidWidgetAccountGuard.kt` 平台实现分工。快递批次元数据沿 `data → domain → feature` 单向传递，不把分页完整性判断下沉到适配器 UI 文案中。
- **充电写操作边界**：硬件/插座在线状态由 `domain/charging` 端口表达并在仓储写入口二次校验；UI 只提交用户确认的动作意图，Repository 在账号会话代次与写代次锁内刷新最新 recordId，不重放结果未知的启停请求。
- **附件的 Android 细节留在外层**：后勤页面只调用 `domain/logistics/AttachmentEncoder`；位图解码、缩放、Base64 实现位于 `data/media`，由 `di/MediaModule` 绑定，平台对象不进入领域模型。
- **共享时间与错误语义留在基础层**：校园时间统一走 `core/time/CampusTime`，铁路客票业务日走 `core/time/TrafficTime`；跨模块可展示错误经 `core/error/AppError` 收敛，业务层不复制平台异常文本。
