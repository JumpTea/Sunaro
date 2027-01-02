// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
import java.util.zip.ZipFile

// Inspect the package after optimization. Code in a preview build alone is insufficient.
fun verifySunaroFeatures(apk: File) {
    val requiredCode = setOf(
        "/auth-api/v0/dsh/auth_init", "/auth-api/v0/dsh/auth_exchange",
        "/auth-api/v0/dsh/auth_cancel", "https://api.deepseek.com/models",
        "/anthropic/v1/messages", "x-dsh-auth-token", "code_verifier", "code_challenge",
        "/oauth/callback", "/auth/authorize", "/auth/token", "nim-next-message",
        "whale_memory", "avatar_", "android.intent.action.SENDTO"
    )
    val requiredResources = setOf(
        "seek_sign_in", "seek_compact", "welcome_start", "splash_meet", "splash_meet_skip", "portrait_select",
        "brief_title", "mail_assistant_title", "nim_agenda", "nim_check_later", "ha_login",
        "gallery_story_preview", "gallery_story_save_btn", "gallery_review_title", "gallery_review_index",
        "gallery_local_chip", "gallery_reselect", "nim_remind_notify", "hub_review", "hub_save_confirmation",
        "gallery_viewer_close", "gallery_select_hint", "notebook_skills_sheet_title", "notebook_body_help",
        "drawer_search_hint", "settings_refined_search", "fusion_voice", "fusion_video", "nim_memory_undo"
    )
    val missing = mutableListOf<String>()
    ZipFile(apk).use { zip ->
        val entries = zip.entries().asSequence().toList()
        val remaining = requiredCode.toMutableSet()
        for (entry in entries.filter { it.name.matches(Regex("classes[0-9]*\\.dex")) }) {
            val contents = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.ISO_8859_1) }
            remaining.removeAll { it in contents }
        }
        missing.addAll(remaining)
        val resources = zip.getInputStream(zip.getEntry("resources.arsc")).use { it.readBytes() }
        val bytes = resources.toString(Charsets.ISO_8859_1)
        val wide = resources.toString(Charsets.UTF_16LE)
        missing.addAll(requiredResources.filterNot { it in bytes || it in wide })
        val callback = entries.filter { it.name.startsWith("res/") && it.name.endsWith(".html") }.any {
            val page = zip.getInputStream(it).bufferedReader().use { reader -> reader.readText() }
            "__APP__://login/return" in page && "__NOTE__" in page && "__BUTTON__" in page
        }
        if (!callback) missing.add("browser callback page")
    }
    check(missing.isEmpty()) { "Missing release features in " + apk.name + ": " + missing.joinToString() }
    logger.lifecycle("Verified packaged login, home, Nim, mail, digest and companion features in " + apk.name)
}

val packaged = layout.buildDirectory.dir("outputs/apk/release")
val checkReleaseFeatures = tasks.register("checkReleaseFeatures") {
    group = "verification"
    description = "Check required features in the optimized release APK."
    dependsOn("packageRelease")
    inputs.dir(packaged)
    val launchTheme = layout.projectDirectory.file("src/main/res/values-v31/themes.xml")
    inputs.file(launchTheme)
    doLast {
        val theme = launchTheme.asFile.readText()
        check(
            """name="android:windowSplashScreenAnimatedIcon">@mipmap/ic_launcher</item>""" in theme ||
                """name="android:windowSplashScreenAnimatedIcon">@drawable/launch_meet</item>""" in theme
        ) {
            "The Android system launch icon must match the approved launcher mark or Meet splash."
        }
        val files = packaged.get().asFile.listFiles { file -> file.extension == "apk" }.orEmpty()
        check(files.size == 1) { "Expected a single release APK. Use a clean build directory." }
        verifySunaroFeatures(files.single())
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn(checkReleaseFeatures) }

// Runs separately so an archived package can never replace the output in the assembly check.
val archived = providers.gradleProperty("archivedApk")
tasks.register("checkArchivedFeatures") {
    group = "verification"
    description = "Inspect a previously built Sunaro APK provided with -ParchivedApk."
    doLast { verifySunaroFeatures(File(archived.get())) }
}
