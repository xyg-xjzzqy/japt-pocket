package com.japt.pocket.v2.core.designsystem

/**
 * 全 App 统一 Lucide 风格 24×24 圆角等宽线性矢量图标库（2dp 描边 + 选中态轻双色微填充），
 * 全部原生驱动 [MorphIcon] 弹簧路径变形引擎，彻底取代呆板的实心 Material 图标。
 */
object AppIcons {

    private fun p(d: String, fillable: Boolean = false): StrokeSpec =
        StrokeSpec.PathData(d, fillable)

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float): StrokeSpec =
        StrokeSpec.Line(x1, y1, x2, y2)

    private fun circle(cx: Float, cy: Float, r: Float, fillable: Boolean = false): StrokeSpec =
        StrokeSpec.Circle(cx, cy, r, fillable)

    private fun rect(x: Float, y: Float, w: Float, h: Float, rx: Float = 0f, fillable: Boolean = false): StrokeSpec =
        StrokeSpec.Rect(x, y, w, h, rx, fillable)

    private fun dot(x: Float, y: Float): StrokeSpec = StrokeSpec.Dot(x, y)

    private fun glyph(
        name: String,
        vararg specs: StrokeSpec,
        autoMirror: Boolean = false,
        defaultActiveFill: Boolean = false,
        strokeWidth: Float = 2.0f,
    ): MorphGlyph = MorphGlyph(
        name = name,
        specs = specs.toList(),
        strokeWidth = strokeWidth,
        autoMirror = autoMirror,
        defaultActiveFill = defaultActiveFill,
    )

    // ── 底栏导航（未选中清爽线性 ↔ 选中态变形 + 轻双色微填充） ─────────────────
    val HomeOutlined = glyph(
        "HomeOutlined",
        p("M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z", fillable = true),
        p("M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8"),
    )
    val HomeFilled = glyph(
        "HomeFilled",
        p("M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z", fillable = true),
        p("M9 21v-6a3 3 0 0 1 6 0v6"),
        defaultActiveFill = true,
    )

    val CalendarMonth = glyph(
        "CalendarMonth",
        line(8f, 2f, 8f, 6f),
        line(16f, 2f, 16f, 6f),
        rect(3f, 4f, 18f, 18f, rx = 2f, fillable = true),
        line(3f, 10f, 21f, 10f),
    )
    val CalendarMonthFilled = glyph(
        "CalendarMonthFilled",
        line(8f, 2f, 8f, 6f),
        line(16f, 2f, 16f, 6f),
        rect(3f, 4f, 18f, 18f, rx = 2f, fillable = true),
        line(3f, 10f, 21f, 10f),
        dot(8f, 14f),
        dot(12f, 14f),
        dot(16f, 14f),
        dot(8f, 18f),
        dot(12f, 18f),
        defaultActiveFill = true,
    )

    val GridOutlined = glyph(
        "GridOutlined",
        rect(3f, 3f, 7f, 7f, rx = 1.5f, fillable = true),
        rect(14f, 3f, 7f, 7f, rx = 1.5f, fillable = true),
        rect(14f, 14f, 7f, 7f, rx = 1.5f, fillable = true),
        rect(3f, 14f, 7f, 7f, rx = 1.5f, fillable = true),
    )
    val GridFilled = glyph(
        "GridFilled",
        rect(3f, 3f, 7f, 7f, rx = 1.5f, fillable = true),
        // 右上角方格自然 Procrustes 旋转 45° 化作菱形亮点
        p("M17.5 2.5 21.5 6.5 17.5 10.5 13.5 6.5Z", fillable = true),
        rect(14f, 14f, 7f, 7f, rx = 1.5f, fillable = true),
        rect(3f, 14f, 7f, 7f, rx = 1.5f, fillable = true),
        defaultActiveFill = true,
    )

    val PersonOutline = glyph(
        "PersonOutline",
        circle(12f, 8f, 4f, fillable = true),
        p("M20 21a8 8 0 0 0-16 0"),
    )
    val PersonFilled = glyph(
        "PersonFilled",
        circle(12f, 7.5f, 4.2f, fillable = true),
        p("M4 20.5a8 8 0 0 1 16 0Z", fillable = true),
        defaultActiveFill = true,
    )

    // ── 通用导航与交互图标（全量替代 Material Rounded 图标） ───────────────────
    val ArrowBack = glyph(
        "ArrowBack",
        line(19f, 12f, 5f, 12f),
        p("M12 19l-7-7 7-7"),
        autoMirror = true,
    )
    val ChevronRight = glyph(
        "ChevronRight",
        p("M9 18l6-6-6-6"),
        autoMirror = true,
    )
    val ExpandMore = glyph(
        "ExpandMore",
        p("M6 9l6 6 6-6"),
    )
    val ExpandLess = glyph(
        "ExpandLess",
        p("M18 15l-6-6-6 6"),
    )
    val Search = glyph(
        "Search",
        circle(11f, 11f, 8f, fillable = true),
        line(21f, 21f, 16.65f, 16.65f),
    )
    val Close = glyph(
        "Close",
        line(18f, 6f, 6f, 18f),
        line(6f, 6f, 18f, 18f),
    )
    val Add = glyph(
        "Add",
        line(12f, 5f, 12f, 19f),
        line(5f, 12f, 19f, 12f),
    )
    val Check = glyph(
        "Check",
        p("M20 6 9 17l-5-5"),
    )
    val CheckCircle = glyph(
        "CheckCircle",
        circle(12f, 12f, 10f, fillable = true),
        p("M9 12l2 2 4-4"),
    )
    val DoneAll = glyph(
        "DoneAll",
        p("M18 6 7 17l-5-5"),
        p("M22 10l-7.5 7.5L13 16"),
    )
    val Warning = glyph(
        "Warning",
        p("M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z", fillable = true),
        line(12f, 9f, 12f, 13f),
        dot(12f, 17f),
    )
    val ErrorOutline = glyph(
        "ErrorOutline",
        circle(12f, 12f, 10f, fillable = true),
        line(12f, 8f, 12f, 12f),
        dot(12f, 16f),
    )
    val Info = glyph(
        "Info",
        circle(12f, 12f, 10f, fillable = true),
        line(12f, 16f, 12f, 12f),
        dot(12f, 8f),
    )
    val Refresh = glyph(
        "Refresh",
        p("M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"),
        p("M3 3v5h5"),
        p("M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"),
        p("M16 16h5v5"),
    )
    val Settings = glyph(
        "Settings",
        p(
            "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z",
            fillable = true,
        ),
        circle(12f, 12f, 3f),
    )
    val Notifications = glyph(
        "Notifications",
        p("M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9", fillable = true),
        p("M10.3 21a1.94 1.94 0 0 0 3.4 0"),
    )
    val Delete = glyph(
        "Delete",
        line(3f, 6f, 21f, 6f),
        p("M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6", fillable = true),
        p("M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2"),
        line(10f, 11f, 10f, 17f),
        line(14f, 11f, 14f, 17f),
    )
    val DeleteSweep = glyph(
        "DeleteSweep",
        line(3f, 6f, 15f, 6f),
        p("M14 6v13a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6", fillable = true),
        p("M7 6V4a1 1 0 0 1 1-1h2a1 1 0 0 1 1 1v2"),
        line(17f, 10f, 21f, 10f),
        line(17f, 14f, 21f, 14f),
        line(17f, 18f, 20f, 18f),
    )
    val Edit = glyph(
        "Edit",
        p("M17 3a2.85 2.83 0 1 1 4 4L7.5 20.5 2 22l1.5-5.5Z", fillable = true),
        line(15f, 5f, 19f, 9f),
    )
    val Send = glyph(
        "Send",
        p(
            "M14.536 21.686a.5.5 0 0 0 .937-.024l6.5-19a.496.496 0 0 0-.635-.635l-19 6.5a.5.5 0 0 0-.024.937l7.93 3.18a2 2 0 0 1 1.112 1.11z",
            fillable = true,
        ),
        line(21.854f, 2.147f, 10.914f, 13.086f),
        autoMirror = true,
    )
    val Call = glyph(
        "Call",
        p(
            "M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z",
            fillable = true,
        ),
    )
    val LocationOn = glyph(
        "LocationOn",
        p("M20 10c0 4.993-5.539 10.193-7.399 11.799a1 1 0 0 1-1.202 0C9.539 20.193 4 14.993 4 10a8 8 0 0 1 16 0", fillable = true),
        circle(12f, 10f, 3f),
    )
    val Star = glyph(
        "Star",
        p("M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z", fillable = true),
    )
    val Lock = glyph(
        "Lock",
        rect(3f, 11f, 18f, 11f, rx = 2f, fillable = true),
        p("M7 11V7a5 5 0 0 1 10 0v4"),
    )
    val AccountCircle = glyph(
        "AccountCircle",
        circle(12f, 12f, 10f, fillable = true),
        circle(12f, 10f, 3f),
        p("M7 20.662V19a2 2 0 0 1 2-2h6a2 2 0 0 1 2 2v1.662"),
    )
    val Smartphone = glyph(
        "Smartphone",
        rect(5f, 2f, 14f, 20f, rx = 2f, fillable = true),
        dot(12f, 18f),
    )
    val ContentCopy = glyph(
        "ContentCopy",
        rect(8f, 8f, 14f, 14f, rx = 2f, fillable = true),
        p("M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"),
    )
    val OpenInNew = glyph(
        "OpenInNew",
        p("M15 3h6v6"),
        line(10f, 14f, 21f, 3f),
        p("M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"),
        autoMirror = true,
    )
    val Visibility = glyph(
        "Visibility",
        p("M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0", fillable = true),
        circle(12f, 12f, 3f),
    )
    val VisibilityOff = glyph(
        "VisibilityOff",
        p("M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49"),
        p("M14.084 14.158a3 3 0 0 1-4.242-4.242"),
        p("M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143"),
        line(2f, 2f, 22f, 22f),
    )
    val FlashOn = glyph(
        "FlashOn",
        p(
            "M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02A1 1 0 0 0 13 10h7a1 1 0 0 1 .78 1.63l-9.9 10.2a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14z",
            fillable = true,
        ),
        defaultActiveFill = true,
    )
    val FlashOff = glyph(
        "FlashOff",
        p("M10.513 4.856 13.12 2.17a.5.5 0 0 1 .86.46l-1.377 4.317"),
        p("M15.656 10H20a1 1 0 0 1 .78 1.63l-1.72 1.773"),
        p("M16.273 16.273 10.88 21.83a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14H4a1 1 0 0 1-.78-1.63l4.507-4.643"),
        line(2f, 2f, 22f, 22f),
    )
    val QrCodeScanner = glyph(
        "QrCodeScanner",
        p("M3 7V5a2 2 0 0 1 2-2h2"),
        p("M17 3h2a2 2 0 0 1 2 2v2"),
        p("M21 17v2a2 2 0 0 1-2 2h-2"),
        p("M7 21H5a2 2 0 0 1-2-2v-2"),
        rect(7f, 7f, 4f, 4f, rx = 0.8f, fillable = true),
        rect(13f, 7f, 4f, 4f, rx = 0.8f),
        rect(7f, 13f, 4f, 4f, rx = 0.8f),
        p("M14 14h3v3"),
    )
    /** 吉职码 / 动态校园码图标（Lucide qr-code 24×24 线性网格，零重叠）。 */
    val QrCode = glyph(
        "QrCode",
        rect(3f, 3f, 6f, 6f, rx = 1.2f, fillable = true),
        rect(15f, 3f, 6f, 6f, rx = 1.2f, fillable = true),
        rect(3f, 15f, 6f, 6f, rx = 1.2f, fillable = true),
        dot(15f, 15f),
        dot(21f, 15f),
        dot(18f, 18f),
        dot(15f, 21f),
        dot(21f, 21f),
    )
    val Bluetooth = glyph(
        "Bluetooth",
        p("M7 7l10 10-5 5V2l5 5L7 17"),
    )
    val PhotoLibrary = glyph(
        "PhotoLibrary",
        rect(3f, 3f, 18f, 18f, rx = 2f, fillable = true),
        circle(9f, 9f, 2f),
        p("M21 15l-3.086-3.086a2 2 0 0 0-2.828 0L6 21"),
    )
    val Smile = glyph(
        "Smile",
        circle(12f, 12f, 10f, fillable = true),
        p("M8 14s1.5 2 4 2 4-2 4-2"),
        dot(9f, 9.5f),
        dot(15f, 9.5f),
    )
    val Shower = glyph(
        "Shower",
        p("M4 4l2.5 2.5"),
        p("M13.5 6.5a4.95 4.95 0 0 0-7 7", fillable = true),
        line(15f, 5f, 5f, 15f),
        dot(14f, 17f),
        dot(10f, 16f),
        dot(13f, 13f),
        dot(16f, 10f),
        dot(17f, 14f),
        dot(19f, 17f),
    )
    val LocalLaundry = glyph(
        "LocalLaundry",
        rect(3f, 2f, 18f, 20f, rx = 2f, fillable = true),
        line(3f, 6f, 21f, 6f),
        circle(12f, 13f, 5f),
        p("M12 18a2.5 2.5 0 0 0 0-5 2.5 2.5 0 0 1 0-5"),
        dot(17f, 4f),
    )
    val Key = glyph(
        "Key",
        p(
            "M2.586 17.414A2 2 0 0 0 2 18.828V21a1 1 0 0 0 1 1h3a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h1a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h.172a2 2 0 0 0 1.414-.586l.814-.814a6.5 6.5 0 1 0-4-4z",
            fillable = true,
        ),
        circle(16.5f, 7.5f, 0.75f),
    )
    val Schedule = glyph(
        "Schedule",
        circle(12f, 12f, 10f, fillable = true),
        p("M12 6v6l4 2"),
    )
    val Timer = glyph(
        "Timer",
        line(10f, 2f, 14f, 2f),
        line(12f, 14f, 15f, 11f),
        circle(12f, 14f, 8f, fillable = true),
    )
    val Shield = glyph(
        "Shield",
        p(
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            fillable = true,
        ),
        p("M9 12l2 2 4-4"),
    )
    val CloudDownload = glyph(
        "CloudDownload",
        p("M12 13v8l-4-4"),
        p("M12 21l4-4"),
        p("M4.393 15.269A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.436 8.284"),
    )
    val SystemUpdate = glyph(
        "SystemUpdate",
        rect(5f, 2f, 14f, 20f, rx = 2f, fillable = true),
        line(12f, 8f, 12f, 15f),
        p("M9.5 12.5 12 15l2.5-2.5"),
    )
    val Code = glyph(
        "Code",
        p("M18 16l4-4-4-4"),
        p("M6 8l-4 4 4 4"),
        line(14.5f, 4f, 9.5f, 20f),
    )
    val ColorLens = glyph(
        "ColorLens",
        p(
            "M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10c.926 0 1.648-.746 1.648-1.688 0-.437-.18-.835-.437-1.125-.29-.289-.438-.652-.438-1.125a1.64 1.64 0 0 1 1.668-1.668h1.996c3.051 0 5.555-2.503 5.555-5.554C21.965 6.012 17.461 2 12 2z",
            fillable = true,
        ),
        dot(13.5f, 6.5f),
        dot(17.5f, 10.5f),
        dot(8.5f, 7.5f),
        dot(6.5f, 12.5f),
    )
    val Shuffle = glyph(
        "Shuffle",
        p("M2 18h1.4c1.3 0 2.5-.6 3.3-1.7l6.1-8.6c.7-1.1 2-1.7 3.3-1.7H22"),
        p("M18 2l4 4-4 4"),
        p("M2 6h1.9c1.5 0 2.9.9 3.6 2.2"),
        p("M22 18h-5.9c-1.3 0-2.6-.7-3.3-1.8l-.5-.8"),
        p("M18 14l4 4-4 4"),
    )
    val AttachFile = glyph(
        "AttachFile",
        p("M13.234 20.252 21 12.3a4.95 4.95 0 0 0-7-7l-9.2 9.19a3.5 3.5 0 0 0 4.95 4.95l8.48-8.49a2 2 0 0 0-2.83-2.83l-7.07 7.07"),
    )

    // ── 校园业务图标（全量 Lucide 现代圆角线性风格） ───────────────────────────
    val School = glyph(
        "School",
        p(
            "M21.42 10.922a1 1 0 0 0-.019-1.838L12.83 5.18a2 2 0 0 0-1.66 0L2.6 9.08a1 1 0 0 0 0 1.832l8.57 3.908a2 2 0 0 0 1.66 0z",
            fillable = true,
        ),
        line(22f, 10f, 22f, 16f),
        p("M6 12.5V16a6 3 0 0 0 12 0v-3.5"),
    )
    val Grade = glyph(
        "Grade",
        circle(12f, 8f, 6f, fillable = true),
        p("M15.477 12.89 17 22l-5-3-5 3 1.523-9.11"),
    )
    val MeetingRoom = glyph(
        "MeetingRoom",
        p("M13 4h3a2 2 0 0 1 2 2v14"),
        line(2f, 20f, 5f, 20f),
        line(13f, 20f, 22f, 20f),
        dot(10f, 12f),
        p("M13 4.562v16.157a1 1 0 0 1-1.242.97L5 20V5.562a2 2 0 0 1 1.515-1.94l4-1A2 2 0 0 1 13 4.561Z", fillable = true),
    )
    val AccountBalanceWallet = glyph(
        "AccountBalanceWallet",
        p("M19 7V4a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15a1 1 0 0 1 1 1v4h-3a2 2 0 0 0 0 4h3a1 1 0 0 0 1-1v-2a1 1 0 0 0-1-1"),
        p("M3 5v14a2 2 0 0 0 2 2h15a1 1 0 0 0 1-1v-4"),
    )
    val CreditCard = glyph(
        "CreditCard",
        rect(2f, 5f, 20f, 14f, rx = 2f, fillable = true),
        line(2f, 10f, 22f, 10f),
    )
    val AddCard = glyph(
        "AddCard",
        p("M22 10V7a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h9"),
        line(2f, 10f, 22f, 10f),
        line(19f, 15f, 19f, 21f),
        line(16f, 18f, 22f, 18f),
    )
    val MenuBook = glyph(
        "MenuBook",
        line(12f, 7f, 12f, 21f),
        p(
            "M3 18a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h5a4 4 0 0 1 4 4 4 4 0 0 1 4-4h5a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1h-6a3 3 0 0 0-3 3 3 3 0 0 0-3-3z",
            fillable = true,
        ),
        autoMirror = true,
    )
    val Campaign = glyph(
        "Campaign",
        p("M3 11l18-5v12L3 14v-3z", fillable = true),
        p("M11.6 16.8a3 3 0 1 1-5.8-1.6"),
    )
    val EventNote = glyph(
        "EventNote",
        rect(8f, 2f, 8f, 4f, rx = 1f),
        p("M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2", fillable = true),
        line(12f, 11f, 16f, 11f),
        line(12f, 16f, 16f, 16f),
        dot(8f, 11f),
        dot(8f, 16f),
        autoMirror = true,
    )
    val Explore = glyph(
        "Explore",
        circle(12f, 12f, 10f, fillable = true),
        p("M16.24 7.76l-1.804 5.411a2 2 0 0 1-1.265 1.265L7.76 16.24l1.804-5.411a2 2 0 0 1 1.265-1.265z"),
    )
    val TaskAlt = glyph(
        "TaskAlt",
        p("M3 17l2 2 4-4"),
        p("M3 7l2 2 4-4"),
        line(13f, 6f, 21f, 6f),
        line(13f, 12f, 21f, 12f),
        line(13f, 18f, 21f, 18f),
    )
    val RateReview = glyph(
        "RateReview",
        p("M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z", fillable = true),
        line(13f, 8f, 7f, 8f),
        line(17f, 12f, 7f, 12f),
    )
    val Description = glyph(
        "Description",
        p("M15 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7Z", fillable = true),
        p("M14 2v4a2 2 0 0 0 2 2h4"),
        line(10f, 9f, 8f, 9f),
        line(16f, 13f, 8f, 13f),
        line(16f, 17f, 8f, 17f),
    )
    val WorkOutline = glyph(
        "WorkOutline",
        rect(2f, 6f, 20f, 14f, rx = 2f, fillable = true),
        p("M16 20V4a2 2 0 0 0-2-2h-4a2 2 0 0 0-2 2v16"),
    )
    val CardGiftcard = glyph(
        "CardGiftcard",
        rect(3f, 8f, 18f, 4f, rx = 1f, fillable = true),
        line(12f, 8f, 12f, 21f),
        p("M19 12v7a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-7"),
        p("M7.5 8a2.5 2.5 0 0 1 0-5A4.8 8 0 0 1 12 8a4.8 8 0 0 1 4.5-5 2.5 2.5 0 0 1 0 5"),
    )
    val Build = glyph(
        "Build",
        p(
            "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z",
            fillable = true,
        ),
    )
    val Forum = glyph(
        "Forum",
        p("M14 9a2 2 0 0 1-2 2H6l-4 4V4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2z", fillable = true),
        p("M18 9h2a2 2 0 0 1 2 2v11l-4-4h-6a2 2 0 0 1-2-2v-1"),
    )
    val Storefront = glyph(
        "Storefront",
        p("M2 7l4.41-4.41A2 2 0 0 1 7.83 2h8.34a2 2 0 0 1 1.42.59L22 7"),
        p("M4 12v8a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8", fillable = true),
        p("M15 22v-4a2 2 0 0 0-2-2h-2a2 2 0 0 0-2 2v4"),
        line(2f, 7f, 22f, 7f),
        p("M22 7v3a2 2 0 0 1-2 2a2.7 2.7 0 0 1-1.59-.63.7.7 0 0 0-.82 0A2.7 2.7 0 0 1 16 12a2.7 2.7 0 0 1-1.59-.63.7.7 0 0 0-.82 0A2.7 2.7 0 0 1 12 12a2.7 2.7 0 0 1-1.59-.63.7.7 0 0 0-.82 0A2.7 2.7 0 0 1 8 12a2.7 2.7 0 0 1-1.59-.63.7.7 0 0 0-.82 0A2.7 2.7 0 0 1 4 12a2 2 0 0 1-2-2V7"),
    )
    val VolunteerHeart = glyph(
        "VolunteerHeart",
        p(
            "M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z",
            fillable = true,
        ),
    )
    val HallService = glyph(
        "HallService",
        p("M6 22V4a2 2 0 0 1 2-2h8a2 2 0 0 1 2 2v18Z", fillable = true),
        p("M6 12H4a2 2 0 0 0-2 2v6a2 2 0 0 0 2 2h2"),
        p("M18 9h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-2"),
        line(10f, 6f, 14f, 6f),
        line(10f, 10f, 14f, 10f),
        line(10f, 14f, 14f, 14f),
        line(10f, 18f, 14f, 18f),
    )
    val FindLost = glyph(
        "FindLost",
        p("M21 10V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l2-1.14"),
        line(7.5f, 4.27f, 16.5f, 9.42f),
        p("M3.29 7 12 12l8.71-5"),
        line(12f, 22f, 12f, 12f),
        circle(18.5f, 15.5f, 2.5f, fillable = true),
        line(20.27f, 17.27f, 22f, 19f),
    )
    val MarkEmailUnread = glyph(
        "MarkEmailUnread",
        rect(2f, 4f, 20f, 16f, rx = 2f, fillable = true),
        p("M22 7l-8.97 5.7a1.94 1.94 0 0 1-2.06 0L2 7"),
    )

    // ── 一卡通分类与统计 ──────────────────────────────────────────────────────
    val Restaurant = glyph(
        "Restaurant",
        p("M3 2v7c0 1.1.9 2 2 2h4a2 2 0 0 0 2-2V2"),
        line(7f, 2f, 7f, 22f),
        p("M21 15V2a5 5 0 0 0-5 5v6c0 1.1.9 2 2 2h3Zm0 0v7"),
    )
    val Plug = glyph(
        "Plug",
        p("M9 7V3"),
        p("M15 7V3"),
        p("M6 7h12v4a6 6 0 0 1-12 0V7Z", fillable = true),
        p("M12 17v4"),
    )
    val Bolt = glyph(
        "Bolt",
        p(
            "M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02A1 1 0 0 0 13 10h7a1 1 0 0 1 .78 1.63l-9.9 10.2a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14z",
            fillable = true,
        ),
    )
    val ShoppingBag = glyph(
        "ShoppingBag",
        p("M6 2 3 6v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6l-3-4Z", fillable = true),
        line(3f, 6f, 21f, 6f),
        p("M16 10a4 4 0 0 1-8 0"),
    )
    val ReceiptLong = glyph(
        "ReceiptLong",
        p("M4 2v20l2-1 2 1 2-1 2 1 2-1 2 1 2-1 2 1V2l-2 1-2-1-2 1-2-1-2 1-2-1-2 1Z", fillable = true),
        line(14f, 8f, 8f, 8f),
        line(16f, 12f, 8f, 12f),
        line(13f, 16f, 8f, 16f),
        autoMirror = true,
    )

    // ── 数据分析与收藏 ────────────────────────────────────────────────────────
    val TrendingUp = glyph(
        "TrendingUp",
        p("M22 7l-8.5 8.5-5-5L2 17"),
        p("M16 7h6v6"),
    )
    val Calculate = glyph(
        "Calculate",
        rect(4f, 2f, 16f, 20f, rx = 2f, fillable = true),
        line(8f, 6f, 16f, 6f),
        line(16f, 14f, 16f, 18f),
        dot(8f, 10f),
        dot(12f, 10f),
        dot(16f, 10f),
        dot(8f, 14f),
        dot(12f, 14f),
        dot(8f, 18f),
        dot(12f, 18f),
    )
    val BookmarkBorder = glyph(
        "BookmarkBorder",
        p("M19 21l-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z", fillable = true),
    )
    val Bookmark = glyph(
        "Bookmark",
        p("M19 21l-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z", fillable = true),
        line(9.5f, 9f, 14.5f, 9f),
        defaultActiveFill = true,
    )
    val AutoAwesome = glyph(
        "AutoAwesome",
        p(
            "M9.937 15.5A2 2 0 0 0 8.5 14.063l-6.135-1.582a.5.5 0 0 1 0-.962L8.5 9.936A2 2 0 0 0 9.937 8.5l1.582-6.135a.5.5 0 0 1 .963 0L14.063 8.5A2 2 0 0 0 15.5 9.937l6.135 1.581a.5.5 0 0 1 0 .964L15.5 14.063a2 2 0 0 0-1.437 1.437l-1.582 6.135a.5.5 0 0 1-.963 0z",
            fillable = true,
        ),
        line(20f, 3f, 20f, 7f),
        line(18f, 5f, 22f, 5f),
        line(4f, 17f, 4f, 19f),
        line(3f, 18f, 5f, 18f),
    )

    // ── 天气图标 ──────────────────────────────────────────────────────────────
    /** 晴天的中性风线图标，不使用太阳或月亮造型。 */
    val Wind = glyph(
        "Wind",
        p("M3 8h11a3 3 0 1 0-3-3"),
        p("M3 12h16a3 3 0 1 1-3 3"),
        p("M3 16h7"),
    )
    val Cloud = glyph(
        "Cloud",
        p("M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z", fillable = true),
    )
    val WaterDrop = glyph(
        "WaterDrop",
        p("M12 2.69l5.66 5.66a8 8 0 1 1-11.31 0z", fillable = true),
    )
    val Thunderstorm = glyph(
        "Thunderstorm",
        p("M6 16.326A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 .5 8.973"),
        p("M13 12l-3 5h4l-3 5"),
    )
    val AcUnit = glyph(
        "AcUnit",
        line(2f, 12f, 22f, 12f),
        line(12f, 2f, 12f, 22f),
        p("M20 16l-4-4 4-4"),
        p("M4 8l4 4-4 4"),
        p("M16 4l-4 4-4-4"),
        p("M8 20l4-4 4 4"),
    )
    /** 取快递入口（Lucide package 风格，保持同一描边网格）。 */
    val Parcel = glyph(
        "Parcel",
        p("M21 8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16Z"),
        p("m3.3 7 8.7 5 8.7-5"),
        p("M12 22V12"),
        p("m7.5 4.27 9 5.15"),
    )

    // ── 交通出行 ──────────────────────────────────────────────────────────────
    /** 12306 列车查询入口：正面列车 + 车灯与轨道。 */
    val TrainFront = glyph(
        "TrainFront",
        rect(5f, 3f, 14f, 15f, rx = 4f, fillable = true),
        line(5f, 10f, 19f, 10f),
        circle(9f, 14f, 1f),
        circle(15f, 14f, 1f),
        p("M8 18l-2 3"),
        p("M16 18l2 3"),
    )

    /** 公交查询占位入口：保持与列车图标一致的圆角线性网格。 */
    val BusFront = glyph(
        "BusFront",
        rect(4f, 3f, 16f, 16f, rx = 3f, fillable = true),
        line(4f, 10f, 20f, 10f),
        line(12f, 3f, 12f, 10f),
        circle(8f, 15.5f, 1f),
        circle(16f, 15.5f, 1f),
        line(8f, 19f, 6f, 22f),
        line(16f, 19f, 18f, 22f),
    )

    /** 火车票查询：交换出发站与到达站。 */
    val SwapVert = glyph(
        "SwapVert",
        p("M8 3v18"),
        p("M4 7l4-4 4 4"),
        p("M16 21V3"),
        p("M12 17l4 4 4-4"),
    )

    /** 全量图标索引（用于单测验证每个图标都合法解析且处于 24×24 视口内）。 */
    val allGlyphs: List<MorphGlyph> by lazy {
        listOf(
            HomeOutlined, HomeFilled, CalendarMonth, CalendarMonthFilled,
            GridOutlined, GridFilled, PersonOutline, PersonFilled,
            ArrowBack, ChevronRight, ExpandMore, ExpandLess,
            Search, Close, Add, Check, CheckCircle, DoneAll,
            Warning, ErrorOutline, Info, Refresh, Settings, Notifications,
            Delete, DeleteSweep, Edit, Send, Call, LocationOn, Star, Lock,
            AccountCircle, Smartphone, ContentCopy, OpenInNew,
            Visibility, VisibilityOff, FlashOn, FlashOff,
            QrCodeScanner, QrCode, Bluetooth, PhotoLibrary, Smile, Shower, LocalLaundry, Key,
            Schedule, Timer, Shield, CloudDownload, SystemUpdate, Code,
            ColorLens, Shuffle, AttachFile,
            School, Grade, MeetingRoom, AccountBalanceWallet, CreditCard, AddCard,
            MenuBook, Campaign, EventNote, Explore, TaskAlt, RateReview,
            Description, WorkOutline, CardGiftcard, Build, Forum, Storefront,
            VolunteerHeart, HallService, FindLost, MarkEmailUnread,
            Restaurant, Bolt, ShoppingBag, ReceiptLong,
            TrendingUp, Calculate, BookmarkBorder, Bookmark, AutoAwesome,
            Wind, Cloud, WaterDrop, Thunderstorm, AcUnit, Parcel,
            TrainFront, BusFront, SwapVert,
        )
    }
}
