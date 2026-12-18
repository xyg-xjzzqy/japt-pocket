package com.japt.pocket.v2.data.campus

import com.japt.pocket.v2.core.recharge.CampusRechargeLauncher
import com.japt.pocket.v2.data.hall.ServiceHallParser
import com.japt.pocket.v2.data.logistics.LogisticsClient
import com.japt.pocket.v2.data.logistics.LogisticsParser
import com.japt.pocket.v2.data.message.MessageCenterParser
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.data.volunteer.VolunteerParser
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusMiniAppsProtocolsTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun `logistics client timestamp truncation and MD5 sign match config js`() {
        val ts = LogisticsClient.bxTimestampMillis(1_734_567_891_987L)
        assertEquals("1734567891000", ts)
        // MD5("tok123" + "1734567891000" + "pri456")
        val sig = LogisticsClient.sign("tok123", ts, "pri456")
        assertEquals(32, sig.length)
        assertTrue(sig.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(sig, LogisticsClient.sign("tok123", ts, "pri456"))
    }

    @Test
    fun `logistics client extracts ssoid from relative or absolute redirect url`() {
        assertEquals(
            "abc-123-uuid",
            LogisticsClient.extractSsoIdFromUrl("/main/login.html?ssoid=abc-123-uuid"),
        )
        assertEquals(
            "xyz_987654",
            LogisticsClient.extractSsoIdFromUrl("https://bx.japt.com.cn/main/login.html?foo=1&ssoid=xyz_987654"),
        )
    }

    @Test
    fun `logistics parser handles mixed case AttrID level-3 tree and repair orders`() {
        val attrJson = json.parseToJsonElement(
            """
            [
              {
                "attrid": "1000",
                "name": "报修地点",
                "attrlevel": 1,
                "children": [
                  {
                    "attrid": "1001",
                    "name": "吉安职业技术学院",
                    "fatherid": "1000",
                    "attrlevel": 2,
                    "children": [
                      {
                        "attrid": "100101",
                        "name": "学生宿舍区",
                        "children": [
                          { "AttrID": "10010101", "AttrName": "1栋男生宿舍" }
                        ]
                      }
                    ]
                  }
                ]
              }
            ]
            """.trimIndent(),
        )
        val tree = LogisticsParser.parseAttrTree(attrJson)
        assertEquals(1, tree.size)
        val building = tree[0].children[0].children[0].children[0]
        assertEquals("10010101", building.id)
        assertEquals("1栋男生宿舍", building.name)

        val orderJson = json.parseToJsonElement(
            """
            [
              {
                "id": "BX20260101001",
                "status": 3,
                "repairstypeid": "2000",
                "school": "吉安职院 / 1栋 / 305",
                "repairsitemamount": 1,
                "repairsitem": [
                  { "pid1": "2001", "pname1": "水电", "pid2": "200101", "pname2": "照明", "pid3": "20010101", "pname3": "日光灯不亮" }
                ],
                "remarks": "晚上7点后在寝室",
                "star": 0
              }
            ]
            """.trimIndent(),
        )
        val orders = LogisticsParser.parseRepairOrders(orderJson)
        assertEquals(1, orders.size)
        assertEquals("维修完成", orders[0].statusLabel)
        assertTrue(orders[0].canRate)
        assertFalse(orders[0].canCancel)
        assertEquals("水电 / 照明 / 日光灯不亮", orders[0].items[0].displayLabel())
    }

    @Test
    fun `logistics parser parses guestbook lost-found and second-hand payloads`() {
        val gbJson = json.parseToJsonElement(
            """
            [
              {
                "id": "88",
                "type": "建议",
                "msg": "希望二食堂增设微波炉",
                "uname": "张同学",
                "lt": "2026-03-10 12:00",
                "school": "本部",
                "count": 1,
                "top": 1,
                "remsgItem": [
                  { "id": "89", "type": "回复", "msg": "已安排采购", "uname": "后勤处", "lt": "2026-03-11 09:00" }
                ]
              }
            ]
            """.trimIndent(),
        )
        val posts = LogisticsParser.parseGuestbookList(gbJson)
        assertEquals(1, posts.size)
        assertTrue(posts[0].isTop)
        assertEquals("已安排采购", posts[0].replies[0].msg)

        val lostJson = json.parseToJsonElement(
            """[{"ID":"12","Message":"在图书馆二楼捡到校园卡一张","CreateDate":"2026-04-01 10:20"}]""",
        )
        val lost = LogisticsParser.parseLostFound(lostJson, "1")
        assertEquals(1, lost.size)
        assertEquals("招领启事", lost[0].typeLabel)
        assertTrue(lost[0].message.contains("校园卡"))

        val tradeJson = json.parseToJsonElement(
            """
            [
              {
                "id": "501",
                "comm_type": "tushu",
                "comm_degree": "95成新",
                "comm_price": "18",
                "tradingway": "当面交易",
                "comm_content": "高等数学教材九五新",
                "linkman": "李同学",
                "mobile": "13800138000",
                "hits": 25,
                "review": 3,
                "comm_photo": [{"url": "/2026/a.jpg"}]
              }
            ]
            """.trimIndent(),
        )
        val items = LogisticsParser.parseSecondHandList(tradeJson)
        assertEquals(1, items.size)
        assertEquals("书籍资料", items[0].categoryLabel)
        assertEquals("https://bx.japt.com.cn/img_upload/2026/a.jpg", items[0].photoUrls[0])
    }

    @Test
    fun `service hall parser extracts BPM processId and parses holiday batches`() {
        assertEquals(
            "ed69ab8c76a6f044ab8b91691fccb9353f07",
            ServiceHallParser.extractProcessId("https://swzx.japt.com.cn/restfulBpm/#/formRender/run?processId=ed69ab8c76a6f044ab8b91691fccb9353f07"),
        )
        assertEquals(
            "f399348f-6977-4460-983a-34521d740662",
            ServiceHallParser.extractProcessId("/process/apply/f399348f-6977-4460-983a-34521d740662?nav=test"),
        )

        val appsJson = json.parseToJsonElement(
            """
            {
              "records": [
                {
                  "appId": "a1",
                  "appName": "学生外出请假申请",
                  "classifyName": "学工事务",
                  "deptName": "学工处",
                  "mobileUrl": "https://swzx.japt.com.cn/restfulBpm/#/formRender/run?processId=abc123456789"
                }
              ]
            }
            """.trimIndent(),
        )
        val apps = ServiceHallParser.parseApps(appsJson, isFlow = true)
        assertEquals(1, apps.size)
        assertTrue(apps[0].canRunNativeBpm)
        assertEquals("abc123456789", apps[0].processId)

        val lcidJson = json.parseToJsonElement("""{"csz":"f399348f-6977-4460-983a-34521d740662"}""")
        assertEquals("f399348f-6977-4460-983a-34521d740662", ServiceHallParser.parseHolidayLcid(lcidJson))

        val holidayJson = json.parseToJsonElement(
            """
            [
              {
                "PKID": "p1",
                "ND": "2026",
                "XN": "2025-2026学年",
                "FBBT": "2026年清明节离校去向登记",
                "ZT": "待返校",
                "DJRQ": "2026-04-01 至 2026-04-03",
                "DJID": "dj99",
                "XSID": "xs1725"
              }
            ]
            """.trimIndent(),
        )
        val batches = ServiceHallParser.parseHolidayBatches(holidayJson)
        assertEquals(1, batches.size)
        assertTrue(batches[0].canConfirmBack)
        assertFalse(batches[0].canApply)
    }

    @Test
    fun `message center parser strips HTML and parses unified todos`() {
        val msgJson = json.parseToJsonElement(
            """
            {
              "records": [
                {
                  "messageId": "m101",
                  "messageTitle": "请假审批通过通知",
                  "messageContent": "<p>您的<b>请假申请</b>已通过&nbsp;请按时返校</p>",
                  "readStatus": "0",
                  "createTime": "2026-04-10 08:30:00"
                }
              ]
            }
            """.trimIndent(),
        )
        val msgs = MessageCenterParser.parseMessages(msgJson)
        assertEquals(1, msgs.size)
        assertFalse(msgs[0].isRead)
        assertEquals("您的 请假申请 已通过 请按时返校", msgs[0].content)

        val todoJson = json.parseToJsonElement(
            """
            {
              "records": [
                {
                  "itemId": "t1",
                  "itemTitle": "补考缓考申请确认",
                  "appName": "教务事务",
                  "mobileUrl": "https://swzx.japt.com.cn/restfulBpm/#/formRender/run?processId=proc_88990011"
                }
              ]
            }
            """.trimIndent(),
        )
        val todos = MessageCenterParser.parseTodos(todoJson)
        assertEquals(1, todos.size)
        assertEquals("proc_88990011", todos[0].processId)
    }

    @Test
    fun `volunteer parser parses activities signup form and duration report card`() {
        val actJson = json.parseToJsonElement(
            """
            {
              "total": 1,
              "records": [
                {
                  "HDID": "hd001",
                  "HDMC": "校园图书馆义务整理志愿活动",
                  "HDXMMC": "校园服务",
                  "HDJBMC": "校级",
                  "HDZT": "报名中",
                  "HDSJ": "2026-04-18 09:00-11:30",
                  "HDDD": "校图书馆三楼",
                  "FWNR": "协助整理图书并引导自习秩序"
                }
              ]
            }
            """.trimIndent(),
        )
        val acts = VolunteerParser.parseActivities(actJson)
        assertEquals(1, acts.size)
        assertEquals("hd001", acts[0].id)
        assertEquals("报名中", acts[0].status)

        val person = json.parseToJsonElement("""{"xm":"张三","yhbh":"2025000001","lxfs":"13800001111"}""").jsonObject
        val fieldsJson = json.parseToJsonElement(
            """
            [
              {"pkid": "f1", "bmsx": "姓名", "sxlx": "1", "sfbt": "1"},
              {"pkid": "f2", "bmsx": "学号", "sxlx": "1", "sfbt": "1"},
              {"pkid": "f3", "bmsx": "申请理由", "sxlx": "2", "sfbt": "1"}
            ]
            """.trimIndent(),
        )
        val fields = VolunteerParser.parseSignupFields(fieldsJson, person)
        assertEquals(3, fields.size)
        assertEquals("张三", fields[0].initialValue)
        assertEquals("2025000001", fields[1].initialValue)
        assertEquals("2", fields[2].fieldType)

        val reportJson = json.parseToJsonElement(
            """
            {
              "baseDataSource": {"dbdjmc": "一星志愿者", "zxf": "1.5", "fwsc": "24.5", "jlsc": "2.0"},
              "durationDataSource": [
                {"xnxq": "2025-2026学年", "zsc": 16, "dbsc": 20, "dbzt": "未达标"}
              ],
              "serviceDataSource": [
                {"hdmc": "迎新志愿服务", "hdjbmc": "校级", "fwsd": "2025-09-01", "sbsc": "8"}
              ]
            }
            """.trimIndent(),
        )
        val summary = VolunteerParser.parseSummary(reportJson)
        assertNotNull(summary)
        assertEquals("一星志愿者", summary.standardLevel)
        assertEquals("24.5", summary.serviceTotalHours)
        assertEquals(1, summary.terms.size)
        assertEquals(0.8f, summary.terms[0].progressFraction, 0.01f)
        assertEquals(1, summary.serviceItems.size)
    }

    @Test
    fun `swzx client upgrades same-host HTTP redirects to HTTPS without touching other origins`() {
        assertEquals(
            "https://swzx.japt.com.cn/zyfwgl/",
            SwzxAppClient.upgradeSwzxHttps("http://swzx.japt.com.cn/zyfwgl/"),
        )
        assertEquals(
            "https://swzx.japt.com.cn/ydxg/api/test?a=1",
            SwzxAppClient.upgradeSwzxHttps("HTTP://swzx.japt.com.cn/ydxg/api/test?a=1"),
        )
        assertEquals(
            "https://swzx.japt.com.cn/zyfwgl/shiro-cas",
            SwzxAppClient.upgradeSwzxHttps("https://swzx.japt.com.cn/zyfwgl/shiro-cas"),
        )
        assertEquals(
            "http://zhjz.japt.com.cn:14106/",
            SwzxAppClient.upgradeSwzxHttps("http://zhjz.japt.com.cn:14106/"),
        )
    }

    @Test
    fun `campus recharge launcher builds exact Alipay mini-program and search URIs`() {
        assertEquals(
            "alipays://platformapi/startapp?appId=2019030163398604&page=pages%2Findex%2Findex",
            CampusRechargeLauncher.buildWanxiaoWaterElecAlipayUri(),
        )
        assertEquals(
            "alipays://platformapi/startapp?appId=2018090661238647&page=pages%2Frecharge%2Frecharge",
            CampusRechargeLauncher.buildQzxyAlipayRechargeUri(),
        )
        assertEquals(
            "weixin://dl/business/?appid=wx2ded7c2a06ef15ea&path=pages/index/index",
            CampusRechargeLauncher.buildQzxyWechatRechargeUri(),
        )
        assertEquals(
            "alipays://platformapi/startapp?appId=2018072460764274",
            CampusRechargeLauncher.buildQiekjWalletAlipayUri(),
        )
        val orderUri = CampusRechargeLauncher.buildQiekjOrderPayAlipayUri("ORD998877")
        assertTrue(orderUri.startsWith("alipays://platformapi/startapp?appId=2018072460764274&page="))
        assertTrue(orderUri.contains("paymentOrder"))
        assertTrue(orderUri.contains("ORD998877"))

        assertEquals(
            "alipays://platformapi/startapp?appId=2018072460764274&page=pages%2Forder%2ForderList%2ForderList",
            CampusRechargeLauncher.buildQiekjOrderListAlipayUri(),
        )

        val searchUri = CampusRechargeLauncher.buildAlipaySearchUri("完美校园")
        assertTrue(searchUri.startsWith("alipays://platformapi/startapp?appId=20001003&keyword="))
        assertFalse(searchUri.contains(" "))
    }

    @Test
    fun `wanxiao campus card parser extracts total balance, status, and trade ledger accurately`() {
        val baseRaw = """
            {
              "code_": 0,
              "result_": true,
              "body": "{\"_result\":1,\"mainFare\":\"42.35\",\"subsidyFare\":\"10.50\",\"status\":\"1\",\"outid\":\"2025000001\",\"cardNo\":\"88001234\",\"name\":\"张三\",\"nouseDate\":\"2028-07-01\"}"
            }
        """.trimIndent()
        val parsed = WanxiaoCardRepository.parseXykBaseInfo(baseRaw)
        assertEquals(52.85, parsed.totalBalance, 0.001)
        assertEquals(42.35, parsed.mainFare, 0.001)
        assertEquals(10.50, parsed.subsidyFare, 0.001)
        assertEquals("正常", parsed.cardStatus)
        assertEquals("2025000001", parsed.studentId)
        assertEquals("88001234", parsed.cardNo)
        assertEquals("2028-07-01", parsed.validUntil)

        val tradeRaw = """
            {
              "code_": 0,
              "body": {
                "_result": 1,
                "data": [
                  {
                    "journo": "J1001",
                    "accdscrp": "餐费支出",
                    "termName": "二食堂一楼03号机",
                    "opfare": "-12.50",
                    "oddfare": "40.35",
                    "businessopdt": "2026-12-18 12:15:30",
                    "type": 1
                  },
                  {
                    "journo": "J1002",
                    "description": "支付宝充值",
                    "termName": "移动充值终端",
                    "opfare": "+50.00",
                    "oddfare": "52.85",
                    "opdt": "2026-12-17 09:00:00",
                    "flag": 0,
                    "type": 10
                  }
                ]
              }
            }
        """.trimIndent()
        val trades = WanxiaoCardRepository.parseTradeDetail(tradeRaw)
        assertEquals(2, trades.size)
        assertEquals(false, trades[0].isIncome)
        assertEquals(12.50, trades[0].amountYuan, 0.001)
        assertEquals(40.35, trades[0].balanceAfterYuan!!, 0.001)
        assertEquals("校园卡", trades[0].cardTypeText)
        assertEquals("-¥12.50", trades[0].toParsedCardTransaction().amountText)

        assertEquals(true, trades[1].isIncome)
        assertEquals(50.00, trades[1].amountYuan, 0.001)
        assertEquals("虚拟卡", trades[1].cardTypeText)
        assertEquals("+¥50.00", trades[1].toParsedCardTransaction().amountText)

        assertTrue(WanxiaoCardRepository.isAuthExpiredResponse("""{"code_": -1, "message_": "token已失效，请重新登录"}"""))
        assertFalse(WanxiaoCardRepository.isAuthExpiredResponse(baseRaw))
        assertEquals("挂失", WanxiaoCardRepository.mapCardStatus("3"))
    }
}
