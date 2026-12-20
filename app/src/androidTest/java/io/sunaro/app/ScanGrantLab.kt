// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Instrumentation
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.content.FileProvider
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.ReportFormat
import io.sunaro.app.core.letters.VisualMaterial
import java.io.File
import java.util.Base64
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking

// Optional isolated AVD fixture. The companion APK exposes only a synthetic three-page scan.
// Its manifest must list io.sunaro.app.preview in <queries> so a fresh install can receive the grant.
internal fun Instrumentation.verifyScanGrant() = runBlocking {
    val ctx = targetContext
    val resolver = ctx.contentResolver
    val source = Uri.parse("content://io.sunaro.scanfixture/scan.pdf")
    fun readPermission() = ctx.checkUriPermission(
        source, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION
    )
    fun permission(action: String) {
        val command = "am broadcast -a $action -n io.sunaro.scanfixture/.Grant"
        ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command)).use {
            check("Broadcast completed" in it.bufferedReader().readText())
        }
    }
    val target = checkNotNull(VisionTarget.from(BrainConfig("https://fixture.invalid/v1", "scan")))
    var calls = 0
    val provider = object : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun visionTarget() = target
        override fun stream(request: BrainRequest) = flow {
            calls++
            val turn = request.turns.last()
            check(turn.images.size == 3 && request.validVisionTurn())
            for ((i, image) in turn.images.withIndex()) {
                File(ctx.cacheDir, "scan-page-${i + 1}.jpg").writeBytes(Base64.getDecoder().decode(image.base64Data))
            }
            emit(BrainChunk.Token("fixture"))
            emit(BrainChunk.Done)
        }
    }
    val brain = BrainRouter(provider, MimicBrain())
    val folder = File(ctx.cacheDir, "exports").apply { mkdirs() }
    val local = File.createTempFile("local", ".pdf", folder)
    try {
        permission("grant")
        check(readPermission() == PackageManager.PERMISSION_GRANTED)
        val pages = (0..2).map { VisualMaterial.preview(resolver, source, it) }
        check(pages.map { it.number } == listOf(1, 2, 3))
        check(VisualMaterial.analyze(resolver, brain, target, pages, "OCR") == "fixture")
        check(calls == 1)
        local.writeBytes(ReportFormat.PDF.encode("Local"))
        val own = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", local)
        val readable = VisualMaterial.preview(resolver, own, 0)
        permission("revoke")
        check(readPermission() == PackageManager.PERMISSION_DENIED)
        suspend fun blocked(batch: List<VisualMaterial.Preview>) {
            try {
                VisualMaterial.analyze(resolver, brain, target, batch, "OCR")
                error("stale preview sent")
            } catch (_: VisualMaterial.SourceUnavailable) {
                check(calls == 1)
            }
        }
        blocked(listOf(readable) + pages)
        check(local.delete())
        blocked(listOf(readable))
    } finally {
        local.delete()
        permission("revoke")
    }
}
