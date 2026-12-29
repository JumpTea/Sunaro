// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.profile

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections

sealed interface ProfileSaveResult {
    data class Saved(val profile: UserProfileBase) : ProfileSaveResult
    data class Invalid(val issues: List<ProfileValidationIssue>) : ProfileSaveResult
    data class Failed(val message: String) : ProfileSaveResult
}

/**
 * Local-only, encrypted, user-edited store for [UserProfileBase].
 *
 * Fail-closed contract:
 * - Stored in its own HistoryCipher-protected file (`user_profile_base.json`).
 * - Legacy plaintext JSON is rejected by [JsonStore].
 * - Corrupt or unreadable files return an empty disabled profile and set [unreadable] = true
 *   without silently overwriting disk state; [clear] calls [JsonStore.delete] to recover.
 * - Every successful [save] or [clear] monotonically bumps [generation] so in-flight model
 *   requests can snapshot and discard stale responses.
 */
class UserProfileStore(private val store: JsonStore) {
    private val lock = Any()

    private val _state: MutableStateFlow<UserProfileBase>
    private val _unreadable: MutableStateFlow<Boolean>

    init {
        val existed = store.exists(FILE_KEY)
        val loaded = if (existed) store.read(FILE_KEY, UserProfileBase.serializer()) else null
        when {
            !existed -> {
                _state = MutableStateFlow(UserProfileBase())
                _unreadable = MutableStateFlow(false)
            }
            loaded != null && loaded.isStructurallyValid() -> {
                _state = MutableStateFlow(loaded.frozen())
                _unreadable = MutableStateFlow(false)
            }
            else -> {
                // Fail-closed: do not inject and do not silently overwrite corrupt/tampered state.
                _state = MutableStateFlow(UserProfileBase(enabled = false))
                _unreadable = MutableStateFlow(true)
            }
        }
    }

    val state: StateFlow<UserProfileBase> = _state.asStateFlow()
    val unreadable: StateFlow<Boolean> = _unreadable.asStateFlow()

    val current: UserProfileBase get() = _state.value

    fun snapshotFor(surface: ProfileSurface, entityId: String = "", fingerprint: String = ""): ProfileRequestSnapshot {
        val profile = _state.value
        val block = if (_unreadable.value) "" else profile.renderFor(surface, entityId, fingerprint)
        return ProfileRequestSnapshot(profile.generation, block)
    }

    /** Check and commit synchronously under the same lock as clear/save. Never hold this across network I/O. */
    fun <T> ifCurrent(generation: Long, action: () -> T): T? = synchronized(lock) {
        if (_unreadable.value || current.generation != generation) null else action()
    }

    private fun UserProfileBase.frozen() = copy(sharePolicy = sharePolicy.copy(
        includedNativeIds = Collections.unmodifiableSet(LinkedHashSet(sharePolicy.includedNativeIds)),
        includedCardIds = Collections.unmodifiableSet(LinkedHashSet(sharePolicy.includedCardIds)),
        entityFingerprints = Collections.unmodifiableMap(LinkedHashMap(sharePolicy.entityFingerprints))
    ))

    fun save(
        candidate: UserProfileBase,
        now: Long = System.currentTimeMillis(),
        expectedGeneration: Long = candidate.generation
    ): ProfileSaveResult = synchronized(lock) {
        if (_unreadable.value) {
            return ProfileSaveResult.Failed("本地画像文件损坏或无法解密，请先清空画像底座再重新保存。")
        }
        val currentGen = current.generation
        if (expectedGeneration != currentGen || candidate.generation != currentGen) {
            return ProfileSaveResult.Failed("画像状态已更新或清空，请重新打开后再保存。")
        }
        if (!candidate.sharePolicy.withinLimits()) {
            return ProfileSaveResult.Invalid(listOf(ProfileValidationIssue("sharePolicy", "共享范围超出上限")))
        }
        val frozen = try {
            candidate.frozen()
        } catch (_: ConcurrentModificationException) {
            return ProfileSaveResult.Failed("共享范围发生变化，请重新选择后再保存。")
        }
        val issues = UserProfileBase.validate(frozen)
        if (issues.isNotEmpty()) {
            return ProfileSaveResult.Invalid(issues)
        }
        if (currentGen >= Long.MAX_VALUE) {
            return ProfileSaveResult.Failed("画像版本计数已达上限，请先清空后重试。")
        }
        val nextGen = currentGen + 1L
        val stamped = frozen.copy(
            version = UserProfileBase.CURRENT_VERSION,
            preferredName = frozen.preferredName.trim(),
            expressionNote = frozen.expressionNote.trim(),
            routineNote = frozen.routineNote.trim(),
            roleHint = frozen.roleHint.trim(),
            generation = nextGen,
            updatedAt = now.coerceAtLeast(0L)
        )
        if (!store.write(FILE_KEY, UserProfileBase.serializer(), stamped)) {
            return ProfileSaveResult.Failed("保存失败，请检查本地存储状态后重试。")
        }
        _state.value = stamped
        _unreadable.value = false
        ProfileSaveResult.Saved(stamped)
    }

    fun clear(expectedGeneration: Long = current.generation): Boolean = synchronized(lock) {
        val currentGen = current.generation
        if (expectedGeneration != currentGen) return false
        // Delete removes both the file and JsonStore's unreadable lock so corrupt state can recover.
        val deleted = store.delete(FILE_KEY)
        if (deleted) {
            val nextGen = if (currentGen == Long.MAX_VALUE) 0L else currentGen + 1L
            _state.value = UserProfileBase(generation = nextGen)
            _unreadable.value = false
        }
        deleted
    }

    companion object {
        const val FILE_KEY = "user_profile_base"
        const val FILE_NAME = "user_profile_base.json"
    }
}
