import Foundation

// MARK: - 办事大厅 / 节假日离校 / 学生请假审批 / 志愿服务（对齐 Android data/hall, data/leave, data/volunteer）

struct HallCategory: Hashable, Identifiable {
    var id: String
    var name: String
}

struct HallAppItem: Hashable, Identifiable {
    var id: String
    var name: String
    var categoryId: String = ""
    var summary: String = ""
    var url: String = ""
    var processId: String = ""
}

struct HolidayBatch: Hashable, Identifiable {
    var id: String // pkid
    var title: String
    var term: String = ""
    var status: String = ""
    var registerRange: String = ""
    var holidayRange: String = ""
    var djId: String = ""
    var studentId: String = ""

    var canApply: Bool { ["新", "审核不通过", ""].contains(status.trimmed) }
    var canConfirmBack: Bool { status.trimmed == "待返校" && !djId.trimmed.isEmpty }
}

struct AffairItem: Hashable, Identifiable {
    var id: String
    var title: String
    var status: String
    var processId: String = ""
    var docUnid: String = ""
    var orunId: String = ""
    var time: String = ""
    var currentNode: String = ""
    var applicant: String = ""
}

struct AffairFlowStep: Hashable, Identifiable {
    var id: String
    var nodeName: String
    var operatorName: String = ""
    var result: String = ""
    var time: String = ""
    var remark: String = ""
}

struct VolunteerActivity: Hashable, Identifiable {
    var id: String
    var title: String
    var project: String = ""
    var level: String = ""
    var status: String = ""
    var time: String = ""
    var registerWindow: String = ""
    var serviceWindow: String = ""
    var location: String = ""
    var audience: String = "全校"
    var content: String = ""
}

struct VolunteerRecord: Hashable, Identifiable {
    var id: String
    var title: String
    var project: String = ""
    var level: String = ""
    var serviceWindow: String = ""
    var hours: String = ""
    var source: String = ""
}

struct VolunteerTermSummary: Hashable, Identifiable {
    var id: String { termName }
    var termName: String
    var earnedHours: String = "0"
    var requiredHours: String = "0"
    var status: String = "未达标"
}

struct VolunteerReportCard {
    var standardLevel: String = ""
    var creditEarned: String = ""
    var serviceTotalHours: String = "0"
    var awardTotalHours: String = "0"
    var terms: [VolunteerTermSummary] = []
    var records: [VolunteerRecord] = []
}

struct VolunteerSignupField: Hashable, Identifiable {
    var id: String // pkid
    var label: String
    var fieldType: String = "1"
    var required: Bool = false
    var value: String = ""
}

struct VolunteerApplyStep: Hashable, Identifiable {
    var id: String { "\(stepName)|\(time)" }
    var stepName: String
    var time: String
}

// MARK: - 办事大厅与节假日离校服务

enum ServiceHallService {
    static let flowLabelType = "065e5fb4d45b4fe295beb5ac5fbd4f4b"
    static let systemLabelType = "38d93be399394d628b0939a130695906"
    static let holidayFallbackProcessId = "f399348f-6977-4460-983a-34521d740662"
    static let leaveDefaultProcessId = "ed69ab8c76a6f044ab8b91691fccb9353f07"

    static func fetchCategories() async throws -> [HallCategory] {
        let env = try await PortalClient.shared.get("api/upp/appStore/v2/queryClassifyList", params: [("labelType", flowLabelType)])
        let rows = extractArray(env.data)
        return rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["classifyId", "id", "code"]), !id.isEmpty,
                  let name = JSONUtil.text(r, ["classifyName", "name", "title"]), !name.isEmpty else { return nil }
            return HallCategory(id: id, name: name)
        }
    }

    static func fetchApps(labelType: String = flowLabelType) async throws -> [HallAppItem] {
        let params: [(String, String)] = [
            ("pageNum", "1"), ("pageSize", "120"), ("labelType", labelType), ("classifyId", ""), ("searchKey", ""),
        ]
        var rows: [[String: Any]] = []
        for path in ["api/upp/appStore/v2/queryApp", "api/upp/appStore/queryApp"] {
            if let env = try? await PortalClient.shared.get(path, params: params), env.success {
                rows = extractArray(env.data)
                if !rows.isEmpty { break }
            }
        }
        return rows.compactMap { r in
            guard let name = JSONUtil.text(r, ["appName", "serviceName", "name", "title"]), !name.isEmpty else { return nil }
            let id = JSONUtil.text(r, ["appId", "id"]) ?? name
            let url = JSONUtil.text(r, ["mobileUrl", "appUrl", "url", "pcUrl"]) ?? ""
            let pid = JSONUtil.text(r, ["processId", "wfProcessId", "flowId", "lcid"])
                ?? extractProcessId(from: url)
                ?? ""
            return HallAppItem(
                id: id,
                name: name,
                categoryId: JSONUtil.text(r, ["classifyId", "categoryId"]) ?? "",
                summary: JSONUtil.text(r, ["appDesc", "summary", "remark", "deptName"]) ?? "",
                url: url,
                processId: pid
            )
        }
    }

    static func fetchHolidayProcessId() async -> String {
        if let env = try? await SwzxAppClient.shared.get(contextPath: "ydxg", relPath: "api/zhxg-xtgl/openapi/getCsszByCsbz", params: [("csbz", "RCGL_JJRLFX_LCID")]),
           env.success, let d = env.data as? [String: Any], let csz = JSONUtil.stringValue(d["csz"]), !csz.isEmpty {
            return csz
        }
        return holidayFallbackProcessId
    }

    static func fetchHolidayBatches() async throws -> [HolidayBatch] {
        let uid = (try? await SwzxAppClient.shared.currentUserId("ydxg")) ?? ""
        let params: [(String, String)] = uid.isEmpty ? [] : [("loginUserId", uid)]
        let env = try await SwzxAppClient.shared.get(contextPath: "ydxg", relPath: "api/sm-daily-mgr/jjrfbxx/selectFbxxList", params: params)
        guard env.success else { throw AppError.business(env.message.isEmpty ? "加载节假日离校批次失败" : env.message) }
        return extractArray(env.data).compactMap { r in
            guard let pkid = JSONUtil.text(r, ["PKID", "pkid", "id"]), !pkid.isEmpty else { return nil }
            let title = JSONUtil.text(r, ["FBBT", "fbbt", "title"]) ?? "节假日离校登记"
            let regRange = JSONUtil.text(r, ["DJRQ", "djrq"])
                ?? [JSONUtil.text(r, ["DJKSSJ", "djkssj"]), JSONUtil.text(r, ["DJJSSJ", "djjssj"])].compactMap { $0 }.joined(separator: " ~ ")
            let holRange = JSONUtil.text(r, ["JJRRQ", "JIRRQ", "jjrrq"])
                ?? [JSONUtil.text(r, ["JJRKSSJ", "jjrkssj"]), JSONUtil.text(r, ["JJRJSSJ", "jjrjssj"])].compactMap { $0 }.joined(separator: " ~ ")
            return HolidayBatch(
                id: pkid,
                title: title,
                term: [JSONUtil.text(r, ["ND", "nd"]), JSONUtil.text(r, ["XN", "xn"])].compactMap { $0 }.joined(separator: " "),
                status: JSONUtil.text(r, ["ZT", "zt"]) ?? "",
                registerRange: regRange,
                holidayRange: holRange,
                djId: JSONUtil.text(r, ["DJID", "djid"]) ?? "",
                studentId: JSONUtil.text(r, ["XSID", "xsid"]) ?? uid
            )
        }
    }

    static func confirmHolidayReturn(batch: HolidayBatch) async throws {
        let body = try JSONSerialization.data(withJSONObject: [
            "djid": batch.djId, "xsid": batch.studentId, "pkid": batch.id, "fxzt": "1",
        ])
        let jsonStr = String(data: body, encoding: .utf8) ?? "{}"
        let env = try await SwzxAppClient.shared.postJson(contextPath: "ydxg", relPath: "api/sm-daily-mgr/jjrdjxx/confirmBackByYD", bodyJson: jsonStr)
        guard env.success else { throw AppError.business(env.message.isEmpty ? "确认返校失败" : env.message) }
    }

    static func extractProcessId(from url: String) -> String? {
        LibParser.firstMatch(url, "(?:processId|lcid|flowId)=([A-Za-z0-9_-]{8,80})")
            ?? LibParser.firstMatch(url, "/process/apply/([A-Za-z0-9_-]{8,80})")
    }

    static func extractArray(_ data: Any?) -> [[String: Any]] {
        if let arr = data as? [[String: Any]] { return arr }
        if let dict = data as? [String: Any] {
            for k in ["records", "list", "rows", "data", "items"] {
                if let arr = dict[k] as? [[String: Any]] { return arr }
            }
            if let nested = dict["data"] as? [String: Any] {
                for k in ["records", "list", "rows", "items"] {
                    if let arr = nested[k] as? [[String: Any]] { return arr }
                }
            }
        }
        return []
    }
}

// MARK: - 审批中心（我的申请 / 待我办理 / 已办结 / 审批流记录）

enum PortalAffairService {
    enum Tab: String, CaseIterable {
        case apply = "我的申请"
        case todo = "待我办理"
        case done = "已办结"
    }

    static func fetchItems(tab: Tab) async throws -> [AffairItem] {
        let paths: [String]
        let groupType: String
        switch tab {
        case .apply:
            paths = ["api/uppcard/affairCenter/queryApplyItems", "api/uppcard/affairCenter/queryDoingItems", "api/uppflow/process/queryFlowItems"]
            groupType = "applyTime"
        case .todo:
            paths = ["api/uppcard/affairCenter/queryTodoItems", "api/uppcard/affairCenter/queryReadItems"]
            groupType = "arriveTime"
        case .done:
            paths = ["api/uppcard/affairCenter/queryDoneItems", "api/uppcard/affairCenter/queryReadedItems"]
            groupType = "endTime"
        }

        var params: [(String, String)] = [
            ("groupType", groupType), ("emergency", ""), ("isRead", ""), ("isUrge", ""),
            ("applyStartime", ""), ("applyEndtime", ""), ("arriveStartime", ""), ("arriveEndtime", ""),
            ("foldList", ""), ("pageSize", "30"), ("pageNum", "1"),
        ]
        if tab != .todo { params.append(("isDone", "")) }

        var lastErr: Error?
        for path in paths {
            do {
                let env = try await PortalClient.shared.get(path, params: params)
                if env.success {
                    return parseAffairs(ServiceHallService.extractArray(env.data))
                }
            } catch let e as AppError where e.isReLogin {
                throw e
            } catch {
                lastErr = error
            }
        }
        if let e = lastErr { throw e }
        return []
    }

    static func fetchFlowHistory(item: AffairItem) async throws -> [AffairFlowStep] {
        var params: [(String, String)] = []
        if !item.orunId.isEmpty { params.append(("orunId", item.orunId)) }
        if !item.docUnid.isEmpty { params.append(("docUnid", item.docUnid)) }
        if !item.processId.isEmpty { params.append(("processId", item.processId)) }
        for path in ["api/uppcard/affairCenter/queryFlowRecord", "api/uppflow/process/queryFlowRecord"] {
            if let env = try? await PortalClient.shared.get(path, params: params), env.success {
                let rows = ServiceHallService.extractArray(env.data)
                if !rows.isEmpty {
                    return rows.enumerated().map { idx, r in
                        AffairFlowStep(
                            id: "\(idx)|\(JSONUtil.text(r, ["nodeName", "stepName", "taskName"]) ?? "")",
                            nodeName: JSONUtil.text(r, ["nodeName", "stepName", "taskName", "activityName"]) ?? "审批节点",
                            operatorName: JSONUtil.text(r, ["operatorName", "userName", "handlerName", "assigneeName", "approver", "dealUserName"]) ?? "",
                            result: JSONUtil.text(r, ["actionName", "dealResult", "result", "statusName"]) ?? "",
                            time: JSONUtil.text(r, ["dealTime", "endTime", "finishTime", "createTime", "operateTime"]) ?? "",
                            remark: JSONUtil.text(r, ["remark", "opinion", "comment", "approveOpinion", "dealOpinion"]) ?? ""
                        )
                    }
                }
            }
        }
        return []
    }

    private static func parseAffairs(_ rows: [[String: Any]]) -> [AffairItem] {
        rows.enumerated().compactMap { idx, r in
            let title = JSONUtil.text(r, ["title", "itemTitle", "processName", "subject", "flowName"]) ?? ""
            guard !title.isEmpty else { return nil }
            let rawStatus = (JSONUtil.text(r, ["statusName", "status", "state"]) ?? "").lowercased()
            let status: String
            switch rawStatus {
            case "1", "running", "doing", "in_progress": status = "审批中"
            case "2", "done", "finished", "completed", "end": status = "已办结"
            case "3", "rejected", "back", "returned": status = "已退回"
            case "4", "cancelled", "withdrawn", "revoke": status = "已撤回"
            case "0", "todo", "pending": status = "待办理"
            default: status = rawStatus.isEmpty ? "审批中" : (JSONUtil.text(r, ["statusName", "status"]) ?? "审批中")
            }
            let docUnid = JSONUtil.text(r, ["docUnid", "docunid", "businessKey", "id"]) ?? ""
            let orunId = JSONUtil.text(r, ["orunId", "runId", "instanceId"]) ?? ""
            return AffairItem(
                id: docUnid.isEmpty ? "\(idx)|\(title)" : docUnid,
                title: title,
                status: status,
                processId: JSONUtil.text(r, ["processId", "lcid", "flowId"]) ?? "",
                docUnid: docUnid,
                orunId: orunId,
                time: JSONUtil.text(r, ["applyTime", "createTime", "arriveTime", "endTime"]) ?? "",
                currentNode: JSONUtil.text(r, ["currentNodeName", "nodeName", "taskName"]) ?? "",
                applicant: JSONUtil.text(r, ["applicant", "applyUserName", "senderName"]) ?? ""
            )
        }
    }
}

// MARK: - 志愿服务客户端（SwzxAppClient ctx="zyfwgl"）

enum VolunteerService {
    private static let ctx = "zyfwgl"

    static func fetchActivities(keyword: String = "", onlyAvailable: Bool = false) async throws -> [VolunteerActivity] {
        let payload: [String: Any] = [
            "hdjb": [], "hdxm": [], "hdzt": [],
            "qt": onlyAvailable ? "1" : "",
            "hdmc": keyword.trimmed,
            "pageNum": 1, "pageSize": 30,
        ]
        let body = String(data: try JSONSerialization.data(withJSONObject: payload), encoding: .utf8) ?? "{}"
        let env = try await SwzxAppClient.shared.postJson(contextPath: ctx, relPath: "api/yl-volunteer/mobileHome/getMobileHomeDataByParams", bodyJson: body)
        guard env.success else { throw AppError.business(env.message.isEmpty ? "加载志愿活动失败" : env.message) }
        return parseActivities(ServiceHallService.extractArray(env.data))
    }

    static func fetchMyApproved(keyword: String = "") async throws -> [VolunteerActivity] {
        let env = try await SwzxAppClient.shared.get(
            contextPath: ctx,
            relPath: "api/yl-volunteer/mineActivity/queryApprovedActivityList",
            params: [("searchParams", keyword.trimmed), ("pageNum", "1"), ("pageSize", "30")]
        )
        guard env.success else { throw AppError.business(env.message.isEmpty ? "加载已通过活动失败" : env.message) }
        return parseActivities(ServiceHallService.extractArray(env.data))
    }

    static func fetchReportCard() async throws -> VolunteerReportCard {
        let env = try await SwzxAppClient.shared.get(contextPath: ctx, relPath: "api/yl-volunteer/mineDurationSummary/getReportCard")
        guard env.success else { throw AppError.business(env.message.isEmpty ? "加载志愿时长汇总失败" : env.message) }
        let d = env.data as? [String: Any] ?? [:]
        let base = d["baseDataSource"] as? [String: Any] ?? d
        let termsArr = d["durationDataSource"] as? [[String: Any]] ?? []
        let terms = termsArr.compactMap { r -> VolunteerTermSummary? in
            guard let name = JSONUtil.text(r, ["xnxq", "XNXQ"]), !name.isEmpty else { return nil }
            return VolunteerTermSummary(
                termName: name,
                earnedHours: JSONUtil.text(r, ["zsc", "ZSC"]) ?? "0",
                requiredHours: JSONUtil.text(r, ["dbsc", "DBSC"]) ?? "0",
                status: JSONUtil.text(r, ["dbzt", "DBZT"]) ?? "未达标"
            )
        }
        let srvRows = (d["serviceDataSource"] as? [[String: Any]] ?? []) + (d["awardDataSource"] as? [[String: Any]] ?? [])
        return VolunteerReportCard(
            standardLevel: JSONUtil.text(base, ["dbdjmc", "DBDJMC"]) ?? "",
            creditEarned: JSONUtil.text(base, ["zxf", "ZXF"]) ?? "0",
            serviceTotalHours: JSONUtil.text(base, ["fwsc", "FWSC"]) ?? "0",
            awardTotalHours: JSONUtil.text(base, ["jlsc", "JLSC"]) ?? "0",
            terms: terms,
            records: parseRecords(srvRows)
        )
    }

    static func checkSignupStatus(hdid: String) async throws -> (canRegister: Bool, hasRegistered: Bool) {
        let env = try await SwzxAppClient.shared.get(contextPath: ctx, relPath: "api/yl-volunteer/mobileHome/checkRegisterStatus", params: [("hdid", hdid)])
        let d = env.data as? [String: Any] ?? [:]
        func flag(_ key: String) -> Bool {
            let s = (JSONUtil.stringValue(d[key]) ?? "").lowercased()
            return s == "true" || s == "1"
        }
        return (flag("sfkbm"), flag("sfybm"))
    }

    static func loadSignupFields(hdid: String) async throws -> [VolunteerSignupField] {
        var prefill: [String: String] = [:]
        if let pEnv = try? await SwzxAppClient.shared.get(contextPath: ctx, relPath: "api/yl-volunteer/mobileHome/queryPersonalInfo"),
           pEnv.success, let p = pEnv.data as? [String: Any] {
            prefill["姓名"] = JSONUtil.text(p, ["xm", "XM"]) ?? ""
            prefill["学号"] = JSONUtil.text(p, ["yhbh", "YHBH"]) ?? ""
            prefill["联系方式"] = JSONUtil.text(p, ["lxfs", "LXFS"]) ?? ""
            prefill["校区"] = JSONUtil.text(p, ["xqmc", "XQMC"]) ?? "校本部"
            prefill["院系"] = JSONUtil.text(p, ["bmmc", "BMMC"]) ?? ""
            prefill["年级"] = JSONUtil.text(p, ["nj", "NJ"]) ?? ""
            prefill["班级"] = JSONUtil.text(p, ["bjmc", "BJMC"]) ?? ""
        }
        let env = try await SwzxAppClient.shared.get(contextPath: ctx, relPath: "api/yl-volunteer/mobileHome/getMobileDetailsItemData", params: [("hdid", hdid)])
        guard env.success else { throw AppError.business(env.message.isEmpty ? "加载报名表单失败" : env.message) }
        return ServiceHallService.extractArray(env.data).compactMap { r in
            guard let pkid = JSONUtil.text(r, ["pkid", "PKID"]), !pkid.isEmpty,
                  let label = JSONUtil.text(r, ["bmsx", "BMSX"]), !label.isEmpty else { return nil }
            let autoVal = prefill.first(where: { label.contains($0.key) })?.value ?? ""
            return VolunteerSignupField(
                id: pkid,
                label: label,
                fieldType: JSONUtil.text(r, ["sxlx", "SXLX"]) ?? "1",
                required: JSONUtil.text(r, ["sfbt", "SFBT"]) == "1",
                value: autoVal
            )
        }
    }

    static func submitSignup(hdid: String, fields: [VolunteerSignupField]) async throws {
        let list = fields.map { ["bmsxid": $0.id, "txnr": $0.value.trimmed] }
        let body = String(data: try JSONSerialization.data(withJSONObject: ["hdid": hdid, "txnrList": list]), encoding: .utf8) ?? "{}"
        let env = try await SwzxAppClient.shared.postJson(contextPath: ctx, relPath: "api/yl-volunteer/mobileHome/activitySignUp", bodyJson: body)
        guard env.success else { throw AppError.business(env.message.isEmpty ? "活动报名提交失败" : env.message) }
    }

    static func queryApplyRecord(hdid: String) async throws -> (answers: [(String, String)], steps: [VolunteerApplyStep]) {
        let env = try await SwzxAppClient.shared.get(contextPath: ctx, relPath: "api/yl-volunteer/mobileHome/queryApplyRecord", params: [("hdid", hdid)])
        let d = env.data as? [String: Any] ?? [:]
        let ans = (d["bmsxxx"] as? [[String: Any]] ?? []).compactMap { r -> (String, String)? in
            guard let k = JSONUtil.text(r, ["bmsx", "BMSX"]) else { return nil }
            return (k, JSONUtil.text(r, ["txnr", "TXNR"]) ?? "")
        }
        let steps = (d["shjdxx"] as? [[String: Any]] ?? []).compactMap { r -> VolunteerApplyStep? in
            guard let name = JSONUtil.text(r, ["hjmc", "HJMC"]) else { return nil }
            return VolunteerApplyStep(stepName: name, time: JSONUtil.text(r, ["jbsj", "JBSJ"]) ?? "")
        }
        return (ans, steps)
    }

    private static func parseActivities(_ rows: [[String: Any]]) -> [VolunteerActivity] {
        rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["HDID", "hdid", "id"]), !id.isEmpty,
                  let title = JSONUtil.text(r, ["HDMC", "hdmc", "title"]), !title.isEmpty else { return nil }
            return VolunteerActivity(
                id: id,
                title: title,
                project: JSONUtil.text(r, ["HDXMMC", "hdxmmc"]) ?? "",
                level: JSONUtil.text(r, ["HDJBMC", "hdjbmc"]) ?? "",
                status: JSONUtil.text(r, ["HDZT", "hdzt"]) ?? "",
                time: JSONUtil.text(r, ["HDSJ", "hdsj"]) ?? "",
                registerWindow: JSONUtil.text(r, ["BMSD", "bmsd"]) ?? "",
                serviceWindow: JSONUtil.text(r, ["FWSD", "fwsd"]) ?? "",
                location: JSONUtil.text(r, ["HDDD", "hddd"]) ?? "",
                audience: JSONUtil.text(r, ["MXBMMC", "MXBJMC", "mxbmmc"]) ?? "全校",
                content: JSONUtil.text(r, ["FWNR", "fwnr"]) ?? ""
            )
        }
    }

    private static func parseRecords(_ rows: [[String: Any]]) -> [VolunteerRecord] {
        rows.enumerated().compactMap { idx, r in
            guard let title = JSONUtil.text(r, ["HDMC", "hdmc"]), !title.isEmpty else { return nil }
            return VolunteerRecord(
                id: JSONUtil.text(r, ["PKID", "HDID", "pkid", "hdid"]) ?? "\(idx)|\(title)",
                title: title,
                project: JSONUtil.text(r, ["HDXMMC", "hdxmmc"]) ?? "",
                level: JSONUtil.text(r, ["HDJBMC", "hdjbmc"]) ?? "",
                serviceWindow: JSONUtil.text(r, ["FWSD", "fwsd"]) ?? "",
                hours: JSONUtil.text(r, ["SBSC", "sbsc"]) ?? "0",
                source: JSONUtil.text(r, ["SJLYMC", "sjlymc"]) ?? ""
            )
        }
    }
}
