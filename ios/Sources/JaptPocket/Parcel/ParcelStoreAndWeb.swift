import Foundation
import SwiftUI
import UIKit
import WebKit
import CoreImage
import CoreImage.CIFilterBuiltins

// MARK: - 取快递多平台独立 Keychain 凭据仓库（与校园会话完全隔离）

final class ParcelCredentialStore {
    static let shared = ParcelCredentialStore()

    private let service = "com.japt.pocket.ios.parcel"
    private let lock = NSLock()
    private var cache: [ParcelPlatform: ParcelCredential] = [:]

    private init() {
        for p in ParcelPlatform.allCases {
            let saved = KeychainStore.load(service: service, account: accountKey(p)) ?? DiskStore.readRaw(name: fallbackName(p))
            if let data = saved,
               let cred = try? JSONDecoder().decode(ParcelCredential.self, from: data),
               cred.isUsable {
                cache[p] = cred
            }
        }
    }

    private func accountKey(_ p: ParcelPlatform) -> String {
        "japt.parcel.cred.\(p.rawValue).v1"
    }

    private func fallbackName(_ p: ParcelPlatform) -> String {
        "parcel.cred.\(p.rawValue).secure.json"
    }

    private func persistData(_ data: Data, for p: ParcelPlatform) {
        if KeychainStore.save(data, service: service, account: accountKey(p)) {
            DiskStore.delete(name: fallbackName(p))
        } else {
            DiskStore.writeRaw(data, name: fallbackName(p))
        }
    }

    func credential(for p: ParcelPlatform) -> ParcelCredential? {
        lock.withLock { cache[p] }
    }

    func allCredentials() -> [ParcelPlatform: ParcelCredential] {
        lock.withLock { cache }
    }

    func save(_ cred: ParcelCredential) {
        lock.withLock { cache[cred.platform] = cred }
        if let data = try? JSONEncoder().encode(cred) {
            persistData(data, for: cred.platform)
        }
    }

    /// 静默刷新已保存的 token/extra（用于顺丰滑动 Cookie 刷新与 staticSeg 回写，不触发账号切换重置）。
    func silentlyUpdate(platform: ParcelPlatform, expectedToken: String? = nil, mutate: (inout ParcelCredential) -> Void) {
        var updated: ParcelCredential? = nil
        lock.withLock {
            guard var cur = cache[platform] else { return }
            if let exp = expectedToken, cur.token != exp { return }
            mutate(&cur)
            cache[platform] = cur
            updated = cur
        }
        if let c = updated, let data = try? JSONEncoder().encode(c) {
            persistData(data, for: platform)
        }
    }

    func remove(for p: ParcelPlatform) {
        lock.withLock { _ = cache.removeValue(forKey: p) }
        KeychainStore.delete(service: service, account: accountKey(p))
        DiskStore.delete(name: fallbackName(p))
    }
}

// MARK: - 拼多多隐藏 WKWebView 签名桥（序列化调用，对齐 PddAntiContent）

@MainActor
final class PddAntiContentBridge: NSObject, WKNavigationDelegate {
    static let shared = PddAntiContentBridge()

    private var webView: WKWebView?
    private var loaded = false
    private var loadContinuation: CheckedContinuation<Void, Never>?
    private var isBusy = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    private override init() { super.init() }

    private func acquire() async {
        if !isBusy { isBusy = true; return }
        await withCheckedContinuation { cont in waiters.append(cont) }
    }

    private func release() {
        if !waiters.isEmpty {
            let next = waiters.removeFirst()
            next.resume()
        } else {
            isBusy = false
        }
    }

    private func ensureLoaded() async {
        if loaded, webView != nil { return }
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .nonPersistent()
        let wv = WKWebView(frame: CGRect(x: 0, y: 0, width: 10, height: 10), configuration: cfg)
        wv.navigationDelegate = self
        self.webView = wv

        let shimJson = jsonQuote(ParcelWebAssets.pddShimJS)
        let fbezJson = jsonQuote(ParcelWebAssets.pddFbeZJS)
        let html = """
        <!DOCTYPE html><html><head><meta charset="utf-8"></head><body><script>
        var registry={};
        function req(key){
          if(registry[key]) return registry[key].exports;
          var mod=registry[key]={i:key,l:false,exports:{}};
          if(key==='8oxB'){ new Function('e','t',\(shimJson))(mod.exports,mod); }
          else { var make=new Function('return ('+\(fbezJson)+');'); make()(mod,mod.exports,req); }
          mod.l=true; return mod.exports;
        }
        window.__ac=null; window.__acErr=null;
        window.startAnti=function(serverTime){
          window.__ac=null; window.__acErr=null;
          try{
            var C=req('fbeZ');
            new C({serverTime:String(serverTime)}).messagePackSync()
              .then(function(v){window.__ac=String(v);},function(e){window.__acErr=String(e);});
          }catch(e){window.__acErr=String(e);}
        };
        </script></body></html>
        """
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            self.loadContinuation = cont
            wv.loadHTMLString(html, baseURL: URL(string: "https://mdkd.pinduoduo.com/weixin/package"))
        }
        loaded = true
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if let c = loadContinuation {
            loadContinuation = nil
            c.resume()
        }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        if let c = loadContinuation {
            loadContinuation = nil
            c.resume()
        }
    }

    private func fetchServerTimeMs() async -> String {
        let fallback = String(Int64(Date().timeIntervalSince1970 * 1000))
        guard let url = URL(string: "https://api.pinduoduo.com/api/server/_stm") else { return fallback }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.timeoutIntervalForRequest = 3
        cfg.timeoutIntervalForResource = 3
        let s = URLSession(configuration: cfg)
        guard let (data, _) = try? await s.data(from: url),
              let obj = JSONUtil.parse(data) as? [String: Any],
              let stm = JSONUtil.text(obj, ["server_time"]), !stm.isEmpty else {
            return fallback
        }
        return stm
    }

    func generate() async throws -> String {
        await acquire()
        defer { release() }
        await ensureLoaded()
        guard let wv = webView else {
            throw ParcelError(.other, "拼多多运行环境初始化失败")
        }
        let stm = await fetchServerTimeMs()
        _ = try? await wv.evaluateJavaScript("window.startAnti(\(jsonQuote(stm)))")

        let deadline = Date().addingTimeInterval(15)
        while Date() < deadline {
            if let res = try? await wv.evaluateJavaScript("(window.__ac||'')+'|'+(window.__acErr||'')") as? String {
                let parts = res.split(separator: "|", maxSplits: 1, omittingEmptySubsequences: false)
                let ac = parts.first.map(String.init) ?? ""
                let err = parts.count > 1 ? String(parts[1]) : ""
                if !err.isEmpty {
                    throw ParcelError(.other, "拼多多请求参数生成失败，请重试")
                }
                if ac.count > 50 { return ac }
            }
            try? await Task.sleep(nanoseconds: 150_000_000)
        }
        throw ParcelError(.other, "拼多多请求参数生成超时，请重试")
    }

    private func jsonQuote(_ s: String) -> String {
        if let d = try? JSONSerialization.data(withJSONObject: [s]),
           let arr = String(data: d, encoding: .utf8),
           arr.count >= 2 {
            return String(arr.dropFirst().dropLast())
        }
        return "\"\""
    }
}

// MARK: - CODE_128 条形码 & 二维码清晰渲染器（白底 + 10 模块静区）

struct ParcelCode128View: View {
    let content: String
    var height: CGFloat = 96

    var body: some View {
        Group {
            if let img = Self.renderCode128(content) {
                Image(uiImage: img)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity)
                    .frame(height: height)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
                    .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color.white))
            } else {
                Text("无法生成条形码")
                    .font(.caption).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, minHeight: height)
                    .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color.white))
            }
        }
    }

    private static func renderCode128(_ text: String) -> UIImage? {
        guard let data = text.data(using: .ascii) else { return nil }
        let filter = CIFilter.code128BarcodeGenerator()
        filter.message = data
        filter.quietSpace = 10
        filter.barcodeHeight = 80
        guard let output = filter.outputImage else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: 4, y: 4))
        let ctx = CIContext()
        guard let cg = ctx.createCGImage(scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

struct ParcelQrView: View {
    let content: String
    var size: CGFloat = 210

    var body: some View {
        Group {
            if let img = Self.renderQr(content) {
                Image(uiImage: img)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .frame(width: size, height: size)
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(Color.white))
            } else {
                ProgressView().frame(width: size, height: size)
            }
        }
    }

    private static func renderQr(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: 10, y: 10))
        let ctx = CIContext()
        guard let cg = ctx.createCGImage(scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

// MARK: - 京东 JCAP 滑块验证弹层（WKWebView + wx.miniProgram.postMessage 桥接）

struct JdCaptchaWebSheet: View {
    @Environment(\.dismiss) private var dismiss
    let captchaUrl: URL
    let onVerifyToken: (String) -> Void

    var body: some View {
        NavigationStack {
            JdCaptchaWebViewRepresentable(captchaUrl: captchaUrl) { vt in
                onVerifyToken(vt)
            }
            .navigationTitle("京东安全验证")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
            }
        }
    }
}

private struct JdCaptchaWebViewRepresentable: UIViewRepresentable {
    let captchaUrl: URL
    let onVerifyToken: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onVerifyToken: onVerifyToken) }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .nonPersistent()
        let ucc = WKUserContentController()
        ucc.add(context.coordinator, name: "iosJdCap")
        let shim = """
        (function(){try{
          window.__CAP_VT=null;
          window.wx={miniProgram:{
            postMessage:function(m){try{
              window.__CAP_MSG=m;
              if(m&&m.data&&m.data.data&&m.data.data.vt){window.__CAP_VT=m.data.data.vt;}
              window.webkit.messageHandlers.iosJdCap.postMessage(JSON.stringify(m&&m.data));
            }catch(e){}},
            navigateBack:function(){}
          },navigateBack:function(){}};
        }catch(e){}})();
        """
        ucc.addUserScript(WKUserScript(source: shim, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        ucc.addUserScript(WKUserScript(source: shim, injectionTime: .atDocumentEnd, forMainFrameOnly: false))
        cfg.userContentController = ucc
        let wv = WKWebView(frame: .zero, configuration: cfg)
        wv.navigationDelegate = context.coordinator
        wv.customUserAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.50 NetType/WIFI Language/zh_CN miniProgram/wx73247c7819d61796"
        wv.load(URLRequest(url: captchaUrl))
        return wv
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        let onVerifyToken: (String) -> Void
        private var delivered = false

        init(onVerifyToken: @escaping (String) -> Void) { self.onVerifyToken = onVerifyToken }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard !delivered, let raw = message.body as? String, raw.count <= 65536 else { return }
            guard let obj = JSONUtil.parse(raw) as? [String: Any] else { return }
            let d1 = obj["data"] as? [String: Any]
            let d2 = d1?["data"] as? [String: Any]
            let vt = JSONUtil.text(obj, ["vt"])
                ?? d1.flatMap { JSONUtil.text($0, ["vt"]) }
                ?? d2.flatMap { JSONUtil.text($0, ["vt"]) }
            if let token = vt, !token.isEmpty, token.count <= 8192 {
                delivered = true
                DispatchQueue.main.async { self.onVerifyToken(token) }
            }
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url, let host = url.host?.lowercased() else {
                decisionHandler(.cancel); return
            }
            let allowed = host == "wxapplogin.m.jd.com" || host.hasSuffix(".jd.com") || host.hasSuffix(".360buyimg.com") || host.hasSuffix(".jd.hk")
            decisionHandler(allowed ? .allow : .cancel)
        }
    }
}

// MARK: - 顺丰极验 v4 验证弹层（WKWebView + sf_geetest.html）

struct SfGeetestArgs: Hashable {
    var lotNumber: String
    var captchaOutput: String
    var passToken: String
    var genTime: String
}

struct SfGeetestWebSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onResult: (Result<SfGeetestArgs, Error>) -> Void

    var body: some View {
        NavigationStack {
            SfGeetestWebViewRepresentable(onResult: onResult)
                .navigationTitle("顺丰安全验证")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                }
        }
    }
}

private struct SfGeetestWebViewRepresentable: UIViewRepresentable {
    let onResult: (Result<SfGeetestArgs, Error>) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onResult: onResult) }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .nonPersistent()
        let ucc = WKUserContentController()
        ucc.add(context.coordinator, name: "iosCaptcha")
        cfg.userContentController = ucc
        let wv = WKWebView(frame: .zero, configuration: cfg)
        wv.navigationDelegate = context.coordinator
        wv.loadHTMLString(ParcelWebAssets.sfGeetestHTML, baseURL: URL(string: "https://mcs-mimp-web.sf-express.com/login"))
        return wv
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        let onResult: (Result<SfGeetestArgs, Error>) -> Void
        private var delivered = false

        init(onResult: @escaping (Result<SfGeetestArgs, Error>) -> Void) { self.onResult = onResult }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard !delivered, let raw = message.body as? String,
                  let obj = JSONUtil.parse(raw) as? [String: Any] else { return }
            if let err = JSONUtil.text(obj, ["error"]), !err.isEmpty {
                delivered = true
                DispatchQueue.main.async { self.onResult(.failure(ParcelError(.other, "极验加载异常：\(err)"))) }
                return
            }
            if let lot = JSONUtil.text(obj, ["lot_number"]),
               let out = JSONUtil.text(obj, ["captcha_output"]),
               let pass = JSONUtil.text(obj, ["pass_token"]),
               let gen = JSONUtil.text(obj, ["gen_time"]) {
                delivered = true
                let args = SfGeetestArgs(lotNumber: lot, captchaOutput: out, passToken: pass, genTime: gen)
                DispatchQueue.main.async { self.onResult(.success(args)) }
            }
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url else { decisionHandler(.allow); return }
            let scheme = (url.scheme ?? "").lowercased()
            if scheme == "about" || scheme == "data" { decisionHandler(.allow); return }
            let host = (url.host ?? "").lowercased()
            let ok = host == "mcs-mimp-web.sf-express.com" || host == "geetest.com" || host.hasSuffix(".geetest.com")
            decisionHandler(ok ? .allow : .cancel)
        }
    }
}

// MARK: - 淘宝风控/网页登录弹层（严格 URL 白名单 + WKHTTPCookieStore 捕获 cookie2 & unb）

struct TaobaoRiskWebSheet: View {
    @Environment(\.dismiss) private var dismiss
    let entryUrl: URL
    let presetCookies: String
    let onCapturedCookies: (String) -> Void

    var body: some View {
        NavigationStack {
            TaobaoRiskWebViewRepresentable(
                entryUrl: entryUrl,
                presetCookies: presetCookies,
                onCapturedCookies: onCapturedCookies
            )
            .navigationTitle("淘宝安全验证")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
            }
        }
    }
}

private struct TaobaoRiskWebViewRepresentable: UIViewRepresentable {
    let entryUrl: URL
    let presetCookies: String
    let onCapturedCookies: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCapturedCookies: onCapturedCookies) }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .nonPersistent()
        let wv = WKWebView(frame: .zero, configuration: cfg)
        wv.navigationDelegate = context.coordinator
        wv.customUserAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
        context.coordinator.startPolling(webView: wv)

        let pairs = ParcelCookieUtil.parseHeader(presetCookies)
        if pairs.isEmpty {
            wv.load(URLRequest(url: entryUrl))
        } else {
            let store = cfg.websiteDataStore.httpCookieStore
            let group = DispatchGroup()
            for (k, v) in pairs {
                if let cookie = HTTPCookie(properties: [
                    .domain: ".taobao.com",
                    .path: "/",
                    .name: k,
                    .value: v,
                    .secure: "TRUE",
                ]) {
                    group.enter()
                    store.setCookie(cookie) { group.leave() }
                }
            }
            group.notify(queue: .main) {
                wv.load(URLRequest(url: entryUrl))
            }
        }
        return wv
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        coordinator.stopPolling()
    }

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onCapturedCookies: (String) -> Void
        private var timer: Timer?
        private var delivered = false

        init(onCapturedCookies: @escaping (String) -> Void) { self.onCapturedCookies = onCapturedCookies }

        func startPolling(webView: WKWebView) {
            stopPolling()
            timer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self, weak webView] _ in
                guard let self, let wv = webView else { return }
                self.checkCookies(in: wv)
            }
        }

        func stopPolling() {
            timer?.invalidate()
            timer = nil
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            checkCookies(in: webView)
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url else { decisionHandler(.cancel); return }
            let scheme = (url.scheme ?? "").lowercased()
            if scheme == "about" { decisionHandler(.allow); return }
            guard let host = url.host else { decisionHandler(.cancel); return }
            let ok = TaobaoUrlPolicy.isMainHost(host) || TaobaoUrlPolicy.isAllowedResourceHost(host)
            decisionHandler(ok ? .allow : .cancel)
        }

        private func checkCookies(in webView: WKWebView) {
            guard !delivered else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.delivered else { return }
                let tbCookies = cookies.filter { c in
                    let d = c.domain.lowercased()
                    return d.contains("taobao.com") || d.contains("tmall.com") || d.contains("alibaba.com") || d.contains("cainiao.com")
                }
                var map: [String: String] = [:]
                for c in tbCookies {
                    if !c.value.isEmpty { map[c.name] = c.value }
                }
                if let c2 = map["cookie2"], !c2.isEmpty, let unb = map["unb"], !unb.isEmpty {
                    self.delivered = true
                    self.stopPolling()
                    let header = map.map { "\($0.key)=\($0.value)" }.joined(separator: "; ")
                    DispatchQueue.main.async { self.onCapturedCookies(header) }
                }
            }
        }
    }
}

// MARK: - 拼多多官方二次验证弹层（WKWebView + 捕获 PDDAccessToken）

struct PddVerifyWebSheet: View {
    @Environment(\.dismiss) private var dismiss
    let verifyUrl: URL
    let onCaptured: (String, [String: String]) -> Void
    let onManualComplete: () -> Void

    var body: some View {
        NavigationStack {
            PddVerifyWebViewRepresentable(verifyUrl: verifyUrl, onCaptured: onCaptured)
                .navigationTitle("拼多多安全验证")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                    ToolbarItem(placement: .topBarTrailing) { Button("已完成验证") { onManualComplete() } }
                }
        }
    }
}

private struct PddVerifyWebViewRepresentable: UIViewRepresentable {
    let verifyUrl: URL
    let onCaptured: (String, [String: String]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCaptured: onCaptured) }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .nonPersistent()
        let wv = WKWebView(frame: .zero, configuration: cfg)
        wv.navigationDelegate = context.coordinator
        wv.customUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        context.coordinator.startPolling(webView: wv)
        wv.load(URLRequest(url: verifyUrl))
        return wv
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        coordinator.stopPolling()
    }

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onCaptured: (String, [String: String]) -> Void
        private var timer: Timer?
        private var delivered = false

        init(onCaptured: @escaping (String, [String: String]) -> Void) { self.onCaptured = onCaptured }

        func startPolling(webView: WKWebView) {
            stopPolling()
            timer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self, weak webView] _ in
                guard let self, let wv = webView else { return }
                self.checkCookies(in: wv)
            }
        }

        func stopPolling() {
            timer?.invalidate()
            timer = nil
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            checkCookies(in: webView)
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url else { decisionHandler(.cancel); return }
            let host = (url.host ?? "").lowercased()
            let ok = host.hasSuffix("yangkeduo.com") || host.hasSuffix("pinduoduo.com") || host.hasSuffix("pddpic.com") || host.hasSuffix("t00img.com")
            decisionHandler(ok ? .allow : .cancel)
        }

        private func checkCookies(in webView: WKWebView) {
            guard !delivered else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.delivered else { return }
                var map: [String: String] = [:]
                for c in cookies {
                    let d = c.domain.lowercased()
                    if d.contains("yangkeduo.com") || d.contains("pinduoduo.com") {
                        map[c.name] = c.value
                    }
                }
                if let tk = map["PDDAccessToken"], !tk.isEmpty {
                    self.delivered = true
                    self.stopPolling()
                    var extra: [String: String] = [:]
                    if let uid = map["pdd_user_id"], !uid.isEmpty { extra["pdd_user_id"] = uid }
                    if let uin = map["pdd_user_uin"], !uin.isEmpty { extra["pdd_uin"] = uin }
                    DispatchQueue.main.async { self.onCaptured(tk, extra) }
                }
            }
        }
    }
}
