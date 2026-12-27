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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.profile.ProfileLanguage
import io.sunaro.app.core.profile.ProfileSaveResult
import io.sunaro.app.core.profile.ProfileSchedulePreset
import io.sunaro.app.core.profile.ProfileStyle
import io.sunaro.app.core.profile.ProfileValidationIssue
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
internal fun UserProfileBaseSection(
    profile: UserProfileBase,
    unreadable: Boolean,
    onOpenEditor: () -> Unit,
    modifier: Modifier = Modifier
) {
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
                    unreadable -> "本地画像文件损坏或无法解密，已停止注入。请进入编辑页清空后重新设置。"
                    !profile.enabled -> "未启用（严格手动开启）。仅存个人基础设定，不含对话历史或任务记忆。"
                    !profile.hasContent() -> "已启用，尚未填写称呼、语言、表达偏好或作息。"
                    else -> profile.populatedFields().joinToString(" · ") { (k, v) -> "$k：$v" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (unreadable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!unreadable && profile.enabled && profile.activeSurfaceLabels().isNotEmpty()) {
                Text(
                    "共享范围：${profile.activeSurfaceLabels().joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = onOpenEditor) {
                Text(if (unreadable) "处理异常并清空" else "编辑画像底座")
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
    var draft by remember(current.generation, unreadable) { mutableStateOf(current) }
    var issues by remember { mutableStateOf<List<ProfileValidationIssue>>(emptyList()) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    fun saveDraft() {
        tap()
        when (val result = onSave(draft)) {
            is ProfileSaveResult.Saved -> {
                issues = emptyList()
                errorMessage = null
                onDismiss()
            }
            is ProfileSaveResult.Invalid -> {
                issues = result.issues
                errorMessage = result.issues.firstOrNull()?.message
            }
            is ProfileSaveResult.Failed -> {
                issues = emptyList()
                errorMessage = result.message
            }
        }
    }

    SunaroSheet(
        title = "全局用户画像底座",
        onDismiss = onDismiss,
        stableHeight = true,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                OutlinedButton(
                    onClick = { tap(); confirmClear = true },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("清空画像底座")
                }
                Button(
                    onClick = ::saveDraft,
                    enabled = !unreadable,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("保存")
                }
            }
        }
    ) {
        Text(
            "仅保存在本机加密文件中，由你手动维护。模型与自动学习无法写入这里，也不会携带对话记录或任务记忆。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (unreadable) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    "检测到本地画像文件损坏或无法解密，当前已停止注入。请点击「清空画像底座」恢复。",
                    modifier = Modifier.padding(SunaroSpace.sm),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Column(
                    modifier = Modifier.padding(SunaroSpace.sm),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                ) {
                    Text(
                        errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    if (issues.size > 1) {
                        issues.drop(1).forEach { issue ->
                            Text(
                                "• ${issue.message}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }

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
                issues = emptyList()
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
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
                issues = emptyList()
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
                issues = emptyList()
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
                issues = emptyList()
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("角色背景提示（最多 ${UserProfileBase.MAX_ROLE_HINT} 字）") }
        )

        HorizontalDivider()
        Text("共享范围控制", style = MaterialTheme.typography.titleMedium)
        Text(
            "独立新增 AI 与导入的角色卡默认关闭，需你明确授权并选择具体对象后才会生效。",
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
            subtitle = "默认关闭；第三方端点需单独勾选授权对象"
        )
        ToggleRow(
            label = "导入的角色卡",
            checked = policy.characterCard,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(characterCard = it)) },
            subtitle = "默认关闭；角色卡包含外部导入设定，需单独勾选授权"
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空画像底座") },
            text = { Text("清空后将删除本机加密画像文件并立即停止向各助手注入；不会影响 Nim 或主页的专属记忆。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        tap()
                        confirmClear = false
                        if (onClear()) {
                            onDismiss()
                        } else {
                            errorMessage = "清空失败，请重试。"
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
