# JAPT Pocket Cross-Platform Contracts (`contracts/`)

仓库根级 `contracts/` 是 **Android (`app/`)、iOS (`ios/`) 与控制面后端 (`server/`)** 的单一事实源（Single Source of Truth）。

## 目录说明

- `remote-config/control-plane.schema.json`：远程控制面与模块熔断清单 v1 的正式 JSON Schema。
- `remote-config/control-plane.v1.json`：18 个业务模块的默认控制面清单，同时作为静态 CDN / GitHub Raw 容灾镜像的标准格式与客户端离线兜底基线。
- `fixtures/control-plane-golden.json`：跨端黄金测试夹具，覆盖四档熔断状态、版本号门槛、HTTPS 白名单域名防劫持与未知字段容错，供 Server / Android / iOS 单测共同校验。

## 强制不变量

1. **零敏感凭据不变量**：控制面仅承载只读配置、版本门槛、降级文案、官方小程序/网页兜底入口与白名单 HTTPS 端点；绝不采集、上报或中转任何用户账号、密码、TGT、Cookie 或支付令牌。
2. **四档健康状态**：
   - `enabled`：原生功能全量可用；
   - `degraded`：原生可用，但顶部展示告警横幅 `notice`；
   - `fallback_only`：阻断高危写入/扣费与脆弱逆向链路，提示并引导一键跳转官方小程序或网页；
   - `disabled`：临时熔断停用该模块。
3. **版本熔断优先**：客户端 `versionCode < minAndroidVersionCode`（或 `iosBuild < minIosBuild`）时，即使模块状态为 `enabled`，也自动降级为 `fallback_only`（无可用兜底动作时为 `disabled`）。
4. **严格域名白名单**：`endpoints` 热覆盖必须为 `https://` 且主机名精确命中该模块 `allowedHosts`（或其合法点分隔子域），拒绝明文 HTTP、userinfo、IP 替换或后缀伪造域名（如 `evil-china-qzxy.cn`）。
5. **双通道容灾**：客户端优先请求自建控制面 `GET /api/v1/config/control-plane`（带 `If-None-Match` ETag 缓存）；主通道不可达或证书失效时自动回退到静态镜像通道 `channels.mirrorUrls`，再不可达则沿用本机上次快照或内置默认清单。
