import Foundation

extension String {
    /// 去除首尾空白与换行。
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
