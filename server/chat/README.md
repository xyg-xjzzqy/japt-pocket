# 吉通服务端与监控总控台

`server/chat/` 是零第三方依赖的 Python 3.10+ HTTPS 服务端（标准库 HTTP Server + SQLite），已按职责拆分为清晰模块：

- `chat_server.py`：HTTP 服务入口、SQLite 存储层、认证/聊天/公告/考表与总控路由；
- `validators.py`：无状态输入校验、密码/令牌哈希与领域异常；
- `control_plane.py`：云端熔断与远程配置内核（消费根级 `contracts/remote-config/control-plane.v1.json` 契约，支持 HTTPS 域名白名单硬约束、ETag/304 与静态镜像原子导出）；
- `exam_schedule.py`：期末考表 `.xlsx` 解析与按班级匹配；
- `monitor.html`：同目录部署的单文件 Apple 风格管理台（不引用 CDN、字体、图片或前端框架）。

## 管理台能做什么

- **概览**：当前在线人数、累计消息、注册用户、有效会话，以及近 1 分钟 / 5 分钟 / 1 小时消息量；最近 30 分钟每分钟消息活跃度柱状图和最近活跃用户。
- **模块熔断与远程配置**：实时控制 18 个业务模块（支付/硬件控阀、第三方快递、校内系统、社区服务）的 4 态开关（`enabled` / `degraded` / `fallback_only` / `disabled`）、最低 Android/iOS 版本门槛、官方小程序降级入口与动态 HTTPS 端点（严格受契约域名白名单约束，禁止越权篡改）；支持一键复制/下载静态镜像 `control-plane.v1.json` 或通过配置项 `control_plane_mirror_path` 自动原子落盘，配合 CDN/GitHub 实现双通道容灾。
- **应用公告 & 期末考表**：实时下发应用公告与导入 `.xlsx` 期末考表。
- **开通申请**：查看、搜索并按 `pending / approved / rejected` 筛选学号开通申请；核对脱敏设备指纹后通过或填写原因拒绝，列表展示审核人、审核时间和拒绝原因。
- **统一黑名单**：按学号搜索当前黑名单、填写原因加入、解除，并查看按时间倒序保留的加入/解除历史（操作人、时间、原因）。加入黑名单会立即撤销该学号的开通状态并让其所有聊天会话失效；解除不会自动恢复权限，需由学生重新申请并审批。
- **消息管理**：按正文、发送者昵称或用户 ID 搜索历史消息；勾选批量软删除单条消息，支持加载更早记录和归档状态查看。
- **成员管理**：按昵称或用户 ID 搜索成员，查看禁言状态，选择预设时长或自定义分钟数禁言，并可立即解禁。被禁言成员仍能查看历史，但发送会被服务端拒绝。
- **清空消息**：需要再次输入确认口令 `CLEAR_ALL`；会递增同步代次，让在线客户端丢弃旧时间线并从新代次重新同步，同时保留 revision 高水位，避免旧请求把已清空消息复活。
- **实时与可访问性**：每 3 秒自动刷新，支持手动刷新、暂停/继续和退出；标签页后台暂停、回前台立即补一次，断网保留旧快照并提示重试。自动跟随系统深浅色，也支持手动切换并记住选择；动态内容只以纯文本写入页面，不执行消息中的 HTML。

清空消息、删除消息、禁言、黑名单加入/解除和申请审核都是立即可见的服务端管理动作，没有回收站或撤销按钮；操作前请确认对象。面板不会替管理员发送消息，也不会自动批准解除黑名单的学号。

## 首次启用

监控管理员密码独立于聊天开通权限，至少 12 个字符。聊天改为“学号申请、管理员审批”后，普通聊天用户没有共享聊天密码，也不能打开管理台。请通过首次启用命令交互设置管理员密码（不通过命令行参数或配置文件明文传入密码）。

```bash
cd /opt/japt-chat   # 以下按你实际部署目录调整
python3 chat_server.py --config /opt/japt-chat/config/config.json --set-monitor-password
```

按提示输入两遍新密码。命令只在配置文件中写入 `monitor_password_salt`、`monitor_password_hash`、`monitor_pbkdf2_iterations`，**不会改动聊天开通申请、黑名单或普通聊天会话**。随后重启服务让配置生效：

```bash
sudo systemctl restart japt-chat.service
```

浏览器打开：

- `https://你的聊天域名/monitor`
- `https://你的聊天域名/monitor/`

输入刚设置的管理员密码即可。密码之后可随时用同一条 `--set-monitor-password` 命令轮换。

## 远程总控与模块熔断接口

- `GET /api/v1/config/control-plane`（公开只读，无需认证）：返回符合 `contracts/remote-config/control-plane.schema.json` 的 JSON 清单，附带 `ETag: "<revision>"` 与 `Cache-Control: public, max-age=60`；客户端携带匹配的 `If-None-Match` 时直接返回 `304 Not Modified`。
- `GET /monitor/api/control-plane`（需管理员 Cookie）：返回当前生效总控配置、默认基线清单与静态镜像导出路径。
- `POST /monitor/api/control-plane`（需管理员 Cookie）：支持整表或单模块增量更新，服务端强制校验 HTTPS 域名白名单且锁定契约级 `allowedHosts` 不可被运行时改写；写入 `control_plane_state` 与 `audit_logs`，若 `config.json` 配置了 `control_plane_mirror_path` 则原子导出静态镜像 JSON。
- `POST /monitor/api/control-plane/reset`（需管理员 Cookie）：将总控配置一键恢复为默认基线并记录审计日志。

## 部署注意

1. 升级部署时将 `chat_server.py`、`validators.py`、`control_plane.py`、`exam_schedule.py` 与 `monitor.html` 放在同一目录并一起覆盖，然后重启服务。新版客户端改用 `/api/v1/chat/access/apply`、`/status`、`/enter` 申请和开启聊天；旧 `POST /api/v1/auth/login` 固定返回 HTTP 410，不再读取或校验共享聊天密码。本版本还要求客户端提交从学校统一身份认证签发的服务票据 `casTicket`，服务端每次向 CAS 验证票据与学号本人一致；未带票的旧客户端会收到 HTTP 401，必须同步升级客户端。**请先升级并重启服务端，再分发新版 APK**。服务端需能访问 `https://cas.japt.com.cn:6080/lyuapServer/p3/serviceValidate`，默认验证的 service 为 `http://zhjz.japt.com.cn:14106/`；两者必须与客户端申请 ST 时使用的学校地址一致，否则 CAS 会判定票据无效。
2. 生产环境沿用聊天服务自己的 HTTPS。Nginx/Caddy 若只反代 `/api/`，需要把整个 `/monitor/` 前缀（页面以及 `/monitor/api/` 下的登录、概览、消息、成员、开通申请、黑名单和审计查询接口）一并反代到同一上游，并保持 Host/HTTPS 终止配置正确。生产 HTTPS 下的管理员 Cookie 自动带 `Secure`。
3. 不建议给 `/monitor` 或 `/monitor/api/snapshot` 配置共享缓存/CDN；它们的响应均为 `Cache-Control: no-store`，登录 Cookie 是 `HttpOnly; SameSite=Strict; Path=/monitor`。
4. 管理员会话保存在进程内存（只存随机令牌的 SHA-256 摘要），默认 8 小时过期；重启聊天服务会使管理员重新登录。普通聊天会话保存在数据库，但每次请求仍会实时校验审批状态、设备绑定和黑名单。管理员登录失败限制为同一 IP 5 次 / 5 分钟。
5. 管理台与监控接口不会返回聊天登录令牌、完整设备 ID、管理员密码哈希或密码盐；申请列表只返回脱敏设备指纹。在线人数沿用聊天服务的定义：近 2 分钟活跃**且会话未过期**的账号。
6. 想手动停用监控：从配置中删除上述三个 `monitor_*` 字段并重启即可；面板页面可留着，但登录接口会返回“监控面板尚未配置管理员密码”。
7. 数据库结构由服务启动时自动迁移：新增 `chat_applications`、`chat_blacklist`、`audit_logs` 及 `users.student_id`（允许历史用户为 NULL，非 NULL 唯一），并兼容原有头像、禁言、消息 revision 和历史消息。旧共享密码会话没有有效的已批准学号绑定，访问聊天接口会得到 HTTP 401 并被撤销，必须重新申请开通；历史消息不删除。旧版按设备生成账号的聊天用户，用同一设备提交申请并获批时，服务端会将该旧账号绑定到学号，保留原昵称、头像及历史消息归属；若此前已在新流程中生成学号账号，则自动合并旧设备的消息和资料，不删除消息。升级前仍建议备份 `data/chat.db`。
8. 头像只接受 JPEG/PNG/WebP 的 base64 data URL，解码后上限 32 KiB；资料、发送消息和所有管理写请求共用 64 KiB 请求体上限。

## 聊天开通、黑名单与管理接口

学号 `studentId` 去除首尾空白后须为 4–32 位字母或数字，`deviceId` 非空且长度受限，`casTicket` 为统一身份认证服务票据；时间字段均为 Unix 毫秒。聊天用户主键由学号确定性哈希生成，默认昵称不展示完整学号。客户端申请、查询状态、进入聊天和删除账号时都必须重新提交同一登录会话签发的 ST，不能手填学号；服务端只信任 CAS `authenticationSuccess` 返回的 principal，并在其与 `studentId` 匹配后才处理请求。票据缺失、失效返回 HTTP 401；CAS 返回的是其他学号返回 HTTP 403；CAS 不可用或响应异常返回 HTTP 503。验证请求最多读取 64 KiB，拒绝 XML DOCTYPE/ENTITY，也不跟随重定向。

- `POST /api/v1/chat/access/apply`（无需管理员令牌）：提交 `{"studentId","deviceId","casTicket"}`。新学号或此前被拒绝的学号进入或重新进入 `pending`，等待中的申请幂等保留，已通过的申请在同一设备上幂等返回 `approved`。此接口只返回申请元数据与状态，**绝不签发 token 或默认批准**。黑名单优先，返回 HTTP 403、`ok:false`、`status:"blacklisted"`、`error:"拒绝开启聊天功能"`。
- `POST /api/v1/chat/access/status`（无需管理员令牌）：提交 `{"studentId","deviceId","casTicket"}`。返回 `ok:true`、`status`（`none / pending / approved / rejected / blacklisted`）、`canChat`、`message` 和脱敏 `application`。只有状态为 `approved` 且设备与申请绑定一致且不在黑名单时 `canChat` 才为 `true`。
- `POST /api/v1/chat/access/enter`（替代旧登录）：提交 `{"studentId","deviceId","casTicket"}`。仅已批准且设备匹配、未入黑名单的学号可换取会话 `token` 与 `expiresAt`。拒绝时返回 HTTP 403 和稳定的 `status`：`blacklisted` → `拒绝开启聊天功能`；`pending` → `聊天功能申请正在审核中，请耐心等待`；`rejected` → `聊天功能申请未通过，可重新提交申请`；`none` → `请先申请开通聊天功能`；`device_mismatch` → `该学号已在其他设备申请开通聊天功能`。`POST /api/v1/auth/login` 固定返回 HTTP 410 `聊天已改为申请开通，请更新客户端`。
- `POST /api/v1/chat/account/delete`（无需聊天 Bearer token）：提交 `{"studentId","casTicket"}`，通过统一身份认证确认是本人后，在一个事务中删除该学号的聊天用户、申请、全部会话及本人发出的消息，返回 `{"ok":true,"deleted":…,"message":"聊天账号已删除"}`。删除不可恢复；黑名单、禁言/管理审计等治理记录不会随账号删除，已入黑名单的学号删除后仍不能重新申请。正常已删除账号可重新走申请审批流程；旧 Bearer token 立即失效。
- 所有普通聊天接口仍使用 `Authorization: Bearer <token>`，但服务端每次请求都实时确认该用户绑定的学号处于 `approved`、申请设备与登录设备一致且不在黑名单；否则返回 HTTP 401 并删除该会话。加入黑名单会同时删除该学号所有会话，历史消息、昵称和头像保留。

以下管理接口都需要先登录管理台（`POST /monitor/api/login`，HttpOnly 管理员 Cookie）；未登录统一 HTTP 401。操作人记录为管理员登录会话的操作人，并附带会话引用到审计详情；所有写操作均写审计记录。

- `GET /monitor/api/chat-applications?status=all|pending|approved|rejected&q=关键词`：返回 `{"ok":true,"applications":[…]}`，按学号模糊搜索；每项含 `id, student_id, device_id`（脱敏指纹）`, status, created_at, updated_at, reviewed_at, reviewed_by, reject_reason, blacklisted`。
- `POST /monitor/api/chat-applications/review`：`{"id":123,"action":"approve"|"reject","reason":"…"}`。通过前再次检查黑名单并在同一事务内创建/复用确定性用户；拒绝必须提供 1–200 字符原因。相同决定的重复提交幂等；已通过后不可直接拒绝、已有不同拒绝原因不可覆盖，冲突返回 HTTP 409。
- `GET /monitor/api/blacklist?q=关键词`：返回 `{"ok":true,"blacklist":[…]}`，每项含 `student_id, reason, added_by, added_at, removed_by, removed_at, updated_at`。查询当前生效的黑名单。
- `POST /monitor/api/blacklist`：`{"studentId":"…","reason":"…"}`（兼容 `student_id` 别名）；原因必填且不超过 200 字符。返回 `{"ok":true,"entry":{…},"alreadyBlacklisted":false|true}`。加入是幂等的，重复加入保留原操作人、时间和原因，不重复写审计；首次加入写入 `blacklist_add`。
- `POST /monitor/api/blacklist/remove`：`{"studentId":"…"}`；当前黑名单记录被删除并写入 `blacklist_remove` 审计，返回 `{"ok":true,"entry":{…},"message":"…"}`。不存在返回 HTTP 404。解除后该学号不会获得 `approved`，旧申请保持/变为 `rejected`，须重新申请。
- `GET /monitor/api/blacklist/history?q=关键词&limit=100`：返回 `{"ok":true,"history":[…]}`（`limit` 范围 1–500），记录 `blacklist_add / blacklist_remove` 的 `id, action, student_id, operator, reason, created_at, detail`，按时间倒序。

## 自测

不需要真实账号、证书或网络：

```bash
cd server/chat
python3 -m unittest discover -s . -p "test_*.py" -v
```

测试使用本地随机端口、临时 SQLite 数据库和假 CAS 验证器，共 53 项，不需要真实学校账号。除原有聊天接口、旧库迁移、资料、禁言、消息与监控台测试外，还覆盖：申请/状态/进入及删除账号的 CAS 票据校验与冒用拒绝；CAS 成功/失败/学号不一致、票据格式、XML 注入/超大或非 UTF-8 响应/非法 principal/重定向；本人删除只清除自己的聊天身份与消息、旧 token 失效、正常账号可重新申请、黑名单用户删除后仍禁止开通，以及治理审计保留。`test_chat_access.py` 同时覆盖学号申请状态机、审批/拒绝/重新申请、设备绑定、旧账号延续与历史合并、解除黑名单不自动批准、操作人与审计历史、旧密码登录禁用和管理接口鉴权。
