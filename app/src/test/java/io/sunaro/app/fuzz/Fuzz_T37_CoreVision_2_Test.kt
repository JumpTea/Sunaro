// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.core.vision.FocusPoint
import io.sunaro.app.core.vision.PreviewSize
import io.sunaro.app.core.vision.RegionTracker
import io.sunaro.app.core.vision.SceneSequence
import io.sunaro.app.core.vision.VisionContext
import io.sunaro.app.core.vision.VisionReply
import io.sunaro.app.core.vision.VisualSignature
import io.sunaro.app.core.vision.previewTransform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/**
 * Cycle 1 fuzz tests for core/vision slice 2 target files:
 * PreviewGeometry, RegionTracker, SceneSequence, VisionReply, VisualSignature.
 *
 * The assertions intentionally expose malformed-input crashes and broken invariants
 * so the follow-up fix cycle can target exact lines.
 */
class Fuzz_T37_CoreVision_2_Test {

    private class ScriptedVisionProvider(
        private val target: VisionTarget
    ) : BrainProvider {
        var nextChunks: List<BrainChunk> = emptyList()
        var lastRequest: BrainRequest? = null

        override val mode: BrainMode = BrainMode.CLOUD

        override fun isReady(): Boolean = true

        override fun visionTarget(): VisionTarget = target

        override fun stream(request: BrainRequest): Flow<BrainChunk> {
            lastRequest = request
            val chunks = nextChunks
            return flow {
                for (chunk in chunks) emit(chunk)
            }
        }
    }

    @Test
    fun previewGeometry_validDomainFuzzInvariants() {
        val rng = Random(0x5037A)
        repeat(300) { round ->
            val width = randomPositiveDimension(rng)
            val height = randomPositiveDimension(rng)
            val size = PreviewSize(width, height)
            assertEquals("area must not overflow round=$round", width.toLong() * height, size.area)

            val degrees = rng.nextInt(-720, 721)
            val rotated = size.rotated(degrees)
            if (degrees % 180 == 0) {
                assertEquals("rotated(180*k) round=$round", size, rotated)
            } else {
                assertEquals("rotated(90/270) round=$round", PreviewSize(height, width), rotated)
                assertEquals("double 90 rotation round=$round", size, rotated.rotated(90))
            }
            assertEquals("double 180 rotation round=$round", rotated, rotated.rotated(180))

            val longEdge = rng.nextInt(1, 5001)
            val fitted = size.fit(longEdge)
            assertTrue(
                "fit must keep positive dimensions round=$round size=$size edge=$longEdge fitted=$fitted",
                fitted.width >= 1 && fitted.height >= 1
            )
            assertTrue(
                "fit must respect long edge round=$round size=$size edge=$longEdge fitted=$fitted",
                maxOf(fitted.width, fitted.height) <= longEdge
            )

            val options = List(rng.nextInt(1, 8)) {
                PreviewSize(randomPositiveDimension(rng), randomPositiveDimension(rng))
            }
            val selected = size.select(options)
            assertTrue(
                "select must return one of options round=$round selected=$selected options=$options",
                options.contains(selected)
            )

            val displayAngle = rng.nextInt(-720, 721)
            val view = PreviewSize(rng.nextInt(1, 3001), rng.nextInt(1, 3001))
            val buffer = PreviewSize(rng.nextInt(1, 5001), rng.nextInt(1, 5001))
            val transform = previewTransform(view, buffer, rng.nextInt(-720, 721), displayAngle)
            assertTrue(
                "positive dimensions must yield finite positive scale round=$round transform=$transform view=$view buffer=$buffer",
                transform.scaleX.isFinite() && transform.scaleY.isFinite() &&
                    transform.scaleX > 0f && transform.scaleY > 0f
            )
            assertEquals("transform rotation round=$round", -displayAngle, transform.rotation)
        }
    }

    @Test
    fun previewGeometry_extremeDimensionsAndMalformedBoundaryDefects() {
        val rng = Random(0x5037B)
        val failures = mutableListOf<String>()
        val extremeDims = intArrayOf(
            0, -1, -400, Int.MIN_VALUE, Int.MAX_VALUE, 1, 400, 480, 640, 720, 1280, 1281, 4096
        )
        val edges = intArrayOf(0, -1, Int.MIN_VALUE, Int.MAX_VALUE, 1, 100, 1280)
        val angles = intArrayOf(Int.MIN_VALUE, Int.MAX_VALUE, -450, -90, 0, 90, 180, 270, 450)

        repeat(220) { round ->
            val width = if (rng.nextBoolean()) {
                extremeDims[rng.nextInt(extremeDims.size)]
            } else {
                rng.nextInt(-1000, 5001)
            }
            val height = if (rng.nextBoolean()) {
                extremeDims[rng.nextInt(extremeDims.size)]
            } else {
                rng.nextInt(-1000, 5001)
            }
            val size = PreviewSize(width, height)
            val degrees = if (rng.nextBoolean()) angles[rng.nextInt(angles.size)] else rng.nextInt()
            val edge = if (rng.nextBoolean()) edges[rng.nextInt(edges.size)] else rng.nextInt()

            runCatching {
                assertEquals("area round=$round", width.toLong() * height, size.area)
                val rotated = size.rotated(degrees)
                if (degrees % 180 == 0) assertEquals(size, rotated)
                else assertEquals(PreviewSize(height, width), rotated)
                val fitted = size.fit(edge)
                assertTrue("fit dimensions must be >=1 round=$round got=$fitted", fitted.width >= 1 && fitted.height >= 1)
                val options = List(rng.nextInt(1, 6)) {
                    PreviewSize(
                        extremeDims[rng.nextInt(extremeDims.size)],
                        extremeDims[rng.nextInt(extremeDims.size)]
                    )
                }
                val selected = size.select(options)
                assertTrue("select must pick an option round=$round", options.contains(selected))
                previewTransform(
                    PreviewSize(width, height),
                    PreviewSize(height, width),
                    degrees,
                    angles[rng.nextInt(angles.size)]
                )
            }.onFailure { error ->
                failures += "PreviewGeometry extreme round=$round size=$size degrees=$degrees edge=$edge 抛出 " +
                    "${error::class.java.name}: ${error.message}"
            }
        }

        // Defect 1: non-empty return type but minBy on empty options throws.
        runCatching { PreviewSize(1280, 720).select(emptyList()) }
            .onFailure { error ->
                failures += "PreviewSize.select(emptyList()) [PreviewGeometry.kt:19] 抛出 " +
                    "${error::class.java.name}: ${error.message}（畸形输入：空候选列表）"
            }

        // Defect 2: zero buffer dimensions blow up scale into NaN/Infinity.
        runCatching { previewTransform(PreviewSize(1080, 1920), PreviewSize(0, 0), 90, 0) }
            .onSuccess { transform ->
                if (!transform.scaleX.isFinite() || !transform.scaleY.isFinite() ||
                    transform.scaleX <= 0f || transform.scaleY <= 0f
                ) {
                    failures += "previewTransform(buffer=0x0) [PreviewGeometry.kt:31-32] 返回非有限/非正变换 $transform" +
                        "（畸形输入：view=1080x1920 buffer=0x0 sensor=90 display=0）"
                }
            }.onFailure { error ->
                failures += "previewTransform(buffer=0x0) 抛出 ${error::class.java.name}: ${error.message}"
            }

        // Defect 3: zero view dimensions make final transform divide by zero.
        runCatching { previewTransform(PreviewSize(0, 0), PreviewSize(640, 480), 0, 0) }
            .onSuccess { transform ->
                if (!transform.scaleX.isFinite() || !transform.scaleY.isFinite() ||
                    transform.scaleX <= 0f || transform.scaleY <= 0f
                ) {
                    failures += "previewTransform(view=0x0) [PreviewGeometry.kt:31-32] 返回非有限/非正变换 $transform" +
                        "（畸形输入：view=0x0 buffer=640x480 sensor=0 display=0）"
                }
            }.onFailure { error ->
                failures += "previewTransform(view=0x0) 抛出 ${error::class.java.name}: ${error.message}"
            }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun regionTracker_validAndOutOfOrderStateMachineFuzz() {
        val rng = Random(0x7A4C)
        repeat(250) { round ->
            val tracker = RegionTracker()
            val frame = IntArray(RegionTracker.WIDTH * RegionTracker.HEIGHT) { rng.nextInt() }

            if (round == 0) {
                assertNull("follow before acquire must return null", tracker.follow(frame))
                assertFalse("tracker must be inactive before acquire", tracker.active)
            }

            val px = randomFocusCoordinate(rng, allowNaN = false)
            val py = randomFocusCoordinate(rng, allowNaN = false)
            val acquired = tracker.acquire(frame, FocusPoint(px, py))
            if (acquired != null) {
                assertTrue("successful acquire must activate tracker round=$round", tracker.active)
                val expectedX = (px * RegionTracker.WIDTH).roundToInt()
                    .coerceIn(5, RegionTracker.WIDTH - 5 - 1)
                val expectedY = (py * RegionTracker.HEIGHT).roundToInt()
                    .coerceIn(5, RegionTracker.HEIGHT - 5 - 1)
                assertEquals(
                    "acquired x clamp round=$round point=($px,$py)",
                    expectedX.toFloat() / RegionTracker.WIDTH,
                    acquired.x,
                    0f
                )
                assertEquals(
                    "acquired y clamp round=$round point=($px,$py)",
                    expectedY.toFloat() / RegionTracker.HEIGHT,
                    acquired.y,
                    0f
                )
                val followed = tracker.follow(frame)
                if (followed != null) {
                    assertTrue("follow x in [0,1] round=$round got=${followed.x}", followed.x in 0f..1f)
                    assertTrue("follow y in [0,1] round=$round got=${followed.y}", followed.y in 0f..1f)
                }
            } else {
                assertFalse("failed acquire must leave tracker inactive round=$round", tracker.active)
                assertNull("inactive tracker must return null round=$round", tracker.follow(frame))
            }

            tracker.reset()
            assertFalse("reset must clear active round=$round", tracker.active)
            assertNull("follow after reset must return null round=$round", tracker.follow(frame))
        }

        val tracker = RegionTracker()
        val distinctive = IntArray(RegionTracker.WIDTH * RegionTracker.HEIGHT) { index ->
            when (index % 3) {
                0 -> 0xFF000000.toInt()
                1 -> 0xFFFFFFFF.toInt()
                else -> 0xFF00FF00.toInt()
            }
        }
        assertNotNull(
            "±Infinity focus must clamp to a corner patch",
            tracker.acquire(distinctive, FocusPoint(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY))
        )
        tracker.reset()

        val uniform = IntArray(RegionTracker.WIDTH * RegionTracker.HEIGHT) { 0xFF808080.toInt() }
        assertNull("uniform patch cannot be acquired", tracker.acquire(uniform, FocusPoint(0.5f, 0.5f)))
        assertFalse("uniform patch must leave tracker inactive", tracker.active)

        assertNotNull(tracker.acquire(distinctive, FocusPoint(0.5f, 0.5f)))
        repeat(3) { attempt ->
            assertNull("flat frame follow must be ambiguous attempt=$attempt", tracker.follow(uniform))
        }
        assertFalse("three consecutive ambiguous misses must reset tracker", tracker.active)

        val wrongAcquire = runCatching {
            tracker.acquire(IntArray(1), FocusPoint(0.5f, 0.5f))
        }.exceptionOrNull()
        assertTrue(
            "acquire with wrong frame size must reject via require, got $wrongAcquire",
            wrongAcquire is IllegalArgumentException
        )
        val wrongFollow = runCatching { tracker.follow(IntArray(1)) }.exceptionOrNull()
        assertTrue(
            "follow with wrong frame size must reject via require, got $wrongFollow",
            wrongFollow is IllegalArgumentException
        )
    }

    @Test
    fun regionTracker_malformedFocusFuzzAndNaNDefect() {
        val rng = Random(0x7A4D)
        val failures = mutableListOf<String>()
        val tracker = RegionTracker()
        var nanRounds = 0
        var nanFailureCount = 0
        var firstNanFailure: Throwable? = null
        var firstNanPoint: FocusPoint? = null

        repeat(220) { round ->
            val frame = IntArray(RegionTracker.WIDTH * RegionTracker.HEIGHT) { rng.nextInt() }
            val px = randomFocusCoordinate(rng, allowNaN = true)
            val py = randomFocusCoordinate(rng, allowNaN = true)
            val point = FocusPoint(px, py)
            val outcome = runCatching { tracker.acquire(frame, point) }
            if (px.isNaN() || py.isNaN()) {
                nanRounds++
                if (outcome.isFailure) {
                    nanFailureCount++
                    if (firstNanFailure == null) {
                        firstNanFailure = outcome.exceptionOrNull()
                        firstNanPoint = point
                    }
                }
            } else {
                outcome.onFailure { error ->
                    failures += "RegionTracker.acquire non-NaN round=$round point=$point 抛出 " +
                        "${error::class.java.name}: ${error.message}"
                }
                outcome.getOrNull()?.let { acquired ->
                    if (acquired.x !in 0f..1f || acquired.y !in 0f..1f) {
                        failures += "RegionTracker.acquire non-NaN 返回越界焦点 round=$round point=$point got=$acquired"
                    }
                }
            }
            tracker.reset()
        }
        if (nanFailureCount > 0) {
            failures += "RegionTracker.acquire(FocusPoint(${firstNanPoint?.x}, ${firstNanPoint?.y})) " +
                "[RegionTracker.kt:23-24] NaN 焦点 $nanFailureCount/$nanRounds 轮抛出 " +
                "${firstNanFailure?.let { it::class.java.name }}: ${firstNanFailure?.message}（roundToInt 不接受 NaN）"
        }

        val fixedFrame = IntArray(RegionTracker.WIDTH * RegionTracker.HEIGHT) { index ->
            ((index * 2654435761L) and 0xFFFFFFFFL).toInt() or 0xFF000000.toInt()
        }
        for (point in listOf(
            FocusPoint(Float.NaN, 0.5f),
            FocusPoint(0.5f, Float.NaN),
            FocusPoint(Float.NaN, Float.NaN)
        )) {
            runCatching { tracker.acquire(fixedFrame, point) }.onFailure { error ->
                val text = "RegionTracker.acquire($point) 抛出 ${error::class.java.name}: ${error.message}"
                if (failures.none { it.contains("RegionTracker.acquire($point)") }) failures += text
            }
            tracker.reset()
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun sceneSequence_fuzzAndSanitizationDefects() {
        val rng = Random(0x5C3E)
        val failures = mutableListOf<String>()
        val questions = listOf(
            "步骤", "刚才做了什么", "what happened", "不要步骤", "只看现在",
            "今天天气怎么样", "", "步骤\n再总结", "不要\n步骤"
        )

        repeat(250) { round ->
            val sequence = SceneSequence()
            repeat(rng.nextInt(0, 9)) {
                val time = rng.nextLong()
                val description = randomSceneText(rng)
                runCatching { sequence.add(time, description) }.onFailure { error ->
                    failures += "SceneSequence.add round=$round time=$time len=${description.length} 抛出 " +
                        "${error::class.java.name}: ${error.message}"
                }
            }
            val question = questions[rng.nextInt(questions.size)] +
                if (rng.nextInt(8) == 0) randomSceneText(rng) else ""
            val output = runCatching { sequence.forQuestion(question) }
                .getOrElse { error ->
                    failures += "SceneSequence.forQuestion round=$round 抛出 " +
                        "${error::class.java.name}: ${error.message}"
                    ""
                }
            val lines = output.lines().filter { it.startsWith("+") && it.contains("ms ") }
            if (lines.size > 5) {
                failures += "SceneSequence LIMIT 失效 round=$round output=${lines.size} lines"
            }
            for (line in lines) {
                val match = Regex("^\\+(\\d+)ms ").find(line)
                if (match == null) {
                    failures += "SceneSequence 输出行格式异常 round=$round line=$line"
                } else {
                    val elapsed = match.groupValues[1].toLongOrNull()
                    if (elapsed == null || elapsed < 0) {
                        failures += "SceneSequence 输出负/非法 elapsed round=$round line=$line"
                    }
                }
            }
        }

        val sequence = SceneSequence()
        sequence.add(1000, " 甲\n乙 ")
        sequence.add(1001, "甲 乙")
        sequence.add(1200, "丙")
        val output = sequence.forQuestion("过程")
        assertTrue("whitespace-normalized description must appear, got=$output", output.contains("+0ms 甲 乙"))
        assertEquals(
            "consecutive duplicate must be suppressed",
            1,
            Regex("\\+\\d+ms 甲 乙").findAll(output).count()
        )
        assertTrue("elapsed relative to first observation must be 200ms", output.contains("+200ms 丙"))

        val limitSequence = SceneSequence()
        for (i in 1..8) limitSequence.add(i * 10L, "事件$i")
        val limitOutput = limitSequence.forQuestion("步骤")
        val limitLines = limitOutput.lines().filter { it.startsWith("+") && it.contains("ms ") }
        assertEquals("LIMIT must retain only 5 observations", 5, limitLines.size)
        assertTrue(
            "LIMIT must evict oldest entries, got=$limitOutput",
            limitOutput.contains("事件4") && limitOutput.contains("事件8") && !limitOutput.contains("事件3")
        )

        assertTrue("non-sequence question must yield empty prompt", SceneSequence().forQuestion("今天天气").isEmpty())
        val declined = SceneSequence()
        declined.add(0, "观察")
        assertTrue("explicit decline must yield empty prompt", declined.forQuestion("不要步骤").isEmpty())

        val cleared = SceneSequence()
        cleared.add(500, "观察")
        cleared.clear()
        assertTrue(
            "cleared sequence must report no prior observations",
            cleared.forQuestion("步骤").contains("没有先前的有效观察")
        )
        cleared.add(10, "重新开始")
        assertTrue(
            "clear must reset origin timestamp",
            cleared.forQuestion("步骤").contains("+0ms 重新开始")
        )

        // Defect 1: take(120) splits a surrogate pair at UTF-16 index 119.
        val emoji = "\uD83D\uDE00"
        val surrogateSequence = SceneSequence()
        surrogateSequence.add(0, "a".repeat(119) + emoji)
        val surrogateOutput = surrogateSequence.forQuestion("步骤")
        if (hasUnpairedSurrogate(surrogateOutput)) {
            failures += "SceneSequence.add [SceneSequence.kt:10] take(120) 截断代理对，产生孤立高位代理项 " +
                "（输入=119*'a'+emoji，输出含孤立代理项）"
        }

        // Defect 2: Long overflow on backward clock produces +1ms instead of clamping to 0.
        val timeSequence = SceneSequence()
        timeSequence.add(Long.MAX_VALUE, "起点")
        timeSequence.add(Long.MIN_VALUE, "时钟回退")
        val timeLine = timeSequence.forQuestion("步骤").lines().firstOrNull { it.contains("时钟回退") } ?: ""
        val elapsed = Regex("^\\+(\\d+)ms ").find(timeLine)?.groupValues?.get(1)?.toLongOrNull()
        if (elapsed != 0L) {
            failures += "SceneSequence.add [SceneSequence.kt:14] 时钟回退 Long overflow 得到 " +
                "+${elapsed}ms，期望 +0ms（输入 timeMs=Long.MIN_VALUE, start=Long.MAX_VALUE）"
        }

        // Defect 3: DECLINE dot does not cross newline, bypassing refusal.
        val declineSequence = SceneSequence()
        declineSequence.add(0, "观察")
        if (declineSequence.forQuestion("不要\n步骤").isNotEmpty()) {
            failures += "SceneSequence.forQuestion [SceneSequence.kt:39] DECLINE 的 .{0,5} 不跨换行，" +
                "'不要\\n步骤' 被误判为请求序列而返回过程摘要"
        }

        // Defect 4: WHITESPACE(\\s+) does not normalize U+2028 LINE SEPARATOR.
        val lineSeparatorSequence = SceneSequence()
        lineSeparatorSequence.add(0, "甲\u2028乙")
        if (lineSeparatorSequence.forQuestion("步骤").contains('\u2028')) {
            failures += "SceneSequence.add [SceneSequence.kt:10,34] WHITESPACE(\\\\s+) 未归一化 U+2028 行分隔符，" +
                "观察描述仍可注入额外文本行"
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun visionReply_validStreamingFuzz() = runTest {
        val rng = Random(0x5605)
        val target = testVisionTarget()
        val provider = ScriptedVisionProvider(target)
        val router = BrainRouter(cloud = provider, mimic = provider)
        val reply = VisionReply(router, Dispatchers.Unconfined)
        val photo = ImageAttachment(mimeType = "image/jpeg", base64Data = "cGhvdG8=")
        val reference = ImageAttachment(mimeType = "image/jpeg", base64Data = "cmVm")

        repeat(250) { round ->
            val expectedBuilder = StringBuilder()
            val chunks = mutableListOf<BrainChunk>()
            val prefix = "观测$round"
            chunks += BrainChunk.Token(prefix)
            expectedBuilder.append(prefix)
            repeat(rng.nextInt(0, 10)) {
                val text = randomPlainVisionText(rng)
                if (text.isNotEmpty()) {
                    chunks += BrainChunk.Token(text)
                    expectedBuilder.append(text)
                }
            }
            chunks += BrainChunk.Done
            provider.nextChunks = chunks
            provider.lastRequest = null

            val question: String? = when (rng.nextInt(5)) {
                0 -> null
                1 -> ""
                else -> randomPlainVisionText(rng)
            }
            val referenceFrame = if (rng.nextBoolean()) reference else null
            val previous = if (rng.nextBoolean()) {
                VisionContext(randomBmpText(rng), randomBmpText(rng))
            } else {
                null
            }
            val chat = if (rng.nextBoolean()) randomBmpText(rng) else ""
            val steps = if (rng.nextInt(4) == 0) randomBmpText(rng) else ""
            val callbacks = mutableListOf<String>()

            val result = reply.observe(
                target = target,
                photo = photo,
                question = question,
                previous = previous,
                reference = referenceFrame,
                chat = chat,
                steps = steps,
                onText = { callbacks += it }
            )
            assertNotNull("observe round=$round must not return null for non-NO_CHANGE reply", result)
            if (result == null) return@repeat
            val expected = expectedBuilder.toString().trim()
            assertEquals("streamed result round=$round must equal concatenated plain text", expected, result)
            assertTrue("result non-empty round=$round", result.isNotEmpty())
            assertTrue("result length <= 4096 round=$round len=${result.length}", result.length <= 4096)
            if (question != null) {
                assertTrue("onText must be called when question != null round=$round", callbacks.isNotEmpty())
            } else {
                assertTrue("onText must not be called when question == null round=$round", callbacks.isEmpty())
            }

            val request = provider.lastRequest
            assertNotNull("provider must receive request round=$round", request)
            if (request == null) return@repeat
            assertTrue("request must be valid vision turn round=$round", request.validVisionTurn())
            assertEquals("compareFrames round=$round", referenceFrame != null, request.compareFrames)
            val lastTurn = request.turns.last()
            assertEquals(
                "image order/count round=$round",
                if (referenceFrame != null) listOf(referenceFrame, photo) else listOf(photo),
                lastTurn.images
            )
            assertFalse(
                "request content must not contain unpaired surrogate round=$round",
                hasUnpairedSurrogate(lastTurn.content)
            )
        }

        provider.nextChunks = listOf(BrainChunk.Token("NO_CHANGE。"), BrainChunk.Done)
        assertNull(
            "question == null + NO_CHANGE. must map to null",
            reply.observe(target, photo, null, null, onText = {})
        )
        provider.nextChunks = listOf(BrainChunk.Token("NO_CHANGE"), BrainChunk.Done)
        assertNull(
            "question == null + NO_CHANGE must map to null",
            reply.observe(target, photo, null, null, onText = {})
        )
        provider.nextChunks = listOf(BrainChunk.Token("NO_CHANGE!"), BrainChunk.Done)
        assertEquals(
            "NO_CHANGE! is not the exact sentinel and must be returned",
            "NO_CHANGE!",
            reply.observe(target, photo, null, null, onText = {})
        )
    }

    @Test
    fun visionReply_malformedStreamsAndPromptTruncationDefects() = runTest {
        val rng = Random(0x5606)
        val target = testVisionTarget()
        val provider = ScriptedVisionProvider(target)
        val router = BrainRouter(cloud = provider, mimic = provider)
        val reply = VisionReply(router, Dispatchers.Unconfined)
        val photo = ImageAttachment(mimeType = "image/jpeg", base64Data = "cGhvdG8=")
        val failures = mutableListOf<String>()

        repeat(200) { round ->
            val responseText = randomPlainVisionText(rng)
            provider.nextChunks = listOf(
                BrainChunk.Token("ok$round$responseText"),
                BrainChunk.Done
            )
            provider.lastRequest = null
            val question: String? = if (rng.nextInt(6) == 0) null else randomPlainVisionText(rng)
            val previous = if (rng.nextBoolean()) {
                VisionContext(randomBmpText(rng), randomBmpText(rng))
            } else {
                null
            }
            val chat = if (rng.nextBoolean()) randomBmpText(rng) else ""
            val steps = if (rng.nextInt(5) == 0) randomBmpText(rng) else ""
            runCatching {
                reply.observe(target, photo, question, previous, chat = chat, steps = steps, onText = {})
            }.onFailure { error ->
                failures += "VisionReply.observe fuzz round=$round 抛出 " +
                    "${error::class.java.name}: ${error.message}"
            }
        }

        val malformedCases: List<Pair<String, List<BrainChunk>>> = listOf(
            "oversized(4100)" to listOf(BrainChunk.Token("x".repeat(4100)), BrainChunk.Done),
            "empty-stream" to emptyList(),
            "done-only" to listOf(BrainChunk.Done),
            "incomplete-no-done" to listOf(BrainChunk.Token("abcdefghijklmnopqrst")),
            "error-after-token" to listOf(
                BrainChunk.Token("abcdefghijklmnopqrst"),
                BrainChunk.Error("boom"),
                BrainChunk.Done
            ),
            "error-only" to listOf(BrainChunk.Error("boom"))
        )
        for ((label, chunks) in malformedCases) {
            provider.nextChunks = chunks
            provider.lastRequest = null
            val outcome = runCatching { reply.observe(target, photo, "这是什么", null, onText = {}) }
            if (label.startsWith("oversized")) {
                outcome.onFailure { error ->
                    failures += "VisionReply.observe($label) 应截断至 4096 而不抛异常，实际 " +
                        "${error::class.java.name}: ${error.message}"
                }
                outcome.onSuccess { result ->
                    if (result != null && result.length > 4096) {
                        failures += "VisionReply.observe($label) 结果长度 ${result.length} 超过 4096"
                    }
                }
            } else {
                // Failure contract: observe() throws IllegalStateException for failed/incomplete/empty
                // streams, which LiveVisionSession maps to LiveFault.RESPONSE.
                val error = outcome.exceptionOrNull()
                if (error !is IllegalStateException) {
                    val detail = if (error == null) "未抛出异常" else
                        "${error::class.java.name}: ${error.message}"
                    failures += "VisionReply.observe($label) 应抛出 IllegalStateException 表示失败契约，实际 $detail"
                }
            }
        }

        suspend fun capturePromptContent(
            label: String,
            previous: VisionContext?,
            chat: String
        ): String? {
            provider.nextChunks = listOf(BrainChunk.Token("ok"), BrainChunk.Done)
            provider.lastRequest = null
            val outcome = runCatching {
                reply.observe(target, photo, "继续", previous, chat = chat, onText = {})
            }
            outcome.onFailure { error ->
                failures += "VisionReply.observe prompt-capture($label) 失败 " +
                    "${error::class.java.name}: ${error.message}"
            }
            val request = provider.lastRequest
            if (outcome.isSuccess && request == null) {
                failures += "VisionReply.observe prompt-capture($label) 未将请求传给 provider"
            }
            return request?.turns?.lastOrNull()?.content
        }

        val emoji = "\uD83D\uDE00"
        val previousQuestionContent = capturePromptContent(
            "previous.question take(180)",
            VisionContext("a".repeat(179) + emoji, "obs"),
            ""
        )
        if (previousQuestionContent != null && hasUnpairedSurrogate(previousQuestionContent)) {
            failures += "VisionReply.observe [VisionReply.kt:35] previous.question.take(180) 截断代理对，" +
                "请求内容含孤立高位代理项（输入=179*'a'+emoji）"
        }
        val previousObservationContent = capturePromptContent(
            "previous.observation take(260)",
            VisionContext("q", "b".repeat(259) + emoji),
            ""
        )
        if (previousObservationContent != null && hasUnpairedSurrogate(previousObservationContent)) {
            failures += "VisionReply.observe [VisionReply.kt:37] previous.observation.take(260) 截断代理对，" +
                "请求内容含孤立高位代理项（输入=259*'b'+emoji）"
        }
        val chatContent = capturePromptContent(
            "chat take(1400)",
            null,
            "c".repeat(1399) + emoji
        )
        if (chatContent != null && hasUnpairedSurrogate(chatContent)) {
            failures += "VisionReply.observe [VisionReply.kt:30] chat.take(1400) 截断代理对，" +
                "请求内容含孤立高位代理项（输入=1399*'c'+emoji）"
        }

        // Streaming display masking: split closing tag leaks unclosed action tag to onText.
        provider.nextChunks = listOf(
            BrainChunk.Token("可见<world_action>隐藏</world_action>结果"),
            BrainChunk.Done
        )
        provider.lastRequest = null
        val callbacks = mutableListOf<String>()
        val maskedOutcome = runCatching {
            reply.observe(target, photo, "这是什么", null, onText = { callbacks += it })
        }
        maskedOutcome.onFailure { error ->
            failures += "VisionReply.observe masked-stream 抛出 ${error::class.java.name}: ${error.message}"
        }
        maskedOutcome.onSuccess { finalText ->
            if (finalText != "可见结果") {
                failures += "VisionReply.observe masked-stream 最终结果错误: '$finalText'，期望 '可见结果'"
            }
        }
        val leaked = callbacks.firstOrNull { it.contains("<world_action>") || it.contains("隐藏") }
        if (leaked != null) {
            failures += "VisionReply.observe onText [VisionReply.kt:62 -> BrainRouter.kt ActionTagMask] " +
                "流式 token 截断闭合标签时未屏蔽动作标签，回调外泄: '$leaked'"
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun visualSignature_fuzzInvariantsAndThresholds() {
        val rng = Random(0x5151)
        repeat(300) { round ->
            val base = IntArray(81) { rng.nextInt() }
            val coordinates = mutableListOf<Pair<Int, Int>>()
            val signatureA = VisualSignature.sample { x, y ->
                coordinates += x to y
                base[y * 9 + x]
            }
            assertEquals("sample must query 81 pixels round=$round", 81, coordinates.size)
            assertTrue(
                "sample coordinates must be in 0..8 round=$round",
                coordinates.all { it.first in 0..8 && it.second in 0..8 }
            )
            assertEquals(
                "sample must query row-major order round=$round",
                (0..80).map { it % 9 to it / 9 },
                coordinates
            )

            assertTrue("self similar normal round=$round", signatureA.similarTo(signatureA, burst = false))
            assertTrue("self similar burst round=$round", signatureA.similarTo(signatureA, burst = true))
            assertFalse("self changedFrom round=$round", signatureA.changedFrom(signatureA))

            val alphaVariant = VisualSignature.sample { x, y ->
                (base[y * 9 + x] and 0x00FFFFFF) or ((rng.nextInt() and 0xFF) shl 24)
            }
            assertTrue(
                "alpha-only differences must be ignored by similarTo round=$round",
                signatureA.similarTo(alphaVariant, false)
            )
            assertFalse(
                "alpha-only differences must be ignored by changedFrom round=$round",
                signatureA.changedFrom(alphaVariant)
            )

            val signatureB = VisualSignature.sample { _, _ -> rng.nextInt() }
            assertEquals(
                "similarTo normal symmetric round=$round",
                signatureA.similarTo(signatureB, false),
                signatureB.similarTo(signatureA, false)
            )
            assertEquals(
                "similarTo burst symmetric round=$round",
                signatureA.similarTo(signatureB, true),
                signatureB.similarTo(signatureA, true)
            )
            assertEquals(
                "changedFrom symmetric round=$round",
                signatureA.changedFrom(signatureB),
                signatureB.changedFrom(signatureA)
            )
            if (signatureA.similarTo(signatureB, false)) {
                assertTrue(
                    "burst tolerance must be at least normal tolerance round=$round",
                    signatureA.similarTo(signatureB, true)
                )
            }
        }

        val black = VisualSignature.sample { _, _ -> 0xFF000000.toInt() }
        val white = VisualSignature.sample { _, _ -> 0xFFFFFFFF.toInt() }
        assertFalse("black vs white must not be similar even in burst", black.similarTo(white, true))
        assertTrue("black vs white must register as changed", black.changedFrom(white))

        val transparentBlack = VisualSignature.sample { _, _ -> 0x00000000 }
        assertTrue("alpha channel must be ignored", black.similarTo(transparentBlack, false))
        assertFalse("alpha channel must be ignored by changedFrom", black.changedFrom(transparentBlack))

        val horizontalStripes = VisualSignature.sample { _, y -> if (y % 2 == 0) 0xFFFFFFFF.toInt() else 0 }
        val verticalStripes = VisualSignature.sample { x, _ -> if (x % 2 == 0) 0xFFFFFFFF.toInt() else 0 }
        assertFalse(
            "horizontal vs vertical stripes must not be similar",
            horizontalStripes.similarTo(verticalStripes, true)
        )
        assertTrue(
            "horizontal vs vertical stripes must register as changed",
            horizontalStripes.changedFrom(verticalStripes)
        )
    }

    private fun testVisionTarget(): VisionTarget =
        VisionTarget.from(
            BrainConfig(endpoint = "https://api.deepseek.com", model = VisionTarget.FLASH)
        ) ?: error("failed to build test VisionTarget")

    private fun randomPositiveDimension(rng: Random): Int {
        val extremes = intArrayOf(
            1, 2, 3, 399, 400, 480, 640, 720, 1080, 1280, 1281, 1920, 3840, 4096,
            Int.MAX_VALUE - 1, Int.MAX_VALUE
        )
        return if (rng.nextInt(3) == 0) {
            extremes[rng.nextInt(extremes.size)]
        } else {
            rng.nextInt(1, 5001)
        }
    }

    private fun randomFocusCoordinate(rng: Random, allowNaN: Boolean): Float {
        val values = floatArrayOf(
            -2f,
            2f,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Float.MAX_VALUE,
            -Float.MAX_VALUE,
            0f,
            0.5f,
            1f,
            rng.nextFloat() * 4f - 2f
        )
        if (allowNaN && rng.nextInt(5) == 0) return Float.NaN
        return values[rng.nextInt(values.size)]
    }

    private fun randomSceneText(rng: Random): String {
        val pieces = listOf(
            "a", "Z", " ", "\t", "\n", "\r", "\u0000", "\u001F",
            "步骤", "过程", "刚才做", "😀", "\uD83D\uDE00", "مرحبا", "עברית",
            "👨‍👩‍👧‍👦", "<world_action>", "</world_action>", "\"", "\\",
            "\u2028", "\u2029", "NO_CHANGE", ".", "。"
        )
        val builder = StringBuilder()
        repeat(rng.nextInt(0, 9)) {
            builder.append(pieces[rng.nextInt(pieces.size)])
        }
        if (rng.nextInt(12) == 0) builder.append("x".repeat(rng.nextInt(0, 260)))
        if (rng.nextInt(12) == 0) builder.append("y".repeat(rng.nextInt(106, 126)))
        repeat(rng.nextInt(0, 4)) {
            val code = rng.nextInt(0x20, 0xFFFF)
            if (code !in 0xD800..0xDFFF) builder.append(code.toChar())
        }
        return builder.toString()
    }

    private fun randomPlainVisionText(rng: Random): String {
        val pieces = listOf(
            "hello", "世界", "😀", "مرحبا", "עברית", "\u0000", "\u001F",
            "\t", "\n", "\r", " ", "\u200F", "\u202E", "NO_CHANGE",
            "。", ".", "\"", "\\", "{", "}", "|", "\u2028"
        )
        val builder = StringBuilder()
        repeat(rng.nextInt(0, 6)) {
            builder.append(pieces[rng.nextInt(pieces.size)])
        }
        if (rng.nextInt(20) == 0) builder.append("x".repeat(rng.nextInt(1, 80)))
        return builder.toString()
    }

    private fun randomBmpText(rng: Random): String {
        val pieces = listOf(
            "a", "步", "骤", " ", "\t", "\n", "\r", "\u0000", "\u001F",
            "\u200F", "\u202E", "مرحبا", "עברית", "\u2028", ".", "。",
            "\"", "\\"
        )
        val builder = StringBuilder()
        repeat(rng.nextInt(0, 10)) {
            builder.append(pieces[rng.nextInt(pieces.size)])
        }
        if (rng.nextInt(20) == 0) builder.append("q".repeat(rng.nextInt(100, 1600)))
        return builder.toString()
    }

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char.isHighSurrogate()) {
                if (index + 1 >= text.length || !text[index + 1].isLowSurrogate()) return true
                index += 2
            } else if (char.isLowSurrogate()) {
                return true
            } else {
                index++
            }
        }
        return false
    }
}
