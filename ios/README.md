# 吉通 iOS 端（xtool / SwiftPM）

面向吉安职业技术学院学生的原生 iOS 客户端（作者：笑一个），是 Android 端「吉通」的 SwiftUI 复刻。
不依赖 Mac/Xcode：在 WSL2 Ubuntu 上用 [xtool](https://github.com/xtool-org/xtool) 直接构建 SwiftPM 包为 iOS App。

- Bundle ID：`com.japt.pocket.ios`
- 显示名：吉通
- 版本：2.4.3（11，与 Android 端对齐）
- 最低系统：iOS 17.0（链接 iOS SDK 27.1，iOS 26+ 启用原生 Liquid Glass）
- 语言：Swift 6 工具链 / Swift 5 语言模式，纯 SwiftUI，**零第三方依赖**

## 目录结构

```text
ios/
├─ Package.swift            # swift-tools-version 6.0，唯一 library product = 主 App
├─ xtool.yml                # bundleID / product / infoPath
├─ Info.plist               # 显示名、版本、ATS、竖屏
├─ Sources/JaptPocket/
│  ├─ App/                  # 入口、RootView、路由、AppModel（全局状态与同步编排）、AppPrefs
│  ├─ Core/                 # SchoolConfig、HTTP、Keychain、DiskStore、CampusTime、RSA、JSONUtil
│  ├─ Models/               # 课表/作息/课程展开、成绩/统计/学期
│  ├─ Parsers/              # 正方教务各接口解析（课表、成绩、校历、选课、评教、预警、空教室）
│  ├─ Net/                  # CasClient（统一认证）、ZfClient（正方教务）、PortalClient（智慧门户）、SwzxAppClient（联奕校园业务子应用网关）
│  ├─ UI/                   # 主题、液态玻璃卡片、通用组件
│  └─ Views/                # LoginView、HomeView、ScheduleView、GradesView、FreeRoomView、
│                           # AcademicView、CountdownView、ToolsView、MeView、SettingsView、AboutView
├─ DevTests/                # 纯逻辑自测（Linux 宿主机 Swift 直接跑，不依赖 iOS SDK）
└─ xtool/                   # 构建产物（.gitignore 已忽略），JaptPocket.ipa / JaptPocket.app
```

## 设计语言：全面液态玻璃

- **为什么才能出现官方悬浮液态玻璃导航栏（关键）**：iOS 26+ 只对 **链接 SDK ≥ 26** 的 App 启用 Liquid Glass 系统外观（`LC_BUILD_VERSION.sdk`）。xtool 默认把 `minos` 与 `sdk` 都写成 `Package.swift` 的最低版本（17.0），导致 iOS 26 把 App 当作旧 SDK 构建、系统 TabView 退化成旧版底栏。`Package.swift` 已通过 `linkerSettings` 传入 `-platform_version ios 17.0 27.1.0`：**minos 仍为 17.0（兼容 iOS 17–25），sdk 记录为 27.1**，iOS 26+ 即可获得真正的官方悬浮液态玻璃导航栏与玻璃材质。`ios/scripts/patch_sdk.py --check <macho>` 可校验二进制的 `minos/sdk`（`scripts/build_ipa.sh` 构建后会自动打印）。
- **底部导航栏：使用 Apple 官方原生 `TabView`**（`App/RootView.swift`）。iOS 26+ 系统会自动呈现官方 Liquid Glass 悬浮底部导航栏——图标/选中透镜对齐、折射材质、滑动形变、滚动收起全部由系统完成；iOS 26+ 额外启用 `.tabBarMinimizeBehavior(.onScrollDown)`，下滑时导航栏自动收成迷你胶囊，上滑恢复。iOS 17–25 自动回退为系统经典 TabBar。**不再自绘底部导航栏**（自绘版本已删除）。
- **统一玻璃表面**（`UI/GlassKit.swift`）：`GlassSurface` 四态降级 —— iOS 26+ 原生 `Glass`（regular/clear/tint/interactive）→ iOS 17–25 材质玻璃回退 → 降低透明度时实色 → 简约 Miuix 实色卡片；`GlassCard` / `Pill` / `IconBadge` / `PrimaryButtonStyle` 全部升级为渐变高光玻璃质感。
- **液态分段控件** `LiquidSegmentedControl`：玻璃轨道 + 强调色滑动胶囊（matchedGeometryEffect），用于课表视图切换、校历选课栏目、设置页深色模式/界面风格/作息模板。
- **Apple 灰 + 极光氛围背景**（`AppBackdrop`）：浅色 `#F5F5F7` / 深色纯黑 + 强调色/紫/青三团低饱和光晕，为玻璃提供可折射的色彩源。
- **设置页**改为玻璃卡片式布局（分组圆角卡片 + 图标徽章行 + 玻璃步进按钮 + 强调色色板），不再使用系统 Form 灰底列表；倒计时新增弹层同样改为玻璃卡片式表单；校园指南、空教室、校历选课等新页面原生采用玻璃风格。
- 旧系统/减弱动态（Reduce Motion）下自动关闭果冻形变与弹跳动画。

## 已实现功能

| 模块 | 状态 | 说明 |
| --- | --- | --- |
| 统一身份认证（联奕 CAS） | ✅ | 学号密码 + 图形验证码（手动输入，可刷新），可选动态口令；密码按学校前端同款「无填充教科书式 RSA」加密（纯 Swift Montgomery 模幂，已与 Python `pow` 逐字节比对） |
| 正方教务免密连接 | ✅ | CAS TGT → 教务专用 ST（`service=…/sso/lyiotlogin` + `loginToken`）→ 跟随 302 链建立教务 Cookie 会话；掉登自动用 TGT 续签重试 |
| 今日首页 | ✅ | 问候/日期、登录 Hero、统一认证/教务状态胶囊、正在上课/下一节课倒计时、周进度条、快捷入口、今日课程时间轴、学业概览、同步错误提示、下拉刷新 |
| 课表 | ✅ | 周视图（可开关周末）+ 列表视图；周次切换/本周；课程详情；集中实训等未排课课程；开学日期/总周数/作息模板/强调色等设置；官方校历自动校准 |
| 成绩查询 | ✅ | 全部学期成绩、按学期筛选、GPA/加权均分/学分/挂科统计、按课程去重（通过优先）、补考重修标记、单科明细 |
| 空教室 | ✅ | 按周次 / 星期 / 多选节次查询空闲教室（N2155 新版位掩码接口），展示楼宇、座位数、教室类型 |
| 校历与选课 | ✅ | 官方校历（Y210501，开学/结课/总周数/上课日）；本学期选课名单（N255010，学分合计、教师、时间地点、重修标记）；学情（学业预警 N105505、评教待评 N401605、学籍档案） |
| 上课提醒 | ✅ | 基于 UNUserNotificationCenter 的本地通知：课前 15 分钟提醒，每次同步课表后自动重排未来 7 天（最多 56 条），设置页可开关 |
| 聊天室 | ✅ | 与 `server/chat` 协议对齐：统一认证票据签发 → 学号申请/管理员审批状态查询 → 通过后免密进入；**公共聊天室**支持文字（≤500 字）、无蓝边原比例图片与动态 GIF（ImageIO 逐帧播放 + 全屏缩放灯箱）、双标签表情包面板（大表情 + 我的表情包导入/长按「存为表情包」）、他人真实头像拉取缓存（`/api/v1/chat/users`）、回复引用、编辑、撤回、8 种表情回应、置顶消息横幅、在线人数、禁言提示、输入法/面板锚定滚动；个人资料（昵称 ≤16 字、头像压缩 ≤32KB 上传/恢复默认、退出聊天室）；2 秒 `after=revision` 增量轮询与 resetEpoch 清空重置；聊天 HTTPS 自签证书按 SHA-256 指纹固定 |
| 图书馆 OPAC | ✅ | 对齐 Android `data/library`：CAS SSO 免密建 OPAC 会话、馆藏全文/题名/著者/索书号/ISBN 检索、热搜词、书籍详情与实时馆藏分布、中图法分类随机漫游、当前在借列表与一键续借 |
| 官网通知公告 & 考试安排 | ✅ | 官网多栏目通知公告浏览、全文检索、正文与附件外链；服务端期末考试安排（`/api/v1/exams`）按班级查询考试时间、考场与座位，并支持一键加入本地倒计时 |
| 校园卡 & 吉职码 | ✅ | 对齐完美校园加密登录（RSA/3DES/AES）：短信验证码/密码登录、校园卡余额（联动首页概览）、近 30 天消费/充值账单、动态吉职码（30 秒自动刷新、亮屏提亮防扫失败）及支付宝/完美校园充值快捷跳转 |
| 后勤报修 / 失物二手 / 意见通 | ✅ | 联奕后勤服务平台 CAS 会话：宿舍报修列表与提交新报修、失物招领与二手市场浏览/发帖、意见通反馈浏览/发布/删除 |
| 办事大厅 / 学生请假 / 志愿服务 | ✅ | 智慧门户一网通办目录检索、节假日离校登记批次与一键返校确认；学生请假我的申请/待办/已办结与审批节点时间线；志愿服务总时长、达标等级、各学期分布与个人认证记录 |
| 首次免责声明 & 服务端公告 | ✅ | 首次启动展示不可跳过免责声明；启动与下拉刷新自动拉取 `/api/v1/announcements/active`，首页置顶横幅 + 大圆角玻璃弹窗提示（按版本去重） |
| 原生扫码 | ✅ | 基于 AVFoundation + CoreImage `CIDetector` 的原生相机扫描与相册识图，已接入趣智热水、胖乖生活与闪开充电 |
| 取快递（4 平台） | ✅ | 拼多多（扫码 / 多题 3002 问答 / 短信 2FA / 官方网页）、淘宝菜鸟（H5 短信 / 多账号 / 风控网页 / MTOP 两阶段签名）、京东（3 步 JCAP 滑块+短信 / 手动 Cookie）、顺丰（极验 v4 + MIMP 短信 + 滑动 Cookie 持久化 + 离线伪动态身份码 / 手动 JWT）；4 平台独立 Keychain 凭据、CODE_128 条形码（白底 10 模块静区 + 亮屏 + 1 秒倒计时）、包裹合并去重筛选与物流轨迹 |
| 闪开充电 | ✅ | 对齐 Android `ChargingRepository`：CoreLocation 按需定位 + WGS84↔GCJ02 火星坐标转换（拒授定位自动回退吉安校区坐标）、附近充电站与空闲口筛选、扫码快搜、手动拼图滑块+短信登录、插座并发实时状态、二次确认启停与操作安全锁、微信充值跳转 |
| 公交查询 | ✅ | 对齐 Android `BusRepository`：城市选择（默认吉安）、线路/站点 350ms 防抖检索（含 AES-256-ECB 响应解密）、附近站牌与 GPS 定位、电子站牌、线路详情与在途实时车辆（MD5 `cryptoSign` + `timeTable` 动态兜底）及本地线路收藏 |
| 火车票查询 | ✅ | 12306 实时余票（只读公众查询，不登录 12306、不保存乘客信息、不发起下单）：内置全国 3423 个客运站索引（来自 Android `train_stations.tsv`），支持站名/全拼/简拼/电报码检索（如 `jax` → 吉安西）、出发/到达站互换、15 天内日期选择、学生票（`purpose_codes=0X00`）；从 `leftTicket/init` 动态发现查询路径并维护独立匿名会话，接口异常自动重建会话重试一次；结果卡片展示车次/车型、始发终到、出发到达时刻、跨日 +N 天、历时中文格式化、可预订状态与各席别余票（商务/一等/二等/特等/高软/动卧/软卧/硬卧/软座/硬座/无座） |
| 趣智热水（云端） | ✅ | 对齐 Android 端 `data/qzxy` 的 **HTTP 云端路径**：手机号 + 短信验证码登录（未注册自动注册，`registerAndLogin`）；钱包余额（`/account/wallet`）、一卡通免密状态（`/settlement/campus/userInfo`，未接入时优雅回退）、近两个月消费账单（`/order/query/account/bill/list`）；设备 MAC 查询绑定（`/device/info/mac`，自动尝试冒号 MAC / 公开台账 MAC 多个变体，支持从扫码链接提取 MAC）；云端设备启停（`rateOrder` → 轮询 `downRateResult` 确认订单号 → 兜底 `queryUsing`；`closeOrder` → 轮询确认空闲 → `consumeOrder/result/query` 厘转元结算）；进行中订单计时、只读探测自动结束、退出清除本机缓存。登录会话存 Keychain。**蓝牙 BLE 直连（isBle 水表）**：CoreBluetooth 扫描附近外设（按 RSSI 排序、广播 FF00 服务优先）→ 连接 FF00 服务、FF01 Notify / FF02 Write 特征 → 帧协议 `#<HEX>\n`（`60 00 len 80 cmd 00 data crc 16`，20 字节分片写入 + 20ms 间隔，通知按 `\n` 重组校验）→ 0x23 查询状态 → 服务端 `bleCompat`（phoneSystem=ios / version=6.5.34）+ `order/downRate/bluetooth/rateOrder` 取费率包 → 0x21 开阀 → 0x80 确认成功 / 非成功上报作废 / 无应答保留「待确认」订单；支持再次靠近水表「刷新水表状态」确认。**完整关阀结算**：0x22 关阀（0x80/0x81 确认；拒绝则上报作废、无应答标记待确认）→ 断开重连（3 次重试）→ 轮询 0x23 状态（state=1 时最多再等 4 次）→ 0x85 采集消费数据（至少 42 字节且首字节 0x80）→ 小写 HEX 签名上传 `/order/upload/bluetooth/data`（成功/错误码 0/206/209 受理；170 签名拒绝；缺 success 视为不确定）→ AES-128-ECB（CommonCrypto `CCCrypt` 必须显式 `CCOptions(kCCOptionECBMode)`，默认是 CBC；NoPadding + 自实现去 PKCS 填充/截零）解密 `clData`，失败再回退 `writeBackData`/`downData` 取 0x86 写回 HEX → 0x86 写回（回复首字节 0x80）→ 重查 0x23 确认 state=0，两次重试；清表成功后清除本机订单、刷新钱包与账单，并按 `upMoney/consumeMoney`（厘÷1000）显示本次消费。开启时若发现水表遗留待结算记录（state=3/6）会自动采集上传、写回清表并提示再次点击开启；关阀结算中任何一步不确定都会保留订单/待确认状态并给出下一步指引。**扫描周围蓝牙开热水**（对齐 Android「扫描附近 BLE 水表→开启」）：登录后首页主入口「扫描周围蓝牙开热水」→ CoreBluetooth 扫描附近外设（显示名称/信号/FF00 标记，自动排除已识别项并发起下一项）→ 自动识别：从名称中的 12 位 HEX 或冒号 MAC、广播厂商自定义数据首/尾 6 字节正倒序推导候选 MAC，查 `/device/info/mac`；未命中则连接读取 GATT Device Information Service `180A / SystemID 2A23`（8 字节取末 6/前 6 字节正倒序）推导 MAC 再查；命中的设备自动写入常用设备并显示「开热水」按钮，直接进入完整开阀/计时/结算流程；识别失败的设备可「重试识别」或回设备列表用贴纸 MAC 手动绑定。**限制**：iOS 无法获取外设蓝牙 MAC，自动识别依赖广播数据或 System ID 暴露 MAC，否则需手动 MAC 绑定 |
| 胖乖生活 | ✅（查询 / 绑定 / 下单支付 / 启停 / 结算） | 对齐 Android 端 `data/qiekj` 的签名协议（`sha256("appSecret=…&channel=android_app&timestamp=…&token=…&version=1.151.1&<path>")`，官方 QEUser UA 与完整头）：手机号+短信验证码登录（`/common/sms/sendCode` → `/user/reg`）、从 Android 端导入 Token 或 `qiekj-login:1|…` 迁移串；账户信息（`/user/info`）、余额/小票余额/积分（`/user/balance`）、今日签到状态（`/signin/todaySignIn`）与每日一键签到（`/signin/signInAcList` → `/signin/doUserSignIn`）；常用设备（`/goods/latestUsed`）与订单列表（`/order/list`）；扫码/SN 绑定设备（`/goods/scan/v2`：解析 NQT/SN/IMEI 参数、嵌套 URL 编码、短链路径尾段与 302 Location 探测、无显式参数的 NQT 回退）；设备详情与档位费率（`/goods/normal/details` + `/goods/normal/skus`，含设备异常码、离线状态、未支付订单 2128 拦截、按流量计费 `/L`·`/秒`、`extAttr.level` 阶梯价解析）。**使用设备（对齐 Android `startWaterOrShower` / `stopWaterOrShower` / `startPrepayDevice` 等）**：① 后付设备（饮水机/淋浴）：启动前风控三连（`checkUserIsRisk`、`addUserAfterPayChannel`、`isCheckLocation`）→ `/goods/water/unlock` 或 `/goods/shower/unlock`（带 `orderRiskSign`：`signOrderRisk` 签名 + `categoryCode/imei/lat/lng/orderRiskTimestamp/orderRiskSign` 头；淋浴有 `msgId` 时轮询 `/machine/msg/sync` 最多 12 次）→ 持久化活跃会话并计时；结束：先 `sync` 只读确认（设备端已先结束则不重复下发）→ `/goods/endWater` 或 `/shower/goods/remoteEnd` → 轮询 `sync` 确认 `workStatus≠2`（饮水机 6 次 / 淋浴结束直接核对）→ `/order/afterPay/creating` 生成账单 → `/order/detail` 判状态（1/2 已付、3-9 终态、0 待付）→ 待付走统一通道 `prePay`→`pay`（`payType=2`，仅一次，不换通道不循环）→ 按 SETTLED/UNPAID/PAYMENT_UNCERTAIN/STOP_UNCERTAIN/BILL_PENDING/ORDER_CLOSED 给出结论；任何不确定都保留“待核对”活跃会话禁止重复停止/扣款。② 预付设备（洗衣机/洗鞋机/烘干机/吹风机/充电桩）：`/trade/create`（items JSON + 风控头）→ 同一统一支付 → `/machine/device_is_start` 轮询 4 次、未启动补发一次 `/trade/order/start` → 结果持久化：明确被拒（未扣款）可手动“重试支付”，已扣款未确认启动只能“重试启动（不再扣款）”，可复制订单号到官方小程序支付宝直付。③ 下拉刷新时自动只读探测活跃后付会话，明确已停止才结算（不自动重发停止指令） |
| 消息待办 | ✅ | 智慧门户（CAS 会话）校内消息：`api/uppmessage/message/queryUserMessagePage` 4 套参数变体依次回退、HTML 清理、按 id 去重、无 id 回退哈希；消息详情 `queryMessageDetail/{id}`（打开即展示缓存摘要，成功后替换并标记已读）；「全部已读」`quickMarkRead`（仅服务端明确受理且 `data` 无业务失败才清本地未读）。统一待办：POST `api/uppcard/unifiedtodo/queryItemDataPage` 两套 body（含 `condition` 单引号 JSON 变体）→ `parseTodos`（sourceApp/sender/status/processId 从链接提取、id 去重）；点开调用 `unifiedtodo/readItem` 单条已读。事务中心计数：`affairCenter/queryTabItems?isCount=1` → 待我办理/我的申请/已办结（仅采用非负真实计数，缺失为 —）。三来源并行独立提交：成功来源（含真实空列表）才更新缓存，失败来源沿用上次缓存并在对应分区单独提示；会话失效统一提示重登；缓存按账号隔离；支持下拉刷新、消息/待办双 Tab 与未读角标 |
| 宿舍电费 | ✅（智能水电免登录模式） | 完美校园「智能水电」公开查询（`xqh5.17wanxiao.com/smartWaterAndElectricityService/SWAEServlet`，对齐 Android `ElectricityRepository` 的 `querySwaeAllBoundMeters` / `queryViaSwaeIndex`）：学校编码默认 `3109` 吉安职业技术学院；**学号** → `getbindroom` 取该学号在完美校园绑定的全部宿舍电表（含空调等分表，按 `roomVerify` 去重）→ 逐块 `h5_getstuindexpage`（`roomverify/account/timestamp`）取读数；只挑真正电表（排除 `bt=1/2` 或名称含水表/冷水/热水，优先 `bussnesstype=0`，再名称含“电”，绝不把水量当电量），同宿舍预付费水表单独解析；无绑定或未填学号时可填**房间验证码** `roomverify` 直接查单房间。展示：剩余电量、今日用电、单价、线路状态（`linestatus.desc` 冒号后 / `modstatus.desc` / status 1正常送电 0已断电）、州近 7 天日耗电柱条（含 0 度日）、日均与预计可用天数（优先周数据，否则本地历史估算并忽略充值跳升）、领取多块电表可点按切换、同宿舍水表余额/用水、本地按电表保留最近 90 条日抄表、低余额提醒（阈值 10 度）。配置与快照按学号本地持久化，只读不充值。**未移植**：完美校园账号密码 / 短信验证码的云缴费登录模式（`CLOUD_LOGIN`，含 RSA 换钥加密登录、图形矩阵验证码、云缴费 cookie 会话） |
| 倒计时 | ✅ | 本地保存的考试/DDL 倒计时，剩余天数配色、长按删除；玻璃卡片式新增表单 |
| 校园指南 | ✅ | 与 Android 端 `CampusGuideScreen` 同源：校内专题直达（2 列玻璃磁贴）、3 条高频锦囊（点击展开/收起）、官方作息时间速查（可切换秋冬季/夏季模板并同步影响课表与提醒）、地址复制、6 条常用电话（点击拨打、长按复制） |
| 工具页 | ✅ | 与 Android 端一致的五大分类完整入口清单；已实现项直接进入，未迁移项展示“即将上线”说明页 |
| 我的 / 设置 / 关于 | ✅ | 学籍档案卡片、账号状态、退出登录；液态玻璃 / 简约 Miuix 双风格、深浅色、8 种强调色、开学日期与总周数、作息模板、自动同步、清缓存、版本信息 |
| 凭据与缓存安全 | ✅ | CAS TGT 会话存 Keychain（失败自动退化为沙盒受保护文件）；课表/成绩/档案为本地 JSON 缓存；退出登录清 Cookie 与缓存 |

### 尚未迁移

桌面小组件（WidgetKit 扩展）。工具箱全部 5 大分类功能已全部上线。

> 说明：iOS 不允许应用内自更新，Android 端的「应用内下载安装新版本」在 iOS 端需改为跳转 App Store / TestFlight。

## 构建

在 WSL2 Ubuntu 中（需已安装 Swift 工具链、usbmuxd、xtool 及 darwin SDK）：

```bash
# 调试构建（产物 .app）
cd /mnt/d/gj/xm/6/japt-pocket-v2/ios
. ~/.local/share/swiftly/env.sh
xtool dev build --configuration debug

# Release 未签名 IPA（产物 xtool/JaptPocket.ipa）
xtool dev build --configuration release --ipa
# 或一键构建并归档到 dist/（按 Info.plist 版本号命名）
bash scripts/build_ipa.sh

# 连接 iPhone 后：构建 → 登记设备 UDID → 签名 → 安装 → 启动（首次必须）
xtool dev
# 或分步：xtool dev build -c release --ipa --sign && xtool install xtool/JaptPocket.ipa
```

签名说明：`xtool dev build --sign` 需要目标 iPhone 的 UDID 已在当前 Apple 开发者团队登记；首次必须先连手机跑一次 `xtool dev`。

## 逻辑自测（无需 iOS 设备）

```bash
bash ios/DevTests/run_core_tests.sh
```

覆盖：周次文本解析（单双周/全角/位串/“共N周第M周开始”）、课表/成绩/校历/选课/评教/预警/空教室/火车票/消息待办/宿舍电费/图书馆 OPAC/火星坐标/公交/闪开充电/取快递策略解析、成绩统计与重修去重、课程展开与今日议程、RSA 密文与 Python `pow` 逐字节比对。共 230 项断言。

## 协议与实现来源

所有接口地址、请求字段与响应解析规则均逐项对照 Android 端 `app/src/main/java/com/japt/pocket/v2/data/**` 与 `core/config/SchoolConfig.kt` 移植：

- 统一认证：`data/auth/CasClient.kt`、`core/crypto/Crypto.kt`
- 智慧门户地基（已移植，待接业务页）：`data/portal/PortalClient.kt` → `ios/Sources/JaptPocket/Net/PortalClient.swift`（CAS SSO 探测→service ticket→ticket 导航建会话；`tryLoginUserInfo` 取 tokenId/userId/orgId；`/en-processing/login` 网关 token 兜底；`csrfToken=md5("timestamp=…,key=lianyi2019")`；请求串行；GET/幂等查询 POST 遇 302 或瞬时传输失败重建会话重放一次、写 POST 不重放；账号代次守卫）；`data/swzx/SwzxAppClient.kt` → `Net/SwzxAppClient.swift`（每个 context 独立 Cookie 会话；手动 30x 跟随 + 同域 http→https 升级 + 跨域/POST 重定向中止；GET 重登重发一次、POST 仅网关明确未登录时补发一次；`meta.success/statusCode/code` 与顶层 `success/code` 严格包络判定）；CAS 服务票据由 `AppModel.portalServiceTicket(service)` 用当前 TGT 现签
- 正方会话：`data/auth/ZfAuthClient.kt`（仅使用 CAS 票据路径）、`data/auth/ZfAuthParser.kt`
- 课表：`data/zf/ZfClient.kt`、`data/zf/ZfScheduleParser.kt`、`domain/schedule/*`
- 成绩：`data/zf/ZfGradeParser.kt`、`data/zf/ZfGradeModels.kt`、`data/zf/ZfGradeSyncPolicy.kt`
- 校历/选课/评教/预警：`data/zf/ZfAcademicParser.kt`
- 空教室：`data/zf/ZfClient.kt#fetchFreeRooms`、`data/zf/ZfRoomParser.kt`
- 设计语言：`core/designsystem/ThemePreferences.kt`（双风格、8 种强调色、深色模式）

## 与 Android 端的已知差异（当前版本）

- 图形验证码由用户手动输入（Android 端内置离线算术验证码识别器）。
- 暂未保存密码做后台静默续签：TGT 有效期内掉登可自动用 TGT 重新换票；TGT 过期需重新登录。
- 桌面小组件、后台自动同步尚未接入（需要 WidgetKit 扩展 / BGTaskScheduler）；上课提醒为本地通知，仅在 App 打开并同步课表后重排，不依赖后台刷新。
