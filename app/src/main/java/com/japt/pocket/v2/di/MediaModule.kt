package com.japt.pocket.v2.di

import com.japt.pocket.v2.data.media.AndroidImageAttachmentEncoder
import com.japt.pocket.v2.domain.logistics.AttachmentEncoder
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** 业务只依赖领域端口；Android 图片编解码在装配根接入。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MediaModule {
    @Binds
    @Singleton
    abstract fun bindAttachmentEncoder(impl: AndroidImageAttachmentEncoder): AttachmentEncoder
}
