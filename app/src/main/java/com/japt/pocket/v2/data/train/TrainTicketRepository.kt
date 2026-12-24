package com.japt.pocket.v2.data.train

import android.content.Context
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.NetworkClientFactory
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.domain.traffic.TrainQueryException
import com.japt.pocket.v2.domain.traffic.TrainQueryGateway
import com.japt.pocket.v2.domain.traffic.TrainStation
import com.japt.pocket.v2.domain.traffic.TrainTicket
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 12306 公众余票查询仓库。
 *
 * 只进行只读的公众查询，不登录 12306、不保存乘客信息、不发起下单。
 * 独立的 [MemoryCookieJar] 仅保存 12306 为初始化页面下发的匿名会话 Cookie。
 * 刷新路径由初始化页动态发现；若会话或路径失效，会清理匿名会话后有限重试一次。
 */
@Singleton
class TrainTicketRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : TrainQueryGateway {
    private val cookieJar = MemoryCookieJar()
    private val client: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NetworkClientFactory.trainClient(cookieJar)
    }
    private val sessionMutex = Mutex()

    @Volatile
    private var queryPath: String? = null

    private val stations: List<TrainStation> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        context.assets.open(STATION_ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
            TrainTicketParser.parseStationIndex(reader.readText())
        }
    }

    private val stationNames: Map<String, String> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        stations.associate { it.telecode to it.name }
    }

    /** 内置的 3423 个客运站索引，首次读取后缓存在内存中。 */
    override suspend fun loadStations(): List<TrainStation> = withContext(Dispatchers.IO) { stations }

    /**
     * 查询指定日期的余票。同一仓库实例的匿名会话刷新与查询串行执行，避免初始化 Cookie
     * 相互覆盖。网络异常与接口错误转为用户可理解的 [TrainQueryException]。
     */
    override suspend fun search(
        date: LocalDate,
        fromStation: TrainStation,
        toStation: TrainStation,
        studentTicket: Boolean,
    ): List<TrainTicket> = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            var lastFormatError: TrainPayloadFormatException? = null
            repeat(2) { attempt ->
                try {
                    val path = ensureQueryPathLocked(forceRefresh = attempt > 0)
                    val url = "https://$HOST/otn/$path".toHttpUrlOrNull()
                        ?.newBuilder()
                        ?.addQueryParameter("leftTicketDTO.train_date", date.toString())
                        ?.addQueryParameter("leftTicketDTO.from_station", fromStation.telecode)
                        ?.addQueryParameter("leftTicketDTO.to_station", toStation.telecode)
                        ?.addQueryParameter("purpose_codes", if (studentTicket) "0X00" else "ADULT")
                        ?.build()
                        ?: throw TrainQueryException("车票查询地址无效，请稍后重试")
                    val request = Request.Builder()
                        .url(url)
                        .header("Accept", "application/json, text/javascript, */*; q=0.01")
                        .header("Referer", "https://$HOST/otn/leftTicket/init?linktypeid=dc")
                        .header("X-Requested-With", "XMLHttpRequest")
                        .build()
                    val payload = executeText(request)
                    return@withLock TrainTicketParser.parseTickets(payload, stationNames)
                } catch (e: TrainPayloadFormatException) {
                    // 网页错误页、status=false 或接口改版：丢弃匿名会话和旧路径后再试一次。
                    lastFormatError = e
                    cookieJar.clear()
                    queryPath = null
                }
            }
            throw TrainQueryException("12306 未返回可查询的车次，请检查出发日期、站点后重试", lastFormatError)
        }
    }

    private suspend fun ensureQueryPathLocked(forceRefresh: Boolean): String {
        val cached = queryPath
        if (!forceRefresh && cached != null && cookieJar.hasCookiesFor(HOST)) return cached
        if (forceRefresh) {
            cookieJar.clear()
            queryPath = null
        }
        val initRequest = Request.Builder()
            .url("https://$HOST/otn/leftTicket/init?linktypeid=dc")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Referer", "https://$HOST/")
            .build()
        val html = executeText(initRequest)
        val discovered = TrainTicketParser.parseInitQueryPath(html)
            ?: throw TrainPayloadFormatException("unable to discover query path")
        queryPath = discovered
        return discovered
    }

    private suspend fun executeText(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        TrainQueryException("连接铁路12306失败：${TransportFailure.userReason(e)}", e),
                    )
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!continuation.isActive) return
                    try {
                        if (!response.isSuccessful) {
                            throw TrainQueryException("铁路12306暂时无响应（${response.code}），请稍后重试")
                        }
                        val body = response.body?.string().orEmpty()
                        if (continuation.isActive) continuation.resume(body)
                    } catch (e: TrainQueryException) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    } catch (e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                TrainQueryException("读取铁路12306响应失败：${TransportFailure.userReason(e)}", e),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    }
                }
            }
        })
    }

    private companion object {
        const val HOST = "kyfw.12306.cn"
        const val STATION_ASSET = "train_stations.tsv"
    }
}
