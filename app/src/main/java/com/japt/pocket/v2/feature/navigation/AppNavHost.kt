package com.japt.pocket.v2.feature.navigation

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.japt.pocket.v2.core.designsystem.AppCenterHudBus
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.GlobalCenterHudHost
import com.japt.pocket.v2.core.designsystem.LocalPageGlassBackdrop
import com.japt.pocket.v2.core.legal.DisclaimerStore
import com.japt.pocket.v2.core.legal.FirstLaunchDisclaimerDialog
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCanvasBackdrop
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.CompactBottomControlSize
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import com.japt.pocket.v2.feature.academic.AcademicScreen
import com.japt.pocket.v2.feature.announcement.HomeAnnouncementBannerSlot
import com.japt.pocket.v2.feature.announcement.StartupAnnouncementHost
import com.japt.pocket.v2.feature.auth.CasLoginScreen
import com.japt.pocket.v2.feature.auth.ZfLoginScreen
import com.japt.pocket.v2.feature.campuscode.CampusCodeScreen
import com.japt.pocket.v2.feature.card.CardScreen
import com.japt.pocket.v2.feature.charging.ChargingScreen
import com.japt.pocket.v2.feature.chat.ChatScreen
import com.japt.pocket.v2.feature.chat.ChatProfileScreen
import com.japt.pocket.v2.feature.countdown.CountdownScreen
import com.japt.pocket.v2.feature.electricity.ElectricityScreen
import com.japt.pocket.v2.feature.grades.GradeScreen
import com.japt.pocket.v2.feature.guide.CampusGuideScreen
import com.japt.pocket.v2.feature.hall.ServiceHallScreen
import com.japt.pocket.v2.feature.home.HomeScreen
import com.japt.pocket.v2.feature.leave.LeaveScreen
import com.japt.pocket.v2.feature.library.BookDetailScreen
import com.japt.pocket.v2.feature.library.LibraryScreen
import com.japt.pocket.v2.feature.logistics.LogisticsScreen
import com.japt.pocket.v2.feature.me.MeScreen
import com.japt.pocket.v2.feature.message.MessageCenterScreen
import com.japt.pocket.v2.feature.notice.NoticeDetailScreen
import com.japt.pocket.v2.feature.notice.NoticeScreen
import com.japt.pocket.v2.feature.parcel.ui.ParcelScreen
import com.japt.pocket.v2.feature.qiekj.QiekjLifeScreen
import com.japt.pocket.v2.feature.qr.QR_SCAN_PURPOSE_KEY
import com.japt.pocket.v2.feature.qr.QR_SCAN_RESULT_KEY
import com.japt.pocket.v2.feature.qr.QrScanScreen
import com.japt.pocket.v2.feature.qzxy.QzxyWaterScreen
import com.japt.pocket.v2.feature.room.RoomScreen
import com.japt.pocket.v2.feature.schedule.ScheduleScreen
import com.japt.pocket.v2.feature.schedule.ScheduleSettingsScreen
import com.japt.pocket.v2.feature.settings.AboutScreen
import com.japt.pocket.v2.feature.settings.AccountCenterScreen
import com.japt.pocket.v2.feature.settings.NotificationSettingsScreen
import com.japt.pocket.v2.feature.settings.PrivacySecurityScreen
import com.japt.pocket.v2.feature.sponsor.SponsorScreen
import com.japt.pocket.v2.feature.settings.SettingsScreen
import com.japt.pocket.v2.feature.settings.StartupUpdateHost
import com.japt.pocket.v2.feature.tools.ToolsScreen
import com.japt.pocket.v2.feature.train.TrainTicketsScreen
import com.japt.pocket.v2.feature.bus.BusQueryScreen
import com.japt.pocket.v2.feature.volunteer.VolunteerScreen
import kotlinx.coroutines.delay

internal fun loginDestinationFor(kind: AuthKind): AppDestination = when (kind) {
    AuthKind.CAS -> AppDestination.CasLogin
    AuthKind.ZF -> AppDestination.ZfLogin
}

enum class TopLevelTab(
    val destination: AppDestination,
    val label: String,
    val iconProvider: (Boolean) -> MorphGlyph,
) {
    HOME(AppDestination.Home, "今日", { selected -> if (selected) AppIcons.HomeFilled else AppIcons.HomeOutlined }),
    SCHEDULE(AppDestination.Schedule, "课表", { selected -> if (selected) AppIcons.CalendarMonthFilled else AppIcons.CalendarMonth }),
    TOOLS(AppDestination.Tools, "工具", { selected -> if (selected) AppIcons.GridFilled else AppIcons.GridOutlined }),
    ME(AppDestination.Me, "我的", { selected -> if (selected) AppIcons.PersonFilled else AppIcons.PersonOutline }),
}

/**
 * 顶层页面横移的方向：LTR 下序号增大的页面向右滑入返回 +1，反向返回 -1；RTL 下镜像。
 * 非顶层页面、相同页面或恢复态无法确定来源时返回 0，由调用方退回普通淡入/小幅推入。
 */
internal fun topLevelSlideDirection(
    from: TopLevelTab?,
    to: TopLevelTab?,
    rtl: Boolean = false,
): Int {
    if (from == null || to == null || from == to) return 0
    val logicalDirection = if (to.ordinal > from.ordinal) 1 else -1
    return if (rtl) -logicalDirection else logicalDirection
}

/**
 * 顶层保活页签在单帧渲染时的纯计算态：
 * - 当 [activeAnimSeq] != [transitionSeq]（刚点击切页、LaunchedEffect 尚未执行 snapTo(0f) 的提交帧），
 *   强制将有效进度钳制为 0f，彻底杜绝新页先以 alpha=1f 闪现 1 帧再跳回 0f 做动画的闪屏 Bug。
 * - 离场页签始终保持 alpha=1f 铺底、仅做轻微视差位移，进场页签在 zIndex=1f 之上从 0f→1f 滑入淡入，
 *   保证整个 200ms 过渡期间屏幕合成不透明度恒为 100%，无中段发灰/闪白。
 */
internal data class TopLevelTabVisualState(
    val visible: Boolean,
    val alpha: Float,
    val translationXFraction: Float,
)

internal fun resolveTopLevelTabVisualState(
    isActive: Boolean,
    isLeaving: Boolean,
    hasLeavingTab: Boolean,
    transitionDirection: Int,
    rawProgress: Float,
    transitionSeq: Int,
    activeAnimSeq: Int,
    reduceMotion: Boolean,
): TopLevelTabVisualState {
    val visible = isActive || isLeaving
    if (!visible) {
        return TopLevelTabVisualState(visible = false, alpha = 0f, translationXFraction = 0f)
    }
    if (!hasLeavingTab || reduceMotion) {
        return TopLevelTabVisualState(
            visible = true,
            alpha = if (isActive) 1f else 0f,
            translationXFraction = 0f,
        )
    }
    val p = (if (activeAnimSeq == transitionSeq) rawProgress else 0f).coerceIn(0f, 1f)
    return when {
        isActive -> TopLevelTabVisualState(
            visible = true,
            alpha = p,
            translationXFraction = if (transitionDirection != 0) 0.10f * transitionDirection * (1f - p) else 0f,
        )
        isLeaving -> TopLevelTabVisualState(
            visible = true,
            alpha = 1f,
            translationXFraction = if (transitionDirection != 0) -0.06f * transitionDirection * p else 0f,
        )
        else -> TopLevelTabVisualState(visible = false, alpha = 0f, translationXFraction = 0f)
    }
}

/**
 * 二级页面的独立不透明背景宿主：
 * 直接使用零离屏图层开销的 [rememberCanvasBackdrop] 为页面顶栏液态玻璃按钮提供纯色光学背板，
 * 同时以实底背景完全遮盖下层页面，杜绝转场透图重影。
 */
private val BottomBarOverlayHeight = 92.dp

@Composable
private fun SecondaryPageHost(content: @Composable () -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    val secondaryBackdrop = rememberCanvasBackdrop(bg)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg),
    ) {
        // 必须通过 GlasmioBackdropProvider 覆盖外层 GlasmioBackdropHost 下发的 LocalGlassBackdrop /
        // LocalControlLensHostBackdrop / LocalBlurBackdrop，否则二级页内的 GlasmioSegmentedControl /
        // GlasmioSwitch 会反采样包含自身的外层 LayerBackdrop，导致 libhwui RenderNode 循环递归 SIGSEGV。
        GlasmioBackdropProvider(secondaryBackdrop) {
            CompositionLocalProvider(
                LocalPageGlassBackdrop provides secondaryBackdrop,
            ) {
                content()
            }
        }
    }
}

private inline fun <reified T : Any> NavGraphBuilder.secondaryScreen(
    crossinline content: @Composable (NavBackStackEntry) -> Unit,
) {
    composable<T> { entry ->
        SecondaryPageHost {
            content(entry)
        }
    }
}

@Composable
fun AppNavHost(
    startTab: StartTabPref = StartTabPref.HOME,
    navBarStyle: NavBarStyle = NavBarStyle.CLASSIC,
    pendingNotificationRoute: String? = null,
    onConsumeNotificationRoute: () -> Unit = {},
) {
    @Suppress("UNUSED_VARIABLE")
    val ignoredNavBarStyle = navBarStyle
    val navController = rememberNavController()
    val reduceMotion = rememberReduceMotion()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val showBottomBar = currentDest?.hierarchy?.any { it.hasRoute(AppDestination.Home::class) } == true
    var homeScrollTopTick by remember { mutableIntStateOf(0) }
    var scheduleJumpCurrentWeekTick by remember { mutableIntStateOf(0) }
    var toolsScrollTopTick by remember { mutableIntStateOf(0) }
    var meScrollTopTick by remember { mutableIntStateOf(0) }
    var lastBackPressedAt by remember { mutableLongStateOf(0L) }
    val startTopTab = remember {
        when (startTab) {
            StartTabPref.HOME -> TopLevelTab.HOME
            StartTabPref.SCHEDULE -> TopLevelTab.SCHEDULE
        }
    }
    var selectedTopTab by rememberSaveable { mutableStateOf(startTopTab) }
    val mountedTabs = remember { mutableStateListOf(startTopTab) }
    if (selectedTopTab !in mountedTabs) {
        mountedTabs.add(selectedTopTab)
    }
    var leavingTab by remember { mutableStateOf<TopLevelTab?>(null) }
    var transitionDirection by remember { mutableIntStateOf(0) }
    var transitionJustMounted by remember { mutableStateOf(false) }
    var transitionSeq by remember { mutableIntStateOf(0) }
    var activeAnimSeq by remember { mutableIntStateOf(0) }
    val transitionProgress = remember { Animatable(1f) }
    var disclaimerAccepted by remember { mutableStateOf(DisclaimerStore.isAccepted(context)) }

    LaunchedEffect(transitionSeq) {
        if (transitionSeq == 0) return@LaunchedEffect
        val from = leavingTab
        if (from == null || from == selectedTopTab || reduceMotion) {
            transitionProgress.snapTo(1f)
            activeAnimSeq = transitionSeq
            leavingTab = null
            transitionJustMounted = false
            return@LaunchedEffect
        }
        transitionProgress.snapTo(0f)
        activeAnimSeq = transitionSeq
        if (transitionJustMounted) {
            // 新页已在首帧以 alpha=0f 完成构图与测量，等待一帧落位后再启动 GPU 位移/淡入。
            withFrameNanos { }
            transitionJustMounted = false
        }
        transitionProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        )
        leavingTab = null
    }

    // 冷启动首帧稳定后在后台空闲分批预热其余顶层页签（隐藏态不参与 placement/draw，零首帧负担）。
    LaunchedEffect(disclaimerAccepted) {
        if (!disclaimerAccepted) return@LaunchedEffect
        delay(1_100L)
        for (tab in TopLevelTab.entries) {
            if (tab !in mountedTabs && showBottomBar) {
                withFrameNanos { }
                if (tab !in mountedTabs) {
                    mountedTabs.add(tab)
                }
                delay(280L)
            }
        }
    }

    fun openLogin(kind: AuthKind) = navController.navigate(loginDestinationFor(kind))

    fun switchTab(tab: TopLevelTab, alreadySelected: Boolean, withHaptic: Boolean = true) {
        if (withHaptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (!showBottomBar) {
            navController.popBackStack<AppDestination.Home>(inclusive = false)
        }
        if (alreadySelected && showBottomBar && tab == selectedTopTab) {
            when (tab) {
                TopLevelTab.HOME -> homeScrollTopTick++
                TopLevelTab.SCHEDULE -> scheduleJumpCurrentWeekTick++
                TopLevelTab.TOOLS -> toolsScrollTopTick++
                TopLevelTab.ME -> meScrollTopTick++
            }
            return
        }
        if (tab != selectedTopTab) {
            val isNewMount = tab !in mountedTabs
            if (isNewMount) {
                mountedTabs.add(tab)
            }
            if (!showBottomBar || reduceMotion) {
                // 从二级页退回目标页签或开启减弱动态效果时直接就位，不叠加二次转场。
                leavingTab = null
                transitionJustMounted = false
                selectedTopTab = tab
            } else {
                leavingTab = selectedTopTab
                transitionDirection = topLevelSlideDirection(selectedTopTab, tab, rtl)
                transitionJustMounted = isNewMount
                selectedTopTab = tab
                transitionSeq++
            }
        }
    }

    BackHandler(enabled = showBottomBar) {
        if (selectedTopTab != startTopTab) {
            switchTab(startTopTab, alreadySelected = false, withHaptic = false)
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressedAt < 2_000L) {
                (context as? Activity)?.finish()
            } else {
                lastBackPressedAt = now
                AppCenterHudBus.show("再按一次退出吉通")
            }
        }
    }

    LaunchedEffect(pendingNotificationRoute) {
        val raw = pendingNotificationRoute ?: return@LaunchedEffect
        val target = NotificationRoute.resolve(raw)
        onConsumeNotificationRoute()
        if (target != null) {
            val matchingTab = TopLevelTab.entries.firstOrNull { it.destination == target }
            if (matchingTab != null) {
                switchTab(matchingTab, alreadySelected = false, withHaptic = false)
            } else {
                navController.navigate(target) { launchSingleTop = true }
            }
        }
    }

    val bottomContentInset = if (showBottomBar) BottomBarOverlayHeight else 0.dp
    val glasmioTabs = remember {
        listOf(
            GlasmioTabItem(TopLevelTab.HOME, TopLevelTab.HOME.label, SfSymbol.HouseFilled),
            GlasmioTabItem(TopLevelTab.SCHEDULE, TopLevelTab.SCHEDULE.label, SfSymbol.ClockFilled),
            GlasmioTabItem(TopLevelTab.TOOLS, TopLevelTab.TOOLS.label, SfSymbol.SquareStackFilled),
            GlasmioTabItem(TopLevelTab.ME, TopLevelTab.ME.label, SfSymbol.PersonFilled),
        )
    }
    val navCompactProgress = remember { mutableFloatStateOf(0f) }

    GlasmioBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContent = {
            val pageBg = MaterialTheme.colorScheme.background
            val pageBackdrop = rememberCanvasBackdrop(pageBg)
            // 用零离屏层开销的 CanvasBackdrop 覆盖外层 GlasmioBackdropHost 的全部背板 Local，
            // 阻止课表页/设置页内 GlasmioSegmentedControl 与 GlasmioSwitch 递归采样外层 LayerBackdrop。
            GlasmioBackdropProvider(pageBackdrop) {
                Scaffold(
                    containerColor = pageBg,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                ) { innerPadding ->
                    CompositionLocalProvider(
                        LocalBottomBarOverlayPadding provides bottomContentInset,
                        LocalPageGlassBackdrop provides pageBackdrop,
                    ) {
                        NavHost(
                        navController = navController,
                        startDestination = AppDestination.Home,
                        modifier = Modifier.padding(innerPadding),
                        enterTransition = {
                            // 二级页实体不透明推入：全屏宽度从右侧丝滑盖过旧页，零透图重影。
                            slideInHorizontally(
                                animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                initialOffsetX = { it },
                            )
                        },
                        exitTransition = {
                            // 纯 iOS 视差横滑退场：不缩小页面比例，杜绝全幅封面页（如“我的”）顶部/底部在转场时漏白。
                            slideOutHorizontally(
                                animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                targetOffsetX = { -(it * 0.24f).toInt() },
                            ) + fadeOut(
                                animationSpec = if (reduceMotion) snap() else AppMotion.defaultEffects(),
                                targetAlpha = 0.82f,
                            )
                        },
                        popEnterTransition = {
                            slideInHorizontally(
                                animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                initialOffsetX = { -(it * 0.24f).toInt() },
                            ) + fadeIn(
                                animationSpec = if (reduceMotion) snap() else AppMotion.defaultEffects(),
                                initialAlpha = 0.82f,
                            )
                        },
                        popExitTransition = {
                            slideOutHorizontally(
                                animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                targetOffsetX = { it },
                            )
                        },
                    ) {
            composable<AppDestination.Home> {
                Box(modifier = Modifier.fillMaxSize()) {
                    for (tab in mountedTabs) {
                        key(tab) {
                            val isActive = tab == selectedTopTab
                            val isLeaving = tab == leavingTab && !isActive
                            val isVisible = isActive || isLeaving
                            val measuredOnce = remember { BooleanArray(1) }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .zIndex(if (isActive) 1f else 0f)
                                    .layout { measurable, constraints ->
                                        // 离屏隐藏页签完成首次预热测量后不再随父容器布局反复重测，切回可见时再恢复正常测量。
                                        if (!isVisible && measuredOnce[0]) {
                                            layout(0, 0) {}
                                        } else {
                                            val placeable = measurable.measure(constraints)
                                            measuredOnce[0] = true
                                            layout(constraints.maxWidth, constraints.maxHeight) {
                                                if (isVisible) {
                                                    placeable.place(0, 0)
                                                }
                                            }
                                        }
                                    }
                                    .graphicsLayer {
                                        val visual = resolveTopLevelTabVisualState(
                                            isActive = isActive,
                                            isLeaving = isLeaving,
                                            hasLeavingTab = leavingTab != null,
                                            transitionDirection = transitionDirection,
                                            rawProgress = transitionProgress.value,
                                            transitionSeq = transitionSeq,
                                            activeAnimSeq = activeAnimSeq,
                                            reduceMotion = reduceMotion,
                                        )
                                        alpha = visual.alpha
                                        translationX = size.width * visual.translationXFraction
                                    },
                            ) {
                                when (tab) {
                                    TopLevelTab.HOME -> HomeScreen(
                                        scrollToTopTick = homeScrollTopTick,
                                        isTabActive = isActive && showBottomBar,
                                        onOpenSchedule = { switchTab(TopLevelTab.SCHEDULE, alreadySelected = false) },
                                        onOpenTools = { switchTab(TopLevelTab.TOOLS, alreadySelected = false) },
                                        onOpenLogin = ::openLogin,
                                        onOpenDestination = { dest -> navController.navigate(dest) },
                                        announcementBanner = {
                                            HomeGlobalNoticeBannerSlot(modifier = Modifier.padding(top = AppSpacing.SectionGap))
                                            HomeAnnouncementBannerSlot(modifier = Modifier.padding(top = AppSpacing.SectionGap))
                                        },
                                    )
                                    TopLevelTab.SCHEDULE -> ScheduleScreen(
                                        jumpToCurrentWeekTick = scheduleJumpCurrentWeekTick,
                                        isTabActive = isActive && showBottomBar,
                                        onOpenLogin = ::openLogin,
                                        onOpenSettings = { navController.navigate(AppDestination.ScheduleSettings) },
                                    )
                                    TopLevelTab.TOOLS -> ToolsScreen(
                                        scrollToTopTick = toolsScrollTopTick,
                                        onOpenDestination = { dest -> navController.navigate(dest) },
                                    )
                                    TopLevelTab.ME -> MeScreen(
                                        scrollToTopTick = meScrollTopTick,
                                        onOpenLogin = ::openLogin,
                                        onOpenAcademic = { navController.navigate(AppDestination.Academic) },
                                        onOpenCampusCard = { navController.navigate(AppDestination.CampusCard) },
                                        onOpenSettings = { navController.navigate(AppDestination.Settings) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            secondaryScreen<AppDestination.ScheduleSettings> {
                ScheduleSettingsScreen(onBack = { navController.popBackStack() })
            }
            secondaryScreen<AppDestination.Settings> {
                SettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenAccountCenter = { navController.navigate(AppDestination.AccountCenter) },
                    onOpenNotificationSettings = { navController.navigate(AppDestination.NotificationSettings) },
                    onOpenPrivacySecurity = { navController.navigate(AppDestination.PrivacySecurity) },
                    onOpenAbout = { navController.navigate(AppDestination.About) },
                    onOpenChat = { navController.navigate(AppDestination.Chat) },
                    onOpenChatProfile = { navController.navigate(AppDestination.ChatProfileSettings) },
                    onEditHomeLayout = {
                        switchTab(TopLevelTab.HOME, alreadySelected = false, withHaptic = false)
                    },
                )
            }
            secondaryScreen<AppDestination.AccountCenter> {
                AccountCenterScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDestination = { dest -> navController.navigate(dest) },
                )
            }
            secondaryScreen<AppDestination.NotificationSettings> {
                NotificationSettingsScreen(onBack = { navController.popBackStack() })
            }
            secondaryScreen<AppDestination.PrivacySecurity> {
                PrivacySecurityScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.About> {
                AboutScreen(
                    onBack = { navController.popBackStack() },
                    onOpenSponsor = { navController.navigate(AppDestination.Sponsor) },
                )
            }
            secondaryScreen<AppDestination.Sponsor> {
                SponsorScreen(onBack = { navController.popBackStack() })
            }
            secondaryScreen<AppDestination.CampusCard> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.WANXIAO_CARD,
                    onBack = { navController.popBackStack() },
                ) {
                    CardScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                        onOpenCampusCode = { navController.navigate(AppDestination.CampusCode) },
                    )
                }
            }
            secondaryScreen<AppDestination.CampusCode> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.CAMPUS_CODE,
                    onBack = { navController.popBackStack() },
                ) {
                    CampusCodeScreen(
                        onBack = { navController.popBackStack() },
                        onOpenCampusCard = {
                            navController.navigate(AppDestination.CampusCard) { launchSingleTop = true }
                        },
                    )
                }
            }
            secondaryScreen<AppDestination.Grades> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.ZF_ACADEMIC,
                    onBack = { navController.popBackStack() },
                ) {
                    GradeScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                    )
                }
            }
            secondaryScreen<AppDestination.Academic> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.ZF_ACADEMIC,
                    onBack = { navController.popBackStack() },
                ) {
                    AcademicScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                    )
                }
            }
            secondaryScreen<AppDestination.FreeRoom> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.ZF_ACADEMIC,
                    onBack = { navController.popBackStack() },
                ) {
                    RoomScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                    )
                }
            }
            secondaryScreen<AppDestination.Countdown> {
                CountdownScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            secondaryScreen<AppDestination.Chat> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.CHAT,
                    onBack = { navController.popBackStack() },
                ) {
                    ChatScreen(
                        onBack = { navController.popBackStack() },
                        onOpenSettings = { navController.navigate(AppDestination.Settings) },
                        onOpenProfileSettings = { navController.navigate(AppDestination.ChatProfileSettings) },
                    )
                }
            }
            secondaryScreen<AppDestination.ChatProfileSettings> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.CHAT,
                    onBack = { navController.popBackStack() },
                ) {
                    ChatProfileScreen(onBack = { navController.popBackStack() })
                }
            }
            secondaryScreen<AppDestination.TrainTickets> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.TRAIN,
                    onBack = { navController.popBackStack() },
                ) {
                    TrainTicketsScreen(
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            secondaryScreen<AppDestination.BusQuery> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.BUS,
                    onBack = { navController.popBackStack() },
                ) {
                    BusQueryScreen(onBack = { navController.popBackStack() })
                }
            }
            secondaryScreen<AppDestination.Charging> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.CHARGING,
                    onBack = { navController.popBackStack() },
                ) {
                    ChargingScreen(
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            secondaryScreen<AppDestination.Library> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.LIBRARY,
                    onBack = { navController.popBackStack() },
                ) {
                    LibraryScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                        onOpenBook = { recno -> navController.navigate(AppDestination.BookDetail(recno)) },
                    )
                }
            }
            secondaryScreen<AppDestination.BookDetail> { entry ->
                val route = entry.toRoute<AppDestination.BookDetail>()
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.LIBRARY,
                    onBack = { navController.popBackStack() },
                ) {
                    BookDetailScreen(
                        recno = route.recno,
                        onBack = { navController.popBackStack() },
                        onOpenLogin = { openLogin(AuthKind.CAS) },
                    )
                }
            }
            secondaryScreen<AppDestination.Notice> { entry ->
                val route = entry.toRoute<AppDestination.Notice>()
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.PORTAL,
                    onBack = { navController.popBackStack() },
                ) {
                    NoticeScreen(
                        initialChannelId = route.initialChannelId,
                        onBack = { navController.popBackStack() },
                        onOpenDetail = { item -> navController.navigate(AppDestination.NoticeDetail(item.url, item.title)) },
                    )
                }
            }
            secondaryScreen<AppDestination.NoticeDetail> { entry ->
                val route = entry.toRoute<AppDestination.NoticeDetail>()
                NoticeDetailScreen(
                    url = route.url,
                    initialTitle = route.title,
                    onBack = { navController.popBackStack() },
                )
            }
            secondaryScreen<AppDestination.CampusGuide> {
                CampusGuideScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDestination = { dest -> navController.navigate(dest) },
                )
            }
            secondaryScreen<AppDestination.Leave> { entry ->
                val route = entry.toRoute<AppDestination.Leave>()
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.BPM_LEAVE,
                    onBack = { navController.popBackStack() },
                ) {
                    LeaveScreen(
                        initialTab = route.initialTab,
                        processId = route.processId,
                        pageTitle = route.title,
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                    )
                }
            }
            secondaryScreen<AppDestination.ServiceHall> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.BPM_LEAVE,
                    onBack = { navController.popBackStack() },
                ) {
                    ServiceHallScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                        onOpenBpmForm = { pid, title ->
                            navController.navigate(
                                AppDestination.Leave(initialTab = 0, processId = pid, title = title),
                            )
                        },
                    )
                }
            }
            secondaryScreen<AppDestination.MessageCenter> {
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.PORTAL,
                    onBack = { navController.popBackStack() },
                ) {
                    MessageCenterScreen(
                        onBack = { navController.popBackStack() },
                        onOpenLogin = ::openLogin,
                        onOpenBpmForm = { pid, title ->
                            navController.navigate(
                                AppDestination.Leave(initialTab = 0, processId = pid, title = title),
                            )
                        },
                        onOpenDestination = { dest -> navController.navigate(dest) },
                        onOpenNotificationSettings = { navController.navigate(AppDestination.NotificationSettings) },
                    )
                }
            }
            secondaryScreen<AppDestination.Logistics> { entry ->
                val route = entry.toRoute<AppDestination.Logistics>()
                LogisticsScreen(
                    initialTab = route.initialTab,
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.Volunteer> {
                VolunteerScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.Electricity> { entry ->
                val scanned by entry.savedStateHandle
                    .getStateFlow<String?>(QR_SCAN_RESULT_KEY, null)
                    .collectAsStateWithLifecycle()
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.ELECTRICITY,
                    onBack = { navController.popBackStack() },
                ) {
                    ElectricityScreen(
                        scannedRaw = scanned,
                        onConsumeScan = {
                            entry.savedStateHandle[QR_SCAN_RESULT_KEY] = null
                            entry.savedStateHandle[QR_SCAN_PURPOSE_KEY] = null
                        },
                        onOpenScan = {
                            navController.navigate(
                                AppDestination.QrScan(
                                    purpose = "electricity",
                                    title = "扫完美校园电费码",
                                    hint = "扫描或从相册选择含房间编码的完美校园二维码",
                                ),
                            )
                        },
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            secondaryScreen<AppDestination.QzxyWater> { entry ->
                val scanned by entry.savedStateHandle
                    .getStateFlow<String?>(QR_SCAN_RESULT_KEY, null)
                    .collectAsStateWithLifecycle()
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.QZXY,
                    onBack = { navController.popBackStack() },
                ) {
                    QzxyWaterScreen(
                        scannedRaw = scanned,
                        onConsumeScan = {
                            entry.savedStateHandle[QR_SCAN_RESULT_KEY] = null
                            entry.savedStateHandle[QR_SCAN_PURPOSE_KEY] = null
                        },
                        onOpenScan = {
                            navController.navigate(
                                AppDestination.QrScan(
                                    purpose = "qzxy",
                                    title = "扫趣智设备贴纸",
                                    hint = "对准宿舍热水器、直饮水机或吹风机上的趣智二维码",
                                ),
                            )
                        },
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            secondaryScreen<AppDestination.QiekjLife> { entry ->
                val scanned by entry.savedStateHandle
                    .getStateFlow<String?>(QR_SCAN_RESULT_KEY, null)
                    .collectAsStateWithLifecycle()
                ControlPlaneRouteGate(
                    moduleId = ControlPlaneModuleIds.QIEKJ,
                    onBack = { navController.popBackStack() },
                ) {
                    QiekjLifeScreen(
                        scannedRaw = scanned,
                        onConsumeScan = {
                            entry.savedStateHandle[QR_SCAN_RESULT_KEY] = null
                            entry.savedStateHandle[QR_SCAN_PURPOSE_KEY] = null
                        },
                        onOpenScan = {
                            navController.navigate(
                                AppDestination.QrScan(
                                    purpose = "qiekj",
                                    title = "扫胖乖设备码或登录码",
                                    hint = "对准饮水机/洗衣机/吹风机胖乖码，或迁移登录码",
                                ),
                            )
                        },
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            secondaryScreen<AppDestination.QrScan> { entry ->
                val route = entry.toRoute<AppDestination.QrScan>()
                QrScanScreen(
                    title = route.title,
                    hint = route.hint,
                    onResult = { raw ->
                        navController.previousBackStackEntry?.savedStateHandle?.apply {
                            set(QR_SCAN_PURPOSE_KEY, route.purpose)
                            set(QR_SCAN_RESULT_KEY, raw)
                        }
                        navController.popBackStack()
                    },
                    onBack = { navController.popBackStack() },
                )
            }
            secondaryScreen<AppDestination.Parcel> {
                ControlPlaneParcelRouteGate(onBack = { navController.popBackStack() }) {
                    ParcelScreen(onBack = { navController.popBackStack() })
                }
            }
            secondaryScreen<AppDestination.CasLogin> {
                CasLoginScreen(
                    onDone = { navController.popBackStack() },
                    onBack = { navController.popBackStack() },
                    onOpenZfLogin = {
                        navController.navigate(AppDestination.ZfLogin) {
                            popUpTo<AppDestination.CasLogin> { inclusive = true }
                        }
                    },
                )
            }
            secondaryScreen<AppDestination.ZfLogin> {
                ZfLoginScreen(
                    onDone = { navController.popBackStack() },
                    onBack = { navController.popBackStack() },
                    onOpenUnifiedLogin = {
                        navController.navigate(AppDestination.CasLogin) {
                            popUpTo<AppDestination.ZfLogin> { inclusive = true }
                        }
                    },
                )
            }
                        }
                    }
                }
            }
        },
            overlayContent = { glasmioBackdrop ->
                // iOS 27 Glasmio 官方悬浮液态玻璃导航栏：实时折射下方滚动页面 + 原生拖动果冻透镜。
                AnimatedVisibility(
                    visible = showBottomBar,
                    enter = slideInVertically(
                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(IntOffset.VisibilityThreshold),
                        initialOffsetY = { it },
                    ) + fadeIn(
                        animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                    ),
                    exit = slideOutVertically(
                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(IntOffset.VisibilityThreshold),
                        targetOffsetY = { it },
                    ) + fadeOut(
                        animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    GlasmioNavigationBar(
                        items = glasmioTabs,
                        selectedKey = selectedTopTab,
                        onSelected = { tab -> switchTab(tab, alreadySelected = false) },
                        onReselect = { tab -> switchTab(tab, alreadySelected = true) },
                        onExpand = {},
                        compactProgress = navCompactProgress,
                        compactSize = CompactBottomControlSize,
                        backdrop = glasmioBackdrop,
                    )
                }
            },
        )

    if (!disclaimerAccepted) {
        FirstLaunchDisclaimerDialog(
            onAccept = {
                DisclaimerStore.markAccepted(context)
                disclaimerAccepted = true
            },
            onDeclineExit = {
                (context as? Activity)?.finishAffinity()
            },
        )
    }

    var mountStartupUpdate by remember { mutableStateOf(false) }
    LaunchedEffect(disclaimerAccepted) {
        if (!disclaimerAccepted) return@LaunchedEffect
        // 更新检查与服务器公告只在免责声明确认且后台空闲时按需构造 ViewModel/OkHttp，不参与首帧构图。
        delay(STARTUP_UPDATE_MOUNT_DELAY_MS)
        mountStartupUpdate = true
    }
    if (disclaimerAccepted && mountStartupUpdate) {
        StartupControlPlaneHost()
        StartupAnnouncementHost()
        StartupUpdateHost()
    }
    GlobalCenterHudHost()
}

private const val STARTUP_UPDATE_MOUNT_DELAY_MS = 1_500L
