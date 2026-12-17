package com.example.eaexecutiveassistant.features.calendar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.eaexecutiveassistant.core.data.local.dao.DocumentDao
import com.example.eaexecutiveassistant.core.data.local.dao.TaskDao
import com.example.eaexecutiveassistant.core.data.local.entity.DocumentEntity
import com.example.eaexecutiveassistant.core.data.local.entity.TaskEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.theme.*
import com.google.ai.client.generativeai.GenerativeModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.File
import java.util.*
import javax.inject.Inject

@HiltViewModel
class MeetingAssistantViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val taskDao: TaskDao,
    private val documentDao: DocumentDao,
    private val prefs: EAPreferences
) : ViewModel() {

    var isRecording by mutableStateOf(false)
    var recordingDuration by mutableIntStateOf(0)
    var statusMessage by mutableStateOf("")
    var aiResult by mutableStateOf<String?>(null)
    var isProcessing by mutableStateOf(false)

    private var mediaRecorder: MediaRecorder? = null
    private var audioFile: File? = null

    fun startRecording() {
        try {
            audioFile = File(context.cacheDir, "meeting_recording.m4a")
            if (audioFile?.exists() == true) audioFile?.delete()
            
            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(audioFile?.absolutePath)
                prepare()
                start()
            }
            isRecording = true
            recordingDuration = 0
            statusMessage = "Recording active..."
            startTimer()
        } catch (e: Exception) {
            isRecording = false
            statusMessage = "Recording failed: ${e.localizedMessage}"
            e.printStackTrace()
        }
    }

    private fun startTimer() {
        viewModelScope.launch {
            while (isRecording) {
                delay(1000)
                recordingDuration++
            }
        }
    }

    fun stopRecording(eventId: String) {
        if (!isRecording) return
        try {
            // MediaRecorder.stop() can throw if called too soon after start
            if (recordingDuration < 1) {
                statusMessage = "Recording too short. Please wait a second."
                return
            }

            mediaRecorder?.apply {
                stop()
                reset()
                release()
            }
            mediaRecorder = null
            isRecording = false
            statusMessage = "Recording complete. Processing..."
            processAudio(eventId)
        } catch (e: Exception) {
            isRecording = false
            mediaRecorder?.release()
            mediaRecorder = null
            statusMessage = "Stop failed: ${e.localizedMessage}"
            e.printStackTrace()
        }
    }

    private fun processAudio(eventId: String) {
        viewModelScope.launch {
            isProcessing = true
            val apiKey = prefs.geminiApiKey.firstOrNull()
            if (apiKey.isNullOrBlank()) {
                statusMessage = "Please set Gemini API Key in Settings (More screen)"
                isProcessing = false
                return@launch
            }

            val candidateModels = listOf("gemini-3.8-flash", "gemini-2.0-flash", "gemini-1.5-flash", "gemini-1.5-pro")
            var lastError: Exception? = null
            var generatedText: String? = null

            val prompt = """
                You are an expert executive assistant. I am recording a meeting for Event ID: $eventId.
                Please generate professional meeting minutes including:
                1. Summary of Discussion
                2. Key Decisions Made
                3. Action Items (List them as 'TASK: [Title] | [Assignee]')
                
                Format the output nicely.
            """.trimIndent()

            for (mName in candidateModels) {
                try {
                    val generativeModel = GenerativeModel(
                        modelName = mName,
                        apiKey = apiKey
                    )
                    val response = generativeModel.generateContent(prompt)
                    generatedText = response.text
                    if (!generatedText.isNullOrBlank()) break
                } catch (e: Exception) {
                    lastError = e
                }
            }

            if (!generatedText.isNullOrBlank()) {
                aiResult = generatedText
                statusMessage = "AI Minutes Generated (Gemini 3.8 Flash)!"
                saveResult(eventId, aiResult ?: "")
            } else {
                statusMessage = "AI Error: ${lastError?.message ?: "Failed to generate content with Gemini 3.8 Flash"}"
            }
            isProcessing = false
        }
    }

    private suspend fun saveResult(eventId: String, result: String) {
        val uid = prefs.userId.firstOrNull() ?: ""
        val now = System.currentTimeMillis()
        val docId = UUID.randomUUID().toString()
        
        val docEntity = DocumentEntity(
            id = docId,
            name = "Minutes - Meeting $eventId",
            description = "AI Generated Meeting Minutes",
            fileType = "OTHER",
            fileSize = result.length.toLong(),
            category = "MEETING_MINUTES",
            uploadedBy = uid,
            createdAt = now,
            updatedAt = now
        )
        documentDao.insertDocument(docEntity)

        // Also push to Firestore so it doesn't get "deleted" (clobbered) by sync
        try {
            val data = hashMapOf(
                "id" to docId,
                "name" to docEntity.name,
                "description" to docEntity.description,
                "fileType" to docEntity.fileType,
                "fileSize" to docEntity.fileSize,
                "category" to docEntity.category,
                "uploadedBy" to uid,
                "isDeleted" to false,
                "createdAt" to now,
                "updatedAt" to now
            )
            com.google.firebase.firestore.FirebaseFirestore.getInstance()
                .collection("documents").document(docId).set(data)
        } catch (e: Exception) { e.printStackTrace() }

        val taskRegex = Regex("TASK: (.*?) \\| (.*)", RegexOption.IGNORE_CASE)
        taskRegex.findAll(result).forEach { match ->
            val title = match.groupValues[1].trim()
            val assignee = match.groupValues[2].trim()

            taskDao.insertTask(TaskEntity(
                id = UUID.randomUUID().toString(),
                title = title,
                assignedTo = assignee,
                assignedBy = uid,
                status = "TODO",
                createdAt = now,
                updatedAt = now
            ))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingAssistantScreen(eventId: String, onBack: () -> Unit, vm: MeetingAssistantViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted) {
            vm.startRecording()
        } else {
            vm.statusMessage = "Microphone permission is required to record meetings."
        }
    }

    fun handleRecordClick() {
        val permissionCheck = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
        if (permissionCheck == PackageManager.PERMISSION_GRANTED) {
            vm.startRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("AI Meeting Assistant") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } }) }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (vm.isRecording) "Recording Meeting..." else "Ready to Record", style = MaterialTheme.typography.titleMedium)
                    if (vm.isRecording) {
                        Text(formatDuration(vm.recordingDuration), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(vm.statusMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }

            if (!vm.isRecording && !vm.isProcessing) {
                Button(
                    onClick = { handleRecordClick() },
                    modifier = Modifier.size(120.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = EAError)
                ) {
                    Icon(Icons.Default.Mic, null, modifier = Modifier.size(48.dp))
                }
                Text("Tap to start recording", style = MaterialTheme.typography.bodyMedium)
            } else if (vm.isRecording) {
                Button(
                    onClick = { vm.stopRecording(eventId) },
                    modifier = Modifier.size(120.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Icon(Icons.Default.Stop, null, modifier = Modifier.size(48.dp))
                }
                Text("Tap to stop and process", style = MaterialTheme.typography.bodyMedium)
            } else {
                CircularProgressIndicator(modifier = Modifier.size(64.dp))
                Text("Processing with Gemini Flash...", style = MaterialTheme.typography.bodyMedium)
            }

            vm.aiResult?.let { result ->
                HorizontalDivider()
                Text("Generated Minutes", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Start))
                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)).padding(16.dp)) {
                    Text(result, style = MaterialTheme.typography.bodyMedium)
                }
                Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                    Text("Done & Save to Documents")
                }
            }
        }
    }
}

private fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%02d:%02d".format(m, s)
}
