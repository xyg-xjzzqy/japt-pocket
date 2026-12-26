package com.japt.pocket.v2.feature.navigation

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.LiquidGlassAmbientCanvas
import com.japt.pocket.v2.core.designsystem.LiquidGlassPresets
import com.japt.pocket.v2.core.designsystem.LocalLiquidAmbientBackdrop
import com.japt.pocket.v2.core.designsystem.LocalLiquidBackdropHost
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.isLiquidGlass
import com.japt.pocket.v2.core.designsystem.liquidBackdropSource
import com.japt.pocket.v2.core.designsystem.liquidGlassBackdrop
import com.japt.pocket.v2.core.designsystem.rememberLiquidBackdropState
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.feature.academic.AcademicScreen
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

private fun topLevelTabOf(destination: NavDestination?): TopLevelTab? =
    TopLevelTab.entries.firstOrNull { tab ->
        destination?.hierarchy?.any { it.hasRoute(tab.destination::class) } == true
    }

/**
 * 二级页面的独立不透明背景宿主：
 * 液态玻璃下自带静态氛围底板，简约模式下自带实底，保证推入/退出过渡时完全遮盖下层页面，
 * 彻底杜绝“我的”顶部封面图等底层内容在转场期间透过顶栏或卡片缝隙闪现。
 */
@Composable
private fun SecondaryPageHost(content: @Composable () -> Unit) {
    val glass = isLiquidGlass
    val secondaryAmbient = rememberLiquidBackdropState()
    CompositionLocalProvider(LocalLiquidAmbientBackdrop provides if (glass) secondaryAmbient else null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (glass) Modifier else Modifier.background(MaterialTheme.colorScheme.background)),
        ) {
            if (glass) {
                LiquidGlassAmbientCanvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidBackdropSource(secondaryAmbient, enabled = true),
                    animate = false,
                )
            }
            content()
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
    val navController = rememberNavController()
    val reduceMotion = rememberReduceMotion()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val showBottomBar = TopLevelTab.entries.any { tab ->
        currentDest?.hierarchy?.any { it.hasRoute(tab.destination::class) } == true
    }
    var homeScrollTopTick by remember { mutableIntStateOf(0) }
    var scheduleJumpCurrentWeekTick by remember { mutableIntStateOf(0) }
    var toolsScrollTopTick by remember { mutableIntStateOf(0) }
    var meScrollTopTick by remember { mutableIntStateOf(0) }
    var lastBackPressedAt by remember { mutableLongStateOf(0L) }
    val initialRoute = remember {
        when (startTab) {
            StartTabPref.HOME -> AppDestination.Home
            StartTabPref.SCHEDULE -> AppDestination.Schedule
        }
    }
    val onStartDestination = currentDest?.hierarchy?.any { it.hasRoute(initialRoute::class) } == true
    BackHandler(enabled = onStartDestination) {
        val now = System.currentTimeMillis()
        if (now - lastBackPressedAt < 2_000L) {
            (context as? Activity)?.finish()
        } else {
            lastBackPressedAt = now
            Toast.makeText(context, "再按一次退出吉通", Toast.LENGTH_SHORT).show()
        }
    }

    fun openLogin(kind: AuthKind) = navController.navigate(loginDestinationFor(kind))

    fun switchTab(tab: TopLevelTab, alreadySelected: Boolean, withHaptic: Boolean = true) {
        // 拖动切换在指针每跨过一个图标时已经给过反馈，松手落位不再重复震动。
        if (withHaptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (alreadySelected) {
            when (tab) {
                TopLevelTab.HOME -> homeScrollTopTick++
                TopLevelTab.SCHEDULE -> scheduleJumpCurrentWeekTick++
                TopLevelTab.TOOLS -> toolsScrollTopTick++
                TopLevelTab.ME -> meScrollTopTick++
            }
            return
        }
        navController.navigate(tab.destination) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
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

    val glass = isLiquidGlass
    val backdropState = rememberLiquidBackdropState()
    val ambientBackdropState = rememberLiquidBackdropState()
    val classicChrome = navBarStyle == NavBarStyle.CLASSIC
    val bottomContentInset = when {
        !showBottomBar -> 0.dp
        !classicChrome -> NonClassicBottomBarOverlayHeight
        glass -> 68.dp
        else -> 0.dp
    }
    val topLevelRoutes = remember { TopLevelTab.entries.map { it.destination::class } }
    fun isTopLevel(dest: NavDestination?): Boolean =
        topLevelRoutes.any { cls -> dest?.hasRoute(cls) == true }

    CompositionLocalProvider(
        LocalLiquidBackdropHost provides backdropState,
        LocalLiquidAmbientBackdrop provides if (glass) ambientBackdropState else null,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidBackdropSource(backdropState, enabled = glass && showBottomBar),
            ) {
                if (glass) {
                    LiquidGlassAmbientCanvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidBackdropSource(ambientBackdropState, enabled = true),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    )
                }
                Scaffold(
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        if (showBottomBar && classicChrome && !glass) {
                            // 原生精工贴底导航栏：纯面 + 0.5dp 极细顶线 + 克制主色微胶囊指示器
                            Column {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                    tonalElevation = 0.dp,
                                    windowInsets = WindowInsets(0, 0, 0, 0),
                                    modifier = Modifier
                                        .navigationBarsPadding()
                                        .height(64.dp),
                                ) {
                                    TopLevelTab.entries.forEach { tab ->
                                        val selected = currentDest?.hierarchy?.any {
                                            it.hasRoute(tab.destination::class)
                                        } == true
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { switchTab(tab, alreadySelected = selected) },
                                            icon = {
                                                MorphIcon(
                                                    icon = tab.iconProvider(selected),
                                                    // 标签文字已命名此导航项；图标仅作装饰，避免 TalkBack 重复朗读。
                                                    contentDescription = null,
                                                    size = 22.dp,
                                                    active = selected,
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = tab.label,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                )
                                            },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.11f),
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    CompositionLocalProvider(LocalBottomBarOverlayPadding provides bottomContentInset) {
                        NavHost(
                            navController = navController,
                            startDestination = initialRoute,
                            modifier = Modifier.padding(innerPadding),
                            enterTransition = {
                                val fromTab = topLevelTabOf(initialState.destination)
                                val toTab = topLevelTabOf(targetState.destination)
                                if (fromTab != null && toTab != null) {
                                    val direction = topLevelSlideDirection(fromTab, toTab, rtl)
                                    if (direction != 0) {
                                        slideInHorizontally(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(IntOffset.VisibilityThreshold),
                                            initialOffsetX = { fullWidth -> (fullWidth * 0.20f * direction).toInt() },
                                        ) + scaleIn(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(),
                                            initialScale = 0.985f,
                                        ) + fadeIn(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                                        )
                                    } else {
                                        fadeIn(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                                        )
                                    }
                                } else {
                                    // 二级页实体不透明推入：全屏宽度从右侧丝滑盖过旧页，零透图重影。
                                    slideInHorizontally(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                        initialOffsetX = { it },
                                    )
                                }
                            },
                            exitTransition = {
                                val fromTab = topLevelTabOf(initialState.destination)
                                val toTab = topLevelTabOf(targetState.destination)
                                if (fromTab != null && toTab != null) {
                                    val direction = topLevelSlideDirection(fromTab, toTab, rtl)
                                    if (direction != 0) {
                                        slideOutHorizontally(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(IntOffset.VisibilityThreshold),
                                            targetOffsetX = { fullWidth -> (-fullWidth * 0.14f * direction).toInt() },
                                        ) + scaleOut(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(),
                                            targetScale = 0.985f,
                                        ) + fadeOut(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                                        )
                                    } else {
                                        fadeOut(
                                            animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                                        )
                                    }
                                } else {
                                    slideOutHorizontally(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                        targetOffsetX = { -(it * 0.24f).toInt() },
                                    ) + scaleOut(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(),
                                        targetScale = 0.96f,
                                    ) + fadeOut(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultEffects(),
                                        targetAlpha = 0.72f,
                                    )
                                }
                            },
                            popEnterTransition = {
                                // 顶层页面经 popUpTo(saveState) 返回左侧标签时同样走方向性横移。
                                val fromTab = topLevelTabOf(initialState.destination)
                                val toTab = topLevelTabOf(targetState.destination)
                                val direction = topLevelSlideDirection(fromTab, toTab, rtl)
                                if (fromTab != null && toTab != null && direction != 0) {
                                    slideInHorizontally(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(IntOffset.VisibilityThreshold),
                                        initialOffsetX = { fullWidth -> (fullWidth * 0.20f * direction).toInt() },
                                    ) + scaleIn(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(),
                                        initialScale = 0.985f,
                                    ) + fadeIn(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                                    )
                                } else {
                                    slideInHorizontally(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                        initialOffsetX = { -(it * 0.24f).toInt() },
                                    ) + scaleIn(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(),
                                        initialScale = 0.96f,
                                    ) + fadeIn(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultEffects(),
                                        initialAlpha = 0.72f,
                                    )
                                }
                            },
                            popExitTransition = {
                                val fromTab = topLevelTabOf(initialState.destination)
                                val toTab = topLevelTabOf(targetState.destination)
                                val direction = topLevelSlideDirection(fromTab, toTab, rtl)
                                if (fromTab != null && toTab != null && direction != 0) {
                                    slideOutHorizontally(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(IntOffset.VisibilityThreshold),
                                        targetOffsetX = { fullWidth -> (-fullWidth * 0.14f * direction).toInt() },
                                    ) + scaleOut(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.defaultSpatial(),
                                        targetScale = 0.985f,
                                    ) + fadeOut(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.fastEffects(),
                                    )
                                } else {
                                    slideOutHorizontally(
                                        animationSpec = if (reduceMotion) snap() else AppMotion.pushSpatial(IntOffset.VisibilityThreshold),
                                        targetOffsetX = { it },
                                    )
                                }
                            },
                        ) {
            composable<AppDestination.Home> {
                HomeScreen(
                    scrollToTopTick = homeScrollTopTick,
                    onOpenSchedule = { switchTab(TopLevelTab.SCHEDULE, alreadySelected = false) },
                    onOpenTools = { switchTab(TopLevelTab.TOOLS, alreadySelected = false) },
                    onOpenLogin = ::openLogin,
                    onOpenDestination = { dest -> navController.navigate(dest) },
                )
            }
            composable<AppDestination.Schedule> {
                ScheduleScreen(
                    jumpToCurrentWeekTick = scheduleJumpCurrentWeekTick,
                    onOpenLogin = ::openLogin,
                    onOpenSettings = { navController.navigate(AppDestination.ScheduleSettings) },
                )
            }
            composable<AppDestination.Tools> {
                ToolsScreen(
                    scrollToTopTick = toolsScrollTopTick,
                    onOpenDestination = { dest -> navController.navigate(dest) },
                )
            }
            secondaryScreen<AppDestination.ScheduleSettings> {
                ScheduleSettingsScreen(onBack = { navController.popBackStack() })
            }
            composable<AppDestination.Me> {
                MeScreen(
                    scrollToTopTick = meScrollTopTick,
                    onOpenLogin = ::openLogin,
                    onOpenAcademic = { navController.navigate(AppDestination.Academic) },
                    onOpenCampusCard = { navController.navigate(AppDestination.CampusCard) },
                    onOpenSettings = { navController.navigate(AppDestination.Settings) },
                )
            }
            secondaryScreen<AppDestination.Settings> {
                SettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenScheduleSettings = { navController.navigate(AppDestination.ScheduleSettings) },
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
                CardScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                    onOpenCampusCode = { navController.navigate(AppDestination.CampusCode) },
                )
            }
            secondaryScreen<AppDestination.CampusCode> {
                CampusCodeScreen(
                    onBack = { navController.popBackStack() },
                    onOpenCampusCard = {
                        navController.navigate(AppDestination.CampusCard) { launchSingleTop = true }
                    },
                )
            }
            secondaryScreen<AppDestination.Grades> {
                GradeScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.Academic> {
                AcademicScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.FreeRoom> {
                RoomScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.Countdown> {
                CountdownScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            secondaryScreen<AppDestination.Chat> {
                ChatScreen(
                    onBack = { navController.popBackStack() },
                    onOpenSettings = { navController.navigate(AppDestination.Settings) },
                    onOpenProfileSettings = { navController.navigate(AppDestination.ChatProfileSettings) },
                )
            }
            secondaryScreen<AppDestination.ChatProfileSettings> {
                ChatProfileScreen(onBack = { navController.popBackStack() })
            }
            secondaryScreen<AppDestination.TrainTickets> {
                TrainTicketsScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            secondaryScreen<AppDestination.BusQuery> {
                BusQueryScreen(onBack = { navController.popBackStack() })
            }
            secondaryScreen<AppDestination.Charging> {
                ChargingScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            secondaryScreen<AppDestination.Library> {
                LibraryScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                    onOpenBook = { recno -> navController.navigate(AppDestination.BookDetail(recno)) },
                )
            }
            secondaryScreen<AppDestination.BookDetail> { entry ->
                val route = entry.toRoute<AppDestination.BookDetail>()
                BookDetailScreen(
                    recno = route.recno,
                    onBack = { navController.popBackStack() },
                    onOpenLogin = { openLogin(AuthKind.CAS) },
                )
            }
            secondaryScreen<AppDestination.Notice> { entry ->
                val route = entry.toRoute<AppDestination.Notice>()
                NoticeScreen(
                    initialChannelId = route.initialChannelId,
                    onBack = { navController.popBackStack() },
                    onOpenDetail = { item -> navController.navigate(AppDestination.NoticeDetail(item.url, item.title)) },
                )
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
                LeaveScreen(
                    initialTab = route.initialTab,
                    processId = route.processId,
                    pageTitle = route.title,
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            secondaryScreen<AppDestination.ServiceHall> {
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
            secondaryScreen<AppDestination.MessageCenter> {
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
            secondaryScreen<AppDestination.QzxyWater> { entry ->
                val scanned by entry.savedStateHandle
                    .getStateFlow<String?>(QR_SCAN_RESULT_KEY, null)
                    .collectAsStateWithLifecycle()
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
            secondaryScreen<AppDestination.QiekjLife> { entry ->
                val scanned by entry.savedStateHandle
                    .getStateFlow<String?>(QR_SCAN_RESULT_KEY, null)
                    .collectAsStateWithLifecycle()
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
                ParcelScreen(onBack = { navController.popBackStack() })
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
            AnimatedVisibility(
                visible = showBottomBar && classicChrome && glass,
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
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlassBackdrop(
                            shape = RectangleShape,
                            spec = LiquidGlassPresets.ClassicBar,
                            cornerRadius = 0.dp,
                        ),
                ) {
                    NavigationBar(
                        containerColor = Color.Transparent,
                        tonalElevation = 0.dp,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier
                            .navigationBarsPadding()
                            .height(64.dp),
                    ) {
                        TopLevelTab.entries.forEach { tab ->
                            val selected = currentDest?.hierarchy?.any {
                                it.hasRoute(tab.destination::class)
                            } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { switchTab(tab, alreadySelected = selected) },
                                icon = {
                                    MorphIcon(
                                        icon = tab.iconProvider(selected),
                                        contentDescription = null,
                                        size = 22.dp,
                                        active = selected,
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = showBottomBar && !classicChrome,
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
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                JaptBottomBar(
                    currentDestination = currentDest,
                    onTabClick = { tab, alreadySelected ->
                        switchTab(tab, alreadySelected = alreadySelected)
                    },
                    onDragSelect = { tab ->
                        switchTab(tab, alreadySelected = false, withHaptic = false)
                    },
                )
            }
        }
    }

    var mountStartupUpdate by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // 更新检查只在后台空闲时按需构造 ViewModel/OkHttp，不参与首帧构图。
        delay(STARTUP_UPDATE_MOUNT_DELAY_MS)
        mountStartupUpdate = true
    }
    if (mountStartupUpdate) StartupUpdateHost()
}

private const val STARTUP_UPDATE_MOUNT_DELAY_MS = 1_500L
