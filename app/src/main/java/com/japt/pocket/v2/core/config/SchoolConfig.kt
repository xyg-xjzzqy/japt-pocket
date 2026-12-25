package com.japt.pocket.v2.core.config

/**
 * 吉安职业技术学院各业务系统地址与配置唯一来源。
 * 所有已实测端点与待确认占位项均集中在此，避免散落在客户端代码中。
 */
object SchoolConfig {

    // ── 0. 智慧门户（联奕融合门户，明文 HTTP + 14106） ─────────────────────────
    const val PORTAL_ORIGIN = "http://zhjz.japt.com.cn:14106"
    const val PORTAL_HOME = "$PORTAL_ORIGIN/"
    const val PORTAL_SSO_PATH = "/shiro-cas"
    const val PORTAL_SSO_URL = "$PORTAL_ORIGIN$PORTAL_SSO_PATH"
    const val PORTAL_CARD_HASH = "#/yktxq"
    const val PORTAL_WEATHER_CITY = "吉安县"
    const val PORTAL_TIMETABLE_CARD_ID = "75ae8ff030444ab78ea571db58a2f7ed"
    const val PORTAL_APP_LABEL_FLOW = "065e5fb4d45b4fe295beb5ac5fbd4f4b"
    const val PORTAL_APP_LABEL_SYSTEM = "38d93be399394d628b0939a130695906"

    // ── 1. 统一身份认证（联奕 CAS） ────────────────────────────────────────────
    const val CAS_BASE = "https://cas.japt.com.cn:6080/lyuapServer"
    const val CAS_DEFAULT_SERVICE = PORTAL_HOME
    const val CAS_PORTAL_SERVICE = PORTAL_SSO_URL

    // ── 2. 一网通办 / 事务中心 / 离校登记 / 团委志愿服务（联奕 swzx） ─────────
    const val PORTAL_BASE = "https://swzx.japt.com.cn"
    const val BPM_UI_PATH = "/restfulBpm/"
    const val BPM_SSO_PATH = "/restfulBpm/shiro-cas"
    const val BPM_SSO_URL = PORTAL_BASE + BPM_SSO_PATH
    const val BPM_LEAVE_PROCESS_ID = "ed69ab8c76a6f044ab8b91691fccb9353f07"
    const val BPM_LEAVE_URL =
        "$PORTAL_BASE$BPM_UI_PATH#/formRender/run?processId=$BPM_LEAVE_PROCESS_ID"
    const val BPM_LEAVE_HASH = "#/formRender/run?processId=$BPM_LEAVE_PROCESS_ID"

    const val YDXG_BASE = "$PORTAL_BASE/ydxg"
    const val YDXG_SSO_URL = "$YDXG_BASE/shiro-cas"
    const val HOLIDAY_LEAVE_FALLBACK_LCID = "f399348f-6977-4460-983a-34521d740662"

    const val ZYFWGL_BASE = "$PORTAL_BASE/zyfwgl"
    const val ZYFWGL_SSO_URL = "$ZYFWGL_BASE/shiro-cas"

    // ── 2.5 后勤综合服务（报修 / 意见通 / 失物招领 / 二手市场，CAS 免密直通） ──
    const val BX_BASE = "https://bx.japt.com.cn"
    const val BX_SSO_URL = "$BX_BASE/api/member/ssologin"
    const val BX_IMG_PREFIX = "$BX_BASE/img_upload"

    // ── 3. 正方教务（新教务支持 CAS 票据免密，保留本地密码直登作为兜底） ────────
    const val ZF_ORIGIN = "https://jwxt.japt.com.cn"
    const val ZF_SSO_PATH = "/sso/lyiotlogin"
    const val ZF_SSO_URL = "$ZF_ORIGIN$ZF_SSO_PATH"
    const val ZF_SSO_LOGIN_TOKEN = "loginToken"
    const val ZF_BASE = "https://jwxt.japt.com.cn/jwglxt"
    const val ZF_LOCAL_LOGIN_MARK = "login_slogin.html"
    const val ZF_LOGIN_URL = "$ZF_BASE/xtgl/$ZF_LOCAL_LOGIN_MARK"
    const val ZF_PUBLIC_KEY_PATH = "/xtgl/login_getPublicKey.html"
    const val ZF_PASSWORD_RETAKE_URL = "$ZF_BASE/pwdmgr/retake/index.zf"
    const val ZF_HOME_MARK = "index_initMenu.html"
    const val ZF_HOME_URL = "$ZF_BASE/xtgl/index_initMenu.html?jsdm=xs&echarts=1"

    const val ZF_SCHEDULE_URL = "$ZF_BASE/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"
    const val ZF_KB_PATH = "/kbcx/xskbcx_cxXsKb.html"
    const val ZF_KB_GNMKDM = "N2151"

    const val ZF_GRADE_URL = "$ZF_BASE/cjcx/cjcx_cxDgXscj.html?gnmkdm=N305005&layout=default"
    const val ZF_GRADE_PATH = "/cjcx/cjcx_cxDgXscj.html"
    const val ZF_GRADE_GNMKDM = "N305005"

    const val ZF_FREE_ROOM_URL = "$ZF_BASE/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default"
    const val ZF_FREE_ROOM_PATH = "/cdjy/cdjy_cxKxcdlb.html"
    const val ZF_FREE_ROOM_GNMKDM = "N2155"

    // 空闲教室查询（N2155）与教室预约申请（N211205）是同一入口下的两套页面，不能混用页面或 gnmkdm。
    const val ZF_CLASSROOM_BOOKING_PATH = "/cdjy/cdjy_cxKxcdlb.html"
    const val ZF_CLASSROOM_BOOKING_GNMKDM = "N211205"
    const val ZF_CLASSROOM_BOOKING_URL = "$ZF_BASE$ZF_CLASSROOM_BOOKING_PATH?ymly=cdjysq&gnmkdm=$ZF_CLASSROOM_BOOKING_GNMKDM"
    const val ZF_CLASSROOM_BOOKING_SUBMIT_PATH = "/cdjy/cdjy_tjKxcd.html"

    // 实测学生角色已授权的高价值正方功能菜单
    const val ZF_CALENDAR_PATH = "/pkgl/xlglMobile_cxXlIndexForxs.html"
    const val ZF_CALENDAR_GNMKDM = "Y210501"
    const val ZF_CALENDAR_URL = "$ZF_BASE$ZF_CALENDAR_PATH?gnmkdm=$ZF_CALENDAR_GNMKDM&layout=default"

    const val ZF_PROFILE_PATH = "/xsxxxggl/xsgrxxwh_cxXsgrxx.html"
    const val ZF_PROFILE_GNMKDM = "N100801"
    const val ZF_PROFILE_URL = "$ZF_BASE$ZF_PROFILE_PATH?gnmkdm=$ZF_PROFILE_GNMKDM&layout=default"

    const val ZF_ENROLLED_PATH = "/xkcx/xkmdcx_cxXkmdcxIndex.html"
    const val ZF_ENROLLED_GNMKDM = "N255010"
    const val ZF_ENROLLED_URL = "$ZF_BASE$ZF_ENROLLED_PATH?gnmkdm=$ZF_ENROLLED_GNMKDM&layout=default"

    const val ZF_WARNING_PATH = "/xjyj/xjyj_cxXjyjjdlb.html"
    const val ZF_WARNING_GNMKDM = "N105505"
    const val ZF_WARNING_URL = "$ZF_BASE/xjyj/xjyj_cxXjyjIndex.html?gnmkdm=$ZF_WARNING_GNMKDM&layout=default"

    const val ZF_EVAL_PATH = "/xspjgl/xspj_cxXspjIndex.html"
    const val ZF_EVAL_GNMKDM = "N401605"
    const val ZF_EVAL_URL = "$ZF_BASE$ZF_EVAL_PATH?doType=details&gnmkdm=$ZF_EVAL_GNMKDM&layout=default"

    // 注：部分院校开放 N358105 考试查询，当前本校学生端暂未授权（HTTP 910），保留常量供兼容
    const val ZF_EXAM_URL = "$ZF_BASE/kwgl/kscx_cxXsksxxIndex.html?gnmkdm=N358105&layout=default"
    const val ZF_EXAM_PATH = "/kwgl/kscx_cxXsksxx.html"
    const val ZF_EXAM_GNMKDM = "N358105"

    // ── 4. 图书馆 OPAC（图创 interlib，HTTPS + 8090） ───────────────────────────
    const val LIBRARY_BASE = "https://lib.japt.com.cn:8090"
    const val LIBRARY_SPACE_PATH = "/opac/reader/space"
    const val LIBRARY_SSO_PATH = "/opac/special/toOpac"
    const val LIBRARY_URL = LIBRARY_BASE + LIBRARY_SPACE_PATH
    const val LIBRARY_SSO_URL = LIBRARY_BASE + LIBRARY_SSO_PATH

    // ── 5. 完美校园 / 新开普（实测确认：吉安职业技术学院智能水电编码 3109，吉职码 HB_2DCode） ───
    const val WANXIAO_ELEC_URL =
        "https://xqh5.17wanxiao.com/smartWaterAndElectricityService/SWAEServlet"
    const val WANXIAO_SCHOOL_CODE = "3109"
    const val WANXIAO_SCHOOL_NAME = "吉安职业技术学院"
    const val WANXIAO_ECARD_HUB_LIGHT_URL = "https://hub.17wanxiao.com/bsacs/light.action"
    const val WANXIAO_ECARD_HUB_REDIRECT_URL = "https://hub.17wanxiao.com/bsacs/redirect.action"
    const val WANXIAO_ECARD_BOOTCALLBACK_URL = "https://ecardh5.17wanxiao.com/ecardh5/bootcallback"
    const val WANXIAO_VCARD_PAY_RESULT_WS_URL = "wss://vcmessage.17wanxiao.com/websocket/payresult"

    // ── 6. 官网通知公告与校园直达服务（实测公网可达） ─────────────────────────
    const val NOTICE_SITE = "https://www.japt.com.cn"
    const val OFFICIAL_SEARCH_URL = "$NOTICE_SITE/aop_component/webber/search/search/search/queryPage"
    const val OFFICIAL_SEARCH_OWNER = "2041085161"
    const val OFFICIAL_SEARCH_SHOW_ID = "3aa72a5699760607f14f50b399d94478"
    const val CHAOXING_URL = "https://japt.fanya.chaoxing.com/portal"
    const val EMPLOYMENT_URL = "$NOTICE_SITE/jyxxw/"
    const val IT_CENTER_URL = "$NOTICE_SITE/wxzx/"
    const val PRINCIPAL_MAIL_URL = "$NOTICE_SITE/ldxx.jsp?urltype=tree.TreeTempUrl&wbtreeid=1801"
    const val JWC_DOWNLOADS_URL = "$NOTICE_SITE/jwc/wjxz.htm"

    // ── 7. 软件更新内置发布源（GitHub Releases + 蓝奏云网盘） ──────────────────
    const val UPDATE_GITHUB_REPO = "xyg-xjzzqy/japt-pocket"
    const val UPDATE_GITHUB_MIRROR_PREFIX = "https://gh-proxy.com/"
    const val UPDATE_CLOUD_DRIVE_NAME = "蓝奏云网盘"
    const val UPDATE_CLOUD_DRIVE_URL = "https://wwbxo.lanzoue.com/b01jtn56yj"
    const val UPDATE_CLOUD_DRIVE_CODE = "jz"

    val bpmConfigured: Boolean get() = BPM_LEAVE_PROCESS_ID.isNotBlank()
    val zfConfigured: Boolean get() = ZF_BASE.isNotBlank()
    val libraryConfigured: Boolean get() = LIBRARY_URL.isNotBlank()
    val noticeConfigured: Boolean get() = NOTICE_SITE.isNotBlank()
    val wanxiaoElecConfigured: Boolean get() = WANXIAO_SCHOOL_CODE.isNotBlank()
    val servicesConfigured: Boolean = true
}
