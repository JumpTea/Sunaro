// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.CorePrettyJson
import io.sunaro.app.core.store.JsonStore
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

interface AppearanceHost {
    val appearance: AppearanceRepository
}

enum class AppearanceSaveState { SAVED, PENDING, FAILED, UNREADABLE }

class AppearanceRepository(
    private val store: JsonStore,
    private val persistScope: CoroutineScope? = null
) {

    private val stateLock = Any()
    private val writer = Any()
    private val _saveState = MutableStateFlow(AppearanceSaveState.SAVED)
    val saveState = _saveState.asStateFlow()
    private var pending: AppearanceConfig? = null
    private var persistJob: Job? = null
    private val _config = MutableStateFlow(loadAndMigrate())
    val config: StateFlow<AppearanceConfig> = _config.asStateFlow()

    init {
        if (pending != null) {
            schedulePersist()
            if (persistScope == null) flush()
        }
    }

    private fun loadAndMigrate(): AppearanceConfig {
        val loaded = store.read(STORE_NAME, AppearanceConfig.serializer())
        if (loaded == null) {
            val file = store.fileFor(STORE_NAME).toPath()
            if (!Files.notExists(file) || !Files.notExists(file.resolveSibling("${file.fileName}.bak"))) {
                _saveState.value = AppearanceSaveState.UNREADABLE
            }
            return AppearanceConfig()
        }
        if (loaded.schemaVersion !in 1..AppearanceConfig.CURRENT_SCHEMA_VERSION) {
            _saveState.value = AppearanceSaveState.UNREADABLE
            return AppearanceConfig()
        }
        var migrated = loaded
        var changed = false

        // Only migrate stock labels, preserving user-defined names.
        val currentBrand = migrated.intro.labels.brand
        val label = currentBrand.trim().removePrefix("|||").trim()
        if (currentBrand != "Sunaro" && isAsciiStockSunaro(label)) {
            migrated = migrated.copy(
                intro = migrated.intro.copy(
                    labels = migrated.intro.labels.copy(brand = "Sunaro")
                )
            )
            changed = true
        }

        if (loaded.schemaVersion < AppearanceConfig.CURRENT_SCHEMA_VERSION) {
            // Upgrade v1 default Chinese splash lines to new official English classic default
            if (loaded.schemaVersion < 3 && loaded.splash.lines == OfficialSplashCaptions.COMPANION_ZH) {
                migrated = migrated.copy(
                    splash = migrated.splash.copy(lines = OfficialSplashCaptions.CLASSIC_EN)
                )
            }
            // v4: the new "Dusk · Daylight" look replaces the old Holo Rain default.
            // Users still on the untouched old default move over; Holo Rain stays selectable.
            if (loaded.schemaVersion < 4 &&
                migrated.activePresetId == OfficialPresets.ID_HOLO_RAIN &&
                migrated.paletteOverride == PaletteOverride()
            ) {
                migrated = migrated.copy(
                    activePresetId = OfficialPresets.ID_DUSK_DAYLIGHT,
                    microFx = migrated.microFx.copy(
                        chromaticEdge = false,
                        scanlines = false
                    )
                )
            }
            if (loaded.schemaVersion < 5) {
                // Old installations could inherit global scanlines. Reset once, then respect opt-ins.
                val oldDefault = SplashConfig(style = SplashStyle.SILHOUETTE_NEON)
                migrated = migrated.copy(
                    microFx = migrated.microFx.copy(scanlines = false),
                    splash = if (migrated.splash == oldDefault) SplashConfig() else migrated.splash
                )
            }
            if (loaded.schemaVersion == 5) {
                val ring = when {
                    loaded.spiritStyles[loaded.spirit]?.look != SpiritLook.HALO -> null
                    loaded.spirit == io.sunaro.app.core.brain.WindSpirit.REFOLO -> Ring.TIDE
                    else -> Ring.CORONA
                }
                migrated = migrated.copy(ring = ring, spiritStyles = loaded.spiritStyles.mapValues { (_, style) ->
                    if (style.look == SpiritLook.HALO) style.copy(look = SpiritLook.INK) else style
                })
            }
            // The Meet name is stable across releases. Keep explicit choices and custom media.
            migrated = migrated.copy(schemaVersion = AppearanceConfig.CURRENT_SCHEMA_VERSION)
            changed = true
        }

        if (changed) pending = migrated
        return migrated
    }

    fun allPresets(): List<ThemePreset> {
        return OfficialPresets.all + _config.value.customPresets
    }

    fun activePreset(): ThemePreset {
        return activePreset(_config.value)
    }

    private fun activePreset(current: AppearanceConfig): ThemePreset {
        val base = (OfficialPresets.all + current.customPresets).firstOrNull { it.id == current.activePresetId }
            ?: OfficialPresets.duskDaylight
        val ov = current.paletteOverride
        val mergedPalette = base.palette.copy(
            primary = ov.primary?.takeIf { ColorMath.isValidHex(it) } ?: base.palette.primary,
            accent = ov.accent?.takeIf { ColorMath.isValidHex(it) } ?: base.palette.accent,
            background = ov.background?.takeIf { ColorMath.isValidHex(it) } ?: base.palette.background
        )
        return base.copy(palette = mergedPalette)
    }

    fun update(transform: (AppearanceConfig) -> AppearanceConfig) {
        synchronized(stateLock) {
            val next = sanitizedForStorage(transform(_config.value))
            if (next == _config.value) return
            _config.value = next
            if (_saveState.value == AppearanceSaveState.UNREADABLE) return
            pending = next
            schedulePersist()
        }
        if (persistScope == null) flush()
    }

    private fun schedulePersist() {
        _saveState.value = AppearanceSaveState.PENDING
        val scope = persistScope ?: return
        persistJob?.cancel()
        persistJob = scope.launch(Dispatchers.IO) {
            delay(250L)
            writeLatest(coroutineContext[Job])
        }
    }

    fun flush() = writeLatest(null)

    /** Always snapshot after taking the writer lock. A cancelled older job can never overwrite a newer write. */
    private fun writeLatest(scheduled: Job?): Boolean = synchronized(writer) {
        val next = synchronized(stateLock) {
            if (_saveState.value == AppearanceSaveState.UNREADABLE) return false
            if (scheduled != null && scheduled !== persistJob) return false
            if (scheduled == null) persistJob?.cancel()
            persistJob = null
            pending
        } ?: return true
        val saved = store.write(STORE_NAME, AppearanceConfig.serializer(), next)
        synchronized(stateLock) { completeWrite(next, saved) }
        saved
    }

    private fun completeWrite(next: AppearanceConfig, saved: Boolean) {
        if (pending !== next) return
        if (saved) pending = null
        _saveState.value = if (saved) AppearanceSaveState.SAVED else AppearanceSaveState.FAILED
    }

    fun selectPreset(presetId: String) {
        if (allPresets().none { it.id == presetId }) return
        update { current ->
            if (current.activePresetId == presetId) current
            else current.copy(activePresetId = presetId, paletteOverride = PaletteOverride())
        }
    }

    fun exportPackage(): String {
        val current = _config.value
        val pkg = AppearancePackage(
            schema = AppearanceConfig.CURRENT_SCHEMA_VERSION,
            presets = listOf(activePreset(current)) + current.customPresets.filter { it.id != current.activePresetId },
            config = current.forSharing()
        )
        return CorePrettyJson.encodeToString(AppearancePackage.serializer(), pkg).withValidSurrogates()
    }

    fun importPackage(rawJson: String): Result<Int> {
        val pkg = try {
            CoreJson.decodeFromString(AppearancePackage.serializer(), rawJson)
        } catch (t: Throwable) {
            if (t is VirtualMachineError && t !is StackOverflowError) throw t
            return Result.failure(IllegalArgumentException())
        }
        val supported = 1..AppearanceConfig.CURRENT_SCHEMA_VERSION
        if (pkg.schema !in supported || pkg.config?.let { it.schemaVersion !in supported } == true) {
            return Result.failure(IllegalArgumentException())
        }

        val validatedPresets = pkg.presets
            .filter { validatePreset(it) }
            .map { preset ->
                val customId = if (preset.id.startsWith("custom.")) preset.id else "custom.${preset.id}"
                preset.copy(id = customId, official = false)
            }

        if (validatedPresets.isEmpty() && pkg.config == null) {
            return Result.failure(IllegalArgumentException())
        }

        val before = _config.value
        val beforePending: AppearanceConfig?
        val beforeState: AppearanceSaveState
        synchronized(stateLock) {
            beforePending = pending
            beforeState = _saveState.value
        }

        update { existing ->
            val mergedMap = LinkedHashMap<String, ThemePreset>()
            existing.customPresets.forEach { mergedMap[it.id] = it }
            validatedPresets.forEach { mergedMap[it.id] = it }
            val importedCfg = pkg.config
            val nextActive = validatedPresets.firstOrNull()?.id
                ?: importedCfg?.activePresetId?.takeIf { id ->
                    (OfficialPresets.all + mergedMap.values).any { it.id == id }
                }
                ?: existing.activePresetId

            existing.copy(
                activePresetId = nextActive,
                customPresets = mergedMap.values.toList(),
                paletteOverride = importedCfg?.paletteOverride?.let(::sanitizeOverride) ?: existing.paletteOverride,
                splash = importedCfg?.splash?.withLocalAssets(existing.splash) ?: existing.splash,
                intro = importedCfg?.intro?.let {
                    it.copy(
                        holdMs = it.holdMs.coerceIn(0L, 60_000L),
                        labels = existing.intro.labels
                    )
                } ?: existing.intro,
                background = importedCfg?.background?.let {
                    existing.background.copy(dim = sanitizeFloat(it.dim, 0.42f, 0f, 0.85f))
                } ?: existing.background,
                microFx = importedCfg?.microFx?.validated() ?: existing.microFx
            )
        }
        if (!flush()) {
            synchronized(stateLock) {
                _config.value = before
                pending = beforePending
                _saveState.value = beforeState
            }
            return Result.failure(IOException())
        }
        return Result.success(validatedPresets.map { it.id }.toSet().size)
    }

    private fun sanitizedForStorage(config: AppearanceConfig): AppearanceConfig = config.copy(
        activePresetId = config.activePresetId.withValidSurrogates(),
        customPresets = config.customPresets.map { it.withValidSurrogates() },
        paletteOverride = sanitizeOverride(config.paletteOverride),
        splash = config.splash.copy(
            lines = config.splash.lines.map { it.withValidSurrogates() },
            customAssetUri = config.splash.customAssetUri?.withValidSurrogates(),
            customAudioUri = config.splash.customAudioUri?.withValidSurrogates(),
            soundVolume = sanitizeFloat(config.splash.soundVolume, 0.36f, 0f, 1f),
            durationMs = config.splash.durationMs.coerceIn(1_800L, 9_000L),
            silhouetteHex = config.splash.silhouetteHex.takeIf { ColorMath.isValidHex(it) } ?: "#000000"
        ),
        intro = config.intro.copy(
            holdMs = config.intro.holdMs.coerceIn(0L, 60_000L),
            labels = config.intro.labels.copy(
                brand = config.intro.labels.brand.withValidSurrogates(),
                status = config.intro.labels.status.withValidSurrogates(),
                action = config.intro.labels.action.withValidSurrogates(),
                sequence = config.intro.labels.sequence.map { it.withValidSurrogates() }
            )
        ),
        background = config.background.copy(
            imageUri = config.background.imageUri?.withValidSurrogates(),
            dim = sanitizeFloat(config.background.dim, 0.42f, 0f, 0.85f)
        ),
        microFx = config.microFx.validated()
    )

    private fun sanitizeFloat(value: Float, fallback: Float, min: Float, max: Float): Float =
        if (value.isFinite()) value.coerceIn(min, max) else fallback

    private fun sanitizeOverride(ov: PaletteOverride): PaletteOverride {
        return PaletteOverride(
            primary = ov.primary?.takeIf { ColorMath.isValidHex(it) }?.withValidSurrogates(),
            accent = ov.accent?.takeIf { ColorMath.isValidHex(it) }?.withValidSurrogates(),
            background = ov.background?.takeIf { ColorMath.isValidHex(it) }?.withValidSurrogates()
        )
    }

    private fun isAsciiStockSunaro(value: String): Boolean {
        if (value.length != 6) return false
        val target = "sunaro"
        return value.indices.all { i ->
            val c = value[i]
            c.code <= 0x7F && c.lowercaseChar() == target[i]
        }
    }

    private fun String.withValidSurrogates(): String {
        var i = 0
        while (i < length) {
            val c = this[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < length && Character.isLowSurrogate(this[i + 1])) {
                    i += 2
                    continue
                }
                break
            }
            if (Character.isLowSurrogate(c)) break
            i++
        }
        if (i >= length) return this
        val sb = StringBuilder(length + 8)
        i = 0
        while (i < length) {
            val c = this[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < length && Character.isLowSurrogate(this[i + 1]) -> {
                    sb.append(c).append(this[i + 1])
                    i += 2
                }
                Character.isHighSurrogate(c) || Character.isLowSurrogate(c) -> {
                    sb.append('\uFFFD')
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun hasDisallowedDisplayChars(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                    i += 2
                    continue
                }
                return true
            }
            if (Character.isLowSurrogate(c)) return true
            val code = c.code
            if (code < 0x20 || code == 0x7F || code in 0x80..0x9F ||
                code in 0x202A..0x202E || code in 0x2066..0x2069 ||
                code == 0x200E || code == 0x200F || code == 0x061C ||
                code == 0x200B || code == 0xFEFF
            ) {
                return true
            }
            i++
        }
        return false
    }

    private fun Map<String, String>.withValidSurrogates(): Map<String, String> =
        entries.associate { (k, v) -> k.withValidSurrogates() to v.withValidSurrogates() }

    private fun ThemePalette.withValidSurrogates(): ThemePalette = copy(
        background = background.withValidSurrogates(),
        surface = surface.withValidSurrogates(),
        surfaceVariant = surfaceVariant.withValidSurrogates(),
        primary = primary.withValidSurrogates(),
        secondary = secondary.withValidSurrogates(),
        accent = accent.withValidSurrogates(),
        onBackground = onBackground.withValidSurrogates(),
        onSurface = onSurface.withValidSurrogates(),
        muted = muted.withValidSurrogates(),
        outline = outline.withValidSurrogates(),
        telemetry = telemetry.withValidSurrogates(),
        error = error.withValidSurrogates(),
        comfortTint = comfortTint.withValidSurrogates()
    )

    private fun ThemeVariant.withValidSurrogates(): ThemeVariant = copy(
        palette = palette.withValidSurrogates(),
        aurora = aurora.map { it.withValidSurrogates() },
        edgeA = edgeA.withValidSurrogates(),
        edgeB = edgeB.withValidSurrogates(),
        moodTints = moodTints.withValidSurrogates()
    )

    private fun ThemePreset.withValidSurrogates(): ThemePreset = copy(
        id = id.withValidSurrogates(),
        name = name.withValidSurrogates(),
        palette = palette.withValidSurrogates(),
        aurora = aurora.map { it.withValidSurrogates() },
        edgeA = edgeA.withValidSurrogates(),
        edgeB = edgeB.withValidSurrogates(),
        moodTints = moodTints.withValidSurrogates(),
        light = light?.withValidSurrogates()
    )

    private fun validatePreset(preset: ThemePreset): Boolean {
        if (preset.id.isBlank() || preset.name.isBlank() || preset.aurora.size < 2) return false
        if (hasDisallowedDisplayChars(preset.id) || hasDisallowedDisplayChars(preset.name)) return false
        if (preset.shape.run { minOf(capsuleDp, cardDp, inputDp) < 0 } || preset.blurDp < 0 ||
            preset.glow !in 0f..1f || preset.light?.let { it.glow !in 0f..1f } == true) return false
        if (!validatePaletteHexes(preset.palette, preset.edgeA, preset.edgeB, preset.aurora, preset.moodTints)) {
            return false
        }
        val light = preset.light ?: return true
        if (light.aurora.size < 2) return false
        return validatePaletteHexes(light.palette, light.edgeA, light.edgeB, light.aurora, light.moodTints)
    }

    private fun validatePaletteHexes(
        p: ThemePalette,
        edgeA: String,
        edgeB: String,
        aurora: List<String>,
        moodTints: Map<String, String>
    ): Boolean {
        val hexFields = listOf(
            p.background, p.surface, p.surfaceVariant, p.primary, p.secondary, p.accent,
            p.onBackground, p.onSurface, p.muted, p.outline, p.telemetry, p.error, p.comfortTint,
            edgeA, edgeB
        ) + aurora + moodTints.values
        return hexFields.all { ColorMath.isValidHex(it) }
    }

    companion object {
        private const val STORE_NAME = "appearance"
    }
}
