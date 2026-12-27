// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

/**
 * Built-in Official Presets for Sunaro's decoupled theme engine.
 */
object OfficialPresets {
    const val ID_INK = "official.warm_ink"
    const val ID_DUSK = "official.dusk"
    const val ID_DUSK_DAYLIGHT = "official.dusk_daylight"
    const val ID_HOLO_RAIN = "official.holo_rain"
    const val ID_MIDNIGHT_AMBER = "official.midnight_amber"
    const val ID_MATERIAL_YOU = "official.material_you"
    const val ID_MINIMAL_LIGHT = "official.minimal_light"

    /**
     * Default flagship look: "Dusk" warm-graphite dark + "Daylight" warm-paper light,
     * following the system day/night setting. One soft glow, no neon, neutral ink actions.
     */
    val duskDaylight: ThemePreset = ThemePreset(
        id = ID_DUSK_DAYLIGHT,
        name = "暮色 · 晨光",
        official = true,
        mode = ThemeMode.SYSTEM,
        dynamicColor = false,
        palette = ThemePalette(
            background = "#141317",
            surface = "#1C1B20",
            surfaceVariant = "#2A2830",
            primary = "#F2B8A0",
            secondary = "#B6A6F0",
            accent = "#E8A0B4",
            onBackground = "#EDEBF0",
            onSurface = "#E6E3EA",
            muted = "#9A96A3",
            outline = "#34323A",
            telemetry = "#C9C4D3",
            error = "#FF8A80",
            comfortTint = "#F5B98A"
        ),
        aurora = listOf("#F2AA8C", "#968CE6", "#E89AB0"),
        edgeA = "#B6A6F0",
        edgeB = "#F2B8A0",
        moodTints = mapOf(
            "calm" to "#9FB8E8",
            "warm" to "#F2AA8C",
            "curious" to "#B6A6F0",
            "concerned" to "#E8909A",
            "playful" to "#F0C987",
            "focused" to "#A8C3D9"
        ),
        shape = ShapeSpec(capsuleDp = 999, cardDp = 22, inputDp = 30),
        blurDp = 24,
        glow = 0.75f,
        ambient = AmbientStyle.SOFT_ORB,
        light = ThemeVariant(
            palette = ThemePalette(
                background = "#F6F4F0",
                surface = "#FFFFFF",
                surfaceVariant = "#E9E5DE",
                primary = "#FF7A45",
                secondary = "#7F6FD8",
                accent = "#D46A88",
                onBackground = "#1D1D1F",
                onSurface = "#1D1D1F",
                muted = "#8E8E93",
                outline = "#DDD8D0",
                telemetry = "#6E6A64",
                error = "#D93A3A",
                comfortTint = "#F0A050"
            ),
            aurora = listOf("#FFD6BE", "#DCD2FF", "#FFE4D4"),
            edgeA = "#A394E8",
            edgeB = "#FF7A45",
            moodTints = mapOf(
                "calm" to "#FF7A45",
                "warm" to "#FF7A45",
                "curious" to "#9B8AE6",
                "concerned" to "#E86C7A",
                "playful" to "#F5A623",
                "focused" to "#6D94C5"
            ),
            glow = 1.0f
        )
    )

    /** Same paper, graphite and soft light as Dusk/Daylight. Reserve ink for actions. */
    val ink: ThemePreset = duskDaylight.copy(
        id = ID_INK,
        name = "暖调黑白",
        palette = duskDaylight.palette.copy(
            primary = "#EFEDE9", secondary = "#C8C2BC", accent = "#E4D7CD",
            muted = "#BEBAC3", surface = "#252428", surfaceVariant = "#302F32"
        ),
        aurora = listOf("#BC7453", "#83739C", "#B78973"),
        edgeA = "#C4BCB5", edgeB = "#D5B29B",
        moodTints = mapOf("calm" to "#A7A3AA", "warm" to "#C58F74", "curious" to "#A59BB4",
            "concerned" to "#AE8582", "playful" to "#BE9D79", "focused" to "#85939E"),
        glow = .46f,
        light = requireNotNull(duskDaylight.light).let { day ->
            day.copy(
                palette = day.palette.copy(
                    primary = "#252523", secondary = "#55504A", accent = "#554D47",
                    muted = "#69635E", error = "#AF332C"
                ),
                aurora = listOf("#FFD6BE", "#DCD2FF", "#F2DACC"),
                edgeA = "#AB9A93", edgeB = "#D0A990",
                moodTints = mapOf("calm" to "#F1E1CC", "warm" to "#FFCEA9", "curious" to "#DBD2EA",
                    "concerned" to "#F2C9BC", "playful" to "#F7D8A6", "focused" to "#C7D4E1"),
                glow = .60f
            )
        }
    )

    val dusk = duskDaylight.copy(
        id = ID_DUSK,
        name = "暮色",
        mode = ThemeMode.DARK,
        light = null
    )

    val holoRain: ThemePreset = ThemePreset(
        id = ID_HOLO_RAIN,
        name = "全息雨夜蓝紫",
        official = true,
        mode = ThemeMode.DARK,
        dynamicColor = false,
        palette = ThemePalette(
            background = "#000000",
            surface = "#0B0B14",
            surfaceVariant = "#141426",
            primary = "#8E7CFF",
            secondary = "#4FC3F7",
            accent = "#FF4FD8",
            onBackground = "#F3F4FF",
            onSurface = "#E5E7FB",
            muted = "#8B90B2",
            outline = "#2C2E4A",
            telemetry = "#7FDBFF",
            error = "#FF6B8A",
            comfortTint = "#FF9E4F"
        ),
        aurora = listOf("#3A1C71", "#5B2EFF", "#00B4FF", "#FF3CAC"),
        edgeA = "#00E5FF",
        edgeB = "#FF2BD6",
        moodTints = mapOf(
            "calm" to "#4FC3F7",
            "warm" to "#FF8AD8",
            "curious" to "#8E7CFF",
            "concerned" to "#FF6B8A",
            "playful" to "#00E5FF",
            "focused" to "#B49BFF"
        ),
        shape = ShapeSpec(capsuleDp = 24, cardDp = 20, inputDp = 28),
        blurDp = 20,
        glow = 0.9f
    )

    val midnightAmber: ThemePreset = ThemePreset(
        id = ID_MIDNIGHT_AMBER,
        name = "深夜琥珀",
        official = true,
        mode = ThemeMode.DARK,
        dynamicColor = false,
        palette = ThemePalette(
            background = "#000000",
            surface = "#120C06",
            surfaceVariant = "#1E140B",
            primary = "#FFB547",
            secondary = "#FF7A3D",
            accent = "#FFD58A",
            onBackground = "#FFF6E8",
            onSurface = "#F5E4CE",
            muted = "#A88B6A",
            outline = "#3A2817",
            telemetry = "#FFD58A",
            error = "#FF6B6B",
            comfortTint = "#FF8C32"
        ),
        aurora = listOf("#2B1200", "#7A3500", "#FF8A00", "#FFC46B"),
        edgeA = "#FF9E3D",
        edgeB = "#FF3D6E",
        moodTints = mapOf(
            "calm" to "#FFB547",
            "warm" to "#FF8A00",
            "curious" to "#FFD58A",
            "concerned" to "#FF5E5E",
            "playful" to "#FFC46B",
            "focused" to "#FF7A3D"
        ),
        shape = ShapeSpec(capsuleDp = 24, cardDp = 20, inputDp = 28),
        blurDp = 18,
        glow = 0.85f
    )

    val materialYou: ThemePreset = ThemePreset(
        id = ID_MATERIAL_YOU,
        name = "跟随系统动态取色",
        official = true,
        mode = ThemeMode.SYSTEM,
        dynamicColor = true,
        palette = ThemePalette(
            background = "#101218",
            surface = "#181B24",
            surfaceVariant = "#242836",
            primary = "#8FA8FF",
            secondary = "#76C7C0",
            accent = "#D6A8FF",
            onBackground = "#ECEEF5",
            onSurface = "#E2E5F0",
            muted = "#959CB2",
            outline = "#383D4F",
            telemetry = "#9CC8FF",
            error = "#FF758F",
            comfortTint = "#FFA65C"
        ),
        aurora = listOf("#28355C", "#4E68B8", "#6EA8E5", "#9B8AF0"),
        edgeA = "#80C8FF",
        edgeB = "#C29BFF",
        moodTints = mapOf(
            "calm" to "#76C7C0",
            "warm" to "#F5A97F",
            "curious" to "#8FA8FF",
            "concerned" to "#FF758F",
            "playful" to "#A6E3A1",
            "focused" to "#B4BEFE"
        ),
        shape = ShapeSpec(capsuleDp = 24, cardDp = 20, inputDp = 28),
        blurDp = 16,
        glow = 0.7f
    )

    val minimalLight: ThemePreset = ThemePreset(
        id = ID_MINIMAL_LIGHT,
        name = "极简晨光",
        official = true,
        mode = ThemeMode.LIGHT,
        dynamicColor = false,
        palette = ThemePalette(
            background = "#F7F7FA",
            surface = "#FFFFFF",
            surfaceVariant = "#ECEEF5",
            primary = "#5B5BD6",
            secondary = "#2B8AE2",
            accent = "#D946EF",
            onBackground = "#111118",
            onSurface = "#1A1B25",
            muted = "#64677E",
            outline = "#D6D8E4",
            telemetry = "#3E47A6",
            error = "#D9385A",
            comfortTint = "#F59E0B"
        ),
        aurora = listOf("#DCE3FF", "#C4B5FD", "#A5F3FC", "#FBCFE8"),
        edgeA = "#38BDF8",
        edgeB = "#C084FC",
        moodTints = mapOf(
            "calm" to "#2B8AE2",
            "warm" to "#EC4899",
            "curious" to "#5B5BD6",
            "concerned" to "#E11D48",
            "playful" to "#0EA5E9",
            "focused" to "#6366F1"
        ),
        shape = ShapeSpec(capsuleDp = 24, cardDp = 20, inputDp = 28),
        blurDp = 14,
        glow = 0.55f
    )

    val all: List<ThemePreset> = listOf(
        ink,
        dusk,
        duskDaylight,
        holoRain,
        midnightAmber,
        materialYou,
        minimalLight
    )
}
