package com.example.eaexecutiveassistant.features.minutetaker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.SavedReportDao
import com.example.eaexecutiveassistant.core.data.local.entity.SavedReportEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.sync.SyncManager
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject

// ─────────────────────────────────────────────
// VIEW MODEL
// ─────────────────────────────────────────────
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MinuteTakerViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val prefs: EAPreferences,
    private val savedReportDao: SavedReportDao,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager
) : ViewModel() {

    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val savedMinutes: StateFlow<List<SavedReportEntity>> = userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else savedReportDao.getSavedReportsForUser(uid)
    }.map { list ->
        list.filter { it.title.contains("Minutes", ignoreCase = true) || it.title.contains("Minute", ignoreCase = true) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript

    private val _summary = MutableStateFlow<String?>(null)
    val summary: StateFlow<String?> = _summary

    private val _isVerifiedByEA = MutableStateFlow(false)
    val isVerifiedByEA: StateFlow<Boolean> = _isVerifiedByEA

    private val _isSummarizing = MutableStateFlow(false)
    val isSummarizing: StateFlow<Boolean> = _isSummarizing

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _elapsedSeconds = MutableStateFlow(0L)
    val elapsedSeconds: StateFlow<Long> = _elapsedSeconds

    var saveSuccessMessage by mutableStateOf<String?>(null)
    var isSaving by mutableStateOf(false)

    private var speechRecognizer: SpeechRecognizer? = null
    private var timerJob: kotlinx.coroutines.Job? = null
    private val committedSegments = StringBuilder()
    private var isRestarting = false

    fun updateSummary(editedText: String) {
        _summary.value = editedText
        if (_isVerifiedByEA.value) {
            _isVerifiedByEA.value = false
        }
    }

    fun setVerifiedByEA(verified: Boolean) {
        _isVerifiedByEA.value = verified
    }

    fun dismissSaveSuccessMessage() {
        saveSuccessMessage = null
    }

    fun saveMeetingMinutes(customTitle: String? = null) {
        val trans = _transcript.value.trim()
        val hasAiSummary = _summary.value != null
        val summ = _summary.value?.trim() ?: ""
        if (trans.isBlank() && summ.isBlank()) return
        if (hasAiSummary && !_isVerifiedByEA.value) return

        val isVerified = hasAiSummary && _isVerifiedByEA.value

        viewModelScope.launch {
            isSaving = true
            saveSuccessMessage = null
            try {
                val uid = userId.value ?: prefs.userId.firstOrNull() ?: ""
                val now = System.currentTimeMillis()
                val verifiedAt = if (isVerified) now else null
                val reportId = UUID.randomUUID().toString()
                val sdf = SimpleDateFormat("MMM d, yyyy - h:mm a", Locale.getDefault())
                val formattedDate = sdf.format(Date(now))
                val title = if (!customTitle.isNullOrBlank()) customTitle else "AI Meeting Minutes ($formattedDate)"

                val fullContent = buildString {
                    append(if (isVerified) "=== EA-VERIFIED MEETING MINUTES ===\n" else "=== MEETING MINUTES & TRANSCRIPT ===\n")
                    append("Date: $formattedDate\n")
                    if (isVerified) {
                        append("Verification Status: EA Verified ($formattedDate)\n")
                    }
                    append("\n")
                    if (summ.isNotBlank()) {
                        append("--- AI GENERATED MEETING MINUTES ---\n")
                        append(summ)
                        append("\n\n")
                    }
                    if (trans.isNotBlank()) {
                        append("--- FULL RECORDED TRANSCRIPT ---\n")
                        append(trans)
                    }
                }

                val entity = SavedReportEntity(
                    id = reportId,
                    reportDate = now,
                    title = title,
                    content = fullContent,
                    userId = uid,
                    generatedAt = now,
                    isDeleted = false,
                    lastSynced = System.currentTimeMillis(),
                    isVerifiedByEA = isVerified,
                    verifiedTimestamp = verifiedAt
                )

                // 1. Save locally in Room DB
                savedReportDao.insertReport(entity)

                // 2. Push to Firestore Cloud
                launch {
                    try {
                        firestore.collection("reports").document(reportId).set(
                            hashMapOf(
                                "id" to reportId,
                                "reportDate" to now,
                                "title" to title,
                                "content" to fullContent,
                                "userId" to uid,
                                "generatedAt" to now,
                                "isDeleted" to false,
                                "updatedAt" to now,
                                "isVerifiedByEA" to isVerified,
                                "verifiedTimestamp" to verifiedAt
                            )
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                // 3. Trigger immediate sync
                syncManager.triggerImmediateSync()

                // 4. Clear live transcript & summary from screen ONLY if recording is stopped
                if (!_isRecording.value) {
                    clearSession()
                }

                saveSuccessMessage = if (isVerified) {
                    "Verified meeting minutes saved to archive!"
                } else {
                    "Meeting transcript saved to archive!"
                }
            } catch (e: Exception) {
                _error.value = "Failed to save minutes: ${e.message}"
            } finally {
                isSaving = false
            }
        }
    }

    fun deleteSavedMinutes(reportId: String) {
        viewModelScope.launch {
            savedReportDao.deleteReport(reportId)
            launch {
                try {
                    firestore.collection("reports").document(reportId).delete()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun buildRecognizerIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra("android.speech.extra.DICTATION_MODE", true)
        }

    private val audioManager by lazy {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
    }

    private fun muteSystemSounds() {
        try {
            audioManager?.adjustStreamVolume(android.media.AudioManager.STREAM_SYSTEM, android.media.AudioManager.ADJUST_MUTE, 0)
            audioManager?.adjustStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.ADJUST_MUTE, 0)
            audioManager?.adjustStreamVolume(android.media.AudioManager.STREAM_ALARM, android.media.AudioManager.ADJUST_MUTE, 0)
        } catch (_: Exception) {}
    }

    private fun unmuteSystemSounds() {
        try {
            audioManager?.adjustStreamVolume(android.media.AudioManager.STREAM_SYSTEM, android.media.AudioManager.ADJUST_UNMUTE, 0)
            audioManager?.adjustStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.ADJUST_UNMUTE, 0)
            audioManager?.adjustStreamVolume(android.media.AudioManager.STREAM_ALARM, android.media.AudioManager.ADJUST_UNMUTE, 0)
        } catch (_: Exception) {}
    }

    fun startRecording() {
        if (_isRecording.value) return
        _error.value = null
        saveSuccessMessage = null

        // Sync committedSegments with current on-screen transcript so existing text is never wiped when starting/resuming recording
        val currentText = _transcript.value.trim()
        if (currentText.isNotBlank()) {
            if (committedSegments.toString().trim() != currentText) {
                committedSegments.clear()
                committedSegments.append(currentText)
            }
        }

        muteSystemSounds()
        _isRecording.value = true
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
            setRecognitionListener(createListener())
            startListening(buildRecognizerIntent())
        }
        timerJob = viewModelScope.launch {
            val start = System.currentTimeMillis()
            while (true) {
                _elapsedSeconds.value = (System.currentTimeMillis() - start) / 1000
                kotlinx.coroutines.delay(1000)
            }
        }
    }

    fun stopRecording() {
        if (!_isRecording.value) return
        _isRecording.value = false
        unmuteSystemSounds()
        timerJob?.cancel()
        timerJob = null
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    private fun restartListeningSafely() {
        if (!_isRecording.value || isRestarting) return
        isRestarting = true

        // Lock in whatever text is currently displayed on screen into committedSegments so restarting recognizer NEVER resets words!
        val currentOnScreenText = _transcript.value.trim()
        if (currentOnScreenText.isNotBlank()) {
            if (committedSegments.toString().trim() != currentOnScreenText) {
                committedSegments.clear()
                committedSegments.append(currentOnScreenText)
            }
        }

        viewModelScope.launch(Dispatchers.Main) {
            try {
                try {
                    speechRecognizer?.cancel()
                    speechRecognizer?.destroy()
                } catch (_: Exception) {}
                speechRecognizer = null

                kotlinx.coroutines.delay(200L)

                if (_isRecording.value) {
                    try {
                        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                            setRecognitionListener(createListener())
                            startListening(buildRecognizerIntent())
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            } finally {
                isRestarting = false
            }
        }
    }

    fun clearSession() {
        stopRecording()
        committedSegments.clear()
        _transcript.value = ""
        _summary.value = null
        _isVerifiedByEA.value = false
        _error.value = null
        _elapsedSeconds.value = 0L
    }

    fun summarize() {
        if (_isRecording.value) return // Prevent summarizing while recording is active
        val text = _transcript.value.trim()
        if (text.isBlank()) return
        _isVerifiedByEA.value = false
        saveSuccessMessage = null
        viewModelScope.launch {
            _isSummarizing.value = true
            _error.value = null
            try {
                val apiKey = "AIzaSyAeGWtYI8-1HrVosj5NGyUO2gkSSIP8AP4"
                val result = withContext(Dispatchers.IO) {
                    callGeminiRest(apiKey, text)
                }
                _isVerifiedByEA.value = false
                _summary.value = result
            } catch (e: Exception) {
                _error.value = "Gemini error: ${e.message}"
            }
            _isSummarizing.value = false
        }
    }

    fun summarizeSavedMinute(minute: SavedReportEntity) {
        val rawContent = minute.content
        val transcript = if (rawContent.contains("--- FULL RECORDED TRANSCRIPT ---")) {
            rawContent.substringAfter("--- FULL RECORDED TRANSCRIPT ---").trim()
        } else {
            rawContent.trim()
        }
        if (transcript.isBlank()) return

        viewModelScope.launch {
            _isSummarizing.value = true
            _error.value = null
            try {
                val apiKey = "AIzaSyAeGWtYI8-1HrVosj5NGyUO2gkSSIP8AP4"
                val newSummary = withContext(Dispatchers.IO) {
                    callGeminiRest(apiKey, transcript)
                }

                val fullContent = buildString {
                    append("--- AI GENERATED MEETING MINUTES ---\n")
                    append(newSummary)
                    append("\n\n--- FULL RECORDED TRANSCRIPT ---\n")
                    append(transcript)
                }

                val now = System.currentTimeMillis()
                val updatedEntity = minute.copy(
                    content = fullContent,
                    generatedAt = now,
                    isVerifiedByEA = false,
                    verifiedTimestamp = null
                )

                // 1. Update local Room DB
                savedReportDao.insertReport(updatedEntity)

                // 2. Update Firestore Cloud
                launch {
                    try {
                        firestore.collection("reports").document(minute.id).update(
                            mapOf(
                                "content" to fullContent,
                                "updatedAt" to now,
                                "isVerifiedByEA" to false,
                                "verifiedTimestamp" to null
                            )
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                // 3. Trigger immediate sync
                syncManager.triggerImmediateSync()

                saveSuccessMessage = "Unverified AI summary updated for ${minute.title}."
            } catch (e: Exception) {
                _error.value = "Gemini error: ${e.message}"
            } finally {
                _isSummarizing.value = false
            }
        }
    }

    private fun callGeminiRest(apiKey: String, transcript: String): String {
        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        val prompt = """
            You are a professional meeting minute taker.
            Summarize the following transcript into concise, well-organized bullet points for meeting minutes.
            Group related points under clear headings. Use professional language.
            Format: Start each bullet with "•". Use bold headings like **Key Discussions**, **Decisions Made**, **Action Items**.

            TRANSCRIPT:
            $transcript
        """.trimIndent()

        val body = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", prompt) })
                    })
                })
            })
        }.toString()

        val candidateModels = listOf(
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemini-1.5-pro-latest",
            "gemini-1.5-flash",
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-4-hydrogen"
        )

        var lastException: Exception? = null

        for (model in candidateModels) {
            try {
                val request = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()

                val response = client.newCall(request).execute()
                val responseBody = response.body?.string() ?: throw Exception("Empty response from $model")

                if (!response.isSuccessful) {
                    val errorJson = runCatching { JSONObject(responseBody) }.getOrNull()
                    val msg = errorJson?.optJSONObject("error")?.optString("message") ?: "HTTP ${response.code}: $responseBody"
                    throw Exception(msg)
                }

                val json = JSONObject(responseBody)
                return json
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
            } catch (e: Exception) {
                lastException = e
            }
        }

        throw lastException ?: Exception("All Gemini model endpoints failed")
    }

    private fun createListener(): RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull() ?: return
            _transcript.value = buildFull(partial)
        }

        override fun onResults(results: Bundle?) {
            val result = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull() ?: ""
            if (result.isNotBlank()) {
                val currentBase = committedSegments.toString().trim()
                if (currentBase.isNotBlank() && !currentBase.endsWith(result, ignoreCase = true)) {
                    if (!currentBase.endsWith(" ")) committedSegments.append(" ")
                    committedSegments.append(result)
                } else if (currentBase.isBlank()) {
                    committedSegments.append(result)
                }
                _transcript.value = committedSegments.toString()
            }
            if (_isRecording.value) {
                restartListeningSafely()
            }
        }

        override fun onError(error: Int) {
            val recoverableErrors = setOf(
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT
            )
            if (_isRecording.value) {
                if (error in recoverableErrors) {
                    restartListeningSafely()
                } else {
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied"
                        SpeechRecognizer.ERROR_NETWORK -> "Network error — check connection"
                        SpeechRecognizer.ERROR_SERVER -> "Server error"
                        else -> "Recognition error ($error)"
                    }
                    _error.value = msg
                    _isRecording.value = false
                    timerJob?.cancel()
                }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun buildFull(partial: String): String {
        val base = committedSegments.toString()
        return when {
            partial.isBlank() -> base
            base.isBlank() -> partial
            else -> "$base $partial"
        }
    }

    override fun onCleared() {
        super.onCleared()
        unmuteSystemSounds()
        speechRecognizer?.destroy()
        timerJob?.cancel()
    }
}

// ─────────────────────────────────────────────
// SCREEN
// ─────────────────────────────────────────────
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MinuteTakerScreen(
    onBack: () -> Unit,
    viewModel: MinuteTakerViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val isRecording by viewModel.isRecording.collectAsState()
    val transcript by viewModel.transcript.collectAsState()
    val summary by viewModel.summary.collectAsState()
    val isVerifiedByEA by viewModel.isVerifiedByEA.collectAsState()
    val isSummarizing by viewModel.isSummarizing.collectAsState()
    val error by viewModel.error.collectAsState()
    val elapsedSeconds by viewModel.elapsedSeconds.collectAsState()
    val savedMinutes by viewModel.savedMinutes.collectAsState()

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var showPermissionDialog by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (!granted) showPermissionDialog = true
        else viewModel.startRecording()
    }

    fun onToggleRecording() {
        if (isRecording) viewModel.stopRecording()
        else if (hasPermission) viewModel.startRecording()
        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(transcript) { scrollState.animateScrollTo(scrollState.maxValue) }

    if (showPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showPermissionDialog = false },
            icon = { Icon(Icons.Default.Mic, null, tint = EAError) },
            title = { Text("Microphone Required", fontWeight = FontWeight.Bold) },
            text = { Text("The AI Minute Taker needs microphone access to record and transcribe your meetings. Please grant permission in Settings.") },
            confirmButton = { TextButton(onClick = { showPermissionDialog = false }) { Text("OK") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("AI Minute Taker", fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium, color = Color.White)
                        Text("Powered by Gemini", style = MaterialTheme.typography.labelSmall, color = EASecondary, fontWeight = FontWeight.Bold)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { viewModel.stopRecording(); onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                    }
                },
                actions = {
                    if (transcript.isNotBlank() || summary != null) {
                        IconButton(onClick = { viewModel.clearSession() }) {
                            Icon(Icons.Default.DeleteOutline, "Clear session", tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = Color.White
                )
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Background Meeting Photo
            AsyncImage(
                model = "https://images.unsplash.com/photo-1517245386807-bb43f82c33c4?q=80&w=2070&auto=format&fit=crop",
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            
            // Forest Green Cinematic Gradient Overlay
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.5f),
                                GradientStart.copy(alpha = 0.85f),
                                GradientEnd.copy(alpha = 0.95f)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                TranscriptCard(
                    transcript = transcript,
                    isRecording = isRecording,
                    elapsedSeconds = elapsedSeconds,
                    onToggleRecording = ::onToggleRecording,
                    onSummarize = { viewModel.summarize() },
                    isSummarizing = isSummarizing
                )

                AnimatedVisibility(visible = error != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    error?.let { msg ->
                        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(EAError.copy(alpha = 0.1f)), border = BorderStroke(1.dp, EAError.copy(alpha = 0.3f))) {
                            Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                                Icon(Icons.Default.Warning, null, tint = EAError, modifier = Modifier.size(20.dp))
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = EAError, modifier = Modifier.weight(1f))
                                IconButton(onClick = { viewModel.clearSession() }, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Default.Close, null, tint = EAError, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = summary != null || isSummarizing, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    SummaryCard(
                        summary = summary,
                        isLoading = isSummarizing,
                        isVerifiedByEA = isVerifiedByEA,
                        onSummaryChange = { viewModel.updateSummary(it) }
                    )
                }

                // Save Action Card (when transcript or summary available)
                AnimatedVisibility(
                    visible = transcript.isNotBlank() || summary != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    val hasAiMinutes = summary != null
                    val canSave = !viewModel.isSaving && !isRecording && !isSummarizing && (!hasAiMinutes || isVerifiedByEA)

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(2.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (hasAiMinutes) {
                                val verificationBorderColor = if (isVerifiedByEA) {
                                    EASuccess.copy(alpha = 0.45f)
                                } else {
                                    EAWarning.copy(alpha = 0.5f)
                                }
                                val verificationBgColor = if (isVerifiedByEA) {
                                    EASuccess.copy(alpha = 0.08f)
                                } else {
                                    EAWarning.copy(alpha = 0.08f)
                                }

                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable(enabled = !isSummarizing && !isRecording && !viewModel.isSaving) {
                                            viewModel.setVerifiedByEA(!isVerifiedByEA)
                                        },
                                    shape = RoundedCornerShape(14.dp),
                                    color = verificationBgColor,
                                    border = BorderStroke(1.dp, verificationBorderColor)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Checkbox(
                                            checked = isVerifiedByEA,
                                            onCheckedChange = { viewModel.setVerifiedByEA(it) },
                                            enabled = !isSummarizing && !isRecording && !viewModel.isSaving,
                                            colors = CheckboxDefaults.colors(
                                                checkedColor = EAPrimary,
                                                uncheckedColor = Color(0xFF9A5B00),
                                                checkmarkColor = Color.White
                                            )
                                        )
                                        Text(
                                            text = "I have reviewed, edited (if needed), and verified the accuracy of these AI-generated meeting minutes.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            fontWeight = FontWeight.Medium,
                                            lineHeight = 18.sp,
                                            modifier = Modifier.weight(1f).padding(vertical = 4.dp)
                                        )
                                    }
                                }
                            }

                            Button(
                                onClick = { viewModel.saveMeetingMinutes() },
                                enabled = canSave,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EASuccess,
                                    contentColor = Color.White,
                                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                ),
                                contentPadding = PaddingValues(vertical = 14.dp)
                            ) {
                                if (viewModel.isSaving) {
                                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        if (hasAiMinutes) "Saving Verified Minutes…" else "Saving Transcript…",
                                        fontWeight = FontWeight.Bold
                                    )
                                } else {
                                    Icon(
                                        if (hasAiMinutes) Icons.Default.Verified else Icons.Default.BookmarkAdd,
                                        null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        if (hasAiMinutes) "Verify & Save Minutes to Archive" else "Save Transcript to Archive",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                // Save Confirmation Banner (persists cleanly after session clears)
                AnimatedVisibility(
                    visible = viewModel.saveSuccessMessage != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    viewModel.saveSuccessMessage?.let { msg ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, EASuccess.copy(alpha = 0.4f)),
                            elevation = CardDefaults.cardElevation(2.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(EASuccess.copy(alpha = 0.12f))
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.CheckCircle, null, tint = EAPrimary, modifier = Modifier.size(20.dp))
                                Text(
                                    msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EAPrimary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { viewModel.dismissSaveSuccessMessage() },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(Icons.Default.Close, "Dismiss", tint = EAPrimary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                // Saved Minutes Archive Section
                if (savedMinutes.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, EAPrimary.copy(alpha = 0.2f)),
                        elevation = CardDefaults.cardElevation(4.dp)
                    ) {
                        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(
                                        modifier = Modifier.size(36.dp).background(EAPrimary.copy(alpha = 0.12f), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.FolderSpecial, null, tint = EAPrimary, modifier = Modifier.size(20.dp))
                                    }
                                    Text("Saved Meeting Minutes (${savedMinutes.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Black)
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            savedMinutes.forEach { minute ->
                                SavedMinuteCard(
                                    minute = minute,
                                    onSummarize = { viewModel.summarizeSavedMinute(it) },
                                    onDelete = { viewModel.deleteSavedMinutes(minute.id) }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(40.dp))
            }
        }
    }
}

// ─────────────────────────────────────────────
// LIVE TRANSCRIPT CARD
// ─────────────────────────────────────────────
@Composable
private fun TranscriptCard(
    transcript: String,
    isRecording: Boolean,
    elapsedSeconds: Long,
    onToggleRecording: () -> Unit,
    onSummarize: () -> Unit,
    isSummarizing: Boolean
) {
    val minutes = elapsedSeconds / 60
    val seconds = elapsedSeconds % 60
    val timerText = "%02d:%02d".format(minutes, seconds)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(3.dp),
        border = BorderStroke(1.dp, if (isRecording) EAError.copy(alpha = 0.4f) else EAInfo.copy(alpha = 0.15f))
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(32.dp).background(EAInfo.copy(alpha = 0.12f), RoundedCornerShape(10.dp)), Alignment.Center) {
                        Icon(Icons.Default.Notes, null, tint = EAInfo, modifier = Modifier.size(18.dp))
                    }
                    Text("Live Transcript", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Black)
                }

                // UPPER RIGHT: Record Mic Button, Live Timer, and Word Count Badge
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isRecording) {
                        Surface(shape = RoundedCornerShape(8.dp), color = EAError.copy(alpha = 0.12f)) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(modifier = Modifier.size(6.dp).background(EAError, CircleShape))
                                Text(timerText, style = MaterialTheme.typography.labelSmall, color = EAError, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else if (transcript.isNotBlank()) {
                        val wordCount = transcript.trim().split("\\s+".toRegex()).size
                        Surface(shape = RoundedCornerShape(8.dp), color = EAInfo.copy(alpha = 0.1f)) {
                            Text("$wordCount words", style = MaterialTheme.typography.labelSmall, color = EAInfo, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                    }

                    // Upper Right Circular Record Mic / Stop Button
                    Surface(
                        onClick = onToggleRecording,
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = if (isRecording) EAError else EAPrimary,
                        shadowElevation = if (isRecording) 6.dp else 2.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = if (isRecording) "Stop Recording" else "Start Recording",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Box(
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 160.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                    .padding(16.dp)
            ) {
                if (transcript.isBlank()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(24.dp))
                        Icon(Icons.Default.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f), modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (isRecording) "Listening… speak now" else "Tap microphone in upper right to record",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(Modifier.height(24.dp))
                    }
                } else {
                    Text(transcript, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, lineHeight = 22.sp)
                }
            }

            AnimatedVisibility(visible = transcript.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Button(
                    onClick = onSummarize,
                    enabled = !isSummarizing && !isRecording,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EAPrimary, contentColor = Color.White),
                    contentPadding = PaddingValues(vertical = 14.dp)
                ) {
                    if (isSummarizing) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Generating Minutes…", fontWeight = FontWeight.Bold)
                    } else if (isRecording) {
                        Icon(Icons.Default.Mic, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Stop Recording to Summarize", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Summarize with Gemini AI", fontWeight = FontWeight.ExtraBold, letterSpacing = 0.3.sp)
                    }
                }
            }
        }
    }
}

// ─────────────────────────────────────────────
// SUMMARY CARD
// ─────────────────────────────────────────────
@Composable
private fun SummaryCard(
    summary: String?,
    isLoading: Boolean,
    isVerifiedByEA: Boolean,
    onSummaryChange: (String) -> Unit
) {
    val amberAccent = Color(0xFF9A5B00)
    val amberText = Color(0xFF7A4700)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
        border = BorderStroke(
            1.dp,
            if (isVerifiedByEA) EASuccess.copy(alpha = 0.55f) else EASecondary.copy(alpha = 0.4f)
        ),
        elevation = CardDefaults.cardElevation(4.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        Modifier.size(38.dp).background(
                            Brush.radialGradient(listOf(EASecondary.copy(alpha = 0.3f), EAPrimary.copy(alpha = 0.1f))),
                            CircleShape
                        ),
                        Alignment.Center
                    ) {
                        Icon(Icons.Default.AutoAwesome, null, tint = EAPrimary, modifier = Modifier.size(20.dp))
                    }
                    Column {
                        Text(
                            "AI Meeting Minutes",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Black,
                            color = EAPrimary
                        )
                        Text(
                            "Generated by Gemini",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                        )
                    }
                }

                if (!isLoading) {
                    Spacer(Modifier.width(8.dp))
                    VerificationStatusBadge(isVerified = isVerifiedByEA)
                }
            }

            // AI Assisting Tool Disclaimer Banner
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = EAWarning.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, EAWarning.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = "AI Assisting Tool Disclaimer",
                        tint = amberAccent,
                        modifier = Modifier.padding(top = 1.dp).size(16.dp)
                    )
                    Text(
                        text = "AI is an assisting tool only and may generate inaccuracies or hallucinations. Please review and verify the minutes before saving.",
                        style = MaterialTheme.typography.labelSmall,
                        color = amberText,
                        lineHeight = 16.sp
                    )
                }
            }

            HorizontalDivider(color = EASecondary.copy(alpha = 0.25f))

            if (isLoading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(color = EAPrimary, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    Text("Analyzing transcript…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                summary?.let { text ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = EAPrimary.copy(alpha = 0.8f),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Review & edit minutes directly below before verifying",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                fontWeight = FontWeight.Medium
                            )
                        }

                        OutlinedTextField(
                            value = text,
                            onValueChange = onSummaryChange,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 180.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                                lineHeight = 24.sp
                            ),
                            placeholder = {
                                Text(
                                    text = "Edit or refine the AI-generated meeting minutes…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                )
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f),
                                focusedBorderColor = EAPrimary.copy(alpha = 0.65f),
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                cursorColor = EAPrimary
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VerificationStatusBadge(isVerified: Boolean) {
    val bgColor = if (isVerified) EASuccess.copy(alpha = 0.14f) else EAWarning.copy(alpha = 0.16f)
    val borderColor = if (isVerified) EASuccess.copy(alpha = 0.45f) else EAWarning.copy(alpha = 0.5f)
    val contentColor = if (isVerified) EAPrimary else Color(0xFF9A5B00)
    val icon = if (isVerified) Icons.Default.Verified else Icons.Default.WarningAmber
    val label = if (isVerified) "EA Verified" else "Unverified AI Draft"

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = contentColor,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

// ─────────────────────────────────────────────
// SAVED MINUTE CARD
// ─────────────────────────────────────────────
@Composable
private fun SavedMinuteCard(
    minute: SavedReportEntity,
    onSummarize: (SavedReportEntity) -> Unit,
    onDelete: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    val content = minute.content
    val summaryHeader = when {
        content.contains("--- AI GENERATED MEETING MINUTES ---") -> "--- AI GENERATED MEETING MINUTES ---"
        content.contains("--- AI SUMMARY & ACTION ITEMS ---") -> "--- AI SUMMARY & ACTION ITEMS ---"
        else -> null
    }
    val summaryText = if (summaryHeader != null) {
        content.substringAfter(summaryHeader)
            .substringBefore("--- FULL RECORDED TRANSCRIPT ---")
            .trim()
    } else null

    val transcriptText = if (content.contains("--- FULL RECORDED TRANSCRIPT ---")) {
        content.substringAfter("--- FULL RECORDED TRANSCRIPT ---", "").trim()
    } else if (summaryHeader != null) {
        ""
    } else {
        content.trim()
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(minute.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(
                        SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.getDefault()).format(Date(minute.reportDate)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                    if (minute.isVerifiedByEA || !summaryText.isNullOrBlank()) {
                        VerificationStatusBadge(isVerified = minute.isVerifiedByEA)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(minute.content))
                            copied = true
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                            "Copy",
                            tint = if (copied) EASuccess else EAPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            "Expand",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.DeleteOutline, "Delete", tint = EAError, modifier = Modifier.size(18.dp))
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (minute.isVerifiedByEA && minute.verifiedTimestamp != null) {
                        val verifiedTimeText = SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.getDefault())
                            .format(Date(minute.verifiedTimestamp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(EASuccess.copy(alpha = 0.1f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Verified, null, tint = EAPrimary, modifier = Modifier.size(14.dp))
                            Text(
                                "Verified by EA on $verifiedTimeText",
                                style = MaterialTheme.typography.labelSmall,
                                color = EAPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // 1. AI Meeting Minutes Summary directly under Saved title
                    if (!summaryText.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = EASecondary.copy(alpha = 0.1f),
                            border = BorderStroke(0.5.dp, EASecondary.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Default.AutoAwesome, null, tint = EAPrimary, modifier = Modifier.size(16.dp))
                                    Text("AI Meeting Summary", style = MaterialTheme.typography.labelMedium, color = EAPrimary, fontWeight = FontWeight.Bold)
                                }
                                HorizontalDivider(color = EASecondary.copy(alpha = 0.2f))
                                Text(summaryText, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }

                    // 2. Transcript Section
                    if (transcriptText.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Recorded Transcript", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                                Text(transcriptText, style = MaterialTheme.typography.bodySmall, lineHeight = 20.sp)
                            }
                        }
                    }

                    // 3. Summarize / Re-Summarize Button
                    OutlinedButton(
                        onClick = { onSummarize(minute) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = EAPrimary)
                    ) {
                        Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (summaryText.isNullOrBlank()) "Summarize with Gemini AI" else "Re-Summarize with Gemini AI", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
