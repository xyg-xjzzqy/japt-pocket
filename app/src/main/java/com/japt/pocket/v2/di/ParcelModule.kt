package com.japt.pocket.v2.di

import android.content.Context
import com.aggapp.platform.pdd.PddAntiContent
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 取快递模块的 Hilt 装配。
 *
 * @Module/@InstallIn 只允许出现在 di 层；取快递的仓库、会话与平台凭据提供者本身仍位于
 * feature/parcel/data，继续由 Hilt 构造注入，这里只承接原 ParcelModule 的框架装配。
 */
@Module
@InstallIn(SingletonComponent::class)
object ParcelModule {
    @Provides
    @Singleton
    fun providePddAntiContent(@ApplicationContext context: Context): PddAntiContent =
        PddAntiContent(context)
}
