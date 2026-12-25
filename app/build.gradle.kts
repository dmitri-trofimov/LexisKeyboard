plugins {
    id("com.android.application")
}

android {
    namespace = "dev.vibecoder.androidkeyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.vibecoder.androidkeyboard"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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

dependencies {
    testImplementation("junit:junit:4.13.2")
}

val checkManifestPermissions by tasks.registering {
    group = "verification"
    description = "Verify AndroidManifest.xml declares only allowed permissions."
    val manifestFile = file("src/main/AndroidManifest.xml")
    inputs.file(manifestFile)
    doLast {
        val text = manifestFile.readText()
        val allowed = setOf("android.permission.VIBRATE")
        val regex = Regex("""<uses-permission\s+android:name="([^"]+)"""")
        val found = regex.findAll(text).map { it.groupValues[1] }.toSet()
        val forbidden = found - allowed
        if (forbidden.isNotEmpty()) {
            throw GradleException("Forbidden permissions in AndroidManifest.xml: $forbidden")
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
            "KeyboardView",
            "KeyboardState",
            "InputController",
            "AndroidKeyboardService",
            "SetupActivity",
            "KeyPopupOverlay",
            "KeyboardModel",
            "LayoutEngine",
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

tasks.register("verify") {
    group = "verification"
    description = "Run full verification suite: unit tests, lint, debug APK build, and hygiene checks."
    dependsOn("testDebugUnitTest", "lintDebug", "assembleDebug", checkManifestPermissions, checkSpecHygiene)
}
