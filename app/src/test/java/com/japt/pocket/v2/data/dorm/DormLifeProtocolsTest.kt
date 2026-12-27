package com.japt.pocket.v2.data.dorm

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.japt.pocket.v2.core.qr.QrDecoder
import com.japt.pocket.v2.data.electricity.DailyElectricUse
import com.japt.pocket.v2.data.electricity.ElectricityReading
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.electricity.WanxiaoConfig
import com.japt.pocket.v2.core.crypto.WanxiaoCrypto
import com.japt.pocket.v2.data.qiekj.QiekjActiveRun
import com.japt.pocket.v2.data.qiekj.QiekjCategory
import com.japt.pocket.v2.data.qiekj.QiekjDevice
import com.japt.pocket.v2.data.qiekj.QiekjRepository
import com.japt.pocket.v2.data.qiekj.QiekjSigner
import com.japt.pocket.v2.data.qzxy.QzxyActiveOrder
import com.japt.pocket.v2.data.qzxy.QzxyBleFrame
import com.japt.pocket.v2.data.qzxy.QzxyBleQueryParser
import com.japt.pocket.v2.data.qzxy.QzxyCrypto
import com.japt.pocket.v2.data.qzxy.QzxyDevice
import com.japt.pocket.v2.data.qzxy.QzxyRepository
import com.japt.pocket.v2.data.qzxy.QzxySession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class DormLifeProtocolsTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // ── 1. 完美校园电费协议与耗电统计 ─────────────────────────────────────────

    @Test
    fun `wanxiao RSA-1024 and 3DES-CBC round-trip and password char encryption`() {
        val rsa = WanxiaoCrypto.generateRsa1024()
        val pubBytes = Base64.getDecoder().decode(rsa.publicKeyBase64)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pubBytes))
        val payload = """{"session":"sid_12345","key":"123456789012345678901234"}"""
        val encCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.ENCRYPT_MODE, pubKey)
        }
        val b64 = Base64.getEncoder().encodeToString(encCipher.doFinal(payload.toByteArray(Charsets.UTF_8)))
        assertEquals(payload, WanxiaoCrypto.rsaDecrypt(b64, rsa.privateKey))

        val key24 = "abcdef0123456789ABCDEF01"
        val ct = WanxiaoCrypto.des3EncryptBase64("hello_wanxiao", key24)
        assertEquals("hello_wanxiao", WanxiaoCrypto.des3Decrypt(ct, key24))

        val charEnc = WanxiaoCrypto.encryptPasswordChars("Ab1!", key24)
        assertEquals(4, charEnc.size)
        assertEquals("Ab1!", charEnc.joinToString("") { WanxiaoCrypto.des3Decrypt(it, key24) })

        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            WanxiaoCrypto.sha256Hex("abc"),
        )
    }

    @Test
    fun `wanxiao link parser extracts schoolCode roomVerify and payProId`() {
        val url = "https://h5cloud.17wanxiao.com:18443/CloudPayment/user/getRoomState.do?payProId=25&schoolcode=1342&roomverify=1--3--405"
        val parsed = WanxiaoCrypto.parseWanxiaoLink(url)
        assertEquals("1342", parsed.schoolCode)
        assertEquals("1--3--405", parsed.roomVerify)
        assertEquals("25", parsed.payProId)
    }

    @Test
    fun `electricity parsers decode double-encoded SWAEServlet and cloud room state`() {
        val innerBody = """
            {
              "roomfullname": "北苑5栋-405",
              "modlist": [{
                "odd": "28.45",
                "dayuse": "4.20",
                "weekuselist": [
                  {"daydate": "12-16", "weekday": "周二", "dayuse": "3.8"},
                  {"daydate": "12-17", "weekday": "周三", "dayuse": "4.6"}
                ]
              }]
            }
        """.trimIndent().replace("\n", "")
        val outerJson = """{"code":"0","body":"${innerBody.replace("\"", "\\\"")}"}"""
        val (reading, weekly) = ElectricityRepository.parseSwaeResponse(outerJson, "fallback")
        assertEquals("北苑5栋-405", reading.roomFullName)
        assertEquals(28.45, reading.remainingKwh, 0.001)
        assertEquals(4.20, reading.todayUseKwh!!, 0.001)
        assertEquals(2, weekly.size)
        assertEquals("12-17", weekly[1].dayDate)

        val cloudRaw = """{"returncode":"SUCCESS","quantity":"15.80度","description":"南区2栋-308"}"""
        val cloudReading = ElectricityRepository.parseCloudRoomState(cloudRaw, "fallback")
        assertEquals(15.80, cloudReading.remainingKwh, 0.001)
        assertEquals("南区2栋-308", cloudReading.roomFullName)

        val rooms = ElectricityRepository.parseRoomList("""{"roomlist":[{"id":"101","name":"1栋"},{"id":"102","name":"2栋"}]}""")
        assertEquals(2, rooms.size)
        assertEquals("102", rooms[1].id)

        // 严格匹配学校编码，绝不误把 customerId (如 80442) 当作 schoolCode
        assertEquals("1332", ElectricityRepository.extractStrictSchoolCode("""{"customerId":"80442","customerCode":"1332","name":"测试"}"""))
        assertNull(ElectricityRepository.extractStrictSchoolCode("""{"customerId":"80442"}"""))

        val wxBase = ElectricityRepository.parseWxBaseInfo(
            """{"code_":0,"data":{"customerCode":"1342","customerName":"吉安职业技术学院","stuNo":"2025000001","customerId":"80442"}}""",
        )
        assertEquals("1342", wxBase.schoolCode)
        assertEquals("吉安职业技术学院", wxBase.schoolName)
        assertEquals("2025000001", wxBase.studentAccount)

        val hidden = ElectricityRepository.extractHiddenInputs(
            """<input type="hidden" id="hostCustomerCode" value="1332"><input type="hidden" name="payUserIdNum" value="2025000001">""",
        )
        assertEquals("1332", hidden["hostCustomerCode"])
        assertEquals("2025000001", hidden["payUserIdNum"])

        val (payId, projLabels) = ElectricityRepository.parseSelfPayProjects(
            """{"payprolist":[{"id":"101","payproname":"校园网费","txcode":"net"},{"id":"1104","payproname":"用电支出","txcode":"elecdetails"}]}""",
        )
        assertEquals("1104", payId)
        assertEquals(2, projLabels.size)

        val histRooms = ElectricityRepository.extractCloudHistoryRooms(
            """<li onclick="clickHistoryRoom(this)" name="1-3--405">北苑3栋405</li>""",
        )
        assertEquals(1, histRooms.size)
        assertEquals("1-3--405", histRooms[0].id)

        val html = """<a href="selectPayProject.do?txcode=water&payProId=99">水费</a><a href="selectPayProject.do?txcode=elecdetails&interurl=elecdetails&payProId=1104">用电支出</a>"""
        assertEquals("1104", ElectricityRepository.extractElecPayProIdFromHtml(html))
    }

    @Test
    fun `electricity getbindroom parses multi-room meters and filters out water meters`() {
        val innerMulti = """
            {
              "result": "0",
              "existflag": "2",
              "roomlist": [
                {
                  "roomverify": "1-2--301",
                  "roomfullname": "北苑2栋301照明",
                  "detaillist": [
                    {"odd": "99.0", "businesstype": "1", "devicename": "CJ/T188水表"},
                    {"odd": "42.5", "use": "120.0", "status": "1", "businesstype": "0", "devicename": "DDS1351电控"}
                  ]
                },
                {
                  "roomverify": "1-2--301-ac",
                  "roomfullname": "北苑2栋301空调",
                  "detaillist": [
                    {"odd": "8.2", "status": "1", "businesstype": "0"}
                  ]
                }
              ]
            }
        """.trimIndent().replace("\n", "")
        val multiRaw = """{"code_":0,"result_":"true","body":"${innerMulti.replace("\"", "\\\"")}"}"""
        val meters = ElectricityRepository.parseGetBindRoomResponse(multiRaw)
        assertEquals(2, meters.size)
        assertEquals("北苑2栋301照明", meters[0].roomName)
        assertEquals(42.5, meters[0].remainingKwh!!, 0.001)
        assertEquals("正常送电", meters[0].statusLabel)
        assertEquals(8.2, meters[1].remainingKwh!!, 0.001)

        // Single room object (existflag=1, no roomlist array)
        val innerSingle = """{"result":"0","existflag":"1","roomverify":"9-101","roomfullname":"3栋101","detaillist":[{"odd":"18.6","businesstype":"0"}]}"""
        val singleRaw = """{"code_":0,"result_":"true","body":"${innerSingle.replace("\"", "\\\"")}"}"""
        val single = ElectricityRepository.parseGetBindRoomResponse(singleRaw)
        assertEquals(1, single.size)
        assertEquals(18.6, single[0].remainingKwh!!, 0.001)

        // JAPT 3109 real h5_getstuindexpage structure: both DDS1354 electric meter + MBUS water meter
        val japtBody = """
            {
              "result": "0",
              "roomfullname": "10号学生公寓-10603",
              "roomverify": "99-10--24-10603",
              "modlist": [
                {
                  "bussnesstype": 0,
                  "devicename": "DDS1354|DDS1351电表",
                  "odd": 37.54,
                  "todayuse": 2.64,
                  "price": "0.62",
                  "linestatus": [{"desc": "第一路:第一路一般送电"}],
                  "weekuselist": [
                    {"daydate": "12-16", "weekday": "星期三", "dayuse": 4.18},
                    {"daydate": "12-17", "weekday": "星期四", "dayuse": 5.18}
                  ]
                },
                {
                  "bussnesstype": 1,
                  "devicename": "MBUS预付费水表",
                  "odd": 763.2,
                  "todayuse": 0,
                  "price": "2.2",
                  "linestatus": [{"desc": "一般开阀"}]
                }
              ]
            }
        """.trimIndent().replace("\n", "")
        val japtRaw = """{"code_":0,"result_":"true","body":"${japtBody.replace("\"", "\\\"")}"}"""
        val parsed = ElectricityRepository.parseSwaeIndexResult(japtRaw, "fallback")
        assertEquals(37.54, parsed.reading.remainingKwh, 0.001)
        assertEquals(2.64, parsed.reading.todayUseKwh!!, 0.001)
        assertEquals(0.62, parsed.reading.unitPriceYuan!!, 0.001)
        assertEquals("第一路一般送电", parsed.reading.lineStatusLabel)
        assertEquals(2, parsed.weekly.size)
        assertNotNull(parsed.waterMeter)
        assertEquals(763.2, parsed.waterMeter!!.remainingTons, 0.001)
        assertEquals(2.2, parsed.waterMeter!!.unitPriceYuan!!, 0.001)
        assertEquals("一般开阀", parsed.waterMeter!!.statusLabel)
    }

    @Test
    fun `electricity dailyAverageKwh ignores recharge spikes and computes days left`() {
        val dayMs = 86_400_000L
        val base = 1_700_000_000_000L
        val history = listOf(
            ElectricityReading(base, "2026-12-10", 30.0),
            ElectricityReading(base + dayMs, "2026-12-11", 25.0),       // -5 kWh in 1 day
            ElectricityReading(base + 2 * dayMs, "2026-12-12", 125.0), // +100 kWh recharge (must be ignored!)
            ElectricityReading(base + 3 * dayMs, "2026-12-13", 120.0), // -5 kWh in 1 day
        )
        val snap = ElectricitySnapshot(
            config = WanxiaoConfig(schoolCode = "1342", roomVerify = "501", lowBalanceThreshold = 10.0),
            latest = history.last(),
            history = history,
        )
        val avg = snap.dailyAverageKwh()
        assertNotNull(avg)
        assertEquals(5.0, avg!!, 0.01)
        assertEquals(24, snap.estimatedDaysLeft())
        assertFalse(snap.isLowBalance)

        // When weekly daily uses exist, they take priority
        val snapWeekly = snap.copy(
            latest = history.last().copy(remainingKwh = 8.0),
            weeklyDailyUses = listOf(
                DailyElectricUse("12-15", "周一", 4.0),
                DailyElectricUse("12-16", "周二", 4.0),
            ),
        )
        assertEquals(4.0, snapWeekly.dailyAverageKwh()!!, 0.01)
        assertEquals(2, snapWeekly.estimatedDaysLeft())
        assertTrue(snapWeekly.isLowBalance)

        val merged = ElectricityRepository.mergeHistory(
            history,
            ElectricityReading(base + 3 * dayMs + 3600_000L, "2026-12-13", 118.5),
        )
        assertEquals(4, merged.size)
        assertEquals(118.5, merged.last().remainingKwh, 0.001)
    }

    // ── 2. 趣智热水签名、BLE 帧与贴纸 MAC 解析 ──────────────────────────────

    @Test
    fun `qzxy crypto password smsSecret and nested BLE signatures`() {
        // RFC 1321: MD5("abc") = 900150983cd24fb0d6963f7d28e17f72 -> last 10 uppercase = 7D28E17F72
        assertEquals("7D28E17F72", QzxyCrypto.encryptPassword("abc"))
        assertEquals(QzxyCrypto.md5Hex("1380000klcx"), QzxyCrypto.smsSecret("13800000000"))

        assertEquals("AABBCCDDEEFF", QzxyCrypto.normalizeMacPlain("aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", QzxyCrypto.normalizeMacColon("aabb-ccdd-eeff"))
        assertNull(QzxyCrypto.normalizeMacPlain("ZZ1122334455"))
        assertEquals("050a", QzxyCrypto.macType(5, 10))

        // Verify case normalization on xfData for BLE upload signature
        val sigUpper = QzxyCrypto.signBleUpload("LC001", "13800000000", "AABBCC")
        val sigLower = QzxyCrypto.signBleUpload("LC001", "13800000000", "aabbcc")
        assertNotNull(sigUpper)
        assertEquals(sigLower, sigUpper)
        assertNull(QzxyCrypto.klcxkjSign("", "abc"))
    }

    @Test
    fun `qzxy BLE compat auth overrides phoneSystem and version without mutating base auth`() {
        val session = QzxySession(
            loginCode = "LC_TEST",
            userId = "1001",
            accountId = "2001",
            projectId = "52",
            telephone = "13800000000",
            projectAccounts = mapOf("52" to "2001", "71" to "3002"),
        )
        val base = session.authFields(targetProjectId = "71")
        val compat = session.bleCompatAuthFields(targetProjectId = "71")

        assertEquals("android", base["phoneSystem"])
        assertEquals("6.5.28", base["version"])
        assertEquals("ios", compat["phoneSystem"])
        assertEquals("6.5.34", compat["version"])
        assertEquals("71", compat["projectId"])
        assertEquals("3002", compat["accountId"])
        assertEquals("LC_TEST", compat["loginCode"])

        val dev = QzxyDevice(
            deviceId = "3145",
            deviceName = "10栋603花洒",
            snCode = "00158304D300",
            macPlain = "00158304D300",
            projectId = "71",
            bigTypeId = 4,
            smallTypeId = 1,
            isBle = true,
        )
        val rateFields = QzxyRepository.buildBleRateOrderFields(
            device = dev,
            macType = "0033",
            protocolType = "",
            randomNumberLower = "DEADBEEF",
            signature = "sig123",
        )
        assertEquals("deadbeef", rateFields["randomNumber"])
        assertEquals("00158304D300", rateFields["macAddress"])

        val uploadFields = QzxyRepository.buildBleUploadFields(
            protocolType = "0A",
            randomNumberLower = "ABCD",
            xfDataLower = "80AABB",
            signature = "sig456",
        )
        assertEquals("abcd", uploadFields["randomNumber"])
        assertEquals("80aabb", uploadFields["xfData"])

        // Business error message must not be prefixed with "数据解析异常："
        assertEquals(
            "系统版本错误,请更新到最新版本",
            AppError.Business("系统版本错误,请更新到最新版本").toUserMessage(),
        )
        assertEquals(
            "数据解析异常：响应非 JSON 格式",
            AppError.Parse("响应非 JSON 格式").toUserMessage(),
        )
    }

    @Test
    fun `qzxy AES clData decryption MAC conversion and active order serialization`() {
        val aesKey = SecretKeySpec("20210118klcx@002".toByteArray(Charsets.US_ASCII), "AES")
        val pkcsCipher = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, aesKey)
        }
        val b64 = Base64.getEncoder().encodeToString(
            pkcsCipher.doFinal("20261219-8001AABBCCDD".toByteArray(Charsets.UTF_8)),
        )
        assertEquals("20261219-8001AABBCCDD", QzxyCrypto.decryptClDataRaw(b64))
        assertEquals("8001AABBCCDD", QzxyCrypto.decryptBleWriteBackHex(b64))
        assertNull(QzxyCrypto.decryptBleWriteBackHex(""))

        // Zero-padded payload (matching native C-string behavior)
        val zeroPadded = ByteArray(32).apply {
            val bytes = "ok-11223344".toByteArray(Charsets.UTF_8)
            System.arraycopy(bytes, 0, this, 0, bytes.size)
        }
        val noPadCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, aesKey)
        }
        val zeroB64 = Base64.getEncoder().encodeToString(noPadCipher.doFinal(zeroPadded))
        assertEquals("11223344", QzxyCrypto.decryptBleWriteBackHex(zeroB64))

        // Broadcast <-> Ledger MAC conversion
        assertEquals("00158304D300", QzxyCrypto.publicAddressOf("C0:15:83:04:D3:00"))
        assertNull(QzxyCrypto.publicAddressOf("00:15:83:04:D3:00"))
        assertEquals("C0158304D300", QzxyCrypto.connectAddressFor("00158304D300"))
        assertEquals("C47F0EDDD7C0", QzxyCrypto.connectAddressFor("C4:7F:0E:DD:D7:C0"))
        val variants = QzxyCrypto.macLookupVariants("C0158304D300")
        assertEquals("C0:15:83:04:D3:00", variants[0])
        assertEquals("00158304d300", variants[1])

        // Active order persistence round-trip
        val active = QzxyActiveOrder(
            device = QzxyDevice(
                deviceId = "99",
                deviceName = "宿舍花洒",
                snCode = "00158304D300",
                macPlain = "00158304D300",
                isBle = true,
            ),
            orderNo = "ORD001",
            startedAtMillis = 1_700_000_000_000L,
            viaBle = true,
            bleConsumeDate = "20261219140000",
            bleProtocolType = "0A",
            bleRandomNumber = "deadbeef",
            bleConnectMac = "C0158304D300",
        )
        assertEquals("C0158304D300", active.device.bleConnectMac)
        val encoded = json.encodeToString(active)
        val decoded = json.decodeFromString(QzxyActiveOrder.serializer(), encoded)
        assertEquals(active, decoded)
    }

    @Test
    fun `qzxy BLE frame build wire round-trip CRC verification and query parser`() {
        val payload = byteArrayOf(0x01, 0x02, 0x7F, 0xAA.toByte())
        val frame = QzxyBleFrame.build(0x21, payload)
        assertTrue(QzxyBleFrame.verify(frame))
        assertEquals(0x21, QzxyBleFrame.cmdOf(frame))
        assertArrayEquals(payload, QzxyBleFrame.payloadOf(frame))

        val wire = QzxyBleFrame.toWire(frame)
        assertEquals('#'.code, wire.first().toInt())
        assertEquals('\n'.code, wire.last().toInt())
        val parsedFrame = QzxyBleFrame.parseWire(wire)
        assertNotNull(parsedFrame)
        assertArrayEquals(frame, parsedFrame)

        // Corrupt CRC byte -> must fail verification
        val corrupted = frame.copyOf()
        corrupted[corrupted.size - 2] = (corrupted[corrupted.size - 2].toInt() xor 0xFF).toByte()
        assertFalse(QzxyBleFrame.verify(corrupted))

        // 28-byte short query state payload
        val p28 = ByteArray(28)
        p28[0] = 0x80.toByte()
        p28[19] = 0x02
        p28[21] = 0x1A
        p28[22] = 0x2B
        p28[23] = 0x05
        p28[24] = 0x09
        val q28 = QzxyBleQueryParser.parse(p28)
        assertNotNull(q28)
        assertEquals("", q28!!.protocolType)
        assertEquals("1A2B", q28.randomNumber)
        assertEquals(2, q28.state)
        assertEquals(5, q28.devType)
        assertEquals(9, q28.a1)

        // 31-byte long query state payload
        val p31 = ByteArray(31)
        p31[0] = 0x80.toByte()
        p31[19] = 0x0A
        p31[24] = 0xDE.toByte()
        p31[25] = 0xAD.toByte()
        p31[26] = 0xBE.toByte()
        p31[27] = 0xEF.toByte()
        p31[28] = 0x01
        p31[29] = 0x04
        p31[30] = 0x07
        val q31 = QzxyBleQueryParser.parse(p31)
        assertNotNull(q31)
        assertEquals("0A", q31!!.protocolType)
        assertEquals("DEADBEEF", q31.randomNumber)
        assertEquals(1, q31.state)
        assertEquals(4, q31.devType)
        assertEquals(7, q31.a1)
    }

    @Test
    fun `qr decoder extracts qzxy MAC from comma sticker colon MAC and URL`() {
        assertEquals("A1B2C3D4E5F6", QrDecoder.parseQzxyMac("1001,2,a1b2c3d4e5f6"))
        assertEquals("A1B2C3D4E5F6", QrDecoder.parseQzxyMac("a1:b2:c3:d4:e5:f6"))
        assertEquals("A1B2C3D4E5F6", QrDecoder.parseQzxyMac("https://qzxy.example/dev?mac=A1-B2-C3-D4-E5-F6"))
        assertNull(QrDecoder.parseQzxyMac("not-a-mac"))
    }

    @Test
    fun `qr decoder decodes dot-matrix LCD QR code with white pixel grid gaps`() {
        val payload = "https://h5.qiekj.com/skip?SN=869108068190652"
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0)
        // 模拟暗环境饮水机蓝白点阵 LCD 屏：外围黑壳(15)、屏幕白底(225)、每个二维码模块拆成带白色网格缝的离散像素点(125)。
        val cellPx = 8
        val lcdW = matrix.width * cellPx + 80
        val lcdH = matrix.height * cellPx + 80
        val frameW = lcdW + 160
        val frameH = lcdH + 220
        val y = ByteArray(frameW * frameH) { 15.toByte() }
        val lcdLeft = (frameW - lcdW) / 2
        val lcdTop = (frameH - lcdH) / 2
        for (py in lcdTop until lcdTop + lcdH) {
            val row = py * frameW
            for (px in lcdLeft until lcdLeft + lcdW) {
                y[row + px] = 225.toByte()
            }
        }
        val qrLeft = lcdLeft + 40
        val qrTop = lcdTop + 40
        for (my in 0 until matrix.height) {
            for (mx in 0 until matrix.width) {
                if (!matrix[mx, my]) continue
                // 每个模块内部保留 2px 白色点阵网格缝，常规未滤波 ZXing 会拒识，暗像素桥接滤波后应稳定解出。
                for (dy in 1 until cellPx - 1) {
                    val py = qrTop + my * cellPx + dy
                    val row = py * frameW
                    for (dx in 1 until cellPx - 1) {
                        val px = qrLeft + mx * cellPx + dx
                        y[row + px] = 125.toByte()
                    }
                }
            }
        }
        val decoded = QrDecoder.decodeCameraFrame(y, frameW, frameH, frameW, rotationDegrees = 90)
        assertEquals(payload, decoded)
    }

    // ── 3. 胖乖生活签名、扫码识别与 JSON 解析 ─────────────────────────────────

    @Test
    fun `qiekj signer computes SHA-256 request and order risk signatures`() {
        val s1 = QiekjSigner.signRequest("/user/info", "1700000000000", "tok_abc")
        val s2 = QiekjSigner.signRequest("user/info", "1700000000000", "tok_abc")
        assertEquals(64, s1.length)
        assertEquals(s1, s2)

        val risk1 = QiekjSigner.signOrderRisk("/goods/water/unlock", "04", "861234567890", "0", "0", "1700000000000", "tok_abc")
        val risk2 = QiekjSigner.signOrderRisk("goods/water/unlock", "04", "861234567890", "0", "0", "1700000000000", "tok_abc")
        val riskShower = QiekjSigner.signOrderRisk("/goods/shower/unlock", "08", "861234567890", "0", "0", "1700000000000", "tok_abc")
        assertEquals(64, risk1.length)
        assertEquals(risk1, risk2)
        assertTrue(risk1 != riskShower)
        assertTrue(risk1.all { it in "0123456789abcdef" })
    }

    @Test
    fun `qiekj scan parser handles URL params raw SN and login migration code`() {
        val login = QiekjSigner.parseScanInput("qiekj-login:1|eyJhbGciOiJIUzI1NiJ9.payload")
        assertEquals("eyJhbGciOiJIUzI1NiJ9.payload", login.loginToken)

        val url = QiekjSigner.parseScanInput("https://m.qiekj.com/scan?NQT=N12345&SN=SN998877&IMEI=86001122")
        assertTrue(url.isValidDevice)
        assertEquals("N12345", url.nqt)
        assertEquals("SN998877", url.sn)
        assertEquals("86001122", url.imei)

        val rawSn = QiekjSigner.parseScanInput("QE2026001122")
        assertTrue(rawSn.isValidDevice)
        assertEquals("QE2026001122", rawSn.sn)

        val nestedEncoded = QiekjSigner.parseScanInput(
            "alipays://platformapi/startapp?appId=2021001100&query=NQT%3DN998877%26SN%3DS112233",
        )
        assertTrue(nestedEncoded.isValidDevice)
        assertTrue(nestedEncoded.hasExplicitParams)
        assertEquals("N998877", nestedEncoded.nqt)
        assertEquals("S112233", nestedEncoded.sn)

        val shortTail = QiekjSigner.parseScanInput("https://em.qiekj.com/scan/ABC123456/")
        assertTrue(shortTail.isValidDevice)
        assertTrue(shortTail.fromUrlTail)
        assertEquals("ABC123456", shortTail.sn)

        assertFalse(QiekjSigner.parseScanInput("hi").isValidDevice)
    }

    @Test
    fun `qiekj repository parsers decode devices skus and orders`() {
        val devEl = json.parseToJsonElement(
            """
            {
              "list": [
                {
                  "goodsId": "g1",
                  "goodsName": "1栋2楼直饮水",
                  "categoryCode": "04",
                  "sn": "SN01",
                  "parentPointName": "1栋",
                  "childPointName": "2楼东"
                },
                {
                  "goodsId": "g2",
                  "goodsName": "滚筒洗衣机03",
                  "categoryCode": "00"
                }
              ]
            }
            """.trimIndent(),
        )
        val devices = QiekjRepository.parseDeviceList(devEl)
        assertEquals(2, devices.size)
        assertEquals(QiekjCategory.WATER, devices[0].category)
        assertFalse(devices[0].category.isPrepay)
        assertEquals("1栋 · 2楼东", devices[0].locationLabel)
        assertEquals(QiekjCategory.WASH, devices[1].category)
        assertTrue(devices[1].category.isPrepay)

        val skuEl = json.parseToJsonElement(
            """[{"skuId":"s1","name":"标准洗","price":"3.00","time":"35分钟"}]""",
        )
        val skus = QiekjRepository.parseSkus(skuEl)
        assertEquals(1, skus.size)
        assertEquals("3.00", skus[0].priceYuan)
        assertEquals("35分钟", skus[0].durationLabel)

        // Metered water SKU: numeric 64-bit skuId + nested extAttr.level[0].price + scanAvailable
        val waterDet = json.parseToJsonElement(
            """{"goodsId":"g1","categoryCode":"04","extAttr":{"flowmeter":1}}""",
        ) as kotlinx.serialization.json.JsonObject
        val unit = QiekjRepository.resolveMeteredUnit(waterDet, QiekjCategory.WATER)
        assertEquals("/L", unit)
        val waterSkuEl = json.parseToJsonElement(
            """[{"skuId":9007199254740993,"name":"热水","price":"0.04","scanAvailable":true,"extAttr":"{\"level\":[{\"price\":\"0.28\"}]}"},{"skuId":9007199254740994,"name":"温水","price":"0.02","scanAvailable":false}]""",
        )
        val waterSkus = QiekjRepository.parseSkus(waterSkuEl, meteredUnit = unit)
        assertEquals(2, waterSkus.size)
        assertEquals("9007199254740993", waterSkus[0].skuId)
        assertEquals("0.28", waterSkus[0].priceYuan)
        assertEquals("/L", waterSkus[0].billingUnit)
        assertTrue(waterSkus[0].available)
        assertFalse(waterSkus[1].available)

        // code=2128 unpaid order extraction from /goods/normal/skus
        val unpaidEnvelope = json.parseToJsonElement(
            """{"code":2128,"msg":"您有未支付的订单","data":{"incompleteOrderNo":"ORD_UNPAID_1","incompleteOrderId":"ID_99"}}""",
        ) as kotlinx.serialization.json.JsonObject
        val unpaid = QiekjRepository.extractUnpaidOrder(
            unpaidEnvelope,
            QiekjDevice(goodsId = "g1", goodsName = "1栋2楼直饮水", categoryCode = "04"),
        )
        assertNotNull(unpaid)
        assertEquals("ORD_UNPAID_1", unpaid!!.orderNo)
        assertEquals("ID_99", unpaid.orderId)

        val okEnvelope = json.parseToJsonElement("""{"code":0,"data":[]}""") as kotlinx.serialization.json.JsonObject
        assertNull(QiekjRepository.extractUnpaidOrder(okEnvelope, QiekjDevice(goodsId = "g1", goodsName = "水机")))

        // Active water run serialization round-trip
        val run = QiekjActiveRun(
            device = QiekjDevice(goodsId = "g1", goodsName = "1栋2楼直饮水", categoryCode = "04", imei = "8600"),
            skuId = "9007199254740993",
            orderNo = "ORD_WATER_1",
            startedAtMillis = 1_700_000_000_000L,
        )
        assertEquals(run, json.decodeFromString(QiekjActiveRun.serializer(), json.encodeToString(run)))

        val ordEl = json.parseToJsonElement(
            """{"records":[{"id":"o1","orderNo":"NO2026","machineName":"滚筒洗衣机03","machineFunctionName":"标准洗","payPrice":"3.00","createTime":"2026-12-18 19:00"}]}""",
        )
        val orders = QiekjRepository.parseOrders(ordEl)
        assertEquals(1, orders.size)
        assertEquals("NO2026", orders[0].orderNo)
        assertEquals("3.00", orders[0].payPrice)
    }
}
