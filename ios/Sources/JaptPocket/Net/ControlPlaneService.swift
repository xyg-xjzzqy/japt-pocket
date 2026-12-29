import Foundation

struct ControlPlaneRawHTTPResponse: Sendable {
    let statusCode: Int
    let data: Data?
    let etag: String?
}

/// 禁止自动跟随重定向的静态镜像 URLSession 委托，防止 302 跳转到非白名单主机。
private final class NoRedirectSessionDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

/// iOS 双通道远程控制面同步服务：
/// - Channel 1：复用 [ChatHTTP] 固定证书 HTTPS 拉取 `GET /api/v1/config/control-plane`（带 `If-None-Match` / 304）；
/// - Channel 2：主控不可达或证书失效时，自动按序尝试 `channels.mirrorUrls` 静态 HTTPS 镜像源；
/// - Channel 3：全网不可用时保留上次成功落盘快照或随包内置基线。
actor ControlPlaneService {
    static let shared = ControlPlaneService()

    private static let cacheKey = "japt.control_plane.manifest_v1"
    private static let etagKey = "japt.control_plane.etag_v1"
    private static let maxManifestBytes = 262_144

    private let runtime: ControlPlaneRuntime
    private var lastEtag: String?
    private var lastFetchedAt: TimeInterval = 0
    private var cacheRestored = false

    private let mirrorDelegate = NoRedirectSessionDelegate()
    private lazy var mirrorSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 8
        cfg.timeoutIntervalForResource = 12
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        cfg.urlCache = nil
        cfg.waitsForConnectivity = false
        return URLSession(configuration: cfg, delegate: mirrorDelegate, delegateQueue: nil)
    }()

    init(runtime: ControlPlaneRuntime = .shared) {
        self.runtime = runtime
    }

    func restoreCachedManifest() -> ControlPlaneManifest {
        if !cacheRestored {
            cacheRestored = true
            if let saved = UserDefaults.standard.data(forKey: Self.cacheKey) {
                _ = runtime.applyJSON(saved)
            }
            lastEtag = UserDefaults.standard.string(forKey: Self.etagKey)
        }
        return runtime.manifest
    }

    func refresh(force: Bool = false) async -> ControlPlaneManifest {
        _ = restoreCachedManifest()
        let now = Date().timeIntervalSince1970
        let ttl = TimeInterval(max(30, min(runtime.manifest.ttlSeconds, 86_400)))
        if !force && lastFetchedAt > 0 && (now - lastFetchedAt) < ttl {
            return runtime.manifest
        }

        let etagHeader: String? = {
            if let existing = lastEtag, !existing.isEmpty { return existing }
            let rev = runtime.manifest.revision
            return rev.isEmpty ? nil : "\"\(rev)\""
        }()

        // Channel 1: 自建主控（固定证书 HTTPS + ETag / 304）
        if let primaryResp = await fetchPrimary(ifNoneMatch: etagHeader),
           applyResponse(primaryResp) {
            lastFetchedAt = Date().timeIntervalSince1970
            return runtime.manifest
        }

        // Channel 2: 静态兜底镜像（GitHub Raw / CDN 标准 CA HTTPS）
        let mirrors = buildMirrorCandidates()
        for urlString in mirrors {
            guard ControlPlaneEvaluator.isValidHttpsUrl(urlString) else { continue }
            if let mirrorResp = await fetchMirror(urlString: urlString, ifNoneMatch: etagHeader),
               applyResponse(mirrorResp) {
                lastFetchedAt = Date().timeIntervalSince1970
                return runtime.manifest
            }
        }

        // Channel 3: 保留本地上次成功快照 / 随包基线
        return runtime.manifest
    }

    private func buildMirrorCandidates() -> [String] {
        var out: [String] = []
        var seen = Set<String>()
        for u in runtime.manifest.channels.mirrorUrls + runtime.baseline.channels.mirrorUrls {
            if !seen.contains(u) {
                seen.insert(u)
                out.append(u)
            }
        }
        return out
    }

    private func fetchPrimary(ifNoneMatch: String?) async -> ControlPlaneRawHTTPResponse? {
        try? await ChatAPI.shared.fetchControlPlaneRaw(ifNoneMatch: ifNoneMatch)
    }

    private func fetchMirror(urlString: String, ifNoneMatch: String?) async -> ControlPlaneRawHTTPResponse? {
        guard let url = URL(string: urlString) else { return nil }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let etag = ifNoneMatch, !etag.isEmpty {
            req.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }
        guard let (data, resp) = try? await mirrorSession.data(for: req),
              let http = resp as? HTTPURLResponse else {
            return nil
        }
        let etag = http.value(forHTTPHeaderField: "ETag")
        if http.statusCode == 304 {
            return ControlPlaneRawHTTPResponse(statusCode: 304, data: nil, etag: etag)
        }
        guard http.statusCode == 200, !data.isEmpty, data.count <= Self.maxManifestBytes else {
            return nil
        }
        return ControlPlaneRawHTTPResponse(statusCode: 200, data: data, etag: etag)
    }

    private func applyResponse(_ response: ControlPlaneRawHTTPResponse) -> Bool {
        if response.statusCode == 304 {
            if let etag = response.etag, !etag.isEmpty {
                lastEtag = etag
                UserDefaults.standard.set(etag, forKey: Self.etagKey)
            }
            return true
        }
        guard response.statusCode == 200,
              let data = response.data,
              !data.isEmpty,
              data.count <= Self.maxManifestBytes,
              let decoded = runtime.applyJSON(data) else {
            return false
        }
        let normalizedEtag: String? = {
            if let e = response.etag, !e.isEmpty { return e }
            return decoded.revision.isEmpty ? nil : "\"\(decoded.revision)\""
        }()
        lastEtag = normalizedEtag
        UserDefaults.standard.set(data, forKey: Self.cacheKey)
        if let e = normalizedEtag {
            UserDefaults.standard.set(e, forKey: Self.etagKey)
        }
        return true
    }
}
