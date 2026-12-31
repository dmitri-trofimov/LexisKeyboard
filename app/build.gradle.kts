plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.vibecoder.lexiskeyboard"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.vibecoder.lexiskeyboard"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        val keystorePath = System.getenv("LEXIS_KEYSTORE_PATH")
        if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("LEXIS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("LEXIS_KEY_ALIAS")
                keyPassword = System.getenv("LEXIS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    androidResources {
        noCompress += "bin"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        disable += setOf(
            "GradleDependency",
            "NewerVersionAvailable",
            "AndroidGradlePluginVersion",
            "OldTargetApi",
        )
    }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

val checkManifestPermissions by tasks.registering {
    group = "verification"
    description = "Verify AndroidManifest.xml declares only allowed permissions."
    val manifestFile = file("src/main/AndroidManifest.xml")
    inputs.file(manifestFile)
    doLast {
        val text = manifestFile.readText()
        val allowed = setOf(
            "android.permission.VIBRATE",
            "android.permission.INTERNET",
            "android.permission.RECORD_AUDIO",
        )
        val regex = Regex("""<uses-permission\s+android:name="([^"]+)"""")
        val found = regex.findAll(text).map { it.groupValues[1] }.toSet()
        val forbidden = found - allowed
        if (forbidden.isNotEmpty()) {
            throw GradleException("Forbidden permissions in AndroidManifest.xml: $forbidden")
        }
    }
}

val checkImeMetadata by tasks.registering {
    group = "verification"
    description = "Verify method.xml enables system inline autofill suggestions and IME service is Direct Boot aware."
    val methodFile = file("src/main/res/xml/method.xml")
    val manifestFile = file("src/main/AndroidManifest.xml")
    inputs.files(methodFile, manifestFile)
    doLast {
        val text = methodFile.readText()
        if (!text.contains("""android:supportsInlineSuggestions="true"""")) {
            throw GradleException("method.xml must declare android:supportsInlineSuggestions=\"true\"")
        }
        val manifest = manifestFile.readText()
        if (!manifest.contains("""android:directBootAware="true"""")) {
            throw GradleException("AndroidManifest.xml must declare android:directBootAware=\"true\" on LexisKeyboardService")
        }
    }
}

val checkImeUiIsolation by tasks.registering {
    group = "verification"
    description = "Verify IME core files stay pure Kotlin + Android Canvas without Compose/Material imports."
    val imeFiles = listOf(
        "AutoCapitalizer.kt",
        "BinaryLexicon.kt",
        "ClipboardController.kt",
        "GeminiLiveTranscriber.kt",
        "GeminiTextAssistant.kt",
        "HapticEngine.kt",
        "InlineAutofillBarView.kt",
        "InlineAutofillController.kt",
        "LexisKeyboardService.kt",
        "InputController.kt",
        "KeyboardModel.kt",
        "KeyboardSettings.kt",
        "KeyboardState.kt",
        "KeyboardView.kt",
        "KeyPopupOverlay.kt",
        "LayoutEngine.kt",
        "Layouts.kt",
        "PersonalDictionary.kt",
        "PredictionEngine.kt",
        "QuantizedMiniLm.kt",
        "SpatialTouchModel.kt",
        "TemplateStore.kt",
        "Theme.kt",
        "TypingSessionController.kt",
        "VoiceInputController.kt",
    ).map { file("src/main/java/dev/vibecoder/lexiskeyboard/$it") }
    inputs.files(imeFiles)
    doLast {
        val forbiddenPrefixes = listOf("import androidx.compose.", "import com.google.android.material.")
        val violations = mutableListOf<String>()
        for (f in imeFiles) {
            if (!f.exists()) continue
            val lines = f.readLines()
            for (line in lines) {
                val trimmed = line.trim()
                if (forbiddenPrefixes.any { trimmed.startsWith(it) }) {
                    violations += "${f.name}: $trimmed"
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException("IME core files must remain pure Canvas without Compose/Material imports:\n${violations.joinToString("\n")}")
        }
    }
}

val checkAppThemeInvariants by tasks.registering {
    group = "verification"
    description = "Verify companion app theme enforces Material 3 Expressive and Light + Dark theme support."
    val themeFile = file("src/main/java/dev/vibecoder/lexiskeyboard/ui/AppTheme.kt")
    inputs.file(themeFile)
    doLast {
        if (!themeFile.exists()) {
            throw GradleException("Missing AppTheme.kt")
        }
        val text = themeFile.readText()
        val requiredTokens = listOf(
            "MaterialExpressiveTheme",
            "MotionScheme.expressive()",
            "isSystemInDarkTheme",
            "dynamicDarkColorScheme",
            "dynamicLightColorScheme",
            "darkColorScheme",
        )
        val missing = requiredTokens.filterNot { text.contains(it) }
        if (missing.isNotEmpty()) {
            throw GradleException("AppTheme.kt violates M3 Expressive / Light+Dark invariants; missing: $missing")
        }
    }
}

val checkSpecHygiene by tasks.registering {
    group = "verification"
    description = "Verify SPEC.md has no roadmap headings or leaked internal type names."
    val specFile = rootProject.file("SPEC.md")
    inputs.file(specFile)
    doLast {
        if (!specFile.exists()) {
            throw GradleException("Missing SPEC.md at repository root")
        }
        val text = specFile.readText()
        val forbiddenHeadings = Regex("""(?im)^#{1,6}\s+.*(roadmap|backlog|future|planned|todo)\b""")
        if (forbiddenHeadings.containsMatchIn(text)) {
            throw GradleException("SPEC.md must describe current state only (found roadmap/planned heading)")
        }
        val internalNames = listOf(
            "AiProofreadUiState",
            "AutoCapitalizer",
            "BinaryLexicon",
            "ClipboardController",
            "ClipboardEntry",
            "GeminiTextAssistant",
            "HapticEngine",
            "HapticFeedbackPreset",
            "ImeRootView",
            "InflatedInlineChip",
            "InlineAutofillBarView",
            "InlineAutofillController",
            "InlineChipBounds",
            "InlineClipSlice",
            "PersonalDictionary",
            "PredictionEngine",
            "QuantizedMiniLm",
            "QuickPasteChipView",
            "SpatialTouchModel",
            "SuggestionCandidate",
            "SuggestionEvaluation",
            "TemplateEntry",
            "TemplateStore",
            "TemplatesCard",
            "TemplatesManagerScreen",
            "TemplatesPanelTarget",
            "TopBarTarget",
            "TypingSessionController",
            "ClipboardPanelTarget",
            "GeminiLiveTranscriber",
            "VoiceInputController",
            "VoiceTranscriptionMode",
            "VoiceUiState",
            "VoicePhase",
            "MicPermissionActivity",
            "KeyboardSettings",
            "KeyboardView",
            "KeyboardState",
            "InputController",
            "LexisKeyboardService",
            "SetupActivity",
            "SettingsActivity",
            "AppTheme",
            "SetupScreen",
            "SettingsScreen",
            "MaterialExpressiveTheme",
            "KeyPopupOverlay",
            "KeyboardHeightCard",
            "KeyboardHeightPreset",
            "KeyboardThemeCard",
            "KeyboardThemePreset",
            "KeyboardPalette",
            "KeyboardMetrics",
            "KeyboardModel",
            "LayoutEngine",
            "TopBarLayoutResult",
            "PlacedTopBarTool",
            "ToolbarTool",
            "KeyAction",
            "KeySpec",
            "RowSpec",
            "PopupSpec",
        )
        val leaked = internalNames.filter { Regex("""\b$it\b""").containsMatchIn(text) }
        if (leaked.isNotEmpty()) {
            throw GradleException("SPEC.md leaks internal type names: $leaked")
        }
    }
}

val checkNoHardcodedSettingsUiStrings by tasks.registering {
    group = "verification"
    description = "Verify SettingsActivity.kt uses stringResource/pluralStringResource instead of hardcoded UI string literals."
    val settingsFile = file("src/main/java/dev/vibecoder/lexiskeyboard/SettingsActivity.kt")
    inputs.file(settingsFile)
    doLast {
        if (!settingsFile.exists()) {
            throw GradleException("Missing SettingsActivity.kt")
        }
        val regex = Regex("""(?:\bText\s*\(\s*|\b(?:text|title|summary|contentDescription)\s*=\s*)["]""")
        val violations = mutableListOf<String>()
        settingsFile.readLines().forEachIndexed { idx, rawLine ->
            val codeOnly = rawLine.substringBefore("//")
            if (regex.containsMatchIn(codeOnly)) {
                violations += "SettingsActivity.kt:${idx + 1}: ${rawLine.trim()}"
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Hardcoded UI string literals are forbidden in SettingsActivity.kt; use stringResource/pluralStringResource:\n" +
                    violations.joinToString("\n"),
            )
        }
    }
}

val checkNoQueryParamApiKeys by tasks.registering {
    group = "verification"
    description = "Verify Kotlin sources do not pass API keys in URL query strings (?key= or &key=)."
    val ktSources = fileTree("src/main/java") { include("**/*.kt") }
    inputs.files(ktSources)
    doLast {
        val regex = Regex("""[?&]key=""", RegexOption.IGNORE_CASE)
        val violations = mutableListOf<String>()
        for (f in ktSources.files.sortedBy { it.path }) {
            f.readLines().forEachIndexed { idx, line ->
                if (regex.containsMatchIn(line)) {
                    violations += "${f.name}:${idx + 1}: ${line.trim()}"
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "API keys must not be passed in URL query strings (?key= / &key=):\n" +
                    violations.joinToString("\n"),
            )
        }
    }
}

val deviceSmokeTest by tasks.registering {
    group = "verification"
    description = "Run instrumented smoke tests via adb install -r + am instrument without uninstalling the app or wiping settings/IME/API key."
    dependsOn("assembleDebug", "assembleDebugAndroidTest")
    val adbProvider = androidComponents.sdkComponents.adb
    doLast {
        val adbExe = adbProvider.get().asFile.absolutePath

        fun runAdb(vararg args: String, checkExit: Boolean = true): String {
            val proc = ProcessBuilder(listOf(adbExe) + args)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            if (checkExit && code != 0) {
                throw GradleException("adb ${args.joinToString(" ")} failed (exit $code):\n$out")
            }
            return out
        }

        val requestedSerial = (project.findProperty("serial") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv("ANDROID_SERIAL")?.trim()?.takeIf { it.isNotEmpty() }

        val serial = requestedSerial ?: run {
            var devOut = runAdb("devices")
            if (devOut.contains("daemon started successfully")) {
                Thread.sleep(2000)
                devOut = runAdb("devices")
            }
            val online = devOut.lineSequence()
                .drop(1)
                .map { it.trim() }
                .filter { it.endsWith("\tdevice") || it.contains(Regex("""\s+device$""")) }
                .map { it.substringBefore('\t').substringBefore(' ') }
                .toList()
            when (online.size) {
                0 -> throw GradleException("No online ADB devices found. Connect a device or pass -Pserial=<serial>.")
                1 -> online[0]
                else -> throw GradleException("Multiple ADB devices connected ($online); pass -Pserial=<serial> or set ANDROID_SERIAL.")
            }
        }

        val appApk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        val testApk = layout.buildDirectory.file("outputs/apk/androidTest/debug/app-debug-androidTest.apk").get().asFile
        runAdb("-s", serial, "install", "-r", appApk.absolutePath)
        runAdb("-s", serial, "install", "-r", testApk.absolutePath)
        try {
            val out = runAdb(
                "-s",
                serial,
                "shell",
                "am",
                "instrument",
                "-w",
                "dev.vibecoder.lexiskeyboard.test/androidx.test.runner.AndroidJUnitRunner",
            )
            logger.lifecycle(out.trim())
            if (!out.contains("OK (") || out.contains("FAILURES!!!") || out.contains("Process crashed")) {
                throw GradleException("Instrumented smoke tests failed:\n$out")
            }
        } finally {
            // Uninstall ONLY the test APK so the app's settings, Keystore API key, permissions, and default IME stay untouched
            runAdb("-s", serial, "uninstall", "dev.vibecoder.lexiskeyboard.test", checkExit = false)
        }
    }
}

tasks.register("verify") {
    group = "verification"
    description = "Run full verification suite: unit tests, lint, debug APK build, and hygiene checks."
    dependsOn(
        "testDebugUnitTest",
        "compileDebugAndroidTestKotlin",
        "lintDebug",
        "assembleDebug",
        checkManifestPermissions,
        checkImeMetadata,
        checkImeUiIsolation,
        checkAppThemeInvariants,
        checkSpecHygiene,
        checkNoHardcodedSettingsUiStrings,
        checkNoQueryParamApiKeys,
    )
}
