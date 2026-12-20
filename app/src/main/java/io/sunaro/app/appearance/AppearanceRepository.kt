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
        if (currentBrand != "Sunaro" && label.equals("Sunaro", true)) {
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
            val next = transform(_config.value)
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
        return CorePrettyJson.encodeToString(AppearancePackage.serializer(), pkg)
    }

    fun importPackage(rawJson: String): Result<Int> {
        val pkg = try {
            CoreJson.decodeFromString(AppearancePackage.serializer(), rawJson)
        } catch (_: IllegalArgumentException) {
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
                intro = importedCfg?.intro?.copy(labels = existing.intro.labels) ?: existing.intro,
                background = importedCfg?.background?.let { existing.background.copy(dim = it.dim.coerceIn(0f, 0.85f)) }
                    ?: existing.background,
                microFx = importedCfg?.microFx?.validated() ?: existing.microFx
            )
        }
        if (!flush()) return Result.failure(IOException())
        return Result.success(validatedPresets.size)
    }

    private fun sanitizeOverride(ov: PaletteOverride): PaletteOverride {
        return PaletteOverride(
            primary = ov.primary?.takeIf { ColorMath.isValidHex(it) },
            accent = ov.accent?.takeIf { ColorMath.isValidHex(it) },
            background = ov.background?.takeIf { ColorMath.isValidHex(it) }
        )
    }

    private fun validatePreset(preset: ThemePreset): Boolean {
        if (preset.id.isBlank() || preset.name.isBlank() || preset.aurora.size < 2) return false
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
