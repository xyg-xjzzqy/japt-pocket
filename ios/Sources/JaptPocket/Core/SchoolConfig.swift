import Foundation

/// 吉安职业技术学院各业务系统地址与配置的唯一来源（与 Android 端 core/config/SchoolConfig.kt 保持一致）。
enum SchoolConfig {

    // MARK: 智慧门户（明 HTTP + 14106）
    static let portalOrigin = "http://zhjz.japt.com.cn:14106"
    static let portalHome = "http://zhjz.japt.com.cn:14106/"
    static let portalSSOURL = "http://zhjz.japt.com.cn:14106/shiro-cas"

    // MARK: 统一身份认证（联奕 CAS）
    static let casBase = "https://cas.japt.com.cn:6080/lyuapServer"
    static let casDefaultService = portalHome
    static let casTicketsURL = "\(casBase)/v1/tickets"
    static let casKaptchaURL = "\(casBase)/kaptcha"

    // MARK: 一网通办 / 事务中心
    static let portalBase = "https://swzx.japt.com.cn"
    static let bpmSSOURL = "\(portalBase)/restfulBpm/shiro-cas"

    // MARK: 后勤综合服务（报修 / 失物 / 二手）
    static let bxBase = "https://bx.japt.com.cn"
    static let bxSSOURL = "\(bxBase)/api/member/ssologin"

    // MARK: 正方教务
    static let zfOrigin = "https://jwxt.japt.com.cn"
    static let zfSSOPath = "/sso/lyiotlogin"
    static let zfSSOURL = "\(zfOrigin)\(zfSSOPath)"
    static let zfSSOLoginToken = "loginToken"
    static let zfBase = "https://jwxt.japt.com.cn/jwglxt"
    static let zfLocalLoginMark = "login_slogin.html"
    static let zfLoginURL = "\(zfBase)/xtgl/\(zfLocalLoginMark)"
    static let zfPublicKeyPath = "/xtgl/login_getPublicKey.html"
    static let zfHomeMark = "index_initMenu.html"
    static let zfHomeURL = "\(zfBase)/xtgl/index_initMenu.html?jsdm=xs&echarts=1"

    static let zfScheduleURL = "\(zfBase)/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"
    static let zfKBPath = "/kbcx/xskbcx_cxXsKb.html"
    static let zfKBGnmkdm = "N2151"

    static let zfGradeURL = "\(zfBase)/cjcx/cjcx_cxDgXscj.html?gnmkdm=N305005&layout=default"
    static let zfGradePath = "/cjcx/cjcx_cxDgXscj.html"
    static let zfGradeGnmkdm = "N305005"

    static let zfFreeRoomURL = "\(zfBase)/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default"
    static let zfFreeRoomPath = "/cdjy/cdjy_cxKxcdlb.html"
    static let zfFreeRoomGnmkdm = "N2155"

    static let zfCalendarPath = "/pkgl/xlglMobile_cxXlIndexForxs.html"
    static let zfCalendarGnmkdm = "Y210501"
    static let zfCalendarURL = "\(zfBase)\(zfCalendarPath)?gnmkdm=\(zfCalendarGnmkdm)&layout=default"

    static let zfProfilePath = "/xsxxxggl/xsgrxxwh_cxXsgrxx.html"
    static let zfProfileGnmkdm = "N100801"
    static let zfProfileURL = "\(zfBase)\(zfProfilePath)?gnmkdm=\(zfProfileGnmkdm)&layout=default"

    static let zfEnrolledPath = "/xkcx/xkmdcx_cxXkmdcxIndex.html"
    static let zfEnrolledGnmkdm = "N255010"
    static let zfEnrolledURL = "\(zfBase)\(zfEnrolledPath)?gnmkdm=\(zfEnrolledGnmkdm)&layout=default"

    static let zfWarningPath = "/xjyj/xjyj_cxXjyjjdlb.html"
    static let zfWarningGnmkdm = "N105505"
    static let zfWarningURL = "\(zfBase)/xjyj/xjyj_cxXjyjIndex.html?gnmkdm=\(zfWarningGnmkdm)&layout=default"

    static let zfEvalPath = "/xspjgl/xspj_cxXspjIndex.html"
    static let zfEvalGnmkdm = "N401605"
    static let zfEvalURL = "\(zfBase)\(zfEvalPath)?doType=details&gnmkdm=\(zfEvalGnmkdm)&layout=default"

    // MARK: 图书馆 OPAC（interlib）
    static let libraryBase = "https://lib.japt.com.cn:8090"
    static let librarySpacePath = "/opac/reader/space"
    static let librarySSOPath = "/opac/special/toOpac"
    static let libraryURL = libraryBase + librarySpacePath
    static let librarySSOURL = libraryBase + librarySSOPath

    // MARK: 完美校园（宿舍水电费 / 校园卡 / 吉职码）
    static let wanxiaoElecURL = "https://xqh5.17wanxiao.com/smartWaterAndElectricityService/SWAEServlet"
    static let wanxiaoSchoolCode = "3109"
    static let wanxiaoAlipayMiniProgramURL = "alipays://platformapi/startapp?appId=2019030163398604&page=pages%2Findex%2Findex"
    static let wanxiaoDormRechargeURL = "https://ur.alipay.com/_3qwaxvTiI97T6MFXKIQGxE"
    static let wanxiaoAppSchemeURL = "wanxiao://17wanxiao.com"

    // MARK: 官网
    static let noticeSite = "https://www.japt.com.cn"

    // MARK: 应用更新（iOS 版仅提示新版本，安装走 App Store / TestFlight）
    static let updateGitHubRepo = "xyg-xjzzqy/japt-pocket"

    // MARK: CAS 登录 RSA 公钥（十六进制 modulus / exponent，与 Android 端 CasClient 相同）
    static let casRSAModulusHex =
        "00b5eeb166e069920e80bebd1fea4829d3d1f3216f2aabe79b6c47a3c18dcee5fd22c2e7ac519cab59198ece036dcf289ea8201e2a0b9ded307f8fb704136eaeb670286f5ad44e691005ba9ea5af04ada5367cd724b5a26fdb5120cc95b6431604bd219c6b7d83a6f8f24b43918ea988a76f93c333aa5a20991493d4eb1117e7b1"
    static let casRSAExponentHex = "010001"

    static let mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    static let appDisplayName = "吉通"
    static let appVersionName = "2.4.3"
    static let appVersionCode = "11"
    static let appAuthor = "笑一个"
}
