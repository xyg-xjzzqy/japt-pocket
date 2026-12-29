import Foundation
#if canImport(CoreLocation)
import CoreLocation
#endif

/// 经纬度坐标点（WGS-84 / GCJ-02）。
struct GeoPoint: Hashable, Codable {
    var latitude: Double
    var longitude: Double

    var isValid: Bool {
        latitude.isFinite && longitude.isFinite &&
        latitude >= -90.0 && latitude <= 90.0 &&
        longitude >= -180.0 && longitude <= 180.0 &&
        !(latitude == 0.0 && longitude == 0.0)
    }
}

/// 中国火星坐标系转换（完全对齐 Android 端 `ChinaCoordinates.kt`）。
enum ChinaCoordinates {
    /// 吉安职业技术学院校园中心（闪开充电默认 WGS-84 坐标）。
    static let chargingCampusWgs84 = GeoPoint(latitude: 27.0974747, longitude: 114.9190854)
    /// 吉安校园附近（公交查询默认 WGS-84 坐标）。
    static let busCampusWgs84 = GeoPoint(latitude: 27.115986, longitude: 114.979466)

    private static let axis = 6_378_245.0
    private static let ee = 0.00669342162296594323

    static func isOutsideChina(lat: Double, lng: Double) -> Bool {
        lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271
    }

    static func wgs84ToGcj02(_ p: GeoPoint) -> GeoPoint {
        if isOutsideChina(lat: p.latitude, lng: p.longitude) { return p }
        let d = delta(lat: p.latitude, lng: p.longitude)
        return GeoPoint(latitude: p.latitude + d.0, longitude: p.longitude + d.1)
    }

    static func gcj02ToWgs84(_ p: GeoPoint) -> GeoPoint {
        if isOutsideChina(lat: p.latitude, lng: p.longitude) { return p }
        let d = delta(lat: p.latitude, lng: p.longitude)
        return GeoPoint(latitude: p.latitude - d.0, longitude: p.longitude - d.1)
    }

    private static func transformLat(_ x: Double, _ y: Double) -> Double {
        var r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        r += (20.0 * sin(6.0 * x * .pi) + 20.0 * sin(2.0 * x * .pi)) * 2.0 / 3.0
        r += (20.0 * sin(y * .pi) + 40.0 * sin(y / 3.0 * .pi)) * 2.0 / 3.0
        r += (160.0 * sin(y / 12.0 * .pi) + 320.0 * sin(y * .pi / 30.0)) * 2.0 / 3.0
        return r
    }

    private static func transformLng(_ x: Double, _ y: Double) -> Double {
        var r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        r += (20.0 * sin(6.0 * x * .pi) + 20.0 * sin(2.0 * x * .pi)) * 2.0 / 3.0
        r += (20.0 * sin(x * .pi) + 40.0 * sin(x / 3.0 * .pi)) * 2.0 / 3.0
        r += (150.0 * sin(x / 12.0 * .pi) + 300.0 * sin(x / 30.0 * .pi)) * 2.0 / 3.0
        return r
    }

    private static func delta(lat: Double, lng: Double) -> (Double, Double) {
        let dLat = transformLat(lng - 105.0, lat - 35.0)
        let dLng = transformLng(lng - 105.0, lat - 35.0)
        let radLat = lat / 180.0 * .pi
        let s = sin(radLat)
        let magic = 1.0 - ee * s * s
        let sqrtMagic = sqrt(magic)
        let mgLat = dLat * 180.0 / (axis * (1.0 - ee) / (magic * sqrtMagic) * .pi)
        let mgLng = dLng * 180.0 / (axis / sqrtMagic * cos(radLat) * .pi)
        return (mgLat, mgLng)
    }
}

#if canImport(CoreLocation)
/// 按需单次定位服务（仅在用户主动点击定位时触发，绝不持久化坐标；拒绝权限时平滑回退校区默认坐标）。
@MainActor
final class CampusLocationService: NSObject, CLLocationManagerDelegate {
    static let shared = CampusLocationService()

    enum LocationResult {
        case located(GeoPoint)
        case denied(String)
        case unavailable(String)
    }

    private let manager = CLLocationManager()
    private var continuation: CheckedContinuation<LocationResult, Never>?
    private var timeoutTask: Task<Void, Never>?

    private override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    /// 请求一次当前 WGS-84 定位（缓存 <= 120s 直接返回，否则最多等待 6 秒）。
    func requestSingleFix(timeoutSeconds: Double = 6.0) async -> LocationResult {
        // 如果已有进行中的请求，先结束旧的避免悬挂
        finish(.unavailable("定位请求已被新的请求替代"))

        if let last = manager.location,
           abs(last.timestamp.timeIntervalSinceNow) <= 120,
           last.horizontalAccuracy > 0, last.horizontalAccuracy <= 1500 {
            let p = GeoPoint(latitude: last.coordinate.latitude, longitude: last.coordinate.longitude)
            if p.isValid { return .located(p) }
        }

        let status = manager.authorizationStatus
        switch status {
        case .denied, .restricted:
            return .denied("未授予位置权限，已回退吉安校区附近坐标。可前往系统设置开启定位。")
        case .authorizedWhenInUse, .authorizedAlways:
            return await waitForFix(timeoutSeconds: timeoutSeconds)
        case .notDetermined:
            return await withCheckedContinuation { cont in
                self.continuation = cont
                self.startTimeout(seconds: max(timeoutSeconds, 12.0))
                self.manager.requestWhenInUseAuthorization()
            }
        @unknown default:
            return .unavailable("系统定位服务不可用，已回退校园默认坐标")
        }
    }

    private func waitForFix(timeoutSeconds: Double) async -> LocationResult {
        await withCheckedContinuation { cont in
            self.continuation = cont
            self.startTimeout(seconds: timeoutSeconds)
            self.manager.requestLocation()
        }
    }

    private func startTimeout(seconds: Double) {
        timeoutTask?.cancel()
        timeoutTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard !Task.isCancelled else { return }
            self?.finish(.unavailable("定位超时，已回退默认坐标"))
        }
    }

    private func finish(_ result: LocationResult) {
        timeoutTask?.cancel()
        timeoutTask = nil
        if let cont = continuation {
            continuation = nil
            cont.resume(returning: result)
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in
            guard self.continuation != nil else { return }
            switch status {
            case .authorizedWhenInUse, .authorizedAlways:
                self.startTimeout(seconds: 6.0)
                self.manager.requestLocation()
            case .denied, .restricted:
                self.finish(.denied("未授予位置权限，已回退默认坐标"))
            default:
                break
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let loc = locations.last else { return }
        let pt = GeoPoint(latitude: loc.coordinate.latitude, longitude: loc.coordinate.longitude)
        Task { @MainActor in
            if pt.isValid {
                self.finish(.located(pt))
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in
            self.finish(.unavailable("定位获取失败，已回退默认坐标"))
        }
    }
}
#endif
