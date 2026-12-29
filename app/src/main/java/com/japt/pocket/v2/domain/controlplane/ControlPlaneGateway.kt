package com.japt.pocket.v2.domain.controlplane

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 全校 18 个业务模块的规范化 ID（与 `contracts/remote-config/control-plane.v1.json` 严格一致）。
 */
object ControlPlaneModuleIds {
    const val QZXY = "qzxy"
    const val QIEKJ = "qiekj"
    const val CHARGING = "charging"
    const val WANXIAO_CARD = "wanxiao_card"
    const val CAMPUS_CODE = "campus_code"
    const val ELECTRICITY = "electricity"

    const val PARCEL_PDD = "parcel_pdd"
    const val PARCEL_TAOBAO = "parcel_taobao"
    const val PARCEL_JD = "parcel_jd"
    const val PARCEL_SF = "parcel_sf"

    const val ZF_ACADEMIC = "zf_academic"
    const val PORTAL = "portal"
    const val LIBRARY = "library"
    const val BPM_LEAVE = "bpm_leave"
    const val EXAM_SYNC = "exam_sync"

    const val CHAT = "chat"
    const val BUS = "bus"
    const val TRAIN = "train"
}

/**
 * 轻量模块元数据描述符，用于在 MicroKernel 宿主内统一登记全量 18 个业务模块。
 */
data class ModuleDescriptor(
    val id: String,
    val name: String,
    val tier: ControlPlaneModuleTier,
    val highRiskWrite: Boolean,
)

class ModuleManifestRegistry(
    val descriptors: List<ModuleDescriptor> = defaultDescriptors(),
) {
    private val byId: Map<String, ModuleDescriptor> = descriptors.associateBy { it.id }

    fun find(moduleId: String): ModuleDescriptor? = byId[moduleId]

    fun byTier(tier: ControlPlaneModuleTier): List<ModuleDescriptor> =
        descriptors.filter { it.tier == tier }

    companion object {
        fun defaultDescriptors(): List<ModuleDescriptor> = listOf(
            ModuleDescriptor(ControlPlaneModuleIds.QZXY, "趣智热水", ControlPlaneModuleTier.PAYMENT, true),
            ModuleDescriptor(ControlPlaneModuleIds.QIEKJ, "胖乖生活", ControlPlaneModuleTier.PAYMENT, true),
            ModuleDescriptor(ControlPlaneModuleIds.CHARGING, "闪开充电", ControlPlaneModuleTier.PAYMENT, true),
            ModuleDescriptor(ControlPlaneModuleIds.WANXIAO_CARD, "完美校园卡", ControlPlaneModuleTier.PAYMENT, true),
            ModuleDescriptor(ControlPlaneModuleIds.CAMPUS_CODE, "吉职码", ControlPlaneModuleTier.PAYMENT, true),
            ModuleDescriptor(ControlPlaneModuleIds.ELECTRICITY, "宿舍水电", ControlPlaneModuleTier.PAYMENT, true),
            ModuleDescriptor(ControlPlaneModuleIds.PARCEL_PDD, "快递 · 拼多多", ControlPlaneModuleTier.EXPRESS, true),
            ModuleDescriptor(ControlPlaneModuleIds.PARCEL_TAOBAO, "快递 · 淘宝/菜鸟", ControlPlaneModuleTier.EXPRESS, true),
            ModuleDescriptor(ControlPlaneModuleIds.PARCEL_JD, "快递 · 京东", ControlPlaneModuleTier.EXPRESS, true),
            ModuleDescriptor(ControlPlaneModuleIds.PARCEL_SF, "快递 · 顺丰", ControlPlaneModuleTier.EXPRESS, true),
            ModuleDescriptor(ControlPlaneModuleIds.ZF_ACADEMIC, "教务课表与成绩", ControlPlaneModuleTier.CAMPUS, false),
            ModuleDescriptor(ControlPlaneModuleIds.PORTAL, "智慧门户与消息", ControlPlaneModuleTier.CAMPUS, false),
            ModuleDescriptor(ControlPlaneModuleIds.LIBRARY, "图书馆借阅", ControlPlaneModuleTier.CAMPUS, false),
            ModuleDescriptor(ControlPlaneModuleIds.BPM_LEAVE, "办事大厅与请假", ControlPlaneModuleTier.CAMPUS, false),
            ModuleDescriptor(ControlPlaneModuleIds.EXAM_SYNC, "期末考试同步", ControlPlaneModuleTier.CAMPUS, false),
            ModuleDescriptor(ControlPlaneModuleIds.CHAT, "校园聊天室", ControlPlaneModuleTier.COMMUNITY, false),
            ModuleDescriptor(ControlPlaneModuleIds.BUS, "实时公交", ControlPlaneModuleTier.COMMUNITY, false),
            ModuleDescriptor(ControlPlaneModuleIds.TRAIN, "火车余票查询", ControlPlaneModuleTier.COMMUNITY, false),
        )
    }
}

/**
 * 客户端只读远程控制面端口（纯领域接口，由 `data/controlplane/ControlPlaneRepository` 实现，
 * 并作为核心能力挂载到 `MicroKernel`）。
 */
interface ControlPlaneGateway {
    val manifest: StateFlow<ControlPlaneManifest>

    fun policyFor(moduleId: String): EffectiveModulePolicy

    fun observePolicy(moduleId: String): Flow<EffectiveModulePolicy> =
        manifest.map { policyFor(moduleId) }.distinctUntilChanged()

    fun endpoint(moduleId: String, key: String, defaultUrl: String): String =
        ControlPlaneEvaluator.resolveEndpoint(policyFor(moduleId), key, defaultUrl)

    @Throws(ModuleWriteBlockedException::class)
    fun requireNativeWriteAllowed(moduleId: String) {
        val policy = policyFor(moduleId)
        if (!policy.allowNativeWrite) {
            throw ModuleWriteBlockedException(policy)
        }
    }

    suspend fun refresh(force: Boolean = false): ControlPlaneManifest

    companion object {
        /** 默认直通实现（供未接入总控的纯单元测试使用，零外部依赖）。 */
        val PASS_THROUGH: ControlPlaneGateway = object : ControlPlaneGateway {
            private val state = MutableStateFlow(ControlPlaneManifest())
            override val manifest: StateFlow<ControlPlaneManifest> = state.asStateFlow()

            override fun policyFor(moduleId: String): EffectiveModulePolicy = EffectiveModulePolicy(
                moduleId = moduleId,
                moduleName = moduleId,
                tier = ControlPlaneModuleTier.COMMUNITY,
                effectiveStatus = ControlPlaneModuleStatus.ENABLED,
                allowNativeWrite = true,
                notice = "",
                minAndroidVersionCode = 1,
                fallbackAction = ControlPlaneFallbackAction(),
                allowedHosts = emptyList(),
                endpoints = emptyMap(),
            )

            override suspend fun refresh(force: Boolean): ControlPlaneManifest = state.value
        }
    }
}
