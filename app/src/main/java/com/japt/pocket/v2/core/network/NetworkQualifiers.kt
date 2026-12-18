package com.japt.pocket.v2.core.network

import javax.inject.Qualifier

@Qualifier @Retention(AnnotationRetention.BINARY) annotation class CasHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class PortalHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class PortalProbeHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class ZfHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class ZfProbeHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class LibHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class LibProbeHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class BpmHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class BpmProbeHttp
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class WebHttp

@Qualifier @Retention(AnnotationRetention.BINARY) annotation class ZfCookies
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class PortalCookies
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class LibCookies
@Qualifier @Retention(AnnotationRetention.BINARY) annotation class BpmCookies
