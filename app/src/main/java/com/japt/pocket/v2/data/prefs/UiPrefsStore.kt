package com.japt.pocket.v2.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

interface LabeledEnum {
    val labelZh: String
}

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

enum class DarkMode(override val labelZh: String) : LabeledEnum {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

enum class ScheduleViewMode(override val labelZh: String) : LabeledEnum {
    GRID("网格"),
    TODAY("今日"),
    LIST("列表"),
}

enum class ThemePreset(val seedArgb: Int?, override val labelZh: String) : LabeledEnum {
    DYNAMIC(null, "跟随壁纸"),
    BLUE(0xFF1A73E8.toInt(), "晴空蓝"),
    TEAL(0xFF00838F.toInt(), "青瓷"),
    GREEN(0xFF2E7D32.toInt(), "森绿"),
    PURPLE(0xFF6750A4.toInt(), "鸢尾紫"),
    AMBER(0xFFE8710A.toInt(), "暖杏橙"),
    PINK(0xFFD81B60.toInt(), "山茶粉"),
    GRAPHITE(0xFF546E7A.toInt(), "石墨灰"),
}

enum class StartTabPref(override val labelZh: String) : LabeledEnum {
    HOME("今日"),
    SCHEDULE("课表"),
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
) {
    val dayCount: Int get() = if (showWeekend) 7 else 5

    val visibleDays: List<Int>
        get() {
            val ordered = (1..7).map { (firstDayOfWeek - 2 + it) % 7 + 1 }
            return if (showWeekend) ordered else ordered.filter { it <= 5 }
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
}

private val Context.uiPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "ui_prefs_v2")

@Singleton
class UiPrefsStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.uiPrefsDataStore

    val flow: Flow<UiPrefs> = store.data.map { p ->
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
        )
    }

    suspend fun setThemePreset(v: ThemePreset) = store.edit { it[KEY_THEME_PRESET] = v.name }
    suspend fun setSchemeVariant(v: SchemeVariant) = store.edit { it[KEY_SCHEME_VARIANT] = v.name }
    suspend fun setDarkMode(v: DarkMode) = store.edit { it[KEY_DARK_MODE] = v.name }
    suspend fun setStartTab(v: StartTabPref) = store.edit { it[KEY_START_TAB] = v.name }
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
    }
}
