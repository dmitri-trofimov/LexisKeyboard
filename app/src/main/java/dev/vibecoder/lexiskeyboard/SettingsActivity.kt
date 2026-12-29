package dev.vibecoder.lexiskeyboard

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.vibecoder.lexiskeyboard.ui.AppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class SettingsUiState(
    val isImeEnabled: Boolean = false,
    val isImeSelected: Boolean = false,
    val suggestionsEnabled: Boolean = KeyboardSettings.DEFAULT_SUGGESTIONS_ENABLED,
    val autoCorrectEnabled: Boolean = KeyboardSettings.DEFAULT_AUTOCORRECT_ENABLED,
    val restoreRussianYoEnabled: Boolean = KeyboardSettings.DEFAULT_RESTORE_RUSSIAN_YO,
    val autoCapitalizationEnabled: Boolean = KeyboardSettings.DEFAULT_AUTO_CAPITALIZATION,
    val doubleSpacePeriodEnabled: Boolean = KeyboardSettings.DEFAULT_DOUBLE_SPACE_PERIOD,
    val heightPreset: KeyboardHeightPreset = KeyboardSettings.DEFAULT_KEYBOARD_HEIGHT_PRESET,
    val hapticPreset: HapticFeedbackPreset = KeyboardSettings.DEFAULT_HAPTIC_FEEDBACK_PRESET,
    val hasVibrator: Boolean = true,
    val personalWords: List<PersonalDictionary.LearnedWord> = emptyList(),
    val templates: List<TemplateEntry> = emptyList(),
    val cloudSuggestionsEnabled: Boolean = KeyboardSettings.DEFAULT_CLOUD_SUGGESTIONS_ENABLED,
    val aiProofreadEnabled: Boolean = KeyboardSettings.DEFAULT_AI_PROOFREAD_ENABLED,
    val voiceInputEnabled: Boolean = KeyboardSettings.DEFAULT_VOICE_INPUT_ENABLED,
    val transcriptionMode: VoiceTranscriptionMode = KeyboardSettings.DEFAULT_VOICE_TRANSCRIPTION_MODE,
    val geminiApiKey: String = "",
    val hasMicPermission: Boolean = false,
)

class SettingsActivity : ComponentActivity() {

    private lateinit var personalDictionary: PersonalDictionary
    private lateinit var templateStore: TemplateStore
    private var uiState by mutableStateOf(SettingsUiState())
    private var showingPersonalDictionary by mutableStateOf(false)
    private var showingTemplates by mutableStateOf(false)
    private var launchedDirectlyToTemplates by mutableStateOf(false)

    private val personalDictionaryListener: (PersonalDictionary.ChangeSource) -> Unit = {
        runOnUiThread {
            if (!isDestroyed && ::personalDictionary.isInitialized) {
                uiState = uiState.copy(personalWords = personalDictionary.allLearnedWords())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        personalDictionary = PersonalDictionary.shared(this)
        personalDictionary.addListener(personalDictionaryListener)
        templateStore = TemplateStore.create(this)
        reloadState()
        if (savedInstanceState != null) {
            showingPersonalDictionary = savedInstanceState.getBoolean(STATE_SHOWING_PERSONAL_DICTIONARY, false)
            showingTemplates = savedInstanceState.getBoolean(STATE_SHOWING_TEMPLATES, false)
            launchedDirectlyToTemplates = savedInstanceState.getBoolean(STATE_DIRECT_TEMPLATES, false)
        } else if (intent?.getBooleanExtra(EXTRA_OPEN_TEMPLATES, false) == true) {
            showingTemplates = true
            launchedDirectlyToTemplates = true
        }
        val isLauncherRoot = intent?.action == Intent.ACTION_MAIN &&
            intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true
        refreshTaskDescription(isLauncherRoot)
        val focusApiKeyOnOpen = savedInstanceState == null &&
            intent?.getBooleanExtra(EXTRA_FOCUS_API_KEY, false) == true

        setContent {
            var rationaleBeforeRequest by rememberSaveable { mutableStateOf(false) }
            val micPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                val micOk = granted || KeyboardSettings.hasMicPermission(this)
                uiState = uiState.copy(hasMicPermission = micOk)
                if (!micOk) {
                    val rationaleAfter = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                    if (!rationaleBeforeRequest && !rationaleAfter) {
                        KeyboardSettings.openAppDetailsSettings(this)
                    }
                }
            }

            AppTheme {
                when {
                    showingPersonalDictionary -> {
                        PersonalDictionaryScreen(
                            words = uiState.personalWords,
                            onAddWord = { raw -> personalDictionary.addOrUpdateWord(raw) },
                            onEditWord = { oldWord, newRaw ->
                                personalDictionary.updateWord(oldWord.display, oldWord.langCode, newRaw)
                            },
                            onDeleteWord = { word -> personalDictionary.removeWord(word.display, word.langCode) },
                            onRestoreWord = { word -> personalDictionary.restoreWord(word) },
                            onClearAll = { personalDictionary.clearAll() },
                            onNavigateBack = { showingPersonalDictionary = false },
                        )
                    }
                    showingTemplates -> {
                        TemplatesManagerScreen(
                            templates = uiState.templates,
                            onAddTemplate = { rawText, rawTitle ->
                                if (templateStore.addTemplate(rawText, rawTitle) != null) {
                                    uiState = uiState.copy(templates = templateStore.entries)
                                }
                            },
                            onEditTemplate = { id, rawText, rawTitle ->
                                if (templateStore.updateTemplate(id, rawText, rawTitle)) {
                                    uiState = uiState.copy(templates = templateStore.entries)
                                }
                            },
                            onDeleteTemplate = { id ->
                                val removed = templateStore.removeTemplate(id)
                                if (removed != null) {
                                    uiState = uiState.copy(templates = templateStore.entries)
                                }
                                removed
                            },
                            onRestoreTemplate = { entry, index ->
                                if (templateStore.restoreTemplate(entry, index)) {
                                    uiState = uiState.copy(templates = templateStore.entries)
                                }
                            },
                            onMoveTemplate = { fromIndex, toIndex ->
                                if (templateStore.moveTemplate(fromIndex, toIndex)) {
                                    uiState = uiState.copy(templates = templateStore.entries)
                                }
                            },
                            onNavigateBack = {
                                if (launchedDirectlyToTemplates) {
                                    finish()
                                } else {
                                    showingTemplates = false
                                }
                            },
                        )
                    }
                    else -> {
                        SettingsScreen(
                            state = uiState,
                            isLauncherRoot = isLauncherRoot,
                            focusApiKeyOnOpen = focusApiKeyOnOpen,
                            onUpdate = { transform, persist ->
                                uiState = transform(uiState)
                                persist()
                            },
                            onEnableImeClick = {
                                runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                            },
                            onSelectImeClick = {
                                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                                imm.showInputMethodPicker()
                            },
                            onOpenPersonalDictionary = {
                                showingPersonalDictionary = true
                            },
                            onOpenTemplates = {
                                launchedDirectlyToTemplates = false
                                showingTemplates = true
                            },
                            onRequestMicPermission = {
                                rationaleBeforeRequest =
                                    shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onNavigateBack = { finish() },
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (::personalDictionary.isInitialized) {
            personalDictionary.removeListener(personalDictionaryListener)
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reloadState()
        if (intent.getBooleanExtra(EXTRA_OPEN_TEMPLATES, false)) {
            showingPersonalDictionary = false
            showingTemplates = true
            launchedDirectlyToTemplates = true
        } else {
            showingPersonalDictionary = false
            showingTemplates = false
            launchedDirectlyToTemplates = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SHOWING_PERSONAL_DICTIONARY, showingPersonalDictionary)
        outState.putBoolean(STATE_SHOWING_TEMPLATES, showingTemplates)
        outState.putBoolean(STATE_DIRECT_TEMPLATES, launchedDirectlyToTemplates)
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
        if (::personalDictionary.isInitialized) {
            personalDictionary.attachToContext(this)
        }
        if (::templateStore.isInitialized) {
            templateStore.reloadFromStorage()
        }
        val (enabled, selected) = readImeStatus()
        uiState = SettingsUiState(
            isImeEnabled = enabled,
            isImeSelected = selected,
            suggestionsEnabled = KeyboardSettings.isSuggestionsEnabled(this),
            autoCorrectEnabled = KeyboardSettings.isAutoCorrectEnabled(this),
            restoreRussianYoEnabled = KeyboardSettings.isRestoreRussianYoEnabled(this),
            autoCapitalizationEnabled = KeyboardSettings.isAutoCapitalizationEnabled(this),
            doubleSpacePeriodEnabled = KeyboardSettings.isDoubleSpacePeriodEnabled(this),
            heightPreset = KeyboardSettings.getKeyboardHeightPreset(this),
            hapticPreset = KeyboardSettings.getHapticFeedbackPreset(this),
            hasVibrator = HapticEngine.hasVibrator(this),
            personalWords = if (::personalDictionary.isInitialized) {
                personalDictionary.allLearnedWords()
            } else {
                emptyList()
            },
            templates = if (::templateStore.isInitialized) templateStore.entries else emptyList(),
            cloudSuggestionsEnabled = KeyboardSettings.isCloudSuggestionsEnabled(this),
            aiProofreadEnabled = KeyboardSettings.isAiProofreadEnabled(this),
            voiceInputEnabled = KeyboardSettings.isVoiceInputEnabled(this),
            transcriptionMode = KeyboardSettings.getVoiceTranscriptionMode(this),
            geminiApiKey = KeyboardSettings.getGeminiApiKey(this),
            hasMicPermission = KeyboardSettings.hasMicPermission(this),
        )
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

    private fun readImeStatus(): Pair<Boolean, Boolean> {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val selected = defaultIme?.startsWith("$packageName/") == true
        return enabled to selected
    }

    private fun refreshImeStatus() {
        val (enabled, selected) = readImeStatus()
        uiState = uiState.copy(isImeEnabled = enabled, isImeSelected = selected)
    }

    companion object {
        const val EXTRA_FOCUS_API_KEY = "focus_api_key"
        const val EXTRA_OPEN_TEMPLATES = "open_templates"
        private const val STATE_SHOWING_PERSONAL_DICTIONARY = "showing_personal_dictionary"
        private const val STATE_SHOWING_TEMPLATES = "showing_templates"
        private const val STATE_DIRECT_TEMPLATES = "direct_templates"
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsScreen(
    state: SettingsUiState,
    isLauncherRoot: Boolean,
    focusApiKeyOnOpen: Boolean,
    onUpdate: (transform: (SettingsUiState) -> SettingsUiState, persist: () -> Unit) -> Unit,
    onEnableImeClick: () -> Unit,
    onSelectImeClick: () -> Unit,
    onOpenPersonalDictionary: () -> Unit,
    onOpenTemplates: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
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

    val dismissTestPanel: () -> Unit = {
        if (testSessionActive && !closingSheet) {
            focusManager.clearFocus()
            keyboardController?.hide()
            if (!sheetRevealed || sheetSlideProgress <= 0.01f) {
                testSessionActive = false
                closingSheet = false
                sheetRevealed = false
                testText = ""
            } else {
                closingSheet = true
                sheetRevealed = false
            }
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
                focusManager.clearFocus()
                if (!sheetRevealed || sheetSlideProgress <= 0.01f) {
                    testSessionActive = false
                    closingSheet = false
                    sheetRevealed = false
                    testText = ""
                } else {
                    closingSheet = true
                    sheetRevealed = false
                }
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

    BackHandler(enabled = testSessionActive && !closingSheet) {
        dismissTestPanel()
    }

    val isKeyboardActive = state.isImeEnabled && state.isImeSelected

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
                        isImeEnabled = state.isImeEnabled,
                        onEnableImeClick = onEnableImeClick,
                        onSelectImeClick = onSelectImeClick,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }

                SectionHeader(title = stringResource(R.string.settings_section_typing))

                KeyboardHeightCard(
                    selectedPreset = state.heightPreset,
                    onPresetSelected = { preset ->
                        onUpdate({ it.copy(heightPreset = preset) }) {
                            KeyboardSettings.setKeyboardHeightPreset(context, preset)
                        }
                    },
                )

                if (state.hasVibrator) {
                    val previewHaptics = remember(context) { HapticEngine.create(context) }
                    HapticFeedbackCard(
                        selectedPreset = state.hapticPreset,
                        onPresetSelected = { preset ->
                            previewHaptics.preview(preset)
                            onUpdate({ it.copy(hapticPreset = preset) }) {
                                KeyboardSettings.setHapticFeedbackPreset(context, preset)
                            }
                        },
                    )
                }

                SettingSwitchCard(
                    title = stringResource(R.string.settings_suggestions_title),
                    summary = stringResource(R.string.settings_suggestions_summary),
                    checked = state.suggestionsEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(suggestionsEnabled = enabled) }) {
                            KeyboardSettings.setSuggestionsEnabled(context, enabled)
                        }
                    },
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_autocorrect_title),
                    summary = stringResource(R.string.settings_autocorrect_summary),
                    checked = state.autoCorrectEnabled,
                    enabled = state.suggestionsEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(autoCorrectEnabled = enabled) }) {
                            KeyboardSettings.setAutoCorrectEnabled(context, enabled)
                        }
                    },
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_restore_yo_title),
                    summary = stringResource(R.string.settings_restore_yo_summary),
                    checked = state.restoreRussianYoEnabled,
                    enabled = state.suggestionsEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(restoreRussianYoEnabled = enabled) }) {
                            KeyboardSettings.setRestoreRussianYoEnabled(context, enabled)
                        }
                    },
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_auto_cap_title),
                    summary = stringResource(R.string.settings_auto_cap_summary),
                    checked = state.autoCapitalizationEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(autoCapitalizationEnabled = enabled) }) {
                            KeyboardSettings.setAutoCapitalizationEnabled(context, enabled)
                        }
                    },
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_double_space_title),
                    summary = stringResource(R.string.settings_double_space_summary),
                    checked = state.doubleSpacePeriodEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(doubleSpacePeriodEnabled = enabled) }) {
                            KeyboardSettings.setDoubleSpacePeriodEnabled(context, enabled)
                        }
                    },
                )

                PersonalDictionaryCard(
                    learnedWordsCount = state.personalWords.size,
                    onClick = onOpenPersonalDictionary,
                )

                TemplatesCard(
                    templatesCount = state.templates.size,
                    onClick = onOpenTemplates,
                )

                Spacer(modifier = Modifier.height(4.dp))

                SectionHeader(title = stringResource(R.string.settings_section_voice))

                SettingSwitchCard(
                    title = stringResource(R.string.settings_cloud_suggestions_title),
                    summary = stringResource(R.string.settings_cloud_suggestions_summary),
                    checked = state.cloudSuggestionsEnabled,
                    enabled = state.suggestionsEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(cloudSuggestionsEnabled = enabled) }) {
                            KeyboardSettings.setCloudSuggestionsEnabled(context, enabled)
                        }
                    },
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_ai_proofread_title),
                    summary = stringResource(R.string.settings_ai_proofread_summary),
                    checked = state.aiProofreadEnabled,
                    enabled = state.suggestionsEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(aiProofreadEnabled = enabled) }) {
                            KeyboardSettings.setAiProofreadEnabled(context, enabled)
                        }
                    },
                )

                SettingSwitchCard(
                    title = stringResource(R.string.settings_voice_enable_title),
                    summary = stringResource(R.string.settings_voice_enable_summary),
                    checked = state.voiceInputEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate({ it.copy(voiceInputEnabled = enabled) }) {
                            KeyboardSettings.setVoiceInputEnabled(context, enabled)
                        }
                    },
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
                            selected = state.transcriptionMode == VoiceTranscriptionMode.SMART,
                            isFirst = true,
                            isLast = false,
                            onClick = {
                                onUpdate({ it.copy(transcriptionMode = VoiceTranscriptionMode.SMART) }) {
                                    KeyboardSettings.setVoiceTranscriptionMode(context, VoiceTranscriptionMode.SMART)
                                }
                            },
                        )
                        SegmentedRadioOptionCard(
                            title = stringResource(R.string.settings_voice_mode_verbatim),
                            summary = stringResource(R.string.settings_voice_mode_verbatim_summary),
                            selected = state.transcriptionMode == VoiceTranscriptionMode.VERBATIM,
                            isFirst = false,
                            isLast = true,
                            onClick = {
                                onUpdate({ it.copy(transcriptionMode = VoiceTranscriptionMode.VERBATIM) }) {
                                    KeyboardSettings.setVoiceTranscriptionMode(context, VoiceTranscriptionMode.VERBATIM)
                                }
                            },
                        )
                    }
                }

                // Gemini API key card (outer extraLarge 28dp - 20dp padding = 8dp inner small corner radius)
                SettingsCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val isConfigured = state.geminiApiKey.isNotBlank()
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
                            value = state.geminiApiKey,
                            onValueChange = { updated ->
                                onUpdate({ it.copy(geminiApiKey = updated) }) {
                                    KeyboardSettings.setGeminiApiKey(context, updated)
                                }
                            },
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
                SettingsCard {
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
                                    if (state.hasMicPermission) {
                                        R.drawable.ic_check_circle
                                    } else {
                                        R.drawable.ic_radio_unchecked
                                    },
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (state.hasMicPermission) {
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
                                        if (state.hasMicPermission) {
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

                        if (!state.hasMicPermission) {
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

@Composable
private fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun KeyboardHeightCard(
    selectedPreset: KeyboardHeightPreset,
    onPresetSelected: (KeyboardHeightPreset) -> Unit,
) {
    ConnectedPresetCard(
        titleRes = R.string.settings_height_title,
        summaryRes = R.string.settings_height_summary,
        options = listOf(
            KeyboardHeightPreset.COMPACT to R.string.settings_height_compact,
            KeyboardHeightPreset.NORMAL to R.string.settings_height_normal,
            KeyboardHeightPreset.TALL to R.string.settings_height_tall,
        ),
        selectedOption = selectedPreset,
        onOptionSelected = onPresetSelected,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HapticFeedbackCard(
    selectedPreset: HapticFeedbackPreset,
    onPresetSelected: (HapticFeedbackPreset) -> Unit,
) {
    ConnectedPresetCard(
        titleRes = R.string.settings_haptic_title,
        summaryRes = R.string.settings_haptic_summary,
        options = listOf(
            HapticFeedbackPreset.OFF to R.string.settings_haptic_off,
            HapticFeedbackPreset.LIGHT to R.string.settings_haptic_light,
            HapticFeedbackPreset.CRISP to R.string.settings_haptic_crisp,
        ),
        selectedOption = selectedPreset,
        onOptionSelected = onPresetSelected,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ConnectedPresetCard(
    titleRes: Int,
    summaryRes: Int,
    options: List<Pair<T, Int>>,
    selectedOption: T,
    onOptionSelected: (T) -> Unit,
) {
    SettingsCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(summaryRes),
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
                options.forEachIndexed { index, (option, labelRes) ->
                    val selected = option == selectedOption
                    val isFirst = index == 0
                    val isLast = index == options.lastIndex
                    val innerCorner by animateDpAsState(
                        targetValue = if (selected) 20.dp else 8.dp,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "presetGroupInnerCorner",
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
                        label = "presetGroupContainerColor",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "presetGroupContentColor",
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onOptionSelected(option) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                                .clip(segmentShape),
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
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PersonalDictionaryCard(
    learnedWordsCount: Int,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .clickable(role = Role.Button, onClick = onClick),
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
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PersonalDictionaryScreen(
    words: List<PersonalDictionary.LearnedWord>,
    onAddWord: (String) -> Unit,
    onEditWord: (PersonalDictionary.LearnedWord, String) -> Unit,
    onDeleteWord: (PersonalDictionary.LearnedWord) -> PersonalDictionary.LearnedWord?,
    onRestoreWord: (PersonalDictionary.LearnedWord) -> Unit,
    onClearAll: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    BackHandler(onBack = onNavigateBack)

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val lazyListState = rememberLazyListState()
    val fabExpanded by remember {
        derivedStateOf {
            lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var dialogOpen by rememberSaveable { mutableStateOf(false) }
    var editingDisplay by rememberSaveable { mutableStateOf<String?>(null) }
    var editingLangCode by rememberSaveable { mutableStateOf(-1) }
    var draftWord by rememberSaveable { mutableStateOf("") }
    var clearDialogOpen by rememberSaveable { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    val dialogFocusRequester = remember { FocusRequester() }

    val filteredWords = remember(words, searchQuery) {
        PersonalDictionary.filterWords(words, searchQuery)
    }

    val deletedMsg = stringResource(R.string.personal_dict_deleted_snackbar)
    val undoLabel = stringResource(R.string.personal_dict_undo)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(text = stringResource(R.string.settings_personal_dict_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.action_navigate_back),
                        )
                    }
                },
                actions = {
                    if (words.isNotEmpty()) {
                        TextButton(onClick = { clearDialogOpen = true }) {
                            Text(
                                text = stringResource(R.string.personal_dict_clear_all),
                                style = MaterialTheme.typography.labelLargeEmphasized,
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.imePadding(),
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editingDisplay = null
                    editingLangCode = -1
                    draftWord = ""
                    dialogOpen = true
                },
                expanded = fabExpanded,
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_add),
                        contentDescription = stringResource(R.string.personal_dict_add_fab),
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.personal_dict_add_fab),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            if (words.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    SettingsCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.personal_dict_empty_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.personal_dict_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                // M3 Expressive Contained Search bar (56dp pill, surfaceContainerHigh on surface)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .height(56.dp)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { runCatching { searchFocusRequester.requestFocus() } },
                        ),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.personal_dict_search_hint),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { updated ->
                                    searchQuery = updated.replace('\n', ' ').replace('\r', ' ')
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Search,
                                ),
                                keyboardActions = KeyboardActions(
                                    onSearch = { focusManager.clearFocus() },
                                ),
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = stringResource(R.string.personal_dict_search_clear),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (filteredWords.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.personal_dict_search_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // Virtualized M3 Expressive Segmented List (28dp outer corners, 4dp inner seams, 2dp gap)
                    LazyColumn(
                        state = lazyListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(
                            items = filteredWords,
                            key = { _, word -> "${word.langCode}:${word.display}" },
                        ) { index, word ->
                            val isFirst = index == 0
                            val isLast = index == filteredWords.lastIndex
                            val topRadius = if (isFirst) 28.dp else 4.dp
                            val bottomRadius = if (isLast) 28.dp else 4.dp
                            val itemShape = RoundedCornerShape(
                                topStart = topRadius,
                                topEnd = topRadius,
                                bottomStart = bottomRadius,
                                bottomEnd = bottomRadius,
                            )

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(itemShape),
                                shape = itemShape,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable {
                                                editingDisplay = word.display
                                                editingLangCode = word.langCode
                                                draftWord = word.display
                                                dialogOpen = true
                                            }
                                            .padding(start = 20.dp, top = 16.dp, end = 8.dp, bottom = 16.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Text(
                                            text = word.display,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    IconButton(
                                        onClick = {
                                            val removed = onDeleteWord(word)
                                            if (removed != null) {
                                                coroutineScope.launch {
                                                    snackbarHostState.currentSnackbarData?.dismiss()
                                                    val res = snackbarHostState.showSnackbar(
                                                        message = deletedMsg,
                                                        actionLabel = undoLabel,
                                                        duration = SnackbarDuration.Short,
                                                    )
                                                    if (res == SnackbarResult.ActionPerformed) {
                                                        onRestoreWord(removed)
                                                    }
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_delete),
                                            contentDescription = stringResource(R.string.action_delete_word),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (dialogOpen) {
        val currentEditDisplay = editingDisplay
        val currentEditLang = editingLangCode
        val validationError = remember(draftWord) {
            PersonalDictionary.validateWord(draftWord)
        }
        val canSave = validationError == null
        val visibleError = when (validationError) {
            PersonalDictionary.WordValidationError.HAS_WHITESPACE -> R.string.personal_dict_error_whitespace
            PersonalDictionary.WordValidationError.HAS_DIGITS -> R.string.personal_dict_error_digits
            PersonalDictionary.WordValidationError.INVALID_CHARS -> R.string.personal_dict_error_invalid_chars
            PersonalDictionary.WordValidationError.MIXED_SCRIPT -> R.string.personal_dict_error_mixed_script
            PersonalDictionary.WordValidationError.TOO_LONG -> R.string.personal_dict_error_too_long
            PersonalDictionary.WordValidationError.TOO_SHORT, null -> null
        }

        val submitDialog: () -> Unit = {
            if (canSave) {
                if (currentEditDisplay == null || currentEditLang !in 0..2) {
                    onAddWord(draftWord)
                } else {
                    val target = words.firstOrNull {
                        it.display == currentEditDisplay && it.langCode == currentEditLang
                    } ?: PersonalDictionary.LearnedWord(
                        display = currentEditDisplay,
                        normalizedKey = PersonalDictionary.normalize(currentEditDisplay, currentEditLang),
                        langCode = currentEditLang,
                        count = 2,
                    )
                    onEditWord(target, draftWord)
                }
                dialogOpen = false
            }
        }

        AlertDialog(
            onDismissRequest = { dialogOpen = false },
            title = {
                Text(
                    text = stringResource(
                        if (currentEditDisplay == null) {
                            R.string.personal_dict_dialog_new_title
                        } else {
                            R.string.personal_dict_dialog_edit_title
                        },
                    ),
                )
            },
            text = {
                OutlinedTextField(
                    value = draftWord,
                    onValueChange = { updated ->
                        draftWord = updated.replace('\n', ' ').replace('\r', ' ')
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(dialogFocusRequester),
                    label = { Text(text = stringResource(R.string.personal_dict_dialog_word_label)) },
                    placeholder = { Text(text = stringResource(R.string.personal_dict_dialog_word_hint)) },
                    isError = visibleError != null,
                    supportingText = visibleError?.let { errRes ->
                        { Text(text = stringResource(errRes)) }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { submitDialog() },
                    ),
                    shape = MaterialTheme.shapes.medium,
                )
                LaunchedEffect(currentEditDisplay) {
                    withFrameNanos { }
                    runCatching { dialogFocusRequester.requestFocus() }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = submitDialog,
                ) {
                    Text(
                        text = stringResource(R.string.personal_dict_dialog_save),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { dialogOpen = false }) {
                    Text(
                        text = stringResource(R.string.personal_dict_dialog_cancel),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        )
    }

    if (clearDialogOpen) {
        AlertDialog(
            onDismissRequest = { clearDialogOpen = false },
            title = {
                Text(text = stringResource(R.string.personal_dict_clear_confirm_title))
            },
            text = {
                Text(text = stringResource(R.string.personal_dict_clear_confirm_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearDialogOpen = false
                        searchQuery = ""
                        snackbarHostState.currentSnackbarData?.dismiss()
                        onClearAll()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.personal_dict_clear_all),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { clearDialogOpen = false }) {
                    Text(
                        text = stringResource(R.string.personal_dict_dialog_cancel),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        )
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TemplatesCard(
    templatesCount: Int,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .clickable(role = Role.Button, onClick = onClick),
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
                    text = stringResource(R.string.settings_templates_title),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (templatesCount > 0) {
                        pluralStringResource(
                            R.plurals.settings_templates_count,
                            templatesCount,
                            templatesCount,
                        )
                    } else {
                        stringResource(R.string.settings_templates_empty)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TemplatesManagerScreen(
    templates: List<TemplateEntry>,
    onAddTemplate: (String, String) -> Unit,
    onEditTemplate: (Long, String, String) -> Unit,
    onDeleteTemplate: (Long) -> Pair<TemplateEntry, Int>?,
    onRestoreTemplate: (TemplateEntry, Int) -> Unit,
    onMoveTemplate: (Int, Int) -> Unit,
    onNavigateBack: () -> Unit,
) {
    BackHandler(onBack = onNavigateBack)

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listScrollState = rememberScrollState()
    val fabExpanded by remember { derivedStateOf { listScrollState.value == 0 } }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var dialogOpen by rememberSaveable { mutableStateOf(false) }
    var dialogEditingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var draftTitle by rememberSaveable { mutableStateOf("") }
    var draftText by rememberSaveable { mutableStateOf("") }
    val dialogFocusRequester = remember { FocusRequester() }

    val canAddMore = templates.size < TemplateStore.MAX_TEMPLATES
    val deletedMsg = stringResource(R.string.templates_deleted_snackbar)
    val undoLabel = stringResource(R.string.templates_undo)
    val moveUpLabel = stringResource(R.string.action_move_template_up)
    val moveDownLabel = stringResource(R.string.action_move_template_down)

    var draggedId by remember { mutableStateOf<Long?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val itemHeightsPx = remember { mutableMapOf<Long, Int>() }
    val itemRootTopPx = remember { mutableMapOf<Long, Float>() }
    var viewportTopRootY by remember { mutableFloatStateOf(0f) }
    var viewportBottomRootY by remember { mutableFloatStateOf(0f) }

    val gapPx = with(density) { 2.dp.toPx() }
    val hysteresisPx = with(density) { 2.dp.toPx() }
    val edgeZonePx = with(density) { 56.dp.toPx() }
    val maxAutoScrollPerFramePx = with(density) { 10.dp.toPx() }

    val currentTemplates by rememberUpdatedState(templates)
    val currentOnMove by rememberUpdatedState(onMoveTemplate)

    val applyDragDelta: (Long, Float) -> Unit = { id, dy ->
        dragOffsetY += dy
        val stepRes = TemplateStore.resolveDragSteps(
            ids = currentTemplates.map { it.id },
            draggedId = id,
            dragOffsetY = dragOffsetY,
            heightsPx = itemHeightsPx,
            gapPx = gapPx,
            hysteresisPx = hysteresisPx,
        )
        dragOffsetY = stepRes.newOffsetY
        if (stepRes.moves.isNotEmpty()) {
            for ((from, to) in stepRes.moves) {
                currentOnMove(from, to)
            }
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    LaunchedEffect(draggedId) {
        val activeId = draggedId ?: return@LaunchedEffect
        while (draggedId == activeId) {
            withFrameNanos { }
            if (currentTemplates.size <= 1 || currentTemplates.none { it.id == activeId }) {
                draggedId = null
                dragOffsetY = 0f
                break
            }
            val layoutTop = itemRootTopPx[activeId] ?: continue
            val itemH = itemHeightsPx[activeId] ?: continue
            if (viewportBottomRootY <= viewportTopRootY) continue

            val visualTop = layoutTop + dragOffsetY
            val visualBottom = visualTop + itemH
            val scrollStep = when {
                visualTop < viewportTopRootY + edgeZonePx && listScrollState.canScrollBackward -> {
                    val ratio = ((viewportTopRootY + edgeZonePx - visualTop) / edgeZonePx).coerceIn(0.15f, 1f)
                    -maxAutoScrollPerFramePx * ratio
                }
                visualBottom > viewportBottomRootY - edgeZonePx && listScrollState.canScrollForward -> {
                    val ratio = ((visualBottom - (viewportBottomRootY - edgeZonePx)) / edgeZonePx).coerceIn(0.15f, 1f)
                    maxAutoScrollPerFramePx * ratio
                }
                else -> 0f
            }
            if (scrollStep != 0f) {
                val consumed = listScrollState.scrollBy(scrollStep)
                if (consumed != 0f) {
                    applyDragDelta(activeId, consumed)
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(text = stringResource(R.string.settings_templates_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.action_navigate_back),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.imePadding(),
            )
        },
        floatingActionButton = {
            if (canAddMore) {
                ExtendedFloatingActionButton(
                    onClick = {
                        dialogEditingId = null
                        draftTitle = ""
                        draftText = ""
                        dialogOpen = true
                    },
                    expanded = fabExpanded,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_add),
                            contentDescription = stringResource(R.string.templates_add_fab),
                        )
                    },
                    text = {
                        Text(
                            text = stringResource(R.string.templates_add_fab),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .onGloballyPositioned { coords ->
                    val rootY = coords.positionInRoot().y
                    viewportTopRootY = rootY
                    viewportBottomRootY = rootY + coords.size.height
                },
        ) {
            if (templates.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    SettingsCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.templates_empty_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.templates_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(listScrollState)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (templates.size > 1) {
                        Text(
                            text = stringResource(R.string.templates_reorder_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    if (!canAddMore) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.templates_limit_reached,
                                TemplateStore.MAX_TEMPLATES,
                                TemplateStore.MAX_TEMPLATES,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }

                    // M3 Expressive Segmented List with tactile finger drag-and-drop reordering
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        templates.forEachIndexed { index, entry ->
                            key(entry.id) {
                                val isDragged = draggedId == entry.id
                                val isFirst = index == 0
                                val isLast = index == templates.lastIndex

                                val seamRadius by animateDpAsState(
                                    targetValue = if (isDragged) 16.dp else 4.dp,
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    label = "templateSeamRadius",
                                )
                                val outerTopRadius by animateDpAsState(
                                    targetValue = if (isDragged) 16.dp else if (isFirst) 28.dp else 4.dp,
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    label = "templateTopRadius",
                                )
                                val outerBottomRadius by animateDpAsState(
                                    targetValue = if (isDragged) 16.dp else if (isLast) 28.dp else 4.dp,
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    label = "templateBottomRadius",
                                )
                                val itemShape = RoundedCornerShape(
                                    topStart = if (isFirst || isDragged) outerTopRadius else seamRadius,
                                    topEnd = if (isFirst || isDragged) outerTopRadius else seamRadius,
                                    bottomStart = if (isLast || isDragged) outerBottomRadius else seamRadius,
                                    bottomEnd = if (isLast || isDragged) outerBottomRadius else seamRadius,
                                )
                                val containerColor by animateColorAsState(
                                    targetValue = if (isDragged) {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    },
                                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                    label = "templateContainerColor",
                                )

                                val previewText = remember(entry.text) {
                                    entry.text.trimStart('\r', '\n').ifEmpty { entry.text }
                                }

                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .zIndex(if (isDragged) 1f else 0f)
                                        .onSizeChanged { sz -> itemHeightsPx[entry.id] = sz.height }
                                        .onGloballyPositioned { coords ->
                                            itemRootTopPx[entry.id] = coords.positionInRoot().y
                                        }
                                        .graphicsLayer {
                                            translationY = if (isDragged) dragOffsetY else 0f
                                        }
                                        .semantics {
                                            val actions = buildList {
                                                if (index > 0) {
                                                    add(
                                                        CustomAccessibilityAction(moveUpLabel) {
                                                            onMoveTemplate(index, index - 1)
                                                            true
                                                        },
                                                    )
                                                }
                                                if (index < templates.lastIndex) {
                                                    add(
                                                        CustomAccessibilityAction(moveDownLabel) {
                                                            onMoveTemplate(index, index + 1)
                                                            true
                                                        },
                                                    )
                                                }
                                            }
                                            if (actions.isNotEmpty()) {
                                                customActions = actions
                                            }
                                        },
                                    shape = itemShape,
                                    color = containerColor,
                                    shadowElevation = if (isDragged) 6.dp else 0.dp,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 6.dp, end = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        // Leading finger drag handle (instant pickup without waiting for long-press)
                                        if (templates.size > 1) {
                                            Box(
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .pointerInput(entry.id) {
                                                        try {
                                                            detectDragGestures(
                                                                onDragStart = {
                                                                    draggedId = entry.id
                                                                    dragOffsetY = 0f
                                                                    haptic.performHapticFeedback(
                                                                        HapticFeedbackType.LongPress,
                                                                    )
                                                                },
                                                                onDragEnd = {
                                                                    if (draggedId == entry.id) {
                                                                        draggedId = null
                                                                        dragOffsetY = 0f
                                                                    }
                                                                },
                                                                onDragCancel = {
                                                                    if (draggedId == entry.id) {
                                                                        draggedId = null
                                                                        dragOffsetY = 0f
                                                                    }
                                                                },
                                                                onDrag = { change, dragAmount ->
                                                                    change.consume()
                                                                    if (draggedId == entry.id) {
                                                                        applyDragDelta(entry.id, dragAmount.y)
                                                                    }
                                                                },
                                                            )
                                                        } finally {
                                                            if (draggedId == entry.id) {
                                                                draggedId = null
                                                                dragOffsetY = 0f
                                                            }
                                                        }
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_drag_handle),
                                                    contentDescription = stringResource(
                                                        R.string.action_drag_reorder_template,
                                                    ),
                                                    tint = if (isDragged) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                )
                                            }
                                        } else {
                                            Spacer(modifier = Modifier.size(14.dp))
                                        }

                                        // Primary action area: tap to edit, or long-press & drag anywhere to reorder
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable {
                                                    dialogEditingId = entry.id
                                                    draftTitle = entry.title
                                                    draftText = entry.text
                                                    dialogOpen = true
                                                }
                                                .then(
                                                    if (templates.size > 1) {
                                                        Modifier.pointerInput(entry.id) {
                                                            try {
                                                                detectDragGesturesAfterLongPress(
                                                                    onDragStart = {
                                                                        draggedId = entry.id
                                                                        dragOffsetY = 0f
                                                                        haptic.performHapticFeedback(
                                                                            HapticFeedbackType.LongPress,
                                                                        )
                                                                    },
                                                                    onDragEnd = {
                                                                        if (draggedId == entry.id) {
                                                                            draggedId = null
                                                                            dragOffsetY = 0f
                                                                        }
                                                                    },
                                                                    onDragCancel = {
                                                                        if (draggedId == entry.id) {
                                                                            draggedId = null
                                                                            dragOffsetY = 0f
                                                                        }
                                                                    },
                                                                    onDrag = { change, dragAmount ->
                                                                        change.consume()
                                                                        if (draggedId == entry.id) {
                                                                            applyDragDelta(entry.id, dragAmount.y)
                                                                        }
                                                                    },
                                                                )
                                                            } finally {
                                                                if (draggedId == entry.id) {
                                                                    draggedId = null
                                                                    dragOffsetY = 0f
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .padding(vertical = 16.dp, horizontal = 4.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (entry.title.isNotEmpty()) {
                                                Text(
                                                    text = entry.title,
                                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = previewText,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = if (entry.title.isNotEmpty()) 2 else 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }

                                        IconButton(
                                            onClick = {
                                                val removed = onDeleteTemplate(entry.id)
                                                if (removed != null) {
                                                    val (removedEntry, removedIdx) = removed
                                                    coroutineScope.launch {
                                                        snackbarHostState.currentSnackbarData?.dismiss()
                                                        val res = snackbarHostState.showSnackbar(
                                                            message = deletedMsg,
                                                            actionLabel = undoLabel,
                                                            duration = SnackbarDuration.Short,
                                                        )
                                                        if (res == SnackbarResult.ActionPerformed) {
                                                            onRestoreTemplate(removedEntry, removedIdx)
                                                        }
                                                    }
                                                }
                                            },
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete),
                                                contentDescription = stringResource(
                                                    R.string.action_delete_template,
                                                ),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(76.dp))
                }
            }
        }
    }

    if (dialogOpen) {
        val editingId = dialogEditingId
        val canSave = draftText.isNotBlank()
        AlertDialog(
            onDismissRequest = { dialogOpen = false },
            title = {
                Text(
                    text = stringResource(
                        if (editingId == null) {
                            R.string.templates_dialog_new_title
                        } else {
                            R.string.templates_dialog_edit_title
                        },
                    ),
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = draftTitle,
                        onValueChange = { updated ->
                            draftTitle = TemplateStore.capLength(
                                updated.replace('\n', ' ').replace('\r', ' '),
                                TemplateStore.MAX_TITLE_CHARS,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(text = stringResource(R.string.templates_dialog_title_label))
                        },
                        placeholder = {
                            Text(text = stringResource(R.string.templates_dialog_title_hint))
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = { runCatching { dialogFocusRequester.requestFocus() } },
                        ),
                        shape = MaterialTheme.shapes.medium,
                    )
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { updated ->
                            draftText = TemplateStore.capLength(updated)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(dialogFocusRequester),
                        label = {
                            Text(text = stringResource(R.string.templates_dialog_text_label))
                        },
                        placeholder = {
                            Text(text = stringResource(R.string.templates_dialog_hint))
                        },
                        supportingText = {
                            Text(
                                text = stringResource(
                                    R.string.templates_char_counter,
                                    draftText.length,
                                    TemplateStore.MAX_TEMPLATE_CHARS,
                                ),
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                        ),
                        shape = MaterialTheme.shapes.medium,
                        minLines = 3,
                        maxLines = 6,
                    )
                }
                LaunchedEffect(editingId) {
                    withFrameNanos { }
                    runCatching { dialogFocusRequester.requestFocus() }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        if (editingId == null) {
                            onAddTemplate(draftText, draftTitle)
                        } else {
                            onEditTemplate(editingId, draftText, draftTitle)
                        }
                        dialogOpen = false
                    },
                ) {
                    Text(
                        text = stringResource(R.string.templates_dialog_save),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { dialogOpen = false }) {
                    Text(
                        text = stringResource(R.string.templates_dialog_cancel),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        )
    }
}
