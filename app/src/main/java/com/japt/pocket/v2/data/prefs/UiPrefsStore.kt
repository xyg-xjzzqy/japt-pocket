package com.japt.pocket.v2.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.core.designsystem.GlassMaterialMode
import com.japt.pocket.v2.core.designsystem.LabeledEnum
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.core.designsystem.ThemePreset
import com.japt.pocket.v2.core.designsystem.VisualStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class CourseTextMode(override val labelZh: String) : LabeledEnum {
    NAME("只显示课名"),
    NAME_ROOM("课名 + 地点"),
}

enum class GridDensity(override val labelZh: String) : LabeledEnum {
    COMPACT("紧凑"),
    STANDARD("标准"),
    COMFORTABLE("宽松"),
}

enum class CourseColorMode(override val labelZh: String) : LabeledEnum {
    COLORFUL("多彩"),
    SINGLE("单色"),
}

enum class BlockBorder(override val labelZh: String) : LabeledEnum {
    NONE("无"),
    SOLID("实线"),
    DASHED("虚线"),
}

enum class ScheduleViewMode(override val labelZh: String) : LabeledEnum {
    GRID("网格"),
    TODAY("今日"),
    LIST("列表"),
}

enum class StartTabPref(override val labelZh: String) : LabeledEnum {
    HOME("今日"),
    SCHEDULE("课表"),
}

enum class NavBarStyle(override val labelZh: String) : LabeledEnum {
    CLASSIC("经典"),
    FLOATING("悬浮"),
}

enum class SyncRefreshStrategy(override val labelZh: String, val summaryZh: String) : LabeledEnum {
    AUTO_SMART("智能自动", "5 分钟缓存有效，打开页面自动同步"),
    WIFI_ONLY_AUTO("仅 Wi-Fi 自动", "移动网络下展示离线快照，下拉随时刷新"),
    MANUAL_ONLY("仅手动刷新", "不自动联网，由下拉刷新触发同步"),
}

/**
 * 统一升级至 Glasmio iOS 27 悬浮光学液态玻璃导航；仅显式保存 CLASSIC 时保留兼容值，
 * 其余未知或默认配置统一落位为 FLOATING。
 */
internal fun navBarStyleOrDefault(raw: String?): NavBarStyle = when (raw) {
    NavBarStyle.CLASSIC.name -> NavBarStyle.CLASSIC
    else -> NavBarStyle.FLOATING
}

/** 统一升级至 Glasmio iOS 27 液态玻璃架构；如需实底无障碍表现请开启 reduceTransparency。 */
internal fun visualStyleOrDefault(raw: String?): VisualStyle = when (raw) {
    VisualStyle.MIUIX.name -> VisualStyle.LIQUID_GLASS
    else -> VisualStyle.LIQUID_GLASS
}

internal fun glassMaterialModeOrDefault(raw: String?): GlassMaterialMode = when (raw) {
    GlassMaterialMode.CLEAR.name -> GlassMaterialMode.CLEAR
    else -> GlassMaterialMode.REGULAR
}

data class UiPrefs(
    val themePreset: ThemePreset = ThemePreset.BLUE,
    val schemeVariant: SchemeVariant = SchemeVariant.TONAL_SPOT,
    val darkMode: DarkMode = DarkMode.LIGHT,
    val startTab: StartTabPref = StartTabPref.HOME,
    val showWeekend: Boolean = true,
    val blockBorder: BlockBorder = BlockBorder.NONE,
    val courseTextMode: CourseTextMode = CourseTextMode.NAME_ROOM,
    val density: GridDensity = GridDensity.STANDARD,
    val liveOutlineEnabled: Boolean = true,
    val liveOutlineWidth: Int = 2,
    val colorMode: CourseColorMode = CourseColorMode.COLORFUL,
    val backgroundPath: String? = null,
    val backgroundOpacity: Float = 0.7f,
    val backgroundBlur: Float = 6f,
    val backgroundScrim: Float = 0.4f,
    val backgroundVersion: Int = 0,
    val viewMode: ScheduleViewMode = ScheduleViewMode.GRID,
    val gridRoundness: Int = 12,
    val gridSpacing: Int = 4,
    val blockAlpha: Float = 1f,
    val firstDayOfWeek: Int = 1,
    /** ISO 日期（yyyy-MM-dd）：首页“今日无课”空状态卡被滑掉后，当天不再显示。 */
    val homeCourseEmptyDismissedDate: String? = null,
    /** 首页 Hero 下方两排快捷入口（最多八个）的稳定 key，逗号分隔；null 表示使用默认布局。 */
    val homeQuickActionIds: String? = null,
    /** 首页快捷入口是否展开第二排；默认收起，用户右滑展开或左滑收起后记住选择。 */
    val homeQuickActionsExpanded: Boolean = false,
    /** 首页卡片区块的排列顺序（稳定 key，逗号分隔）；null 表示默认顺序。 */
    val homeLayoutOrder: String? = null,
    /** 首页被用户隐藏的卡片区块（稳定 key，逗号分隔）；null 表示全部显示。 */
    val homeLayoutHidden: String? = null,
    val navBarStyle: NavBarStyle = NavBarStyle.FLOATING,
    val visualStyle: VisualStyle = VisualStyle.LIQUID_GLASS,
    val glassMaterialMode: GlassMaterialMode = GlassMaterialMode.REGULAR,
    val reduceTransparency: Boolean = false,
    /** 默认关闭，避免旧版本保存的 themePreset / schemeVariant 在升级后突然改变原有固定配色。 */
    val accentEnabled: Boolean = false,
    /** 校园聊天默认关闭；只有在设置中用聊天密码开启后才在工具页显示入口。 */
    val chatEnabled: Boolean = false,
    /** 防截屏、防录屏与最近任务后台预览隐藏（FLAG_SECURE）。 */
    val screenPrivacyEnabled: Boolean = false,
    /** 敏感模块独立可见开关：快递取件与校园卡/水电模块可按需隐藏。 */
    val parcelModuleEnabled: Boolean = true,
    val campusCardModuleEnabled: Boolean = true,
    /** 首页与校园数据自动刷新策略。 */
    val syncRefreshStrategy: SyncRefreshStrategy = SyncRefreshStrategy.AUTO_SMART,
    /** 切回前台时是否允许后台自动静默刷新。 */
    val backgroundSyncEnabled: Boolean = true,
) {
    val dayCount: Int get() = if (showWeekend) 7 else 5

    val visibleDays: List<Int>
        get() {
            val idx = (firstDayOfWeek.coerceIn(1, 7) - 1) * 2 + if (showWeekend) 1 else 0
            return PRECOMPUTED_VISIBLE_DAYS[idx]
        }

    val cellHeightDp: Int
        get() = when (density) {
            GridDensity.COMPACT -> 50
            GridDensity.STANDARD -> 60
            GridDensity.COMFORTABLE -> 68
        }

    val courseFontSp: Float
        get() = when (density) {
            GridDensity.COMPACT -> 10f
            GridDensity.STANDARD -> 11.5f
            GridDensity.COMFORTABLE -> 13f
        }

    val roomFontSp: Float
        get() = when (density) {
            GridDensity.COMPACT -> 8.5f
            GridDensity.STANDARD -> 9.5f
            GridDensity.COMFORTABLE -> 10.5f
        }

    companion object {
        // 14 种 (firstDayOfWeek 1..7) × (showWeekend false/true) 预计算表，避免重组时高频分配列表。
        private val PRECOMPUTED_VISIBLE_DAYS: Array<List<Int>> = Array(14) { idx ->
            val firstDay = (idx / 2) + 1
            val includeWeekend = (idx % 2) == 1
            val ordered = (1..7).map { (firstDay - 2 + it) % 7 + 1 }
            if (includeWeekend) ordered else ordered.filter { it <= 5 }
        }
    }
}

private val Context.uiPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ui_prefs_v2",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

@Singleton
class UiPrefsStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.uiPrefsDataStore
    private val startupMirror = context.getSharedPreferences(STARTUP_MIRROR_PREFS, Context.MODE_PRIVATE)

    /**
     * 首帧零阻塞同步读取核心启动外观配置（仅 ~150 字节 SharedPreferences 镜像），
     * 避免 MainActivity 首帧白屏空等 DataStore 异步读盘。
     */
    fun readStartupPrefsSync(): UiPrefs = UiPrefs(
        themePreset = enumOrDefault(startupMirror.getString(MIRROR_THEME_PRESET, null), ThemePreset.BLUE),
        schemeVariant = enumOrDefault(startupMirror.getString(MIRROR_SCHEME_VARIANT, null), SchemeVariant.TONAL_SPOT),
        darkMode = enumOrDefault(startupMirror.getString(MIRROR_DARK_MODE, null), DarkMode.LIGHT),
        startTab = enumOrDefault(startupMirror.getString(MIRROR_START_TAB, null), StartTabPref.HOME),
        navBarStyle = navBarStyleOrDefault(startupMirror.getString(MIRROR_NAV_BAR_STYLE, null)),
        visualStyle = visualStyleOrDefault(startupMirror.getString(MIRROR_VISUAL_STYLE, null)),
        glassMaterialMode = glassMaterialModeOrDefault(startupMirror.getString(MIRROR_GLASS_MATERIAL_MODE, null)),
        reduceTransparency = startupMirror.getBoolean(MIRROR_REDUCE_TRANSPARENCY, false),
        accentEnabled = startupMirror.getBoolean(MIRROR_ACCENT_ENABLED, false),
        screenPrivacyEnabled = startupMirror.getBoolean(MIRROR_SCREEN_PRIVACY, false),
    )

    private data class StartupMirrorSnapshot(
        val themePreset: ThemePreset,
        val schemeVariant: SchemeVariant,
        val darkMode: DarkMode,
        val startTab: StartTabPref,
        val navBarStyle: NavBarStyle,
        val visualStyle: VisualStyle,
        val glassMaterialMode: GlassMaterialMode,
        val reduceTransparency: Boolean,
        val accentEnabled: Boolean,
        val screenPrivacyEnabled: Boolean,
    )

    @Volatile
    private var lastMirroredStartup: StartupMirrorSnapshot? = null

    private fun mirrorStartupPrefs(prefs: UiPrefs) {
        val snap = StartupMirrorSnapshot(
            themePreset = prefs.themePreset,
            schemeVariant = prefs.schemeVariant,
            darkMode = prefs.darkMode,
            startTab = prefs.startTab,
            navBarStyle = prefs.navBarStyle,
            visualStyle = prefs.visualStyle,
            glassMaterialMode = prefs.glassMaterialMode,
            reduceTransparency = prefs.reduceTransparency,
            accentEnabled = prefs.accentEnabled,
            screenPrivacyEnabled = prefs.screenPrivacyEnabled,
        )
        // 仅当 10 个启动镜像字段之一真正变化时才触发 SharedPreferences 落盘，消除多订阅者重复写盘风暴。
        if (snap == lastMirroredStartup) return
        synchronized(this) {
            if (snap == lastMirroredStartup) return
            lastMirroredStartup = snap
            startupMirror.edit()
                .putString(MIRROR_THEME_PRESET, prefs.themePreset.name)
                .putString(MIRROR_SCHEME_VARIANT, prefs.schemeVariant.name)
                .putString(MIRROR_DARK_MODE, prefs.darkMode.name)
                .putString(MIRROR_START_TAB, prefs.startTab.name)
                .putString(MIRROR_NAV_BAR_STYLE, prefs.navBarStyle.name)
                .putString(MIRROR_VISUAL_STYLE, prefs.visualStyle.name)
                .putString(MIRROR_GLASS_MATERIAL_MODE, prefs.glassMaterialMode.name)
                .putBoolean(MIRROR_REDUCE_TRANSPARENCY, prefs.reduceTransparency)
                .putBoolean(MIRROR_ACCENT_ENABLED, prefs.accentEnabled)
                .putBoolean(MIRROR_SCREEN_PRIVACY, prefs.screenPrivacyEnabled)
                .apply()
        }
    }

    val flow: Flow<UiPrefs> = store.data
        // 主界面等首个配置才能构图；单个损坏/不可读的偏好文件不应让应用永远白屏。
        // 文件损坏由 ReplaceFileCorruptionHandler 修复，这里再兜底瞬时 IO 失败并回落到安全默认值。
        .catch { emit(emptyPreferences()) }
        .map { p ->
        UiPrefs(
            themePreset = enumOrDefault(p[KEY_THEME_PRESET], ThemePreset.BLUE),
            schemeVariant = enumOrDefault(p[KEY_SCHEME_VARIANT], SchemeVariant.TONAL_SPOT),
            darkMode = enumOrDefault(p[KEY_DARK_MODE], DarkMode.LIGHT),
            startTab = enumOrDefault(p[KEY_START_TAB], StartTabPref.HOME),
            showWeekend = p[KEY_SHOW_WEEKEND] ?: true,
            blockBorder = enumOrDefault(p[KEY_BLOCK_BORDER], BlockBorder.NONE),
            courseTextMode = enumOrDefault(p[KEY_TEXT_MODE], CourseTextMode.NAME_ROOM),
            density = enumOrDefault(p[KEY_DENSITY], GridDensity.STANDARD),
            liveOutlineEnabled = p[KEY_LIVE_OUTLINE] ?: true,
            liveOutlineWidth = p[KEY_LIVE_OUTLINE_WIDTH] ?: 2,
            colorMode = enumOrDefault(p[KEY_COLOR_MODE], CourseColorMode.COLORFUL),
            backgroundPath = p[KEY_BG_PATH],
            backgroundOpacity = p[KEY_BG_OPACITY] ?: 0.7f,
            backgroundBlur = p[KEY_BG_BLUR] ?: 6f,
            backgroundScrim = p[KEY_BG_SCRIM] ?: 0.4f,
            backgroundVersion = p[KEY_BG_VERSION] ?: 0,
            viewMode = enumOrDefault(p[KEY_VIEW_MODE], ScheduleViewMode.GRID),
            gridRoundness = p[KEY_GRID_ROUNDNESS] ?: 12,
            gridSpacing = p[KEY_GRID_SPACING] ?: 4,
            blockAlpha = p[KEY_BLOCK_ALPHA] ?: 1f,
            firstDayOfWeek = p[KEY_FIRST_DAY] ?: 1,
            homeCourseEmptyDismissedDate = p[KEY_HOME_COURSE_EMPTY_DISMISSED_DATE],
            homeQuickActionIds = p[KEY_HOME_QUICK_ACTION_IDS],
            homeQuickActionsExpanded = p[KEY_HOME_QUICK_ACTIONS_EXPANDED] ?: false,
            homeLayoutOrder = p[KEY_HOME_LAYOUT_ORDER],
            homeLayoutHidden = p[KEY_HOME_LAYOUT_HIDDEN],
            navBarStyle = navBarStyleOrDefault(p[KEY_NAV_BAR_STYLE]),
            visualStyle = visualStyleOrDefault(p[KEY_VISUAL_STYLE]),
            glassMaterialMode = glassMaterialModeOrDefault(p[KEY_GLASS_MATERIAL_MODE]),
            reduceTransparency = p[KEY_REDUCE_TRANSPARENCY] ?: false,
            accentEnabled = p[KEY_ACCENT_ENABLED] ?: false,
            chatEnabled = p[KEY_CHAT_ENABLED] ?: false,
            screenPrivacyEnabled = p[KEY_SCREEN_PRIVACY] ?: false,
            parcelModuleEnabled = p[KEY_PARCEL_MODULE] ?: true,
            campusCardModuleEnabled = p[KEY_CAMPUS_CARD_MODULE] ?: true,
            syncRefreshStrategy = enumOrDefault(p[KEY_SYNC_STRATEGY], SyncRefreshStrategy.AUTO_SMART),
            backgroundSyncEnabled = p[KEY_BACKGROUND_SYNC] ?: true,
        ).also(::mirrorStartupPrefs)
    }

    suspend fun setThemePreset(v: ThemePreset) = store.edit { it[KEY_THEME_PRESET] = v.name }
    suspend fun setSchemeVariant(v: SchemeVariant) = store.edit { it[KEY_SCHEME_VARIANT] = v.name }
    suspend fun setDarkMode(v: DarkMode) = store.edit { it[KEY_DARK_MODE] = v.name }
    suspend fun setStartTab(v: StartTabPref) = store.edit { it[KEY_START_TAB] = v.name }
    suspend fun setNavBarStyle(v: NavBarStyle) = store.edit { it[KEY_NAV_BAR_STYLE] = v.name }
    suspend fun setVisualStyle(
        v: VisualStyle,
        autoSwitchFloatingNav: Boolean = v == VisualStyle.LIQUID_GLASS,
    ) = store.edit { prefs ->
        prefs[KEY_VISUAL_STYLE] = v.name
        if (autoSwitchFloatingNav) {
            prefs[KEY_NAV_BAR_STYLE] = NavBarStyle.FLOATING.name
        }
    }
    suspend fun setGlassMaterialMode(v: GlassMaterialMode) = store.edit { it[KEY_GLASS_MATERIAL_MODE] = v.name }
    suspend fun setReduceTransparency(v: Boolean) = store.edit { it[KEY_REDUCE_TRANSPARENCY] = v }
    suspend fun setAccentEnabled(v: Boolean) = store.edit { it[KEY_ACCENT_ENABLED] = v }
    suspend fun setChatEnabled(v: Boolean) = store.edit { it[KEY_CHAT_ENABLED] = v }
    suspend fun setScreenPrivacyEnabled(v: Boolean) = store.edit { it[KEY_SCREEN_PRIVACY] = v }
    suspend fun setParcelModuleEnabled(v: Boolean) = store.edit { it[KEY_PARCEL_MODULE] = v }
    suspend fun setCampusCardModuleEnabled(v: Boolean) = store.edit { it[KEY_CAMPUS_CARD_MODULE] = v }
    suspend fun setSyncRefreshStrategy(v: SyncRefreshStrategy) = store.edit { it[KEY_SYNC_STRATEGY] = v.name }
    suspend fun setBackgroundSyncEnabled(v: Boolean) = store.edit { it[KEY_BACKGROUND_SYNC] = v }
    suspend fun setShowWeekend(v: Boolean) = store.edit { it[KEY_SHOW_WEEKEND] = v }
    suspend fun setBlockBorder(v: BlockBorder) = store.edit { it[KEY_BLOCK_BORDER] = v.name }
    suspend fun setCourseTextMode(v: CourseTextMode) = store.edit { it[KEY_TEXT_MODE] = v.name }
    suspend fun setDensity(v: GridDensity) = store.edit { it[KEY_DENSITY] = v.name }
    suspend fun setLiveOutline(v: Boolean) = store.edit { it[KEY_LIVE_OUTLINE] = v }
    suspend fun setLiveOutlineWidth(v: Int) = store.edit { it[KEY_LIVE_OUTLINE_WIDTH] = v }
    suspend fun setColorMode(v: CourseColorMode) = store.edit { it[KEY_COLOR_MODE] = v.name }
    suspend fun setViewMode(v: ScheduleViewMode) = store.edit { it[KEY_VIEW_MODE] = v.name }
    suspend fun setGridRoundness(v: Int) = store.edit { it[KEY_GRID_ROUNDNESS] = v.coerceIn(0, 24) }
    suspend fun setGridSpacing(v: Int) = store.edit { it[KEY_GRID_SPACING] = v.coerceIn(0, 12) }
    suspend fun setBlockAlpha(v: Float) = store.edit { it[KEY_BLOCK_ALPHA] = v.coerceIn(0.35f, 1f) }
    suspend fun setFirstDayOfWeek(v: Int) = store.edit { it[KEY_FIRST_DAY] = v.coerceIn(1, 7) }
    suspend fun setHomeCourseEmptyDismissedDate(date: String) = store.edit {
        it[KEY_HOME_COURSE_EMPTY_DISMISSED_DATE] = date
    }
    suspend fun setHomeQuickActionIds(ids: String) = store.edit {
        it[KEY_HOME_QUICK_ACTION_IDS] = ids
    }
    suspend fun setHomeQuickActionsExpanded(expanded: Boolean) = store.edit {
        it[KEY_HOME_QUICK_ACTIONS_EXPANDED] = expanded
    }
    suspend fun setHomeLayoutConfig(order: String, hidden: String) = store.edit {
        it[KEY_HOME_LAYOUT_ORDER] = order
        it[KEY_HOME_LAYOUT_HIDDEN] = hidden
    }

    suspend fun setBackground(path: String) = store.edit { p ->
        p[KEY_BG_PATH] = path
        p[KEY_BG_VERSION] = (p[KEY_BG_VERSION] ?: 0) + 1
    }

    suspend fun setBackgroundOpacity(v: Float) = store.edit { it[KEY_BG_OPACITY] = v.coerceIn(0.15f, 0.95f) }
    suspend fun setBackgroundBlur(v: Float) = store.edit { it[KEY_BG_BLUR] = v.coerceIn(0f, 20f) }
    suspend fun setBackgroundScrim(v: Float) = store.edit { it[KEY_BG_SCRIM] = v.coerceIn(0f, 0.9f) }

    suspend fun clearBackground() = store.edit { p ->
        p.remove(KEY_BG_PATH)
        p.remove(KEY_BG_OPACITY)
        p.remove(KEY_BG_BLUR)
        p.remove(KEY_BG_SCRIM)
        p[KEY_BG_VERSION] = (p[KEY_BG_VERSION] ?: 0) + 1
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T =
        raw?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private companion object {
        val KEY_THEME_PRESET = stringPreferencesKey("theme_preset")
        val KEY_SCHEME_VARIANT = stringPreferencesKey("scheme_variant")
        val KEY_DARK_MODE = stringPreferencesKey("dark_mode")
        val KEY_START_TAB = stringPreferencesKey("start_tab")
        val KEY_NAV_BAR_STYLE = stringPreferencesKey("nav_bar_style")
        val KEY_VISUAL_STYLE = stringPreferencesKey("visual_style")
        val KEY_GLASS_MATERIAL_MODE = stringPreferencesKey("glass_material_mode")
        val KEY_REDUCE_TRANSPARENCY = booleanPreferencesKey("reduce_transparency")
        val KEY_ACCENT_ENABLED = booleanPreferencesKey("accent_enabled")
        val KEY_CHAT_ENABLED = booleanPreferencesKey("chat_enabled")
        val KEY_SCREEN_PRIVACY = booleanPreferencesKey("screen_privacy_enabled")
        val KEY_PARCEL_MODULE = booleanPreferencesKey("parcel_module_enabled")
        val KEY_CAMPUS_CARD_MODULE = booleanPreferencesKey("campus_card_module_enabled")
        val KEY_SYNC_STRATEGY = stringPreferencesKey("sync_refresh_strategy")
        val KEY_BACKGROUND_SYNC = booleanPreferencesKey("background_sync_enabled")
        val KEY_SHOW_WEEKEND = booleanPreferencesKey("show_weekend")
        val KEY_BLOCK_BORDER = stringPreferencesKey("block_border")
        val KEY_TEXT_MODE = stringPreferencesKey("course_text_mode")
        val KEY_DENSITY = stringPreferencesKey("grid_density")
        val KEY_LIVE_OUTLINE = booleanPreferencesKey("live_outline")
        val KEY_LIVE_OUTLINE_WIDTH = intPreferencesKey("live_outline_width")
        val KEY_COLOR_MODE = stringPreferencesKey("color_mode")
        val KEY_BG_PATH = stringPreferencesKey("grid_bg_path")
        val KEY_BG_OPACITY = floatPreferencesKey("grid_bg_opacity")
        val KEY_BG_BLUR = floatPreferencesKey("grid_bg_blur")
        val KEY_BG_SCRIM = floatPreferencesKey("grid_bg_scrim")
        val KEY_BG_VERSION = intPreferencesKey("grid_bg_version")
        val KEY_VIEW_MODE = stringPreferencesKey("schedule_view_mode")
        val KEY_GRID_ROUNDNESS = intPreferencesKey("grid_roundness")
        val KEY_GRID_SPACING = intPreferencesKey("grid_spacing")
        val KEY_BLOCK_ALPHA = floatPreferencesKey("block_alpha")
        val KEY_FIRST_DAY = intPreferencesKey("first_day_of_week")
        val KEY_HOME_COURSE_EMPTY_DISMISSED_DATE = stringPreferencesKey("home_course_empty_dismissed_date")
        val KEY_HOME_QUICK_ACTION_IDS = stringPreferencesKey("home_quick_action_ids")
        val KEY_HOME_QUICK_ACTIONS_EXPANDED = booleanPreferencesKey("home_quick_actions_expanded_v2")
        val KEY_HOME_LAYOUT_ORDER = stringPreferencesKey("home_layout_order")
        val KEY_HOME_LAYOUT_HIDDEN = stringPreferencesKey("home_layout_hidden")

        const val STARTUP_MIRROR_PREFS = "japt_startup_ui_mirror_v1"
        const val MIRROR_THEME_PRESET = "theme_preset"
        const val MIRROR_SCHEME_VARIANT = "scheme_variant"
        const val MIRROR_DARK_MODE = "dark_mode"
        const val MIRROR_START_TAB = "start_tab"
        const val MIRROR_NAV_BAR_STYLE = "nav_bar_style"
        const val MIRROR_VISUAL_STYLE = "visual_style"
        const val MIRROR_GLASS_MATERIAL_MODE = "glass_material_mode"
        const val MIRROR_REDUCE_TRANSPARENCY = "reduce_transparency"
        const val MIRROR_ACCENT_ENABLED = "accent_enabled"
        const val MIRROR_SCREEN_PRIVACY = "screen_privacy"
    }
}
