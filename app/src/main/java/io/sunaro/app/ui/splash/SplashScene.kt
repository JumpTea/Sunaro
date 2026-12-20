// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.splash

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import io.sunaro.app.R
import io.sunaro.app.appearance.SplashConfig
import io.sunaro.app.appearance.SplashStyle
import io.sunaro.app.ui.fx.scanlines
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SplashScene(
    splash: SplashConfig,
    brandLabel: String,
    onFinished: () -> Unit
) {
    if (splash.showCorona) {
        CoronaSplash(brandLabel, splash.tapToSkip, onFinished)
        return
    }
    if (splash.showOrbs) {
        OrbSplash(brandLabel, splash.tapToSkip, onFinished)
        return
    }
    if (splash.showMeet) {
        MeetSplash(brandLabel, splash.tapToSkip, onFinished)
        return
    }
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val scope = rememberCoroutineScope()
    val lean = remember { Animatable(0f) }
    val sceneAlpha = remember { Animatable(0f) }
    var visibleLines by remember { mutableIntStateOf(0) }
    var finishedSent by remember { mutableStateOf(false) }

    val mediaPlayerRef = remember { arrayOfNulls<MediaPlayer>(1) }

    val hasCustomAsset = !splash.customAssetUri.isNullOrBlank()
    val overDarkScrim = hasCustomAsset || splash.style == SplashStyle.SILHOUETTE_NEON

    // Play sensual ambient startup soundscape synchronized with the silhouette entrance (off main thread)
    LaunchedEffect(splash.soundEnabled, splash.customAudioUri, splash.soundVolume) {
        if (splash.soundEnabled && splash.soundVolume > 0.01f) {
            val vol = splash.soundVolume.coerceIn(0f, 1f)
            val player = withContext(Dispatchers.IO) {
                runCatching {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()

                    val mp = if (!splash.customAudioUri.isNullOrBlank()) {
                        MediaPlayer().apply {
                            setAudioAttributes(attrs)
                            setDataSource(context, splash.customAudioUri.toUri())
                            prepare()
                        }
                    } else {
                        MediaPlayer.create(context, R.raw.sunaro_startup_ambient)
                    }
                    mp?.apply {
                        setVolume(vol, vol)
                        start()
                    }
                }.getOrNull()
            }
            if (!finishedSent) {
                mediaPlayerRef[0] = player
            } else {
                runCatching {
                    player?.apply {
                        if (isPlaying) stop()
                        release()
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                mediaPlayerRef[0]?.apply {
                    if (isPlaying) stop()
                    release()
                }
            }
            mediaPlayerRef[0] = null
        }
    }

    val finishOnce = {
        if (!finishedSent) {
            finishedSent = true
            val mp = mediaPlayerRef[0]
            if (mp != null) {
                scope.launch {
                    val startVol = splash.soundVolume.coerceIn(0f, 1f)
                    for (step in 3 downTo 0) {
                        val v = startVol * (step / 3f)
                        runCatching { mp.setVolume(v, v) }
                        delay(30L)
                    }
                    runCatching {
                        if (mp.isPlaying) mp.stop()
                        mp.release()
                    }
                    mediaPlayerRef[0] = null
                    onFinished()
                }
            } else {
                onFinished()
            }
        }
    }

    LaunchedEffect(splash) {
        launch {
            sceneAlpha.animateTo(1f, animationSpec = tween(durationMillis = 760, easing = FastOutSlowInEasing))
        }
        if (splash.style == SplashStyle.SILHOUETTE_NEON) {
            launch {
                lean.animateTo(1f, animationSpec = tween(durationMillis = 3400, easing = FastOutSlowInEasing))
            }
        }
        val linesCount = splash.lines.size.coerceAtLeast(1)
        val stepDelay = (splash.durationMs / (linesCount + 2)).coerceIn(760L, 1450L)
        launch {
            delay(580L)
            for (i in 1..splash.lines.size) {
                visibleLines = i
                delay(stepDelay)
            }
        }
        delay(splash.durationMs.coerceIn(1800L, 9000L))
        finishOnce()
    }

    val tapModifier = if (splash.tapToSkip) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = finishOnce
        )
    } else {
        Modifier
    }

    val baseColor = if (overDarkScrim) {
        Color.Black
    } else {
        MaterialTheme.colorScheme.background
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(baseColor)
            .scanlines(visuals.microFx.scanlines, visuals.microFx.intensity, visuals.telemetry)
            .then(tapModifier)
    ) {
        val compact = maxHeight < 480.dp
        if (hasCustomAsset) {
            AsyncImage(
                model = splash.customAssetUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = sceneAlpha.value }
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f), Color.Black)
                        )
                    )
            )
        } else if (splash.style == SplashStyle.SILHOUETTE_NEON) {
            NeonBacklight(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = sceneAlpha.value }
            )
            SilhouetteFigure(
                leanProgress = lean.value,
                silhouetteHex = splash.silhouetteHex,
                rim = splash.rim,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = sceneAlpha.value }
            )
            // Soft velvet OLED bottom gradient melting the silhouette seamlessly into the caption area
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(250.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f), Color.Black)
                        )
                    )
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = 24.dp)
                    .padding(top = if (compact) maxHeight * .12f else 0.dp)
                    .graphicsLayer { alpha = sceneAlpha.value },
                contentAlignment = if (compact) Alignment.TopCenter else Alignment.Center
            ) {
                Text(
                    text = brandLabel.replace("|", "").trim().ifEmpty { "Sunaro" },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 26.sp,
                        letterSpacing = 4.sp
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        val captionColor = if (overDarkScrim) Color.White else MaterialTheme.colorScheme.onBackground
        val hintColor = if (overDarkScrim) Color.White.copy(alpha = 0.56f) else visuals.muted

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeDrawingPadding()
                .padding(horizontal = if (compact) 20.dp else 32.dp)
                .padding(bottom = if (compact) 12.dp else 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp)
        ) {
            splash.lines.forEachIndexed { idx, line ->
                AnimatedVisibility(
                    visible = idx < visibleLines,
                    enter = fadeIn(animationSpec = tween(durationMillis = 920, easing = FastOutSlowInEasing))
                ) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = if (idx == 0) 18.sp else 16.sp,
                            fontWeight = if (idx == 0) FontWeight.Normal else FontWeight.Light,
                            letterSpacing = 1.4.sp
                        ),
                        color = captionColor.copy(alpha = if (idx == 0) 0.95f else 0.82f),
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (splash.tapToSkip) {
                Spacer(modifier = Modifier.height(if (compact) 4.dp else 14.dp))
                Text(
                    text = stringResource(R.string.splash_skip_hint),
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                    color = hintColor
                )
            }
        }
    }
}
