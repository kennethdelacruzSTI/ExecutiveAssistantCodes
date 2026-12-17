package com.example.eaexecutiveassistant.features.contacts

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.eaexecutiveassistant.core.data.local.dao.ContactDao
import com.example.eaexecutiveassistant.core.data.local.dao.InteractionLogDao
import com.example.eaexecutiveassistant.core.data.local.entity.ContactEntity
import com.example.eaexecutiveassistant.core.data.local.entity.InteractionLogEntity
import com.example.eaexecutiveassistant.core.data.preferences.EAPreferences
import com.example.eaexecutiveassistant.core.domain.model.*
import com.example.eaexecutiveassistant.core.sync.SyncManager
import com.example.eaexecutiveassistant.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

@HiltViewModel
class ContactsViewModel @Inject constructor(
    private val contactDao: ContactDao,
    private val logDao: InteractionLogDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager
) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    val userId = prefs.userId.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val fieldLabelsJson = prefs.fieldLabels.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")

    fun refresh() {
        syncManager.triggerImmediateSync()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contacts: StateFlow<List<Contact>> = combine(_query, userId) { q, uid -> q to uid }
        .flatMapLatest { (q, uid) ->
            if (uid.isNullOrBlank()) flowOf(emptyList())
            else if (q.isBlank()) contactDao.getAllContacts(uid)
            else contactDao.searchContacts(uid, "%$q%")
        }.map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val networkReminders = userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else contactDao.getContactsDueForFollowUp(uid)
    }.map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var firestoreListener: ListenerRegistration? = null

    init {
        viewModelScope.launch {
            userId.collect { uid ->
                if (!uid.isNullOrBlank()) startFirestoreListener(uid)
            }
        }
    }

    private fun startFirestoreListener(uid: String) {
        firestoreListener?.remove()
        firestoreListener = firestore.collection("contacts")
            .whereEqualTo("createdBy", uid) // STRICTUREST PRIVACY: Only sync MY contacts
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                viewModelScope.launch {
                    snapshot.documentChanges.forEach { change ->
                        val doc = change.document
                        if (change.type == com.google.firebase.firestore.DocumentChange.Type.REMOVED || doc.getBoolean("isDeleted") == true) {
                            contactDao.deleteContact(doc.id)
                            return@forEach
                        }

                        try {
                            val entity = ContactEntity(
                                id = doc.getString("id") ?: doc.id,
                                firstName = doc.getString("firstName") ?: return@forEach,
                                lastName = doc.getString("lastName") ?: "",
                                company = doc.getString("company"),
                                role = doc.getString("role"),
                                email = doc.getString("email"),
                                phone = doc.getString("phone"),
                                notes = doc.getString("notes"),
                                category = doc.getString("category") ?: "CONTACT",
                                reminderDays = (doc.getLong("reminderDays") ?: 30).toInt(),
                                createdBy = doc.getString("createdBy") ?: "",
                                isDeleted = false,
                                lastSynced = System.currentTimeMillis()
                            )
                            contactDao.insertContact(entity)
                        } catch (e: Exception) { null }
                    }
                }
            }
    }

    override fun onCleared() { super.onCleared(); firestoreListener?.remove() }

    fun setQuery(q: String) { _query.value = q }
    fun deleteContact(id: String) {
        viewModelScope.launch {
            contactDao.deleteContact(id)
            try {
                firestore.collection("contacts").document(id).delete()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

@HiltViewModel
class AddContactViewModel @Inject constructor(
    private val dao: ContactDao,
    private val prefs: EAPreferences,
    private val firestore: FirebaseFirestore,
    private val syncManager: SyncManager
) : ViewModel() {
    var contactId by mutableStateOf<String?>(null)
    var firstName by mutableStateOf("")
    var lastName by mutableStateOf("")
    var company by mutableStateOf("")
    var role by mutableStateOf("")
    var email by mutableStateOf("")
    var phone by mutableStateOf("")
    var notes by mutableStateOf("")
    var category by mutableStateOf(ContactCategory.CONTACT)
    var reminderDays by mutableStateOf(30)
    var isSaving by mutableStateOf(false)

    fun loadContact(id: String?) {
        if (id == null) {
            contactId = null
            firstName = ""
            lastName = ""
            company = ""
            role = ""
            email = ""
            phone = ""
            notes = ""
            category = ContactCategory.CONTACT
            reminderDays = 30
            isSaving = false
            return
        }
        if (id == contactId) return
        viewModelScope.launch {
            dao.getContactById(id)?.let { entity ->
                contactId = entity.id
                firstName = entity.firstName
                lastName = entity.lastName
                company = entity.company ?: ""
                role = entity.role ?: ""
                email = entity.email ?: ""
                phone = entity.phone ?: ""
                notes = entity.notes ?: ""
                category = ContactCategory.valueOf(entity.category)
                reminderDays = entity.reminderDays
            }
        }
    }

    fun save(onDone: () -> Unit) {
        val trimmedFirstName = firstName.trim()
        val trimmedLastName = lastName.trim()
        val trimmedEmail = email.trim()
        
        if (trimmedFirstName.isBlank()) return
        
        viewModelScope.launch {
            isSaving = true
            val uid = prefs.userId.firstOrNull() ?: ""
            val currentId = contactId ?: UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            
            val existing = if (contactId != null) dao.getContactById(contactId!!) else null
            val createdAt = existing?.createdAt ?: now

            val entity = ContactEntity(
                id = currentId, firstName = trimmedFirstName, lastName = trimmedLastName,
                company = company.ifBlank { null }, role = role.ifBlank { null },
                email = trimmedEmail.ifBlank { null }, phone = phone.ifBlank { null },
                notes = notes.ifBlank { null }, category = category.name,
                reminderDays = reminderDays, createdBy = existing?.createdBy ?: uid,
                createdAt = createdAt, updatedAt = now
            )
            dao.insertContact(entity)

            // Sync with Firestore
            firestore.collection("contacts").document(currentId).set(hashMapOf(
                "id" to currentId, "firstName" to trimmedFirstName, "lastName" to trimmedLastName,
                "company" to company.ifBlank { null }, "role" to role.ifBlank { null },
                "email" to trimmedEmail.ifBlank { null }, "phone" to phone.ifBlank { null },
                "notes" to notes.ifBlank { null }, "category" to category.name,
                "reminderDays" to reminderDays, "createdBy" to (existing?.createdBy ?: uid),
                "isDeleted" to false, "createdAt" to createdAt, "updatedAt" to now
            )).addOnSuccessListener {
                syncManager.triggerImmediateSync()
            }
            isSaving = false
            onDone()
        }
    }
}

@HiltViewModel
class ContactDetailViewModel @Inject constructor(
    private val contactDao: ContactDao,
    private val logDao: InteractionLogDao,
    private val prefs: EAPreferences
) : ViewModel() {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getContact(id: String) = prefs.userId.flatMapLatest { uid ->
        if (uid.isNullOrBlank()) flowOf(emptyList())
        else contactDao.getAllContacts(uid)
    }.map { list -> list.find { it.id == id }?.toDomain() }

    fun logInteraction(contactId: String, type: InteractionType, notes: String, followUp: String?, followUpDate: Long?) {
        viewModelScope.launch {
            val uid = prefs.userId.firstOrNull() ?: ""
            logDao.insertLog(InteractionLogEntity(
                id = UUID.randomUUID().toString(), contactId = contactId,
                date = System.currentTimeMillis(), type = type.name, notes = notes.ifBlank { null },
                followUpAction = followUp?.ifBlank { null }, followUpDate = followUpDate, createdBy = uid
            ))
            // Update last contact date
            val contact = contactDao.getContactById(contactId)
            contact?.let { contactDao.updateContact(it.copy(lastContactDate = System.currentTimeMillis())) }
        }
    }

    fun getLogsForContact(id: String) = logDao.getLogsForContact(id).map { it.map { l -> l.toDomain() } }
}

// ─── CONTACTS LIST ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    role: UserRole, 
    onContactClick: (String) -> Unit, 
    onAddContact: () -> Unit, 
    onBack: () -> Unit, 
    paddingValues: PaddingValues = PaddingValues(0.dp),
    vm: ContactsViewModel = hiltViewModel()
) {
    val contacts by vm.contacts.collectAsState()
    val query by vm.query.collectAsState()
    val reminders by vm.networkReminders.collectAsState()
    val labelsJson by vm.fieldLabelsJson.collectAsState()
    val fieldOverrides = remember(labelsJson) { com.example.eaexecutiveassistant.features.maintenance.parseFieldLabels(labelsJson) }
    val contactCategoryLabel = fieldOverrides["contact_category"] ?: "Contact Category"

    Scaffold(
        topBar = { 
            TopAppBar(
                title = { Text("CRM & Contacts", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = Color.White) }, 
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null, tint = Color.White) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            ) 
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAddContact, icon = { Icon(Icons.Default.PersonAdd, null) }, text = { Text("Add Contact") })
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize()) {
            // Header with Background
            Box(modifier = Modifier.fillMaxWidth().height(160.dp)) {
                AsyncImage(
                    model = "https://images.unsplash.com/photo-1521737711867-e3b97375f902?q=80&w=1974&auto=format&fit=crop",
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.3f), MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)))
                ))
                Text(
                    "Network & CRM",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.align(Alignment.BottomStart).padding(24.dp)
                )
            }
            
            // Search
            OutlinedTextField(value = query, onValueChange = { vm.setQuery(it) }, placeholder = { Text("Search contacts...") }, leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), shape = RoundedCornerShape(16.dp), singleLine = true,
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Default.Clear, null) } })

            LazyColumn(
                modifier = Modifier.imePadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = paddingValues.calculateBottomPadding() + 48.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Network reminders banner
                if (reminders.isNotEmpty() && query.isBlank()) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = EAWarning.copy(alpha = 0.1f)), shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, EAWarning.copy(alpha = 0.3f))) {
                            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Default.Notifications, null, tint = EAWarning)
                                Column { Text("${reminders.size} contacts need follow-up", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold); Text("Tap contacts below to log interactions", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }

                if (contacts.isEmpty()) {
                    item { Box(modifier = Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) { Text("No contacts found", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                } else {
                    items(contacts, key = { it.id }) { contact ->
                        ContactItem(contact, reminders.any { it.id == contact.id }, contactCategoryLabel = contactCategoryLabel) { onContactClick(it) }
                    }
                }
            }
        }
    }
}

@Composable
fun ContactItem(contact: Contact, needsFollowUp: Boolean, contactCategoryLabel: String = "Category", onClick: (String) -> Unit) {
    Card(onClick = { onClick(contact.id) }, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), elevation = CardDefaults.cardElevation(2.dp),
        border = if (needsFollowUp) BorderStroke(1.dp, EAWarning.copy(alpha = 0.5f)) else null) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(modifier = Modifier.size(48.dp).background(EAPrimary.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
                Text(contact.firstName.takeIf { it.isNotBlank() }?.first()?.uppercase() ?: "?", style = MaterialTheme.typography.titleMedium, color = EAPrimary, fontWeight = FontWeight.Bold)
            }
            Column(modifier = Modifier.weight(1f)) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = EASecondary.copy(alpha = 0.12f),
                    modifier = Modifier.padding(bottom = 4.dp)
                ) {
                    Text(
                        "$contactCategoryLabel: ${contact.category.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EASecondary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(contact.fullName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    if (needsFollowUp) Icon(Icons.Default.NotificationsActive, null, tint = EAWarning, modifier = Modifier.size(14.dp))
                }
                contact.company?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                contact.email?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ─── CONTACT+ DETAIL ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactDetailScreen(contactId: String, onBack: () -> Unit, onViewLogs: (String) -> Unit, onEdit: (String) -> Unit, role: UserRole, vm: ContactDetailViewModel = hiltViewModel()) {
    val contactFlow = remember(contactId) { vm.getContact(contactId) }
    val contact by contactFlow.collectAsState(initial = null)
    val contactsVm: ContactsViewModel = hiltViewModel()

    var showLogDialog by remember { mutableStateOf(false) }
    var logNotes by remember { mutableStateOf("") }
    var logType by remember { mutableStateOf(InteractionType.MEETING) }

    if (showLogDialog) {
        AlertDialog(onDismissRequest = { showLogDialog = false },
            title = { Text("Log Interaction") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = logNotes, onValueChange = { logNotes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        InteractionType.entries.forEach { t ->
                            FilterChip(selected = logType == t, onClick = { logType = t }, label = { Text(t.name) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.logInteraction(contactId, logType, logNotes, null, null)
                    showLogDialog = false; logNotes = ""
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showLogDialog = false }) { Text("Cancel") } }
        )
    }

    var showDeleteConfirm by remember { mutableStateOf(false) }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Contact") },
            text = { Text("Are you sure you want to remove this contact? This will also remove associated interaction logs.") },
            confirmButton = {
                Button(onClick = { contactsVm.deleteContact(contactId); onBack() }, colors = ButtonDefaults.buttonColors(containerColor = EAError)) {
                    Text("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } }
        )
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Contact") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } },
            actions = {
                // Anyone can log interactions with contacts they can see
                IconButton(onClick = { showLogDialog = true }) { Icon(Icons.Default.NoteAdd, "Log Interaction") }
                
                // Anyone can edit/delete contacts they can see (privacy ensures ownership)
                IconButton(onClick = { onEdit(contactId) }) { Icon(Icons.Default.Edit, "Edit Contact") }
                IconButton(onClick = { showDeleteConfirm = true }) { Icon(Icons.Default.Delete, "Delete Contact", tint = MaterialTheme.colorScheme.error) }

                IconButton(onClick = { onViewLogs(contactId) }) { Icon(Icons.Default.History, "View Logs") }
            })
    }) { padding ->
        if (contact == null) { Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return@Scaffold }
        val c = contact!!
        SelectionContainer {
            LazyColumn(modifier = Modifier.padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(modifier = Modifier.padding(24.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(modifier = Modifier.size(80.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                                Text(c.firstName.takeIf { it.isNotBlank() }?.first()?.uppercase() ?: "?", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                            Text(c.fullName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            c.company?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                            if (c.needsFollowUp) {
                                Chip(EAWarning, "Follow-up needed • ${c.daysSinceContact} days")
                            }
                        }
                    }
                }
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            c.email?.let { InfoRow(Icons.Default.Email, "Email", it) }
                            c.phone?.let { InfoRow(Icons.Default.Phone, "Phone", it) }
                            c.role?.let { InfoRow(Icons.Default.Work, "Role", it) }
                            c.notes?.let { InfoRow(Icons.Default.Notes, "Notes", it) }
                            if (c.tags.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                    c.tags.forEach { tag -> Box(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) { Text("#$tag", style = MaterialTheme.typography.labelSmall) } }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String) {
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Column(modifier = Modifier.weight(1f)) { 
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium) 
        }
        IconButton(
            onClick = {
                clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(value))
                copied = true
            },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                contentDescription = "Copy $label",
                tint = if (copied) EASuccess else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
fun Chip(color: Color, text: String) {
    Box(modifier = Modifier.background(color.copy(alpha = 0.15f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

// ─── INTERACTION LOGS ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InteractionLogsScreen(contactId: String, onBack: () -> Unit, vm: ContactDetailViewModel = hiltViewModel()) {
    val logs by vm.getLogsForContact(contactId).collectAsState(initial = emptyList())
    Scaffold(topBar = { TopAppBar(title = { Text("Interaction Logs") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) } }) }) { padding ->
        LazyColumn(modifier = Modifier.padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (logs.isEmpty()) {
                item { Text("No interactions logged yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 32.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            } else {
                items(logs) { log ->
                    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), elevation = CardDefaults.cardElevation(2.dp)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(log.type.name, style = MaterialTheme.typography.labelSmall, color = EASecondary)
                                Text(SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(log.date)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            log.notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                            log.followUpAction?.let {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.NextPlan, null, modifier = Modifier.size(14.dp), tint = EAWarning)
                                    Text("Follow-up: $it", style = MaterialTheme.typography.bodySmall, color = EAWarning)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ─── ADD CONTACT ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddContactScreen(contactId: String? = null, onBack: () -> Unit, vm: AddContactViewModel = hiltViewModel()) {
    var showCategoryMenu by remember { mutableStateOf(false) }

    LaunchedEffect(contactId) {
        vm.loadContact(contactId)
    }

    Scaffold(topBar = { TopAppBar(title = { Text(if (contactId == null) "New Contact" else "Edit Contact") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, null) } },
        actions = { TextButton(onClick = { vm.save(onBack) }, enabled = vm.firstName.isNotBlank() && !vm.isSaving) { Text(if (contactId == null) "Save" else "Update") } }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = vm.firstName, onValueChange = { vm.firstName = it }, label = { Text("First Name *") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp))
                OutlinedTextField(value = vm.lastName, onValueChange = { vm.lastName = it }, label = { Text("Last Name") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp))
            }
            OutlinedTextField(value = vm.company, onValueChange = { vm.company = it }, label = { Text("Company") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.role, onValueChange = { vm.role = it }, label = { Text("Role / Title") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.email, onValueChange = { vm.email = it }, label = { Text("Email") }, leadingIcon = { Icon(Icons.Default.Email, null) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            OutlinedTextField(value = vm.phone, onValueChange = { vm.phone = it }, label = { Text("Phone") }, leadingIcon = { Icon(Icons.Default.Phone, null) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
            ExposedDropdownMenuBox(expanded = showCategoryMenu, onExpandedChange = { showCategoryMenu = it }) {
                OutlinedTextField(value = vm.category.name, onValueChange = {}, readOnly = true, label = { Text("Category") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(showCategoryMenu) }, modifier = Modifier.fillMaxWidth().menuAnchor(), shape = RoundedCornerShape(12.dp))
                ExposedDropdownMenu(expanded = showCategoryMenu, onDismissRequest = { showCategoryMenu = false }) {
                    ContactCategory.entries.forEach { cat -> DropdownMenuItem(text = { Text(cat.name) }, onClick = { vm.category = cat; showCategoryMenu = false }) }
                }
            }
            OutlinedTextField(value = vm.notes, onValueChange = { vm.notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth(), minLines = 2, shape = RoundedCornerShape(12.dp))
            if (vm.isSaving) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}
