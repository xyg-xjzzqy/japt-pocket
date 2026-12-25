package com.japt.pocket.v2.di

// Application composition root：只有这里可以把 core 基础设施、data 实现与 Room 数据库装配到一起。

import android.content.Context
import androidx.room.Room
import com.japt.pocket.v2.core.crypto.AndroidKeystoreCipher
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.network.BpmCookies
import com.japt.pocket.v2.core.network.BpmHttp
import com.japt.pocket.v2.core.network.BpmProbeHttp
import com.japt.pocket.v2.core.network.CasHttp
import com.japt.pocket.v2.core.network.LibCookies
import com.japt.pocket.v2.core.network.LibHttp
import com.japt.pocket.v2.core.network.LibProbeHttp
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.NetworkClientFactory
import com.japt.pocket.v2.core.network.PortalCookies
import com.japt.pocket.v2.core.network.PortalHttp
import com.japt.pocket.v2.core.network.PortalProbeHttp
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.core.network.ZfCookies
import com.japt.pocket.v2.core.network.ZfHttp
import com.japt.pocket.v2.core.network.ZfProbeHttp
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.AppDatabase
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.ScheduleDao
import com.japt.pocket.v2.data.notification.BackgroundPollPort
import com.japt.pocket.v2.data.notification.ExamReminderSyncPort
import com.japt.pocket.v2.data.widget.WidgetAccountGuard
import com.japt.pocket.v2.domain.auth.AccountChangeGuard
import com.japt.pocket.v2.widgets.AndroidBackgroundPollCoordinator
import com.japt.pocket.v2.widgets.AndroidExamReminderSync
import com.japt.pocket.v2.widgets.AndroidWidgetAccountGuard
import com.japt.pocket.v2.data.widget.ParcelWidgetPublisher
import com.japt.pocket.v2.widgets.ParcelWidgetSync
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CoreProvidesModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideCampusClock(): Clock = Clock.system(CampusTime.ZONE)

    @Provides @Singleton @ZfCookies
    fun provideZfCookies(tokenStore: TokenStore): MemoryCookieJar = MemoryCookieJar(
        loadPersisted = { tokenStore.zfCookiesJson },
        savePersisted = { tokenStore.zfCookiesJson = it },
    )

    @Provides @Singleton @PortalCookies
    fun providePortalCookies(tokenStore: TokenStore): MemoryCookieJar = MemoryCookieJar(
        loadPersisted = { tokenStore.portalCookiesJson },
        savePersisted = { tokenStore.portalCookiesJson = it },
    )

    @Provides @Singleton @LibCookies
    fun provideLibCookies(tokenStore: TokenStore): MemoryCookieJar = MemoryCookieJar(
        loadPersisted = { tokenStore.libCookiesJson },
        savePersisted = { tokenStore.libCookiesJson = it },
    )

    @Provides @Singleton @BpmCookies
    fun provideBpmCookies(tokenStore: TokenStore): MemoryCookieJar = MemoryCookieJar(
        loadPersisted = { tokenStore.bpmCookiesJson },
        savePersisted = { tokenStore.bpmCookiesJson = it },
    )

    @Provides @Singleton @CasHttp
    fun provideCasHttp(): OkHttpClient = NetworkClientFactory.casClient()

    @Provides @Singleton @WebHttp
    fun provideWebHttp(): OkHttpClient = NetworkClientFactory.webClient()

    @Provides @Singleton @ZfHttp
    fun provideZfHttp(@ZfCookies jar: MemoryCookieJar): OkHttpClient =
        NetworkClientFactory.zfClient(jar)

    @Provides @Singleton @ZfProbeHttp
    fun provideZfProbeHttp(@ZfCookies jar: MemoryCookieJar): OkHttpClient =
        NetworkClientFactory.zfProbeClient(jar)

    @Provides @Singleton @PortalHttp
    fun providePortalHttp(@PortalCookies jar: MemoryCookieJar): OkHttpClient =
        NetworkClientFactory.portalClient(jar)

    @Provides @Singleton @PortalProbeHttp
    fun providePortalProbeHttp(@PortalHttp portalHttp: OkHttpClient): OkHttpClient =
        portalHttp.newBuilder().followRedirects(false).build()

    @Provides @Singleton @LibHttp
    fun provideLibHttp(@LibCookies jar: MemoryCookieJar): OkHttpClient =
        NetworkClientFactory.libraryClient(jar)

    @Provides @Singleton @LibProbeHttp
    fun provideLibProbeHttp(@LibHttp libHttp: OkHttpClient): OkHttpClient =
        libHttp.newBuilder().followRedirects(false).build()

    @Provides @Singleton @BpmHttp
    fun provideBpmHttp(@BpmCookies jar: MemoryCookieJar): OkHttpClient =
        NetworkClientFactory.bpmClient(jar)

    @Provides @Singleton @BpmProbeHttp
    fun provideBpmProbeHttp(@BpmHttp bpmHttp: OkHttpClient): OkHttpClient =
        bpmHttp.newBuilder().followRedirects(false).build()

    @Provides
    @Singleton
fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase =
    Room.databaseBuilder(context, AppDatabase::class.java, "japt_pocket_v2.db")
        .build()

    @Provides
    fun provideEncryptedCacheDao(db: AppDatabase): EncryptedCacheDao = db.encryptedCacheDao()

    @Provides
    fun provideScheduleDao(db: AppDatabase): ScheduleDao = db.scheduleDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CoreBindsModule {

    @Binds
    @Singleton
    abstract fun bindTextCipher(impl: AndroidKeystoreCipher): TextCipher

    /**
     * 业务层通过 data 层端口发布快递快照；Android AppWidget 适配器在装配根接入。
     * feature 不直接依赖 widgets，平台组件也不反向依赖业务页面。
     */
    @Binds
    @Singleton
    abstract fun bindParcelWidgetPublisher(impl: ParcelWidgetSync): ParcelWidgetPublisher

    @Binds
    @Singleton
    abstract fun bindWidgetAccountGuard(impl: AndroidWidgetAccountGuard): WidgetAccountGuard

    @Binds
    @Singleton
    abstract fun bindAccountChangeGuard(impl: AndroidWidgetAccountGuard): AccountChangeGuard

    @Binds
    @Singleton
    abstract fun bindExamReminderSyncPort(impl: AndroidExamReminderSync): ExamReminderSyncPort

    @Binds
    @Singleton
    abstract fun bindBackgroundPollPort(impl: AndroidBackgroundPollCoordinator): BackgroundPollPort
}
