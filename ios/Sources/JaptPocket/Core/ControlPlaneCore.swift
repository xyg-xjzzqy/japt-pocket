import Foundation

/// 全校 18 个业务模块的规范化 ID（与仓库 `contracts/remote-config/control-plane.v1.json` 严格一致）。
enum ControlPlaneModuleIds {
    static let qzxy = "qzxy"
    static let qiekj = "qiekj"
    static let charging = "charging"
    static let wanxiaoCard = "wanxiao_card"
    static let campusCode = "campus_code"
    static let electricity = "electricity"

    static let parcelPdd = "parcel_pdd"
    static let parcelTaobao = "parcel_taobao"
    static let parcelJd = "parcel_jd"
    static let parcelSf = "parcel_sf"

    static let zfAcademic = "zf_academic"
    static let portal = "portal"
    static let library = "library"
    static let bpmLeave = "bpm_leave"
    static let examSync = "exam_sync"

    static let chat = "chat"
    static let bus = "bus"
    static let train = "train"

    static let allParcelIds: [String] = [parcelPdd, parcelTaobao, parcelJd, parcelSf]
}

enum ControlPlaneModuleStatus: String, Codable, Equatable, Sendable {
    case enabled = "enabled"
    case degraded = "degraded"
    case fallbackOnly = "fallback_only"
    case disabled = "disabled"

    static func fromWireOrNil(_ raw: String?) -> ControlPlaneModuleStatus? {
        let norm = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return ControlPlaneModuleStatus(rawValue: norm)
    }
}

enum ControlPlaneFallbackType: String, Codable, Equatable, Sendable {
    case none = "none"
    case wechatMiniprogram = "wechat_miniprogram"
    case alipayMiniprogram = "alipay_miniprogram"
    case url = "url"

    static func fromWire(_ raw: String?) -> ControlPlaneFallbackType {
        let norm = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return ControlPlaneFallbackType(rawValue: norm) ?? .none
    }
}

enum ControlPlaneModuleTier: String, Codable, Equatable, Sendable {
    case payment = "payment"
    case express = "express"
    case campus = "campus"
    case community = "community"

    static func fromWire(_ raw: String?) -> ControlPlaneModuleTier {
        let norm = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return ControlPlaneModuleTier(rawValue: norm) ?? .community
    }
}

struct ControlPlaneFallbackAction: Equatable, Sendable {
    var type: ControlPlaneFallbackType = .none
    var label: String = ""
    var target: String = ""

    var isAvailable: Bool {
        type != .none && !target.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

struct ControlPlaneChannels: Equatable, Sendable {
    var primaryUrl: String = ""
    var mirrorUrls: [String] = []
}

struct ControlPlaneModuleConfig: Equatable, Sendable {
    var id: String
    var name: String
    var tier: ControlPlaneModuleTier
    var status: ControlPlaneModuleStatus = .enabled
    var rawStatus: String = "enabled"
    var notice: String = ""
    var minAndroidVersionCode: Int = 1
    var minIosBuild: Int = 1
    var fallbackAction: ControlPlaneFallbackAction = ControlPlaneFallbackAction()
    var allowedHosts: [String] = []
    var endpoints: [String: String] = [:]
}

struct ControlPlaneManifest: Equatable, Sendable {
    var schemaVersion: Int = 1
    var revision: String = ""
    var updatedAt: Int64 = 0
    var ttlSeconds: Int = 300
    var globalNotice: String = ""
    var channels: ControlPlaneChannels = ControlPlaneChannels()
    var modules: [String: ControlPlaneModuleConfig] = [:]
}

struct EffectiveModulePolicy: Equatable, Sendable {
    let moduleId: String
    let moduleName: String
    let tier: ControlPlaneModuleTier
    let effectiveStatus: ControlPlaneModuleStatus
    let allowNativeWrite: Bool
    let notice: String
    let minIosBuild: Int
    let fallbackAction: ControlPlaneFallbackAction
    let allowedHosts: [String]
    let endpoints: [String: String]
    let versionBlocked: Bool

    var isRouteBlocked: Bool {
        effectiveStatus == .fallbackOnly || effectiveStatus == .disabled
    }

    var isDegraded: Bool {
        effectiveStatus == .degraded
    }

    var blockedDisplayMessage: String {
        if !notice.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return notice
        }
        switch effectiveStatus {
        case .fallbackOnly:
            return "\(moduleName)当前已切换为官方入口兜底，暂不可执行原生操作"
        case .disabled:
            return "\(moduleName)当前已暂停服务，请稍后再试"
        default:
            return "\(moduleName)当前不可执行写操作"
        }
    }
}

struct ControlPlaneBlockedError: Error, LocalizedError, Equatable, Sendable {
    let policy: EffectiveModulePolicy
    var errorDescription: String? { policy.blockedDisplayMessage }
}

/// 纯 Foundation 控制面评估与安全校验引擎：
/// 与 `contracts/fixtures/control-plane-golden.json`、Server 和 Android 保持 100% 语义一致。
enum ControlPlaneEvaluator {
    private static let maxUrlLength = 512

    struct StatusEvaluation: Equatable {
        let effectiveStatus: ControlPlaneModuleStatus
        let allowNativeWrite: Bool
        let versionBlocked: Bool
    }

    static func evaluateEffectiveStatus(
        moduleStatus: String?,
        minVersion: Int,
        clientVersion: Int,
        hasFallback: Bool
    ) -> StatusEvaluation {
        let norm = (moduleStatus ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch norm {
        case "disabled":
            return StatusEvaluation(effectiveStatus: .disabled, allowNativeWrite: false, versionBlocked: false)
        case "fallback_only":
            return StatusEvaluation(effectiveStatus: .fallbackOnly, allowNativeWrite: false, versionBlocked: false)
        case "enabled":
            if clientVersion < minVersion {
                return StatusEvaluation(
                    effectiveStatus: hasFallback ? .fallbackOnly : .disabled,
                    allowNativeWrite: false,
                    versionBlocked: true
                )
            }
            return StatusEvaluation(effectiveStatus: .enabled, allowNativeWrite: true, versionBlocked: false)
        case "degraded":
            if clientVersion < minVersion {
                return StatusEvaluation(
                    effectiveStatus: hasFallback ? .fallbackOnly : .disabled,
                    allowNativeWrite: false,
                    versionBlocked: true
                )
            }
            return StatusEvaluation(effectiveStatus: .degraded, allowNativeWrite: true, versionBlocked: false)
        default:
            return StatusEvaluation(effectiveStatus: .degraded, allowNativeWrite: true, versionBlocked: false)
        }
    }

    static func isValidHttpsUrl(_ url: String?) -> Bool {
        guard let raw = url, !raw.isEmpty, raw.count <= maxUrlLength else { return false }
        if raw.trimmingCharacters(in: .whitespacesAndNewlines) != raw { return false }
        for scalar in raw.unicodeScalars {
            if CharacterSet.whitespacesAndNewlines.contains(scalar) || CharacterSet.controlCharacters.contains(scalar) {
                return false
            }
        }
        guard let comps = URLComponents(string: raw) else { return false }
        guard comps.scheme?.lowercased() == "https" else { return false }
        // 拒绝任何形式的 userinfo（例如 https://trusted.com@evil.com/）
        if comps.user != nil || comps.password != nil || comps.percentEncodedUser != nil || comps.percentEncodedPassword != nil {
            return false
        }
        // 额外检查原始 authority 片段中绝不含 '@'
        if let schemeEnd = raw.range(of: "://") {
            let afterScheme = raw[schemeEnd.upperBound...]
            let authorityEnd = afterScheme.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) ?? afterScheme.endIndex
            let authority = afterScheme[..<authorityEnd]
            if authority.isEmpty || authority.contains("@") {
                return false
            }
        } else {
            return false
        }
        let host = (comps.host ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        guard !host.isEmpty, host.contains(".") else { return false }
        return true
    }

    static func isEndpointUrlAllowed(_ url: String?, allowedHosts: [String]) -> Bool {
        guard !allowedHosts.isEmpty, isValidHttpsUrl(url), let raw = url, let comps = URLComponents(string: raw) else {
            return false
        }
        let host = (comps.host ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        guard !host.isEmpty else { return false }
        for rawAllowed in allowedHosts {
            let allowed = rawAllowed.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
            if !allowed.isEmpty && (host == allowed || host.hasSuffix("." + allowed)) {
                return true
            }
        }
        return false
    }

    static func evaluateModule(_ config: ControlPlaneModuleConfig, clientIosBuild: Int) -> EffectiveModulePolicy {
        let eval = evaluateEffectiveStatus(
            moduleStatus: config.rawStatus,
            minVersion: config.minIosBuild,
            clientVersion: clientIosBuild,
            hasFallback: config.fallbackAction.isAvailable
        )
        let effectiveNotice: String
        if !config.notice.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            effectiveNotice = config.notice
        } else if eval.versionBlocked {
            effectiveNotice = "当前版本过旧，请更新吉通 App 或暂用官方入口"
        } else {
            effectiveNotice = ""
        }
        let safeEndpoints = config.endpoints.filter { isEndpointUrlAllowed($0.value, allowedHosts: config.allowedHosts) }
        return EffectiveModulePolicy(
            moduleId: config.id,
            moduleName: config.name,
            tier: config.tier,
            effectiveStatus: eval.effectiveStatus,
            allowNativeWrite: eval.allowNativeWrite,
            notice: effectiveNotice,
            minIosBuild: config.minIosBuild,
            fallbackAction: config.fallbackAction,
            allowedHosts: config.allowedHosts,
            endpoints: safeEndpoints,
            versionBlocked: eval.versionBlocked
        )
    }

    static func resolveEndpoint(policy: EffectiveModulePolicy?, key: String, defaultURL: String) -> String {
        guard let candidate = policy?.endpoints[key]?.trimmingCharacters(in: .whitespacesAndNewlines),
              !candidate.isEmpty else {
            return defaultURL
        }
        guard isEndpointUrlAllowed(candidate, allowedHosts: policy?.allowedHosts ?? []) else {
            return defaultURL
        }
        return candidate.hasSuffix("/") ? String(candidate.dropLast()) : candidate
    }
}

/// JSON 编解码与基线白名单锚定器：远端或镜像响应绝不能放宽随包内置的 `allowedHosts`。
enum ControlPlaneCodec {
    private struct ManifestDTO: Decodable {
        var schemaVersion: Int?
        var revision: String?
        var updatedAt: Int64?
        var ttlSeconds: Int?
        var globalNotice: String?
        var channels: ChannelsDTO?
        var modules: [String: ModuleDTO]?
    }

    private struct ChannelsDTO: Decodable {
        var primaryUrl: String?
        var mirrorUrls: [String]?
    }

    private struct FallbackDTO: Decodable {
        var type: String?
        var label: String?
        var target: String?
    }

    private struct ModuleDTO: Decodable {
        var id: String?
        var name: String?
        var tier: String?
        var status: String?
        var notice: String?
        var minAndroidVersionCode: Int?
        var minIosBuild: Int?
        var fallbackAction: FallbackDTO?
        var allowedHosts: [String]?
        var endpoints: [String: String]?
    }

    static func decode(data: Data, baseline: ControlPlaneManifest? = nil) -> ControlPlaneManifest? {
        guard let dto = try? JSONDecoder().decode(ManifestDTO.self, from: data) else { return nil }
        guard (dto.schemaVersion ?? 0) == 1 else { return nil }

        let safeTtl = max(30, min(dto.ttlSeconds ?? 300, 86_400))
        let primaryRaw = (dto.channels?.primaryUrl ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let safePrimary = ControlPlaneEvaluator.isValidHttpsUrl(primaryRaw) ? primaryRaw : ""
        var mirrors: [String] = []
        var seenMirrors = Set<String>()
        for raw in dto.channels?.mirrorUrls ?? [] {
            let clean = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if ControlPlaneEvaluator.isValidHttpsUrl(clean) && !seenMirrors.contains(clean) {
                seenMirrors.insert(clean)
                mirrors.append(clean)
                if mirrors.count >= 8 { break }
            }
        }
        if mirrors.isEmpty, let baseMirrors = baseline?.channels.mirrorUrls {
            mirrors = baseMirrors
        }

        let remoteModules = dto.modules ?? [:]
        var merged: [String: ControlPlaneModuleConfig] = [:]
        if let base = baseline {
            for (modId, baseMod) in base.modules {
                if let remote = remoteModules[modId] {
                    merged[modId] = mapModule(modId: modId, dto: remote, anchoredBase: baseMod)
                } else {
                    merged[modId] = baseMod
                }
            }
            for (modId, remote) in remoteModules where merged[modId] == nil && !modId.isEmpty {
                var stripped = remote
                stripped.allowedHosts = []
                stripped.endpoints = [:]
                merged[modId] = mapModule(modId: modId, dto: stripped, anchoredBase: nil)
            }
        } else {
            for (modId, remote) in remoteModules where !modId.isEmpty {
                merged[modId] = mapModule(modId: modId, dto: remote, anchoredBase: nil)
            }
        }

        return ControlPlaneManifest(
            schemaVersion: 1,
            revision: (dto.revision ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
            updatedAt: max(0, dto.updatedAt ?? 0),
            ttlSeconds: safeTtl,
            globalNotice: String((dto.globalNotice ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(300)),
            channels: ControlPlaneChannels(primaryUrl: safePrimary, mirrorUrls: mirrors),
            modules: merged
        )
    }

    private static func mapModule(
        modId: String,
        dto: ModuleDTO,
        anchoredBase: ControlPlaneModuleConfig?
    ) -> ControlPlaneModuleConfig {
        let allowedHosts = anchoredBase?.allowedHosts ?? (dto.allowedHosts ?? [])
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
        let rawStatus = (dto.status ?? "enabled").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let effectiveRaw = rawStatus.isEmpty ? "enabled" : rawStatus
        let parsedStatus = ControlPlaneModuleStatus.fromWireOrNil(effectiveRaw) ?? .degraded

        let fbType = ControlPlaneFallbackType.fromWire(dto.fallbackAction?.type)
        let fbLabel = String((dto.fallbackAction?.label ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(40))
        let fbTarget = String((dto.fallbackAction?.target ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(512))
        let fallback: ControlPlaneFallbackAction
        if fbType == .none {
            fallback = ControlPlaneFallbackAction()
        } else if fbType == .url && !fbTarget.isEmpty && !ControlPlaneEvaluator.isValidHttpsUrl(fbTarget) {
            fallback = anchoredBase?.fallbackAction ?? ControlPlaneFallbackAction()
        } else {
            fallback = ControlPlaneFallbackAction(type: fbType, label: fbLabel, target: fbTarget)
        }

        var safeEndpoints: [String: String] = [:]
        for (rawK, rawV) in dto.endpoints ?? [:] {
            let k = rawK.trimmingCharacters(in: .whitespacesAndNewlines)
            let v = rawV.trimmingCharacters(in: .whitespacesAndNewlines)
            if !k.isEmpty && ControlPlaneEvaluator.isEndpointUrlAllowed(v, allowedHosts: allowedHosts) {
                safeEndpoints[k] = v
            }
        }

        let nameVal = (dto.name ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return ControlPlaneModuleConfig(
            id: anchoredBase?.id ?? ((dto.id ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? modId : (dto.id ?? modId)),
            name: anchoredBase?.name ?? (nameVal.isEmpty ? modId : nameVal),
            tier: anchoredBase?.tier ?? ControlPlaneModuleTier.fromWire(dto.tier),
            status: parsedStatus,
            rawStatus: effectiveRaw,
            notice: String((dto.notice ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(240)),
            minAndroidVersionCode: max(1, min(dto.minAndroidVersionCode ?? 1, 1_000_000)),
            minIosBuild: max(1, min(dto.minIosBuild ?? 1, 1_000_000)),
            fallbackAction: fallback,
            allowedHosts: allowedHosts,
            endpoints: safeEndpoints
        )
    }
}

/// 线程安全运行时控制面快照持有者（供非 `@MainActor` 网络客户端同步查询策略、端点与写操作硬闸）。
final class ControlPlaneRuntime: @unchecked Sendable {
    static let shared = ControlPlaneRuntime()

    private let lock = NSLock()
    let baseline: ControlPlaneManifest
    private var currentManifest: ControlPlaneManifest
    private var clientIosBuild: Int

    init(
        baselineJSON: String = ControlPlaneDefaults.manifestJSON,
        clientIosBuild: Int = ControlPlaneRuntime.bundleBuildNumber()
    ) {
        let parsed = baselineJSON.data(using: .utf8).flatMap { ControlPlaneCodec.decode(data: $0, baseline: nil) }
            ?? ControlPlaneManifest()
        self.baseline = parsed
        self.currentManifest = parsed
        self.clientIosBuild = max(1, clientIosBuild)
    }

    static func bundleBuildNumber() -> Int {
        if let raw = Bundle.main.infoDictionary?["CFBundleVersion"] as? String,
           let val = Int(raw.trimmingCharacters(in: .whitespacesAndNewlines)),
           val > 0 {
            return val
        }
        return 1
    }

    var manifest: ControlPlaneManifest {
        lock.lock()
        defer { lock.unlock() }
        return currentManifest
    }

    func update(manifest: ControlPlaneManifest) {
        lock.lock()
        currentManifest = manifest
        lock.unlock()
    }

    @discardableResult
    func applyJSON(_ data: Data) -> ControlPlaneManifest? {
        guard let decoded = ControlPlaneCodec.decode(data: data, baseline: baseline) else { return nil }
        update(manifest: decoded)
        return decoded
    }

    func policy(for moduleId: String) -> EffectiveModulePolicy {
        lock.lock()
        let current = currentManifest
        let build = clientIosBuild
        lock.unlock()
        if let cfg = current.modules[moduleId] ?? baseline.modules[moduleId] {
            return ControlPlaneEvaluator.evaluateModule(cfg, clientIosBuild: build)
        }
        return EffectiveModulePolicy(
            moduleId: moduleId,
            moduleName: moduleId,
            tier: .community,
            effectiveStatus: .enabled,
            allowNativeWrite: true,
            notice: "",
            minIosBuild: 1,
            fallbackAction: ControlPlaneFallbackAction(),
            allowedHosts: [],
            endpoints: [:],
            versionBlocked: false
        )
    }

    func endpoint(moduleId: String, key: String, defaultURL: String) -> String {
        ControlPlaneEvaluator.resolveEndpoint(policy: policy(for: moduleId), key: key, defaultURL: defaultURL)
    }

    func requireNativeWriteAllowed(_ moduleId: String) throws {
        let p = policy(for: moduleId)
        if !p.allowNativeWrite {
            throw ControlPlaneBlockedError(policy: p)
        }
    }
}

/// 随包内置的默认控制面基线（与 `contracts/remote-config/control-plane.v1.json` 逐字同步，由 DevTests 校验一致）。
enum ControlPlaneDefaults {
    static let manifestJSON: String = #"""
{
  "schemaVersion": 1,
  "revision": "7b2db9d068d5e95e",
  "updatedAt": 0,
  "ttlSeconds": 300,
  "globalNotice": "",
  "channels": {
    "primaryUrl": "",
    "mirrorUrls": [
      "https://gh-proxy.com/https://raw.githubusercontent.com/xyg-xjzzqy/japt-pocket/main/contracts/remote-config/control-plane.v1.json",
      "https://raw.githubusercontent.com/xyg-xjzzqy/japt-pocket/main/contracts/remote-config/control-plane.v1.json"
    ]
  },
  "modules": {
    "qzxy": {
      "id": "qzxy",
      "name": "趣智热水",
      "tier": "payment",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "打开趣智校园官方入口",
        "target": "趣智校园"
      },
      "allowedHosts": ["v3-api.china-qzxy.cn", "china-qzxy.cn"],
      "endpoints": {
        "apiBase": "https://v3-api.china-qzxy.cn"
      }
    },
    "qiekj": {
      "id": "qiekj",
      "name": "胖乖生活",
      "tier": "payment",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "alipay_miniprogram",
        "label": "前往胖乖生活小程序",
        "target": "胖乖生活"
      },
      "allowedHosts": ["userapi.qiekj.com", "qiekj.com"],
      "endpoints": {
        "apiBase": "https://userapi.qiekj.com"
      }
    },
    "charging": {
      "id": "charging",
      "name": "闪开充电",
      "tier": "payment",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "打开闪开来电小程序",
        "target": "闪开来电"
      },
      "allowedHosts": ["wemp.issks.com", "issks.com"],
      "endpoints": {
        "apiBase": "https://wemp.issks.com"
      }
    },
    "wanxiao_card": {
      "id": "wanxiao_card",
      "name": "完美校园卡",
      "tier": "payment",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "前往完美校园",
        "target": "完美校园"
      },
      "allowedHosts": ["server.59wanmei.com", "server.17wanxiao.com", "app.17wanxiao.com", "app.59wanmei.com"],
      "endpoints": {
        "xykPrimary": "https://server.59wanmei.com/YKT_Interface/xyk",
        "xykFallback": "https://server.17wanxiao.com/YKT_Interface/xyk"
      }
    },
    "campus_code": {
      "id": "campus_code",
      "name": "吉职码",
      "tier": "payment",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "前往智慧吉职小程序",
        "target": "智慧吉职"
      },
      "allowedHosts": ["ecardh5.17wanxiao.com", "17wanxiao.com"],
      "endpoints": {}
    },
    "electricity": {
      "id": "electricity",
      "name": "宿舍水电",
      "tier": "payment",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "前往完美校园水电",
        "target": "完美校园"
      },
      "allowedHosts": ["xqh5.17wanxiao.com", "compush5.17wanxiao.com", "17wanxiao.com", "59wanmei.com"],
      "endpoints": {}
    },
    "parcel_pdd": {
      "id": "parcel_pdd",
      "name": "快递 · 拼多多",
      "tier": "express",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "打开拼多多查看取件码",
        "target": "拼多多"
      },
      "allowedHosts": ["mobile.yangkeduo.com", "api.pinduoduo.com", "yangkeduo.com", "pinduoduo.com"],
      "endpoints": {}
    },
    "parcel_taobao": {
      "id": "parcel_taobao",
      "name": "快递 · 淘宝/菜鸟",
      "tier": "express",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "alipay_miniprogram",
        "label": "打开菜鸟查看取件码",
        "target": "菜鸟"
      },
      "allowedHosts": ["h5api.m.taobao.com", "login.m.taobao.com", "taobao.com", "cainiao.com"],
      "endpoints": {}
    },
    "parcel_jd": {
      "id": "parcel_jd",
      "name": "快递 · 京东",
      "tier": "express",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "打开京东快递小程序",
        "target": "京东快递"
      },
      "allowedHosts": ["lop-proxy.jd.com", "jd.com"],
      "endpoints": {}
    },
    "parcel_sf": {
      "id": "parcel_sf",
      "name": "快递 · 顺丰",
      "tier": "express",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 11,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "wechat_miniprogram",
        "label": "打开顺丰速运小程序",
        "target": "顺丰速运+"
      },
      "allowedHosts": ["mimp.sf-express.com", "sf-express.com"],
      "endpoints": {}
    },
    "zf_academic": {
      "id": "zf_academic",
      "name": "教务课表与成绩",
      "tier": "campus",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": ["japt.com.cn"],
      "endpoints": {}
    },
    "portal": {
      "id": "portal",
      "name": "智慧门户与消息",
      "tier": "campus",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": ["japt.com.cn"],
      "endpoints": {}
    },
    "library": {
      "id": "library",
      "name": "图书馆借阅",
      "tier": "campus",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": ["japt.com.cn"],
      "endpoints": {}
    },
    "bpm_leave": {
      "id": "bpm_leave",
      "name": "办事大厅与请假",
      "tier": "campus",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": ["japt.com.cn"],
      "endpoints": {}
    },
    "exam_sync": {
      "id": "exam_sync",
      "name": "期末考试同步",
      "tier": "campus",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": [],
      "endpoints": {}
    },
    "chat": {
      "id": "chat",
      "name": "校园聊天室",
      "tier": "community",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": [],
      "endpoints": {}
    },
    "bus": {
      "id": "bus",
      "name": "实时公交",
      "tier": "community",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "none",
        "label": "",
        "target": ""
      },
      "allowedHosts": ["chelaile.net.cn", "atbus.cn"],
      "endpoints": {}
    },
    "train": {
      "id": "train",
      "name": "火车余票查询",
      "tier": "community",
      "status": "enabled",
      "notice": "",
      "minAndroidVersionCode": 1,
      "minIosBuild": 1,
      "fallbackAction": {
        "type": "url",
        "label": "前往 12306 官网",
        "target": "https://www.12306.cn"
      },
      "allowedHosts": ["kyfw.12306.cn", "12306.cn"],
      "endpoints": {}
    }
  }
}
"""#
}
