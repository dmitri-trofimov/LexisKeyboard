# Keep Android entry points declared in AndroidManifest.xml
-keep public class dev.vibecoder.lexiskeyboard.LexisKeyboardService
-keep public class dev.vibecoder.lexiskeyboard.SettingsActivity
-keep public class dev.vibecoder.lexiskeyboard.MicPermissionActivity

# Suppress optional TLS provider references in OkHttp on Android
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
