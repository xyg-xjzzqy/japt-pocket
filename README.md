# 吉职口袋 (japt-pocket)

面向吉安职业技术学院的原生 Android 校园客户端（Kotlin + Jetpack Compose；校园核心业务 100% 原生 JSON 渲染，第三方快递验证按需使用隔离 WebView 授权宿主）。

当前版本：**2.4.2**（versionCode 10）。

## 主要功能

- **今日首页**：可滑动桌面小组件、实时课程进度、校园卡余额、在借图书、成绩速览、校园通知、可编辑快捷入口、精准同步状态横幅与局部失败一键重试，以及日间/夜间自适应主题
- **课程表**：周网格 / 今日 / 列表三视图，支持学期周次管理、外观自定义与本地离线缓存
- **教务与校园**：成绩查询与 GPA 统计、学籍与学业预警、空教室查询、图书馆馆藏检索与借阅管理、通知公告、学生请假、办事大厅、全局消息与待办聚合中心、后勤报修、失物招领、二手市场、团委志愿服务
- **校园卡与宿舍生活**：原生动态 **吉职码**（支持桌面长按图标快捷直达与后台会话预热）、完美校园校园卡余额与流水、宿舍水电费查询与近 6 日趋势、趣智校园蓝牙热水控制、胖乖生活设备扫码控制，支持官方小程序充值；“闪开充电”支持附近充电站、空闲插座、实时功率与计费状态，以及官方短信登录、经确认的启停充电和官方小程序充值
- **交通出行**：城市公交城市/线路/站点查询、站名搜索、附近线路与收藏，以及 12306 铁路客票查询
- **桌面、提醒与校园交流**：提供课表/快递桌面小组件、上课与考试精确提醒、可配置的后台节能巡检（默认 60 分钟 / 仅 Wi-Fi，支持低电量与审批变更预警）；内置校园聊天及 Apple 风格管理监控台
- **账号中心与安全隐私**：统一账号管理中心（集中查看 CAS、正方教务、完美校园、趣智、胖乖、闪开、快递连接状态），所有凭据与离线快照通过 Android Keystore AES-256-GCM 本地加密保存，支持防截屏/隐藏后台预览与无密 JSON 备份恢复，直连官方接口、不经中转服务器
- **应用设置与更新**：简约 Miuix / 液态玻璃双界面风格、自定义主题配色、深色模式、启动首屏、启动自动检查新版本，支持 GitHub 应用内下载安装与网盘双通道更新

## 技术栈

`Kotlin` · `Jetpack Compose` · `Material 3` · `Hilt` · `Navigation` · `Coroutines` · `OkHttp` · `Kotlinx Serialization` · `Room` · `DataStore` · `CameraX` · `ZXing`

分层职责与依赖约束见 [架构说明](docs/ARCHITECTURE.md)。

## 本地构建

环境要求：JDK 17、Android SDK (API 36)，在项目根目录配置 `local.properties`（`sdk.dir=...`）。

```powershell
# 运行单元测试与 Lint 检查
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug

# 构建 Release 安装包
.\gradlew.bat :app:assembleRelease
```

可选：如需使用自定义签名，在根目录创建 `keystore.properties`（已加入 `.gitignore`，切勿提交至仓库）：

```properties
storeFile=path/to/release.jks
storePassword=***
keyAlias=***
keyPassword=***
```

## 开源致谢

- [Kotlin](https://github.com/JetBrains/kotlin) / [Android Jetpack](https://developer.android.com/jetpack) / [Dagger Hilt](https://github.com/google/dagger) / [OkHttp](https://github.com/square/okhttp) / [MaterialKolor](https://github.com/jordond/MaterialKolor) / [ZXing](https://github.com/zxing/zxing)
- 液态玻璃光学着色器与材质方程参考：[NEORUAA/Glasmio](https://github.com/NEORUAA/Glasmio)（Apache-2.0）
- 校园生活协议参考：[Andtun02/school-charge-open](https://github.com/Andtun02/school-charge-open)、[zuwei522/perfect-campus_electricity-alert](https://github.com/zuwei522/perfect-campus_electricity-alert)、[yehu-imei/linyu](https://github.com/yehu-imei/linyu)
- 闪开充电公开查询协议参考：[jasonmumiao/EndlessPower](https://github.com/jasonmumiao/EndlessPower)；应用内充值仅跳转官方小程序，不在应用内收集支付信息
- 公交查询协议参考：[Lumorian/chelaile-open](https://github.com/Lumorian/chelaile-open)

## 许可协议

本项目采用 [MIT License](LICENSE) 开源。
