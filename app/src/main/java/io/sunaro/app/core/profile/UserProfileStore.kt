// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.profile

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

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
    private val generationCounter = AtomicLong(0L)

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
                generationCounter.set(loaded.generation.coerceAtLeast(0L))
                _state = MutableStateFlow(loaded)
                _unreadable = MutableStateFlow(false)
            }
            else -> {
                // Fail-closed: do not inject and do not silently overwrite corrupt/tampered state.
                _state = MutableStateFlow(UserProfileBase())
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

    fun save(candidate: UserProfileBase, now: Long = System.currentTimeMillis()): ProfileSaveResult = synchronized(lock) {
        if (_unreadable.value) {
            return ProfileSaveResult.Failed("本地画像文件损坏或无法解密，请先清空画像底座再重新保存。")
        }
        val issues = UserProfileBase.validate(candidate.copy(version = UserProfileBase.CURRENT_VERSION))
        if (issues.isNotEmpty()) {
            return ProfileSaveResult.Invalid(issues)
        }
        val nextGen = generationCounter.incrementAndGet()
        val stamped = candidate.copy(
            version = UserProfileBase.CURRENT_VERSION,
            preferredName = candidate.preferredName.trim(),
            expressionNote = candidate.expressionNote.trim(),
            routineNote = candidate.routineNote.trim(),
            roleHint = candidate.roleHint.trim(),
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

    fun clear(): Boolean = synchronized(lock) {
        // Delete removes both the file and JsonStore's unreadable lock so corrupt state can recover.
        val deleted = store.delete(FILE_KEY)
        if (deleted) {
            val nextGen = generationCounter.incrementAndGet()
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
