package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.diagnostics.AppDiagnosticLog
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.AppJson
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.ZfHttp
import com.japt.pocket.v2.data.auth.AuthSessionController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ZfClient @Inject constructor(
    @ZfHttp private val http: OkHttpClient,
    private val authSession: AuthSessionController,
    private val uaHolder: AppUserAgent,
) {
    /** 已完成探活/请求验证的会话版本；-1 表示尚未确认。 */
    @Volatile
    private var syncedZfVersion = -1L

    fun resetSessionFlag() {
        syncedZfVersion = -1L
    }

    suspend fun fetchKb(xnm: String, xqm: String): String =
        postWithSessionRetry(
            endpoint = SchoolConfig.ZF_KB_PATH,
            gnmkdm = SchoolConfig.ZF_KB_GNMKDM,
            referer = SchoolConfig.ZF_SCHEDULE_URL,
            fields = linkedMapOf(
                "xnm" to xnm,
                "xqm" to xqm,
                "gnmkdm" to SchoolConfig.ZF_KB_GNMKDM,
            ),
        )

    suspend fun fetchFreeRooms(
        xnm: String,
        xqm: String,
        zc: String,
        xqj: String,
        jcdm: String,
        jxl: String = "",
        xqhId: String = "",
    ): String {
        val weekInt = zc.toIntOrNull()?.coerceIn(1, 30) ?: 1
        val sectionInts = jcdm.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..20 }
        val zcdMask = (1L shl (weekInt - 1)).toString()
        val jcdMask = sectionInts.distinct().sumOf { 1L shl (it - 1) }.coerceAtLeast(1L).toString()

        // 优先走新版正方空闲教室（cdjy_cxKxcdlb.html?doType=query，使用周次/节次位掩码，支持校区与楼宇服务端筛选）
        val modernFields = linkedMapOf(
            "fwzt" to "cx",
            "xqh_id" to xqhId,
            "xnm" to xnm,
            "xqm" to xqm,
            "cdlb_id" to "",
            "cdejlb_id" to "",
            "qszws" to "",
            "jszws" to "",
            "cdmc" to "",
            "lh" to jxl,
            "jyfs" to "0",
            "cdjylx" to "",
            "sfbhkc" to "",
            "zcd" to zcdMask,
            "xqj" to xqj,
            "jcd" to jcdMask,
            "_search" to "false",
            "nd" to System.currentTimeMillis().toString(),
            "queryModel.showCount" to "300",
            "queryModel.currentPage" to "1",
            "queryModel.sortName" to "cdbh",
            "queryModel.sortOrder" to "asc",
            "time" to "0",
            "gnmkdm" to SchoolConfig.ZF_FREE_ROOM_GNMKDM,
        )
        val modern = runCatching {
            postWithSessionRetry(
                endpoint = SchoolConfig.ZF_FREE_ROOM_PATH,
                gnmkdm = SchoolConfig.ZF_FREE_ROOM_GNMKDM,
                referer = SchoolConfig.ZF_FREE_ROOM_URL,
                fields = modernFields,
                extraQuery = "doType=query",
            )
        }
        modern.onSuccess { body ->
            val trimmed = body.trimStart()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                return validateRowsJson(body, "空闲教室")
            }
        }
        val modernErr = modern.exceptionOrNull()
        if (modernErr is AppError.ReLoginRequired || modernErr is AppError.Network) throw modernErr

        // 旧版正方兜底端点
        val legacyFields = linkedMapOf(
            "xnm" to xnm,
            "xqm" to xqm,
            "zc" to zc,
            "xqj" to xqj,
            "jcdm" to jcdm,
            "jxl" to jxl,
            "gnmkdm" to SchoolConfig.ZF_FREE_ROOM_GNMKDM,
        )
        val legacyRaw = postWithSessionRetry(
            endpoint = "/cdjy/cdjy_cxJas.html",
            gnmkdm = SchoolConfig.ZF_FREE_ROOM_GNMKDM,
            referer = SchoolConfig.ZF_FREE_ROOM_URL,
            fields = legacyFields,
            extraQuery = "doType=query",
        )
        return validateRowsJson(legacyRaw, "空闲教室")
    }

    suspend fun fetchGrades(xnm: String, xqm: String): String {
        val showCount = if (xnm.isBlank() && xqm.isBlank()) "500" else "100"
        val fields = linkedMapOf(
            "xnm" to xnm,
            "xqm" to xqm,
            "_search" to "false",
            "nd" to System.currentTimeMillis().toString(),
            "queryModel.showCount" to showCount,
            "queryModel.currentPage" to "1",
            "queryModel.sortName" to "",
            "queryModel.sortOrder" to "asc",
            "time" to "0",
            "gnmkdm" to SchoolConfig.ZF_GRADE_GNMKDM,
        )
        val endpoints = listOf(SchoolConfig.ZF_GRADE_PATH, "/cjcx/cjcx_cxXsgrcj.html")
        var lastError: AppError? = null
        for (ep in endpoints) {
            try {
                val raw = postWithSessionRetry(
                    endpoint = ep,
                    gnmkdm = SchoolConfig.ZF_GRADE_GNMKDM,
                    referer = SchoolConfig.ZF_GRADE_URL,
                    fields = fields,
                    extraQuery = "doType=query",
                )
                return validateRowsJson(raw, "成绩")
            } catch (e: AppError.Parse) {
                lastError = e
            } catch (e: AppError.Business) {
                if (ZfResponseChecks.isPermissionDeniedMessage(e.message.orEmpty())) throw e
                lastError = e
            }
        }
        throw lastError ?: AppError.Parse("成绩接口未返回有效数据")
    }

    suspend fun fetchExams(xnm: String, xqm: String): String {
        val fields = linkedMapOf(
            "xnm" to xnm,
            "xqm" to xqm,
            "_search" to "false",
            "nd" to System.currentTimeMillis().toString(),
            "queryModel.showCount" to "100",
            "queryModel.currentPage" to "1",
            "queryModel.sortName" to "",
            "queryModel.sortOrder" to "asc",
            "time" to "0",
            "gnmkdm" to SchoolConfig.ZF_EXAM_GNMKDM,
        )
        val raw = postWithSessionRetry(
            endpoint = SchoolConfig.ZF_EXAM_PATH,
            gnmkdm = SchoolConfig.ZF_EXAM_GNMKDM,
            referer = SchoolConfig.ZF_EXAM_URL,
            fields = fields,
            extraQuery = "doType=query",
        )
        return validateRowsJson(raw, "考试")
    }

    suspend fun fetchGradePageHtml(): String? = fetchAuthorizedPageHtml(SchoolConfig.ZF_GRADE_URL)

    /** 从正方课表入口页解析学校当前默认选中的学年/学期（如 2026 / 3）。 */
    suspend fun fetchActiveTerm(): Pair<String, String>? {
        val html = fetchAuthorizedPageHtml(SchoolConfig.ZF_SCHEDULE_URL) ?: return null
        return ZfAcademicParser.parseSelectedTermFromHtml(html)
    }

    /** 直连正方 `Y210501` 校历查询页，获取真实开学日期、结课日期、总周数与上课日清单。 */
    suspend fun fetchOfficialCalendar(xnm: String = "", xqm: String = ""): ZfCalendarInfo? {
        val html = fetchAuthorizedPageHtml(SchoolConfig.ZF_CALENDAR_URL) ?: return null
        return ZfAcademicParser.parseCalendarHtml(html, xnm, xqm)
    }

    /** 直连正方 `N100801` 个人信息页，仅提取公开学业档案（学院/专业/班级/年级/学籍状态）。 */
    suspend fun fetchStudentProfile(): ZfStudentProfile? {
        val html = fetchAuthorizedPageHtml(SchoolConfig.ZF_PROFILE_URL) ?: return null
        return ZfAcademicParser.parseStudentProfileHtml(html)
    }

    /** 从正方 `N2155` 空闲教室页解析学校真实校区与 25 栋楼宇代码清单。 */
    suspend fun fetchRoomFilterOptions(): ZfRoomFilterOptions {
        val html = fetchAuthorizedPageHtml(SchoolConfig.ZF_FREE_ROOM_URL) ?: return ZfRoomFilterOptions()
        return ZfAcademicParser.parseRoomOptionsHtml(html)
    }

    /** 读取官方教室预约申请表（N211205）中的当前学期、校区、申请人及表单默认值；结果仅驻留内存。 */
    suspend fun fetchClassroomBookingContext(): ZfClassroomBookingContext {
        val html = fetchAuthorizedPageHtml(SchoolConfig.ZF_CLASSROOM_BOOKING_URL)
            ?: throw AppError.Parse("无法读取教室预约页，请重新连接教务系统后再试")
        return ZfClassroomBookingParser.parseContext(html)
            ?: throw AppError.Parse("教室预约页格式异常，无法确认预约所需的账号信息")
    }

    /**
     * 在用户核对并点击确认后提交一次场地预约申请。
     * 与官方 `yyCd(1)` 相同走 `/cdjy/cdjy_tjKxcd.html`，不做自动重放，避免重复提交申请。
     */
    suspend fun submitClassroomBooking(
        context: ZfClassroomBookingContext,
        request: ZfClassroomBookingRequest,
    ): String {
        val fields = try {
            ZfClassroomBookingParser.buildSubmitFields(context, request)
        } catch (e: IllegalArgumentException) {
            throw AppError.Parse(e.message ?: "预约信息不完整")
        }
        // 先确保会话可用（只探活，不发预约表单），再只发送一次非幂等 POST。
        val requestVersion = ensureSession(force = false, probeUrl = SchoolConfig.ZF_CLASSROOM_BOOKING_URL)
        val (code, raw) = try {
            postForm(
                endpoint = SchoolConfig.ZF_CLASSROOM_BOOKING_SUBMIT_PATH,
                gnmkdm = SchoolConfig.ZF_CLASSROOM_BOOKING_GNMKDM,
                referer = SchoolConfig.ZF_CLASSROOM_BOOKING_URL,
                fields = fields,
                asMultipart = true,
            )
        } catch (e: AppError.Network) {
            // 连接中断时请求可能已经被学校受理；不得自动重放，也不能把超时/断线说成预约失败。
            throw AppError.OutcomeUnknown(
                "预约请求可能已送达学校，但尚未收到确认结果。请先到教务系统“场地预约”记录中核实是否已受理，切勿重复提交。",
                e,
            )
        }
        if (code == 910) {
            throw AppError.Business("学校教务系统未开放教室预约权限")
        }
        if (isSessionReject(code, raw)) {
            // 明确的登录拒绝没有形成预约，但也不能用旧表单静默续签后重放；让用户重新登录并确认后手动再发。
            authSession.markZfSessionLost(requestVersion)
            throw AppError.ReLoginRequired("教务登录状态已失效，本次预约未提交；请重新连接后核对信息再提交")
        }
        if (code !in 200..299) {
            if (ZfClassroomBookingParser.classifyResponse(raw) == ZfBookingOutcome.REJECTED) {
                throw AppError.Business(ZfClassroomBookingParser.responseMessage(raw))
            }
            throw AppError.OutcomeUnknown(
                "学校服务尚未给出明确的预约结果（HTTP $code）。请先到教务系统预约记录中核实，切勿重复提交。",
            )
        }
        authSession.markZfSessionAlive(requestVersion)
        return when (ZfClassroomBookingParser.classifyResponse(raw)) {
            ZfBookingOutcome.ACCEPTED -> ZfClassroomBookingParser.responseMessage(raw)
            ZfBookingOutcome.REJECTED -> throw AppError.Business(ZfClassroomBookingParser.responseMessage(raw))
            ZfBookingOutcome.UNKNOWN -> throw AppError.OutcomeUnknown(
                "学校尚未返回可确认的预约回执，申请可能已被受理。请先到教务系统预约记录中核实，切勿重复提交。",
            )
        }
    }

    /** 直连正方 `N255010` 选课名单 JSON 接口，返回本学期全部已选课程、学分、教师与教学班。 */
    suspend fun fetchEnrolledCourses(xnm: String, xqm: String): List<ZfEnrolledCourse> {
        val fields = linkedMapOf(
            "xnm" to xnm,
            "xqm" to xqm,
            "_search" to "false",
            "nd" to System.currentTimeMillis().toString(),
            "queryModel.showCount" to "100",
            "queryModel.currentPage" to "1",
            "queryModel.sortName" to "",
            "queryModel.sortOrder" to "asc",
            "time" to "0",
            "gnmkdm" to SchoolConfig.ZF_ENROLLED_GNMKDM,
        )
        val raw = postWithSessionRetry(
            endpoint = SchoolConfig.ZF_ENROLLED_PATH,
            gnmkdm = SchoolConfig.ZF_ENROLLED_GNMKDM,
            referer = SchoolConfig.ZF_ENROLLED_URL,
            fields = fields,
            extraQuery = "doType=query",
        )
        return ZfAcademicParser.parseEnrolledCoursesJson(validateRowsJson(raw, "选课名单"))
    }

    /** 直连正方 `N401605` 学生评教 JSON 接口，检查待评教任务数。 */
    suspend fun fetchEvalPendingCount(): Int {
        val fields = linkedMapOf(
            "_search" to "false",
            "nd" to System.currentTimeMillis().toString(),
            "queryModel.showCount" to "50",
            "queryModel.currentPage" to "1",
            "gnmkdm" to SchoolConfig.ZF_EVAL_GNMKDM,
        )
        val raw = postWithSessionRetry(
            endpoint = SchoolConfig.ZF_EVAL_PATH,
            gnmkdm = SchoolConfig.ZF_EVAL_GNMKDM,
            referer = SchoolConfig.ZF_EVAL_URL,
            fields = fields,
            extraQuery = "doType=query",
        )
        return ZfAcademicParser.parseEvalPendingCount(validateRowsJson(raw, "评教任务"))
    }

    /** 直连正方 `N105505` 学业预警 JSON 接口。 */
    suspend fun fetchAcademicWarnings(): List<String> {
        val fields = linkedMapOf(
            "xnm" to "",
            "xqm" to "",
            "_search" to "false",
            "nd" to System.currentTimeMillis().toString(),
            "queryModel.showCount" to "50",
            "queryModel.currentPage" to "1",
            "gnmkdm" to SchoolConfig.ZF_WARNING_GNMKDM,
        )
        val raw = postWithSessionRetry(
            endpoint = SchoolConfig.ZF_WARNING_PATH,
            gnmkdm = SchoolConfig.ZF_WARNING_GNMKDM,
            referer = SchoolConfig.ZF_WARNING_URL,
            fields = fields,
            extraQuery = "doType=query",
        )
        val trimmed = raw.trim()
        // N105505 在“无预警”时真实返回空体或字面量 null；这是合法空集合，不是解析失败。
        if (trimmed.isEmpty() || trimmed == "null") return emptyList()
        validateRowsJson(raw, "学业预警")
        return ZfAcademicParser.parseAcademicWarnings(raw)
    }

    /**
     * 校验正方 JSON 信封与行容器，避免把登录页/网关错误页/业务失败的空响应误当成“无数据”。
     * 放行三类合法正方响应：含已知行容器数组、含已识别正方业务行对象、或显式 `total=0` 的分页空结果。
     */
    internal fun validateRowsJson(raw: String, label: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw AppError.Parse("$label 接口返回空响应")
        val root = runCatching { AppJson.Lenient.parseToJsonElement(trimmed) }.getOrElse {
            throw AppError.Parse("$label 接口返回了无法解析的数据", it)
        }
        if (root is JsonNull) throw AppError.Parse("$label 接口返回空数据")
        val hasRows = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.hasRecognizedDomainRow(root)
        ZfResponseChecks.businessFailure(root, hasRows)?.let { msg ->
            if (ZfResponseChecks.isPermissionDeniedMessage(msg)) {
                throw AppError.Business("学校教务系统当前未开放${label}查询权限（$msg）")
            }
            throw AppError.Business(msg)
        }
        if (!hasRows && !ZfResponseChecks.totalIsZero(root)) {
            val detail = when (root) {
                is JsonObject -> "keys=[${root.keys.take(12).joinToString(",")}]"
                is JsonPrimitive -> {
                    val sample = root.content.replace(Regex("\\d{6,}"), "***").take(160)
                    "primitive(isString=${root.isString},len=${root.content.length},sample=$sample)"
                }
                else -> "type=${root::class.simpleName.orEmpty()}"
            }
            AppDiagnosticLog.warn("ZfClient", "$label 响应缺少数据行容器 $detail")
            throw AppError.Parse("$label 接口响应缺少数据行容器")
        }
        return raw
    }

    /** 直连正方 `N305005` 成绩明细接口（查询单科平时/期中/期末/实验占比明细）。 */
    suspend fun fetchGradeComponentDetail(xnm: String, xqm: String, jxbId: String): String? {
        if (jxbId.isBlank()) return null
        return runCatching {
            postWithSessionRetry(
                endpoint = "/cjcx/cjcx_cxCjxqGjh.html",
                gnmkdm = SchoolConfig.ZF_GRADE_GNMKDM,
                referer = SchoolConfig.ZF_GRADE_URL,
                fields = linkedMapOf(
                    "xnm" to xnm,
                    "xqm" to xqm,
                    "jxb_id" to jxbId,
                    "gnmkdm" to SchoolConfig.ZF_GRADE_GNMKDM,
                ),
            )
        }.getOrNull()
    }

    private suspend fun fetchAuthorizedPageHtml(url: String): String? = runCatching {
        ensureSession(force = false, probeUrl = url)
        withContext(Dispatchers.IO) {
            http.newCall(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", uaHolder.resolveOrFallback())
                    .header("Referer", SchoolConfig.ZF_HOME_URL)
                    .get()
                    .build(),
            ).execute().use { resp ->
                if (resp.request.url.toString().contains(SchoolConfig.ZF_LOCAL_LOGIN_MARK, ignoreCase = true)) {
                    null
                } else {
                    resp.body?.string()?.takeIf { it.length >= 200 }
                }
            }
        }
    }.getOrNull()

    private suspend fun postWithSessionRetry(
        endpoint: String,
        gnmkdm: String,
        referer: String,
        fields: Map<String, String>,
        extraQuery: String = "",
        asMultipart: Boolean = false,
    ): String {
        val requestVersion = ensureSession(force = false, probeUrl = referer)
        val (code1, body1) = postForm(endpoint, gnmkdm, referer, fields, extraQuery, asMultipart)
        if (code1 == 910) {
            throw AppError.Server(910, "学校教务系统未对学生端开放该功能权限")
        }
        if (!isSessionReject(code1, body1)) {
            authSession.markZfSessionAlive(requestVersion)
            return body1
        }
        // 首次被拒时先尝试无感静默重登（若已开启硬件加密凭据保活），彻底消除 20-30 分钟掉登
        authSession.trySilentReloginZf()
        // 上面已完成一次续签尝试（CAS 票据优先，本地密码兜底）；这里只重新探测，不重复静默尝试
        val retryVersion = ensureSession(force = true, probeUrl = referer, allowSilentRelogin = false)
        val (code2, body2) = postForm(endpoint, gnmkdm, referer, fields, extraQuery, asMultipart)
        if (code2 == 910) {
            throw AppError.Server(910, "学校教务系统未对学生端开放该功能权限")
        }
        if (!isSessionReject(code2, body2)) {
            authSession.markZfSessionAlive(retryVersion)
            return body2
        }
        // 只清理本次请求观察到的那一代会话；若期间用户已重新登录，旧请求的 401 不得打断新会话。
        authSession.markZfSessionLost(retryVersion)
        throw AppError.ReLoginRequired("教务会话已失效（HTTP $code2），请重新连接教务系统")
    }

    /**
     * 精准识别正方真实掉线（不再把 N105505 无预警时的 HTTP 200 空响应误判成掉线踢出！）。
     */
    internal fun isSessionReject(code: Int, body: String): Boolean {
        if (code == 901 || code == 401 || code == 403) return true
        val t = body.trimStart()
        if (t.isEmpty()) return code !in 200..299
        if (body.contains("lyuapServer/login", ignoreCase = true)) return true
        if (t.startsWith("<")) {
            val lower = t.take(1500).lowercase()
            return lower.contains("login_slogin") ||
                lower.contains("lyuapserver") ||
                lower.contains("用户登录") ||
                lower.contains("会话超时") ||
                lower.contains("登录超时") ||
                lower.contains("请重新登录") ||
                lower.contains("<form")
        }
        if (t.startsWith("{") && t.length <= 600) {
            val parsed = runCatching { AppJson.Lenient.parseToJsonElement(t) }.getOrNull()
            if (parsed != null && !ZfResponseChecks.hasRecognizedDomainRow(parsed)) {
                val lower = t.lowercase()
                if (lower.contains("会话超时") ||
                    lower.contains("登录超时") ||
                    lower.contains("会话已失效") ||
                    lower.contains("请重新登录") ||
                    lower.contains("login_slogin") ||
                    lower.contains("未登录")
                ) {
                    return true
                }
            }
        }
        return false
    }

    private suspend fun postForm(
        endpoint: String,
        gnmkdm: String,
        referer: String,
        fields: Map<String, String>,
        extraQuery: String = "",
        asMultipart: Boolean = false,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val form: RequestBody = if (asMultipart) {
            MultipartBody.Builder().setType(MultipartBody.FORM).apply {
                fields.forEach { (k, v) -> addFormDataPart(k, v) }
            }.build()
        } else {
            FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        }
        val prefix = if (extraQuery.isBlank()) "" else "$extraQuery&"
        try {
            http.newCall(
                Request.Builder()
                    .url("${SchoolConfig.ZF_BASE}$endpoint?$prefix" + "gnmkdm=$gnmkdm")
                    .header("User-Agent", uaHolder.resolveOrFallback())
                    .header("Referer", referer)
                    .header("Origin", ZF_ORIGIN)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .post(form)
                    .build(),
            ).execute().use { it.code to it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw AppError.Network("无法连接正方教务系统，请检查网络", e)
        }
    }

    private suspend fun ensureSession(
        force: Boolean,
        probeUrl: String = SchoolConfig.ZF_SCHEDULE_URL,
        allowSilentRelogin: Boolean = true,
    ): Long {
        val currentVersion = authSession.zfSessionVersion.value
        if (!force && syncedZfVersion == currentVersion) return currentVersion
        val landedUrl = probeSessionUrl(probeUrl)
        if (!landedUrl.contains(SchoolConfig.ZF_LOCAL_LOGIN_MARK, ignoreCase = true)) {
            val transitioned = authSession.markZfSessionAlive(currentVersion)
            val verifiedVersion = authSession.zfSessionVersion.value
            if (verifiedVersion == currentVersion || (transitioned && verifiedVersion == currentVersion + 1L)) {
                syncedZfVersion = verifiedVersion
                return verifiedVersion
            }
            // 探活期间发生了另一轮登录/退出：不要用旧探活结果标记新会话，交给下一次调用重新确认。
            syncedZfVersion = -1L
            return verifiedVersion
        }
        // 会话确实过期：先尝试后台无感静默重登，成功则再探一次即无缝恢复
        if (allowSilentRelogin && authSession.trySilentReloginZf()) {
            val afterReloginVersion = authSession.zfSessionVersion.value
            val retriedUrl = probeSessionUrl(probeUrl)
            if (!retriedUrl.contains(SchoolConfig.ZF_LOCAL_LOGIN_MARK, ignoreCase = true)) {
                val transitioned = authSession.markZfSessionAlive(afterReloginVersion)
                val verifiedVersion = authSession.zfSessionVersion.value
                syncedZfVersion = if (
                    verifiedVersion == afterReloginVersion ||
                    (transitioned && verifiedVersion == afterReloginVersion + 1L)
                ) {
                    verifiedVersion
                } else {
                    -1L
                }
                return verifiedVersion
            }
        }
        syncedZfVersion = -1L
        // 续签尝试失败后版本可能已推进；仅当仍然停留在本次观察到的版本时，才把当前会话标记失效。
        val latestVersion = authSession.zfSessionVersion.value
        if (latestVersion != currentVersion && allowSilentRelogin) {
            // trySilentReloginZf 内部已按代次处理过失效标记；这里不重复清理可能刚建立的新会话。
        } else {
            authSession.markZfSessionLost(latestVersion)
        }
        throw AppError.ReLoginRequired("教务会话已过期，请重新连接正方教务系统")
    }

    private suspend fun probeSessionUrl(probeUrl: String): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(
                Request.Builder()
                    .url(probeUrl)
                    .header("User-Agent", uaHolder.resolveOrFallback())
                    .header("Referer", SchoolConfig.ZF_HOME_URL)
                    .build(),
            ).execute().use { it.request.url.toString() }
        } catch (e: IOException) {
            throw AppError.Network("无法连接正方教务系统，请检查网络", e)
        }
    }

    companion object {
        private const val ZF_ORIGIN = "https://jwxt.japt.com.cn"
    }
}
