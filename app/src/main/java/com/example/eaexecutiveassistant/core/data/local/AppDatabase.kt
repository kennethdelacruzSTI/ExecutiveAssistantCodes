package com.example.eaexecutiveassistant.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.example.eaexecutiveassistant.core.data.local.dao.*
import com.example.eaexecutiveassistant.core.data.local.entity.*

@Database(
    entities = [
        UserEntity::class,
        CalendarEventEntity::class,
        ContactEntity::class,
        InteractionLogEntity::class,
        TaskEntity::class,
        DocumentEntity::class,
        MessageEntity::class,
        ChannelEntity::class,
        SyncQueueEntity::class,
        AuditLogEntity::class,
        VaultEntryEntity::class,
        CustomTrackerEntity::class,
        TrackerEntryEntity::class,
        SavedReportEntity::class
    ],
    version = 12,          // v12: Added subscription fields to UserEntity
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    // Module 1: User Mgt & Security
    abstract fun userDao(): UserDao
    // Module 4: Calendar
    abstract fun calendarEventDao(): CalendarEventDao
    // Module 5: Communication & CRM
    abstract fun contactDao(): ContactDao
    abstract fun interactionLogDao(): InteractionLogDao
    abstract fun channelDao(): ChannelDao
    abstract fun messageDao(): MessageDao
    // Module 6: Document & Information Control
    abstract fun documentDao(): DocumentDao
    // Module 7: Task & Project Coordination
    abstract fun taskDao(): TaskDao
    abstract fun vaultDao(): VaultDao
    // Module 3: Database (sync + audit)
    abstract fun syncQueueDao(): SyncQueueDao
    abstract fun auditLogDao(): AuditLogDao
    // CMS: File Maintenance
    abstract fun customTrackerDao(): CustomTrackerDao
    // Reports
    abstract fun savedReportDao(): SavedReportDao

    companion object {
        const val DATABASE_NAME = "ea_database"
    }
}

