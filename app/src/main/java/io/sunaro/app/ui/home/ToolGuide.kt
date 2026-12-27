// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.delay

@Composable
internal fun ToolGuide(modifier: Modifier, dismiss: () -> Unit) {
    val visuals = LocalSunaroVisuals.current
    val focus = LocalFocusManager.current
    val cue = remember { Animatable(0f) }
    LaunchedEffect(visuals.microFx.breathingGlow) {
        focus.clearFocus()
        if (visuals.microFx.breathingGlow) {
            delay(650)
            repeat(2) {
                cue.animateTo(7f)
                cue.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 180f))
            }
        }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Sunaro", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = dismiss) { Text("跳过") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
            Text("为对话添加附件", style = MaterialTheme.typography.headlineMedium)
            Text("点左下角的 ＋ 选择图片、拍照或添加文档。其他工具在底部的「全部功能」里。", color = visuals.muted,
                style = MaterialTheme.typography.bodyLarge)
            GuideItem(SunaroIcons.Photo, "附件分析", "先预览，写下问题，点发送后再分析。")
            GuideItem(SunaroIcons.Home, "智能家居", "在 Nim 的「应用」里连接设备，确认后再开灯或运行场景。")
            GuideItem(SunaroIcons.Sparkle, "插件市场", "试用灯光模板，也能亲手制作。")
            GuideItem(SunaroIcons.Chat, "切换角色", "点主页顶部的名字，选择大肥鱼，或导入自己的角色卡。")
            GuideItem(SunaroIcons.Note, "笔记与图库", "记下灵感，整理照片。")
        }
        Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SunaroIcon(SunaroIcons.ArrowUp, null,
                Modifier.width(52.dp).graphicsLayer { rotationZ = 180f; translationY = cue.value.dp.toPx() },
                tint = MaterialTheme.colorScheme.primary, size = 26.dp)
            Text("试着点一下", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun GuideItem(icon: ImageVector, title: String, subtitle: String) {
    val visuals = LocalSunaroVisuals.current
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(visuals.materials.chrome, SunaroRadius.Md),
            contentAlignment = Alignment.Center) {
            SunaroIcon(icon, null, tint = MaterialTheme.colorScheme.primary, size = 23.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = visuals.muted)
        }
    }
}
