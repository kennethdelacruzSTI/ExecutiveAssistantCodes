package com.example.eaexecutiveassistant.core.di

import android.content.Context
import androidx.room.Room
import com.example.eaexecutiveassistant.core.data.local.AppDatabase
import com.example.eaexecutiveassistant.core.data.local.dao.*
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            AppDatabase.DATABASE_NAME
        )
            .fallbackToDestructiveMigration()   // handles v1→v2 schema change
            .build()
    }

    // Module 1: User Mgt & Security
    @Provides fun provideUserDao(db: AppDatabase): UserDao = db.userDao()
    // Module 4: Calendar
    @Provides fun provideCalendarEventDao(db: AppDatabase): CalendarEventDao = db.calendarEventDao()
    // Module 5: Communication & CRM
    @Provides fun provideContactDao(db: AppDatabase): ContactDao = db.contactDao()
    @Provides fun provideInteractionLogDao(db: AppDatabase): InteractionLogDao = db.interactionLogDao()
    @Provides fun provideChannelDao(db: AppDatabase): ChannelDao = db.channelDao()
    @Provides fun provideMessageDao(db: AppDatabase): MessageDao = db.messageDao()
    // Module 6: Document & Information Control
    @Provides fun provideDocumentDao(db: AppDatabase): DocumentDao = db.documentDao()
    // Module 7: Task & Project Coordination
    @Provides fun provideTaskDao(db: AppDatabase): TaskDao = db.taskDao()
    @Provides fun provideVaultDao(db: AppDatabase): VaultDao = db.vaultDao()
    // Module 3: Database (sync + audit)
    @Provides fun provideSyncQueueDao(db: AppDatabase): SyncQueueDao = db.syncQueueDao()
    @Provides fun provideAuditLogDao(db: AppDatabase): AuditLogDao = db.auditLogDao()
    // CMS: File Maintenance
    @Provides fun provideCustomTrackerDao(db: AppDatabase): CustomTrackerDao = db.customTrackerDao()
    // Reports
    @Provides fun provideSavedReportDao(db: AppDatabase): SavedReportDao = db.savedReportDao()
}
