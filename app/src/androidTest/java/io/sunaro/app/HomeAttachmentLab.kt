// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.core.content.FileProvider
import androidx.core.app.ActivityOptionsCompat
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.home.HomeAttachment
import io.sunaro.app.ui.letters.readMaterial
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.io.File

/** The lab substitutes the system activities, never the production decoding or URI checks. */
internal class HomeAttachmentLab(private val context: Context) : ActivityResultRegistryOwner {
    private val folder = File(context.cacheDir, "exports").apply { mkdirs() }
    private val photo = File(folder, "fixture-photo.jpg")
    private val doc = File(folder, "fixture-text.txt")
    private val resolver = context.contentResolver
    private fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    private fun paint(out: Uri) {
        val bitmap = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(0xffedf1ff.toInt())
        canvas.drawCircle(120f, 80f, 50f, android.graphics.Paint().apply { color = 0xffff855c.toInt() })
        requireNotNull(resolver.openOutputStream(out)).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        bitmap.recycle()
    }
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
            input: I, options: ActivityOptionsCompat?) {
            val result = when (contract) {
                is PickMultipleVisualMedia -> Intent().setData(uri(photo))
                is TakePicture -> { paint(input as Uri); Intent() }
                is StartActivityForResult -> Intent().setData(uri(doc))
                else -> error("unexpected permission or activity")
            }
            dispatchResult(requestCode, Activity.RESULT_OK, result)
        }
    }

    fun checkRequests() = runBlocking {
        val config = BrainConfig("https://fixture.invalid", "sample")
        val target = requireNotNull(VisionTarget.from(config))
        val calls = mutableListOf<BrainRequest>()
        val model = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun visionTarget() = target
            override fun stream(request: BrainRequest) = flow {
                calls.add(request)
                emit(BrainChunk.Token("模拟分析"))
                emit(BrainChunk.Done)
            }
        }
        val router = BrainRouter(model, MimicBrain())
        paint(uri(photo))
        val page = VisualMaterial.preview(resolver, uri(photo), 0)
        val images = HomeAttachment(pages = listOf(page), vision = target)
        check(images.analyze(resolver, router, "画面有什么？", false) { true } == "模拟分析")
        check(calls.single().validVisionTurn())
        check(calls.single().turns.last().images.single().base64Data.length > 100)
        check(photo.delete())
        check(runCatching { images.analyze(resolver, router, "不可用", false) { true } }.isFailure)
        paint(uri(photo))
        doc.writeText("本周例会记录")
        val content = resolver.readMaterial(uri(doc), "").sections.joinToString("")
        val files = HomeAttachment(file = uri(doc), document = content, textTarget = LetterTarget.api(config))
        check(files.analyze(resolver, router, "总结", false) { true } == "模拟分析")
        check(content in calls.last().turns.last().content && calls.last().letterDestination == LetterTarget.api(config)?.id)
        check(runCatching { files.analyze(resolver, router, "过期", false) { false } }.isFailure)
        doc.writeText("变更后的文档")
        check(runCatching { files.analyze(resolver, router, "替换", false) { true } }.isFailure)
        check(calls.size == 2)
        doc.writeText("本周例会记录")
    }
    fun cleanup() {
        doc.delete()
        photo.delete()
    }
}
