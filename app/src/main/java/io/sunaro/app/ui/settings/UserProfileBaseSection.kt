// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.profile.ProfileLanguage
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.profile.ProfileSaveResult
import io.sunaro.app.core.profile.ProfileSchedulePreset
import io.sunaro.app.core.profile.ProfileStyle
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ProfileBaseEditor(store: UserProfileStore, onDismiss: () -> Unit) {
    val profile by store.state.collectAsStateWithLifecycle()
    val unreadable by store.unreadable.collectAsStateWithLifecycle()
    val openingGeneration = remember(store) { profile.generation }
    UserProfileBaseSheet(profile, unreadable,
        onSave = { store.save(it, expectedGeneration = openingGeneration) },
        onClear = { store.clear(expectedGeneration = openingGeneration) },
        onDismiss = onDismiss)
}

@Composable
internal fun ProfileEntitySwitch(
    store: UserProfileStore, surface: ProfileSurface, name: String, id: String, fingerprint: String
) {
    val profile by store.state.collectAsStateWithLifecycle()
    val policy = profile.sharePolicy
    val enabled = when (surface) {
        ProfileSurface.NATIVE_EXTRA -> policy.nativeExtra
        ProfileSurface.CHARACTER_CARD -> policy.characterCard
        else -> return
    }
    if (!profile.enabled || !enabled) return
    val snapshot = profile
    val included = policy.allows(surface, id, fingerprint)
    val scope = rememberCoroutineScope()
    var busy by remember(id, fingerprint) { mutableStateOf(false) }
    var error by remember(id, fingerprint) { mutableStateOf(false) }
    if (fingerprint.isBlank()) {
        Text("当前没有可确认的模型，已停止共享。", style = MaterialTheme.typography.bodySmall)
        return
    }
    ToggleRow(label = "与$name 共享画像底座", checked = included,
        subtitle = "仅用于文字对话。模型或角色配置改变后需要重新授权。",
        onCheckedChange = { checked ->
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        val updated = policy.withEntity(surface, id, fingerprint, checked)
                        error = withContext(Dispatchers.IO) {
                            store.save(snapshot.copy(sharePolicy = updated)) !is ProfileSaveResult.Saved
                        }
                    } finally { busy = false }
                }
            }
        })
    if (error) Text("授权没有更新，请检查画像设置后重试。", color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun UserProfileBaseSection(
    profile: UserProfileBase,
    unreadable: Boolean,
    onOpenEditor: () -> Unit,
    modifier: Modifier = Modifier
) {
    val unavailable = unreadable || !profile.isStructurallyValid()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(SunaroSpace.md),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            Text(
                "全局用户画像底座",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                when {
                    unavailable -> "本地画像无法读取，已停止共享。请清空后重新设置。"
                    !profile.enabled -> "当前未启用。仅保存你填写的个人偏好，不含对话历史或任务记忆。"
                    !profile.hasContent() -> "已启用，尚未填写称呼、语言、表达偏好或作息。"
                    else -> profile.populatedFields().joinToString(" · ") { (k, v) -> "$k：$v" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!unavailable && profile.enabled && profile.hasContent() && profile.activeSurfaceLabels().isNotEmpty()) {
                Text(
                    "共享范围：${profile.activeSurfaceLabels().joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "以上授权仅用于文字对话。独立 AI 或角色卡配置变化后需重新确认。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = onOpenEditor) {
                Text(if (unavailable) "处理异常并清空" else "编辑画像底座")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserProfileBaseSheet(
    current: UserProfileBase,
    unreadable: Boolean,
    onSave: (UserProfileBase) -> ProfileSaveResult,
    onClear: () -> Boolean,
    onDismiss: () -> Unit
) {
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    val unavailable = unreadable || !current.isStructurallyValid()
    // A concurrent clear must never rebase an old draft onto the new version.
    var draft by remember {
        mutableStateOf(if (unavailable) UserProfileBase(generation = current.generation) else current)
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val stale = draft.generation != current.generation

    fun saveDraft() {
        if (saving || unavailable || stale) return
        tap()
        val submitted = draft
        saving = true
        errorMessage = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { onSave(submitted) }
            saving = false
            when (result) {
                is ProfileSaveResult.Saved -> onDismiss()
                is ProfileSaveResult.Invalid -> errorMessage = result.issues.firstOrNull()?.message
                is ProfileSaveResult.Failed -> errorMessage = result.message
            }
        }
    }

    SunaroSheet(
        title = "全局用户画像底座",
        onDismiss = onDismiss,
        dismissible = !saving,
        stableHeight = true,
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                errorMessage?.let { message ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            message,
                            modifier = Modifier.padding(SunaroSpace.sm),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                ) {
                    OutlinedButton(
                        onClick = { tap(); confirmClear = true },
                        enabled = !saving && !stale,
                        modifier = Modifier.weight(1.5f)
                    ) {
                        Text("清空画像底座")
                    }
                    Button(
                        onClick = ::saveDraft,
                        enabled = !unavailable && !saving && !stale,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存")
                    }
                }
            }
        }
    ) {
        if (saving || stale || unavailable) {
            Text(
                when {
                    saving -> "正在更新画像…"
                    stale -> "画像已更新或清空，请关闭后重新打开。"
                    else -> "本地画像无法读取，已停止共享。请点击「清空画像底座」恢复。"
                },
                color = if (saving) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
            )
            return@SunaroSheet
        }
        Text(
            "画像在本机加密保存，仅由你填写。启用后，文字对话会把这些偏好发送给你选择的模型，可能包括第三方。语音、临时聊天和后台任务不共享。关闭或清空会停止后续共享，无法撤回已发出的请求。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        ToggleRow(
            label = "启用全局用户画像底座",
            checked = draft.enabled,
            onCheckedChange = { draft = draft.copy(enabled = it) },
            subtitle = "关闭时不会向任何助手注入画像底座内容"
        )

        OutlinedTextField(
            value = draft.preferredName,
            onValueChange = {
                draft = draft.copy(preferredName = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "称呼" },
            singleLine = true,
            label = { Text("称呼（最多 ${UserProfileBase.MAX_PREFERRED_NAME} 字）") }
        )

        Text("常用语言", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            ProfileLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = draft.language == lang,
                    onClick = { draft = draft.copy(language = lang) },
                    label = { Text(lang.label) }
                )
            }
        }

        Text("表达风格", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            ProfileStyle.entries.forEach { style ->
                FilterChip(
                    selected = draft.expressionStyle == style,
                    onClick = { draft = draft.copy(expressionStyle = style) },
                    label = { Text(style.label) }
                )
            }
        }

        OutlinedTextField(
            value = draft.expressionNote,
            onValueChange = {
                draft = draft.copy(expressionNote = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 3,
            label = { Text("表达补充（最多 ${UserProfileBase.MAX_EXPRESSION_NOTE} 字）") }
        )

        Text("作息偏好", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            ProfileSchedulePreset.entries.forEach { preset ->
                FilterChip(
                    selected = draft.schedulePreset == preset,
                    onClick = { draft = draft.copy(schedulePreset = preset) },
                    label = { Text(preset.label) }
                )
            }
        }

        OutlinedTextField(
            value = draft.routineNote,
            onValueChange = {
                draft = draft.copy(routineNote = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 3,
            label = { Text("作息补充（最多 ${UserProfileBase.MAX_ROUTINE_NOTE} 字）") }
        )

        OutlinedTextField(
            value = draft.roleHint,
            onValueChange = {
                draft = draft.copy(roleHint = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("角色背景提示（最多 ${UserProfileBase.MAX_ROLE_HINT} 字）") }
        )

        HorizontalDivider()
        Text("共享范围控制", style = MaterialTheme.typography.titleMedium)
        Text(
            "独立新增 AI 与导入的角色卡默认关闭。保存后到「AI 与角色卡」选择具体对象授权。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val policy = draft.sharePolicy
        ToggleRow(
            label = "默认 AI",
            checked = policy.homeDefault,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(homeDefault = it)) }
        )
        ToggleRow(
            label = "Nim 个人智能体",
            checked = policy.nim,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(nim = it)) }
        )
        ToggleRow(
            label = "大肥鱼",
            checked = policy.whale,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(whale = it)) }
        )
        ToggleRow(
            label = "独立新增 AI",
            checked = policy.nativeExtra,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(nativeExtra = it)) },
            subtitle = "默认关闭。需要单独选择接收画像的 AI"
        )
        ToggleRow(
            label = "导入的角色卡",
            checked = policy.characterCard,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(characterCard = it)) },
            subtitle = "默认关闭。需要单独选择可共享的角色卡"
        )
    }

    if (confirmClear && !stale && !saving) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空画像底座") },
            text = { Text("将删除本机画像和共享授权，停止后续共享。已发送的请求无法撤回，Nim 和主页的专属记忆会保留。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        tap()
                        confirmClear = false
                        saving = true
                        errorMessage = null
                        scope.launch {
                            val cleared = withContext(Dispatchers.IO) { onClear() }
                            saving = false
                            if (cleared) onDismiss() else errorMessage = "清空失败，请重新打开后重试。"
                        }
                    }
                ) {
                    Text(stringResource(R.string.setup_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.setup_cancel))
                }
            }
        )
    }
}
