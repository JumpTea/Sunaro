// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.ModelBrand
import io.sunaro.app.core.brain.NativeProfile
import io.sunaro.app.core.brain.Portraits
import io.sunaro.app.ui.theme.*

@Composable
internal fun CompanionAvatar(modifier: Modifier) {
    PersonalPortrait(LocalSunaroVisuals.current.persona, modifier)
}

@Composable
internal fun SunaroMark(modifier: Modifier) {
    Image(androidx.compose.ui.res.painterResource(io.sunaro.app.R.drawable.launcher_mark_white), null,
        modifier.clip(CircleShape).background(androidx.compose.ui.graphics.Color.Black))
}

@Composable
internal fun PersonalPortrait(persona: HomePersona, modifier: Modifier) {
    val v = LocalSunaroVisuals.current
    val photo = v.portraits[persona]
    if (photo != null) {
        Image(photo.asImageBitmap(), null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
        return
    }
    when (persona) {
        HomePersona.DEFAULT, HomePersona.NATIVE -> ModelPortrait(v.defaultAi.brand, modifier)
        HomePersona.WHALE -> WhalePortrait(modifier)
        HomePersona.CARD -> Box(
            modifier.clip(CircleShape).background(
                Brush.linearGradient(listOf(v.materials.ink, MaterialTheme.colorScheme.onSurfaceVariant))
            ), contentAlignment = Alignment.Center
        ) {
            Image(SunaroIcons.Sparkle, null, Modifier.fillMaxSize(.58f),
                colorFilter = ColorFilter.tint(v.materials.onInk))
        }
    }
}

@Composable
internal fun ProfilePortrait(profile: NativeProfile, modifier: Modifier) {
    val bitmap = androidx.compose.runtime.key(profile.id, profile.thumbnail) {
        androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                Portraits.cardBitmap(profile.thumbnail)
            }
        }.value
    }
    if (bitmap != null) Image(bitmap.asImageBitmap(), null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
    else ModelPortrait(androidx.compose.runtime.remember(profile.config) { ModelBrand.resolve(profile.config) }, modifier)
}

@Composable
internal fun ModelPortrait(brand: ModelBrand, modifier: Modifier) {
    val visuals = LocalSunaroVisuals.current
    val icon = when (brand) {
        ModelBrand.OPENAI -> R.drawable.model_openai
        ModelBrand.DEEPSEEK -> R.drawable.model_deepseek
        ModelBrand.CLAUDE -> R.drawable.model_claude
        ModelBrand.GEMINI -> R.drawable.model_gemini
        ModelBrand.GEMMA -> R.drawable.model_gemma
        ModelBrand.GROK -> R.drawable.model_grok
        ModelBrand.QWEN -> R.drawable.model_qwen
        ModelBrand.KIMI -> R.drawable.model_kimi
        ModelBrand.DOUBAO -> R.drawable.model_doubao
        ModelBrand.ZHIPU -> R.drawable.model_zhipu
        ModelBrand.META -> R.drawable.model_meta
        ModelBrand.HUNYUAN -> R.drawable.model_hunyuan
        ModelBrand.MINIMAX -> R.drawable.model_minimax
        ModelBrand.MISTRAL -> R.drawable.model_mistral
        ModelBrand.PERPLEXITY -> R.drawable.model_perplexity
        ModelBrand.SPARK -> R.drawable.model_spark
        ModelBrand.STEPFUN -> R.drawable.model_stepfun
        ModelBrand.WENXIN -> R.drawable.model_wenxin
        ModelBrand.COHERE -> R.drawable.model_cohere
        ModelBrand.OLLAMA -> R.drawable.model_ollama
        ModelBrand.OPENROUTER -> R.drawable.model_openrouter
        ModelBrand.SILICONCLOUD -> R.drawable.model_siliconcloud
        ModelBrand.UNKNOWN -> null
    }
    Box(modifier.clip(CircleShape).background(visuals.materials.chrome), contentAlignment = Alignment.Center) {
        val size = Modifier.fillMaxSize(.66f)
        if (icon != null) Icon(androidx.compose.ui.res.painterResource(icon), null, size, tint = visuals.materials.ink)
        else Icon(SunaroIcons.Sparkle, null, size, tint = visuals.materials.ink)
    }
}

private object Sea {
    val sky = Color(0xffbcefff)
    val deep = Color(0xff2355b1)
    val crest = Color(0xff46cef5)
    val blue = Color(0xff3379ef)
    val dark = Color(0xff122956)
}

/** An original small blue whale, drawn at the target density. */
@Composable
private fun WhalePortrait(modifier: Modifier) {
    Canvas(modifier.clip(CircleShape)) {
        val unit = size.minDimension / 100f
        drawCircle(Brush.linearGradient(listOf(Sea.sky, Sea.crest, Sea.deep)))
        withTransform({
            translate(center.x - 50 * unit, center.y - 50 * unit)
            scale(unit, unit, Offset.Zero)
        }) {
            val whale = Path().apply {
                moveTo(13f, 55f)
                cubicTo(13f, 26f, 53f, 15f, 69f, 48f)
                cubicTo(75f, 60f, 83f, 47f, 80f, 42f)
                cubicTo(71f, 41f, 67f, 33f, 69f, 26f)
                quadraticTo(81f, 27f, 84f, 36f)
                quadraticTo(89f, 29f, 98f, 31f)
                quadraticTo(96f, 42f, 86f, 44f)
                cubicTo(90f, 70f, 67f, 84f, 38f, 80f)
                quadraticTo(13f, 76f, 13f, 55f)
                close()
            }
            drawPath(whale, Brush.verticalGradient(listOf(Sea.crest, Sea.blue, Sea.deep), 20f, 77f))
            val belly = Path().apply {
                moveTo(14f, 61f)
                cubicTo(33f, 67f, 43f, 54f, 61f, 66f)
                quadraticTo(70f, 72f, 79f, 65f)
                cubicTo(64f, 89f, 19f, 82f, 14f, 61f)
            }
            drawPath(belly, Color.White.copy(alpha = .92f))
            drawPath(Path().apply {
                moveTo(49f, 57f)
                quadraticTo(66f, 54f, 65f, 72f)
                quadraticTo(51f, 73f, 49f, 57f)
            }, Sea.blue)
            drawCircle(Sea.dark, 3.2f, Offset(32f, 51f))
            drawCircle(Color.White, 1f, Offset(31f, 50f))
            drawCircle(Color.White, 2f, Offset(29f, 20f), .86f)
            drawCircle(Color.White, 3f, Offset(40f, 14f), .9f)
            drawPath(Path().apply {
                moveTo(21f, 44f)
                quadraticTo(27f, 35f, 37f, 34f)
            }, Color.White, alpha = .68f, style = Stroke(2.6f, cap = StrokeCap.Round))
        }
    }
}
