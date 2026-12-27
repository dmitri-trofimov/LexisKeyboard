package dev.vibecoder.lexiskeyboard

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.vibecoder.lexiskeyboard.ui.AppTheme
import kotlinx.coroutines.delay

class SettingsActivity : ComponentActivity() {

    private var isImeEnabled by mutableStateOf(false)
    private var isImeSelected by mutableStateOf(false)
    private var suggestionsEnabled by mutableStateOf(KeyboardSettings.DEFAULT_SUGGESTIONS_ENABLED)
    private var autoCorrectEnabled by mutableStateOf(KeyboardSettings.DEFAULT_AUTOCORRECT_ENABLED)
    private var restoreRussianYoEnabled by mutableStateOf(KeyboardSettings.DEFAULT_RESTORE_RUSSIAN_YO)
    private var autoCapitalizationEnabled by mutableStateOf(KeyboardSettings.DEFAULT_AUTO_CAPITALIZATION)
    private var doubleSpacePeriodEnabled by mutableStateOf(KeyboardSettings.DEFAULT_DOUBLE_SPACE_PERIOD)
    private var heightPreset by mutableStateOf(KeyboardSettings.DEFAULT_KEYBOARD_HEIGHT_PRESET)
    private var learnedWordsCount by mutableIntStateOf(0)
    private var cloudSuggestionsEnabled by mutableStateOf(KeyboardSettings.DEFAULT_CLOUD_SUGGESTIONS_ENABLED)
    private var aiProofreadEnabled by mutableStateOf(KeyboardSettings.DEFAULT_AI_PROOFREAD_ENABLED)
    private var voiceInputEnabled by mutableStateOf(KeyboardSettings.DEFAULT_VOICE_INPUT_ENABLED)
    private var transcriptionMode by mutableStateOf(KeyboardSettings.DEFAULT_VOICE_TRANSCRIPTION_MODE)
    private var geminiApiKey by mutableStateOf("")
    private var hasMicPermission by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        reloadState()
        val isLauncherRoot = intent?.action == Intent.ACTION_MAIN &&
            intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true
        refreshTaskDescription(isLauncherRoot)
        val focusApiKeyOnOpen = savedInstanceState == null &&
            intent?.getBooleanExtra(EXTRA_FOCUS_API_KEY, false) == true

        setContent {
            var rationaleBeforeRequest by remember { mutableStateOf(false) }
            val micPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                hasMicPermission = granted || KeyboardSettings.hasMicPermission(this)
                if (!hasMicPermission) {
                    val rationaleAfter = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                    if (!rationaleBeforeRequest && !rationaleAfter) {
                        runCatching {
                            startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null),
                                ),
                            )
                        }
                    }
                }
            }

            AppTheme {
                SettingsScreen(
                    isLauncherRoot = isLauncherRoot,
                    isImeEnabled = isImeEnabled,
                    isImeSelected = isImeSelected,
                    onEnableImeClick = {
                        runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                    },
                    onSelectImeClick = {
                        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.showInputMethodPicker()
                    },
                    suggestionsEnabled = suggestionsEnabled,
                    onSuggestionsChange = { enabled ->
                        suggestionsEnabled = enabled
                        KeyboardSettings.setSuggestionsEnabled(this, enabled)
                    },
                    autoCorrectEnabled = autoCorrectEnabled,
                    onAutoCorrectChange = { enabled ->
                        autoCorrectEnabled = enabled
                        KeyboardSettings.setAutoCorrectEnabled(this, enabled)
                    },
                    restoreRussianYoEnabled = restoreRussianYoEnabled,
                    onRestoreRussianYoChange = { enabled ->
                        restoreRussianYoEnabled = enabled
                        KeyboardSettings.setRestoreRussianYoEnabled(this, enabled)
                    },
                    autoCapitalizationEnabled = autoCapitalizationEnabled,
                    onAutoCapitalizationChange = { enabled ->
                        autoCapitalizationEnabled = enabled
                        KeyboardSettings.setAutoCapitalizationEnabled(this, enabled)
                    },
                    doubleSpacePeriodEnabled = doubleSpacePeriodEnabled,
                    onDoubleSpacePeriodChange = { enabled ->
                        doubleSpacePeriodEnabled = enabled
                        KeyboardSettings.setDoubleSpacePeriodEnabled(this, enabled)
                    },
                    heightPreset = heightPreset,
                    onHeightPresetChange = { preset ->
                        heightPreset = preset
                        KeyboardSettings.setKeyboardHeightPreset(this, preset)
                    },
                    learnedWordsCount = learnedWordsCount,
                    onClearPersonalDictionary = {
                        PersonalDictionary.create(this).clearAll()
                        KeyboardSettings.notifyPersonalDictionaryCleared(this)
                        learnedWordsCount = 0
                    },
                    cloudSuggestionsEnabled = cloudSuggestionsEnabled,
                    onCloudSuggestionsChange = { enabled ->
                        cloudSuggestionsEnabled = enabled
                        KeyboardSettings.setCloudSuggestionsEnabled(this, enabled)
                    },
                    aiProofreadEnabled = aiProofreadEnabled,
                    onAiProofreadChange = { enabled ->
                        aiProofreadEnabled = enabled
                        KeyboardSettings.setAiProofreadEnabled(this, enabled)
                    },
                    voiceInputEnabled = voiceInputEnabled,
                    onVoiceInputChange = { enabled ->
                        voiceInputEnabled = enabled
                        KeyboardSettings.setVoiceInputEnabled(this, enabled)
                    },
                    transcriptionMode = transcriptionMode,
                    onTranscriptionModeChange = { mode ->
                        transcriptionMode = mode
                        KeyboardSettings.setVoiceTranscriptionMode(this, mode)
                    },
                    geminiApiKey = geminiApiKey,
                    onGeminiApiKeyChange = { updated ->
                        geminiApiKey = updated
                        KeyboardSettings.setGeminiApiKey(this, updated)
                    },
                    hasMicPermission = hasMicPermission,
                    onRequestMicPermission = {
                        rationaleBeforeRequest =
                            shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    focusApiKeyOnOpen = focusApiKeyOnOpen,
                    onNavigateBack = { finish() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reloadState()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshImeStatus()
        }
    }

    private fun reloadState() {
        refreshImeStatus()
        suggestionsEnabled = KeyboardSettings.isSuggestionsEnabled(this)
        autoCorrectEnabled = KeyboardSettings.isAutoCorrectEnabled(this)
        restoreRussianYoEnabled = KeyboardSettings.isRestoreRussianYoEnabled(this)
        autoCapitalizationEnabled = KeyboardSettings.isAutoCapitalizationEnabled(this)
        doubleSpacePeriodEnabled = KeyboardSettings.isDoubleSpacePeriodEnabled(this)
        heightPreset = KeyboardSettings.getKeyboardHeightPreset(this)
        learnedWordsCount = PersonalDictionary.create(this).totalLearnedWords()
        cloudSuggestionsEnabled = KeyboardSettings.isCloudSuggestionsEnabled(this)
        aiProofreadEnabled = KeyboardSettings.isAiProofreadEnabled(this)
        voiceInputEnabled = KeyboardSettings.isVoiceInputEnabled(this)
        transcriptionMode = KeyboardSettings.getVoiceTranscriptionMode(this)
        geminiApiKey = KeyboardSettings.getGeminiApiKey(this)
        hasMicPermission = KeyboardSettings.hasMicPermission(this)
    }

    private fun refreshTaskDescription(isLauncherRoot: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val labelRes = if (isLauncherRoot) R.string.app_name else R.string.settings_title
            setTaskDescription(
                ActivityManager.TaskDescription.Builder()
                    .setLabel(getString(labelRes))
                    .setIcon(R.mipmap.ic_launcher)
                    .build(),
            )
        }
    }

    private fun refreshImeStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        isImeEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        isImeSelected = defaultIme?.startsWith("$packageName/") == true
    }

    companion object {
        const val EXTRA_FOCUS_API_KEY = "focus_api_key"
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsScreen(
    isLauncherRoot: Boolean,
    isImeEnabled: Boolean,
    isImeSelected: Boolean,
    onEnableImeClick: () -> Unit,
    onSelectImeClick: () -> Unit,
    suggestionsEnabled: Boolean,
    onSuggestionsChange: (Boolean) -> Unit,
    autoCorrectEnabled: Boolean,
    onAutoCorrectChange: (Boolean) -> Unit,
    restoreRussianYoEnabled: Boolean,
    onRestoreRussianYoChange: (Boolean) -> Unit,
    autoCapitalizationEnabled: Boolean,
    onAutoCapitalizationChange: (Boolean) -> Unit,
    doubleSpacePeriodEnabled: Boolean,
    onDoubleSpacePeriodChange: (Boolean) -> Unit,
    heightPreset: KeyboardHeightPreset,
    onHeightPresetChange: (KeyboardHeightPreset) -> Unit,
    learnedWordsCount: Int,
    onClearPersonalDictionary: () -> Unit,
    cloudSuggestionsEnabled: Boolean,
    onCloudSuggestionsChange: (Boolean) -> Unit,
    aiProofreadEnabled: Boolean,
    onAiProofreadChange: (Boolean) -> Unit,
    voiceInputEnabled: Boolean,
    onVoiceInputChange: (Boolean) -> Unit,
    transcriptionMode: VoiceTranscriptionMode,
    onTranscriptionModeChange: (VoiceTranscriptionMode) -> Unit,
    geminiApiKey: String,
    onGeminiApiKeyChange: (String) -> Unit,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    focusApiKeyOnOpen: Boolean,
    onNavigateBack: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scrollState = rememberScrollState()
    val fabExpanded by remember { derivedStateOf { scrollState.value == 0 } }
    var apiKeyVisible by rememberSaveable { mutableStateOf(false) }
    val apiKeyFocusRequester = remember { FocusRequester() }

    var testSessionActive by rememberSaveable { mutableStateOf(false) }
    var testText by rememberSaveable { mutableStateOf("") }
    var sheetRevealed by remember { mutableStateOf(false) }
    var closingSheet by remember { mutableStateOf(false) }
    val testFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val navInsets = WindowInsets.navigationBars

    val dismissTestPanel: () -> Unit = {
        if (testSessionActive && !closingSheet) {
            closingSheet = true
            sheetRevealed = false
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    LaunchedEffect(focusApiKeyOnOpen) {
        if (focusApiKeyOnOpen) {
            runCatching { apiKeyFocusRequester.requestFocus() }
        }
    }

    // Observe IME height via snapshotFlow (zero root recompositions during the 120Hz IME animation):
    // 1. Reveals the pre-composed bottom sheet on the exact frame the IME begins rising.
    // 2. Begins sliding the sheet down immediately on frame 1 when the user dismisses the IME via system Back.
    LaunchedEffect(testSessionActive, density) {
        if (!testSessionActive) {
            sheetRevealed = false
            closingSheet = false
            return@LaunchedEffect
        }
        var maxImePx = 0
        val collapseThresholdPx = with(density) { 24.dp.roundToPx() }
        snapshotFlow { imeInsets.getBottom(density) }.collect { imePx ->
            if (closingSheet) return@collect
            if (imePx > 0 && !sheetRevealed) {
                sheetRevealed = true
            }
            if (imePx > maxImePx) {
                maxImePx = imePx
            } else if (maxImePx > 0 && (imePx == 0 || imePx < maxImePx - collapseThresholdPx)) {
                closingSheet = true
                sheetRevealed = false
                focusManager.clearFocus()
            }
        }
    }

    // Fallback reveal when a hardware keyboard suppresses the soft IME
    LaunchedEffect(testSessionActive) {
        if (testSessionActive) {
            delay(140L)
            if (!closingSheet && !sheetRevealed) {
                sheetRevealed = true
            }
        }
    }

    val standardMotion = remember { MotionScheme.standard() }
    val sheetSlideProgress by animateFloatAsState(
        targetValue = if (testSessionActive && sheetRevealed && !closingSheet) 1f else 0f,
        animationSpec = standardMotion.defaultSpatialSpec(),
        finishedListener = { value ->
            if (closingSheet && value <= 0.01f) {
                testSessionActive = false
                closingSheet = false
                sheetRevealed = false
                testText = ""
            }
        },
        label = "testSheetSlide",
    )
    val scrimAlpha by animateFloatAsState(
        targetValue = if (testSessionActive && sheetRevealed && !closingSheet) 0.32f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "testScrimAlpha",
    )

    BackHandler(enabled = testSessionActive && !closingSheet) {
        dismissTestPanel()
    }

    val isKeyboardActive = isImeEnabled && isImeSelected

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                MediumFlexibleTopAppBar(
                    title = {
                        Text(
                            text = stringResource(
                                if (isLauncherRoot) R.string.app_name else R.string.settings_title,
                            ),
                        )
                    },
                    navigationIcon = {
                        if (!isLauncherRoot) {
                            IconButton(onClick = onNavigateBack) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_arrow_back),
                                    contentDescription = stringResource(R.string.action_navigate_back),
                                )
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            floatingActionButton = {
                if (isKeyboardActive && !testSessionActive) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            focusManager.clearFocus()
                            testText = ""
                            closingSheet = false
                            sheetRevealed = false
                            testSessionActive = true
                        },
                        expanded = fabExpanded,
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_keyboard),
                                contentDescription = stringResource(R.string.test_keyboard_title),
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.test_keyboard_fab),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                            )
                        },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .then(if (!testSessionActive) Modifier.imePadding() else Modifier)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!isKeyboardActive) {
                    SetupActivationCard(
                        isImeEnabled = isImeEnabled,
                        onEnableImeClick = onEnableImeClick,
                        onSelectImeClick = onSelectImeClick,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }

                SectionHeader(title = stringResource(R.string.settings_section_typing))

                KeyboardHeightCard(
                    selectedPreset = heightPreset,
                    onPresetSelected = onHeightPresetChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_suggestions_title),
                    summary = stringResource(R.string.settings_suggestions_summary),
                    checked = suggestionsEnabled,
                    onCheckedChange = onSuggestionsChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_autocorrect_title),
                    summary = stringResource(R.string.settings_autocorrect_summary),
                    checked = autoCorrectEnabled,
                    enabled = suggestionsEnabled,
                    onCheckedChange = onAutoCorrectChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_restore_yo_title),
                    summary = stringResource(R.string.settings_restore_yo_summary),
                    checked = restoreRussianYoEnabled,
                    enabled = suggestionsEnabled,
                    onCheckedChange = onRestoreRussianYoChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_auto_cap_title),
                    summary = stringResource(R.string.settings_auto_cap_summary),
                    checked = autoCapitalizationEnabled,
                    onCheckedChange = onAutoCapitalizationChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_double_space_title),
                    summary = stringResource(R.string.settings_double_space_summary),
                    checked = doubleSpacePeriodEnabled,
                    onCheckedChange = onDoubleSpacePeriodChange,
                )

                PersonalDictionaryCard(
                    learnedWordsCount = learnedWordsCount,
                    onClearClick = onClearPersonalDictionary,
                )

                Spacer(modifier = Modifier.height(4.dp))

                SectionHeader(title = stringResource(R.string.settings_section_voice))

                SettingSwitchCard(
                    title = stringResource(R.string.settings_cloud_suggestions_title),
                    summary = stringResource(R.string.settings_cloud_suggestions_summary),
                    checked = cloudSuggestionsEnabled,
                    enabled = suggestionsEnabled,
                    onCheckedChange = onCloudSuggestionsChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_ai_proofread_title),
                    summary = stringResource(R.string.settings_ai_proofread_summary),
                    checked = aiProofreadEnabled,
                    enabled = suggestionsEnabled,
                    onCheckedChange = onAiProofreadChange,
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_voice_enable_title),
                    summary = stringResource(R.string.settings_voice_enable_summary),
                    checked = voiceInputEnabled,
                    onCheckedChange = onVoiceInputChange,
                )

                // Transcription mode (M3 Expressive Segmented Radio List exposing all options)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_voice_mode_title),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SegmentedRadioOptionCard(
                            title = stringResource(R.string.settings_voice_mode_smart),
                            summary = stringResource(R.string.settings_voice_mode_smart_summary),
                            selected = transcriptionMode == VoiceTranscriptionMode.SMART,
                            isFirst = true,
                            isLast = false,
                            onClick = { onTranscriptionModeChange(VoiceTranscriptionMode.SMART) },
                        )
                        SegmentedRadioOptionCard(
                            title = stringResource(R.string.settings_voice_mode_verbatim),
                            summary = stringResource(R.string.settings_voice_mode_verbatim_summary),
                            selected = transcriptionMode == VoiceTranscriptionMode.VERBATIM,
                            isFirst = false,
                            isLast = true,
                            onClick = { onTranscriptionModeChange(VoiceTranscriptionMode.VERBATIM) },
                        )
                    }
                }

                // Gemini API key card (outer extraLarge 28dp - 20dp padding = 8dp inner small corner radius)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val isConfigured = geminiApiKey.isNotBlank()
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.settings_api_key_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(
                                    if (isConfigured) {
                                        R.string.settings_api_key_configured
                                    } else {
                                        R.string.settings_api_key_missing
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        OutlinedTextField(
                            value = geminiApiKey,
                            onValueChange = onGeminiApiKeyChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(apiKeyFocusRequester),
                            label = { Text(text = stringResource(R.string.settings_api_key_label)) },
                            placeholder = { Text(text = stringResource(R.string.settings_api_key_placeholder)) },
                            singleLine = true,
                            shape = MaterialTheme.shapes.small,
                            visualTransformation = if (apiKeyVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Password,
                            ),
                            trailingIcon = {
                                IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                                    Icon(
                                        painter = painterResource(
                                            if (apiKeyVisible) {
                                                R.drawable.ic_visibility_off
                                            } else {
                                                R.drawable.ic_visibility
                                            },
                                        ),
                                        contentDescription = stringResource(
                                            if (apiKeyVisible) {
                                                R.string.action_hide_api_key
                                            } else {
                                                R.string.action_show_api_key
                                            },
                                        ),
                                    )
                                }
                            },
                        )
                    }
                }

                // Microphone permission status card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (hasMicPermission) {
                                        R.drawable.ic_check_circle
                                    } else {
                                        R.drawable.ic_radio_unchecked
                                    },
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (hasMicPermission) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.settings_mic_title),
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(
                                        if (hasMicPermission) {
                                            R.string.settings_mic_granted
                                        } else {
                                            R.string.settings_mic_missing
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (!hasMicPermission) {
                            FilledTonalButton(
                                onClick = onRequestMicPermission,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_mic_grant_button),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }

                // Bottom clearance so the FAB never covers the bottom card when scrolled down
                Spacer(modifier = Modifier.height(76.dp))
            }
        }

        if (testSessionActive) {
            LaunchedEffect(Unit) {
                runCatching { testFocusRequester.requestFocus() }
                keyboardController?.show()
            }

            val scrimBaseColor = MaterialTheme.colorScheme.scrim
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = scrimAlpha }
                    .background(scrimBaseColor)
                    .then(
                        if (!closingSheet) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = dismissTestPanel,
                            )
                        } else {
                            Modifier
                        },
                    ),
            )

            // M3 Modal Bottom Sheet docked flush onto the top edge of the IME:
            // positioned strictly in Placement + GraphicsLayer phases for 0-recomposition 120Hz motion
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .offset {
                        val bottomInset = maxOf(
                            imeInsets.getBottom(this),
                            navInsets.getBottom(this),
                        )
                        IntOffset(x = 0, y = -bottomInset)
                    }
                    .graphicsLayer {
                        val hiddenFraction = (1f - sheetSlideProgress).coerceAtLeast(0f)
                        val navPx = navInsets.getBottom(this).toFloat()
                        translationY = hiddenFraction * (size.height + navPx)
                        alpha = if (sheetSlideProgress > 0.005f) 1f else 0f
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = RoundedCornerShape(
                    topStart = 28.dp,
                    topEnd = 28.dp,
                    bottomStart = 0.dp,
                    bottomEnd = 0.dp,
                ),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.test_keyboard_title),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (testText.isNotEmpty()) {
                            TextButton(onClick = { testText = "" }) {
                                Text(
                                    text = stringResource(R.string.action_clear_test_text),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                        IconButton(onClick = dismissTestPanel) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.action_close_test_keyboard),
                            )
                        }
                    }

                    // Outer 28dp top sheet - 16dp padding = 12dp inner medium corner radius
                    OutlinedTextField(
                        value = testText,
                        onValueChange = { testText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 8.dp)
                            .focusRequester(testFocusRequester),
                        placeholder = {
                            Text(text = stringResource(R.string.test_keyboard_hint))
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                        ),
                        shape = MaterialTheme.shapes.medium,
                        minLines = 2,
                        maxLines = 4,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SetupActivationCard(
    isImeEnabled: Boolean,
    onEnableImeClick: () -> Unit,
    onSelectImeClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(
                        if (!isImeEnabled) {
                            R.string.setup_step_enable_title
                        } else {
                            R.string.setup_step_select_title
                        },
                    ),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(
                        if (!isImeEnabled) {
                            R.string.setup_step_enable_body
                        } else {
                            R.string.setup_step_select_body
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Button(
                onClick = if (!isImeEnabled) onEnableImeClick else onSelectImeClick,
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(
                        if (!isImeEnabled) {
                            R.string.setup_enable_button
                        } else {
                            R.string.setup_select_button
                        },
                    ),
                    style = MaterialTheme.typography.labelLargeEmphasized,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SegmentedRadioOptionCard(
    title: String,
    summary: String,
    selected: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
) {
    // M3 10-step corner scale: 28dp (CornerExtraLarge) outer, 4dp (CornerExtraSmall) -> 16dp (CornerLarge) inner morph
    val seamRadius by animateDpAsState(
        targetValue = if (selected) 16.dp else 4.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "segmentedSeamRadius",
    )
    val topRadius = if (isFirst) 28.dp else seamRadius
    val bottomRadius = if (isLast) 28.dp else seamRadius
    val itemShape = RoundedCornerShape(
        topStart = topRadius,
        topEnd = topRadius,
        bottomStart = bottomRadius,
        bottomEnd = bottomRadius,
    )

    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "segmentedContainerColor",
    )
    val titleColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "segmentedTitleColor",
    )
    val summaryColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "segmentedSummaryColor",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(itemShape)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        shape = itemShape,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = MaterialTheme.colorScheme.primary,
                    unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = if (selected) {
                        MaterialTheme.typography.titleMediumEmphasized
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    color = titleColor,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = summaryColor,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KeyboardHeightCard(
    selectedPreset: KeyboardHeightPreset,
    onPresetSelected: (KeyboardHeightPreset) -> Unit,
) {
    val options = listOf(
        KeyboardHeightPreset.COMPACT to R.string.settings_height_compact,
        KeyboardHeightPreset.NORMAL to R.string.settings_height_normal,
        KeyboardHeightPreset.TALL to R.string.settings_height_tall,
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_height_title),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_height_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // M3 Expressive ConnectedButtonGroupSmall: 2dp BetweenSpace, 40dp visual container inside
            // 48dp touch target, CornerFull (20dp) outer ends, 8dp -> 20dp spatial inner corner morph,
            // bounded to max 420dp width so tablet layouts never over-stretch segments.
            Row(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEachIndexed { index, (preset, labelRes) ->
                    val selected = preset == selectedPreset
                    val isFirst = index == 0
                    val isLast = index == options.lastIndex
                    val innerCorner by animateDpAsState(
                        targetValue = if (selected) 20.dp else 8.dp,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "heightGroupInnerCorner",
                    )
                    val startRadius = if (isFirst) 20.dp else innerCorner
                    val endRadius = if (isLast) 20.dp else innerCorner
                    val segmentShape = RoundedCornerShape(
                        topStart = startRadius,
                        bottomStart = startRadius,
                        topEnd = endRadius,
                        bottomEnd = endRadius,
                    )
                    val containerColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "heightGroupContainerColor",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "heightGroupContentColor",
                    )

                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .height(40.dp)
                            .clip(segmentShape)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { onPresetSelected(preset) },
                            ),
                        shape = segmentShape,
                        color = containerColor,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(
                                space = 6.dp,
                                alignment = Alignment.CenterHorizontally,
                            ),
                        ) {
                            if (selected) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_check),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = contentColor,
                                )
                            }
                            Text(
                                text = stringResource(labelRes),
                                style = if (selected) {
                                    MaterialTheme.typography.labelLargeEmphasized
                                } else {
                                    MaterialTheme.typography.labelLarge
                                },
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PersonalDictionaryCard(
    learnedWordsCount: Int,
    onClearClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_personal_dict_title),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (learnedWordsCount > 0) {
                        pluralStringResource(
                            R.plurals.settings_personal_dict_count,
                            learnedWordsCount,
                            learnedWordsCount,
                        )
                    } else {
                        stringResource(R.string.settings_personal_dict_empty)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (learnedWordsCount > 0) {
                FilledTonalButton(
                    onClick = onClearClick,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_personal_dict_clear),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingSwitchCard(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                thumbContent = if (checked) {
                    {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(SwitchDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        }
    }
}
