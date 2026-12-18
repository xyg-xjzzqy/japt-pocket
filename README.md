# 吉职口袋 (japt-pocket)

面向吉安职业技术学院的原生 Android 校园客户端（Kotlin + Jetpack Compose）。

## 主要功能

- **今日首页**：实时课程进度、校园卡余额、在借图书、成绩速览、校园通知与常用服务快捷入口
- **课程表**：周网格 / 今日 / 列表三视图，支持学期周次管理、外观自定义与本地离线缓存
- **教务与校园**：成绩查询与 GPA 统计、学籍与学业预警、空教室查询、图书馆馆藏检索与借阅管理、通知公告、学生请假、办事大厅、消息待办、后勤报修、失物招领、二手市场、团委志愿服务
- **宿舍生活**：宿舍水电费查询与近 6 日趋势、趣智校园蓝牙热水控制、胖乖生活设备扫码控制，支持支付宝小程序直达充值
- **账号与安全**：统一身份认证 + 正方教务 + 完美校园校园卡管理，所有凭据与离线快照通过 Android Keystore AES-256-GCM 本地加密保存，直连官方接口、不经中转服务器
- **应用设置与更新**：主题配色、深色模式、启动首屏、启动自动检查新版本，支持 GitHub 应用内下载安装与网盘双通道更新

## 技术栈

`Kotlin` · `Jetpack Compose` · `Material 3` · `Hilt` · `Navigation` · `Coroutines` · `OkHttp` · `Kotlinx Serialization` · `Room` · `DataStore` · `CameraX` · `ZXing`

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
- 校园生活协议参考：[Andtun02/school-charge-open](https://github.com/Andtun02/school-charge-open)、[zuwei522/perfect-campus_electricity-alert](https://github.com/zuwei522/perfect-campus_electricity-alert)、[yehu-imei/linyu](https://github.com/yehu-imei/linyu)

## 许可协议

本项目采用 [MIT License](LICENSE) 开源。
