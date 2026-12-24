# 吉通聊天服务与监控台

`chat_server.py` 是零第三方依赖的 Python 3.10+ HTTPS 聊天服务（标准库 HTTP Server + SQLite）。`monitor.html` 是同目录部署的轻量只读监控网页：不引用 CDN、字体、图片或任何前端框架，一个文件即可打开。

## 监控台能做什么

- 一眼查看当前在线人数、累计消息、注册用户、有效会话，以及近 1 分钟 / 5 分钟 / 1 小时消息量。
- 最近 30 分钟消息活跃度柱状图（每分钟一桶，前端无需图表库）。
- 最近活跃的在线用户，以及最新 50 条消息流（最新在前）。
- 消息流按昵称、正文或用户 ID 即时筛选；新到消息有短暂高亮。
- 每 3 秒自动刷新一次快照，支持手动刷新、暂停/继续、退出。标签页切到后台时停止轮询，回到前台立即补一次；断网时保留上一份快照并提示重试，暂停后不再自动请求。
- 自动跟随系统深浅色，也支持手动切换并记住选择；窄屏和桌面端均可用。

面板是**只读**的：不会发送、撤回或修改消息，也不会踢出聊天用户。

## 首次启用

监控管理员密码是独立于共享聊天密码的，不能相同，至少 12 个字符。这样普通聊天用户即使知道共享聊天密码，也不能打开监控台。

```bash
cd /opt/japt-chat   # 以下按你实际部署目录调整
python3 chat_server.py --config /opt/japt-chat/config/config.json --set-monitor-password
```

按提示输入两遍新密码。命令只在配置文件中写入 `monitor_password_salt`、`monitor_password_hash`、`monitor_pbkdf2_iterations`，**不会修改聊天密码或已有聊天登录会话**。随后重启服务让配置生效：

```bash
sudo systemctl restart japt-chat.service
```

浏览器打开：

- `https://你的聊天域名/monitor`
- `https://你的聊天域名/monitor/`

输入刚设置的管理员密码即可。密码之后可随时用同一条 `--set-monitor-password` 命令轮换。

## 部署注意

1. `chat_server.py` 与 `monitor.html` 必须放在同一目录；升级时两个文件一起覆盖。
2. 生产环境沿用聊天服务自己的 HTTPS。Nginx/Caddy 若只反代 `/api/`，需要把 `/monitor`、`/monitor/`、`/monitor/api/login`、`/monitor/api/logout`、`/monitor/api/snapshot` 一并反代到同一上游，并保持 Host/HTTPS 终止配置正确。生产 HTTPS 下的管理员 Cookie 自动带 `Secure`。
3. 不建议给 `/monitor` 或 `/monitor/api/snapshot` 配置共享缓存/CDN；它们的响应均为 `Cache-Control: no-store`，登录 Cookie 是 `HttpOnly; SameSite=Strict; Path=/monitor`。
4. 管理员会话保存在进程内存（只存随机令牌的 SHA-256 摘要），默认 8 小时过期；重启聊天服务会使管理员重新登录，**不影响普通聊天登录**。管理员登录失败限制为同一 IP 5 次 / 5 分钟，与聊天登录限速相互独立。
5. 监控不会返回登录令牌、设备 ID、密码哈希或密码盐。在线人数沿用聊天服务的定义：近 2 分钟活跃**且会话未过期**的账号。
6. 想手动停用监控：从配置中删除上述三个 `monitor_*` 字段并重启即可；面板页面可留着，但登录接口会返回“监控面板尚未配置管理员密码”。

## 自测

不需要真实账号、证书或网络：

```bash
cd server/chat
python3 -m unittest test_chat_server.py test_monitor.py -v
```

测试使用本地随机端口和临时 SQLite 数据库，覆盖原有聊天接口，以及监控页自包含/安全头、独立管理员认证、Cookie 属性、真实统计与活动桶、按事件时间排序的最新消息、不泄密、退出撤销、限速、未配置保护、会话过期与密码轮换不覆盖聊天凭据。
