package com.japt.pocket.v2.feature.navigation

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.feature.academic.AcademicScreen
import com.japt.pocket.v2.feature.auth.CasLoginScreen
import com.japt.pocket.v2.feature.auth.ZfLoginScreen
import com.japt.pocket.v2.feature.card.CardScreen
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
import com.japt.pocket.v2.feature.qiekj.QiekjLifeScreen
import com.japt.pocket.v2.feature.qr.QR_SCAN_PURPOSE_KEY
import com.japt.pocket.v2.feature.qr.QR_SCAN_RESULT_KEY
import com.japt.pocket.v2.feature.qr.QrScanScreen
import com.japt.pocket.v2.feature.qzxy.QzxyWaterScreen
import com.japt.pocket.v2.feature.room.RoomScreen
import com.japt.pocket.v2.feature.schedule.ScheduleScreen
import com.japt.pocket.v2.feature.schedule.ScheduleSettingsScreen
import com.japt.pocket.v2.feature.settings.AboutScreen
import com.japt.pocket.v2.feature.settings.SettingsScreen
import com.japt.pocket.v2.feature.settings.StartupUpdateHost
import com.japt.pocket.v2.feature.tools.ToolsScreen
import com.japt.pocket.v2.feature.volunteer.VolunteerScreen

enum class TopLevelTab(
    val destination: AppDestination,
    val label: String,
    val iconProvider: (Boolean) -> ImageVector,
) {
    HOME(AppDestination.Home, "今日", { selected -> if (selected) Icons.Filled.Home else Icons.Outlined.Home }),
    SCHEDULE(AppDestination.Schedule, "课表", { selected -> if (selected) AppIcons.CalendarMonthFilled else AppIcons.CalendarMonth }),
    TOOLS(AppDestination.Tools, "工具", { selected -> if (selected) AppIcons.GridFilled else AppIcons.GridOutlined }),
    ME(AppDestination.Me, "我的", { selected -> if (selected) Icons.Filled.Person else Icons.Outlined.Person }),
}

@Composable
fun AppNavHost(
    startTab: StartTabPref = StartTabPref.HOME,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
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
            Toast.makeText(context, "再按一次退出吉职口袋", Toast.LENGTH_SHORT).show()
        }
    }

    fun openLogin(kind: AuthKind) = navController.navigate(AppDestination.loginFor(kind))

    fun switchTab(tab: TopLevelTab, alreadySelected: Boolean) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                // 澎湃 OS 贴底轻透导航栏：极淡顶分割 + 无呆板 M3 宽胶囊 + 灵动弹簧微缩放
                Column {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    )
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.96f),
                        tonalElevation = 0.dp,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier
                            .navigationBarsPadding()
                            .height(62.dp),
                    ) {
                        TopLevelTab.entries.forEach { tab ->
                            val selected = currentDest?.hierarchy?.any {
                                it.hasRoute(tab.destination::class)
                            } == true
                            val iconScale by animateFloatAsState(
                                targetValue = if (selected) 1.08f else 1f,
                                animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
                                label = "nav_icon_scale_${tab.name}",
                            )
                            NavigationBarItem(
                                selected = selected,
                                onClick = { switchTab(tab, alreadySelected = selected) },
                                icon = {
                                    Icon(
                                        imageVector = tab.iconProvider(selected),
                                        contentDescription = tab.label,
                                        modifier = Modifier
                                            .size(23.dp)
                                            .graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            },
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = Color.Transparent,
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
        val topLevelRoutes = remember { TopLevelTab.entries.map { it.destination::class } }
        val hyperDecelerate = remember { CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f) }
        fun isTopLevel(dest: androidx.navigation.NavDestination?): Boolean =
            topLevelRoutes.any { cls -> dest?.hasRoute(cls) == true }

        NavHost(
            navController = navController,
            startDestination = initialRoute,
            modifier = Modifier.padding(innerPadding),
            enterTransition = {
                if (isTopLevel(initialState.destination) && isTopLevel(targetState.destination)) {
                    fadeIn(animationSpec = tween(150))
                } else {
                    slideInHorizontally(
                        animationSpec = tween(220, easing = hyperDecelerate),
                        initialOffsetX = { it / 7 },
                    ) + fadeIn(animationSpec = tween(180))
                }
            },
            exitTransition = {
                if (isTopLevel(initialState.destination) && isTopLevel(targetState.destination)) {
                    fadeOut(animationSpec = tween(110))
                } else {
                    slideOutHorizontally(
                        animationSpec = tween(190, easing = hyperDecelerate),
                        targetOffsetX = { -it / 12 },
                    ) + fadeOut(animationSpec = tween(140))
                }
            },
            popEnterTransition = {
                slideInHorizontally(
                    animationSpec = tween(190, easing = hyperDecelerate),
                    initialOffsetX = { -it / 12 },
                ) + fadeIn(animationSpec = tween(160))
            },
            popExitTransition = {
                slideOutHorizontally(
                    animationSpec = tween(190, easing = hyperDecelerate),
                    targetOffsetX = { it / 7 },
                ) + fadeOut(animationSpec = tween(140))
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
            composable<AppDestination.ScheduleSettings> {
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
            composable<AppDestination.Settings> {
                SettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenScheduleSettings = { navController.navigate(AppDestination.ScheduleSettings) },
                    onOpenAbout = { navController.navigate(AppDestination.About) },
                )
            }
            composable<AppDestination.About> {
                AboutScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable<AppDestination.CampusCard> {
                CardScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.Grades> {
                GradeScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.Academic> {
                AcademicScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.FreeRoom> {
                RoomScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.Countdown> {
                CountdownScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable<AppDestination.Library> {
                LibraryScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                    onOpenBook = { recno -> navController.navigate(AppDestination.BookDetail(recno)) },
                )
            }
            composable<AppDestination.BookDetail> { entry ->
                val route = entry.toRoute<AppDestination.BookDetail>()
                BookDetailScreen(
                    recno = route.recno,
                    onBack = { navController.popBackStack() },
                )
            }
            composable<AppDestination.Notice> { entry ->
                val route = entry.toRoute<AppDestination.Notice>()
                NoticeScreen(
                    initialChannelId = route.initialChannelId,
                    onBack = { navController.popBackStack() },
                    onOpenDetail = { item -> navController.navigate(AppDestination.NoticeDetail(item.url, item.title)) },
                )
            }
            composable<AppDestination.NoticeDetail> { entry ->
                val route = entry.toRoute<AppDestination.NoticeDetail>()
                NoticeDetailScreen(
                    url = route.url,
                    initialTitle = route.title,
                    onBack = { navController.popBackStack() },
                )
            }
            composable<AppDestination.CampusGuide> {
                CampusGuideScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDestination = { dest -> navController.navigate(dest) },
                )
            }
            composable<AppDestination.Leave> { entry ->
                val route = entry.toRoute<AppDestination.Leave>()
                LeaveScreen(
                    initialTab = route.initialTab,
                    processId = route.processId,
                    pageTitle = route.title,
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.ServiceHall> {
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
            composable<AppDestination.MessageCenter> {
                MessageCenterScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                    onOpenBpmForm = { pid, title ->
                        navController.navigate(
                            AppDestination.Leave(initialTab = 0, processId = pid, title = title),
                        )
                    },
                )
            }
            composable<AppDestination.Logistics> { entry ->
                val route = entry.toRoute<AppDestination.Logistics>()
                LogisticsScreen(
                    initialTab = route.initialTab,
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.Volunteer> {
                VolunteerScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLogin = ::openLogin,
                )
            }
            composable<AppDestination.Electricity> { entry ->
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
            composable<AppDestination.QzxyWater> { entry ->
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
            composable<AppDestination.QiekjLife> { entry ->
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
            composable<AppDestination.QrScan> { entry ->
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
            composable<AppDestination.CasLogin> {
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
            composable<AppDestination.ZfLogin> {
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

    StartupUpdateHost()
}
