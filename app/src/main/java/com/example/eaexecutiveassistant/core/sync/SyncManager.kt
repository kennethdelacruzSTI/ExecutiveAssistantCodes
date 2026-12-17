package com.example.eaexecutiveassistant.core.sync

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SyncManager — single entry point for triggering sync operations.
 * Call [schedulePeriodicSync] once at startup.
 * Call [triggerImmediateSync] after any local data write.
 */
@Singleton
class SyncManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val workManager = WorkManager.getInstance(context)

    /** Register a periodic 15-minute background sync. */
    fun schedulePeriodicSync() {
        workManager.enqueueUniquePeriodicWork(
            SyncWorker.WORK_NAME_PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            SyncWorker.periodicRequest()
        )
    }

    /** Trigger an immediate one-time sync (e.g. after saving a task). */
    fun triggerImmediateSync() {
        workManager.enqueueUniqueWork(
            SyncWorker.WORK_NAME_IMMEDIATE,
            ExistingWorkPolicy.REPLACE,
            SyncWorker.oneTimeRequest()
        )
    }

    /** Cancel all background sync work. */
    fun cancelAll() {
        workManager.cancelUniqueWork(SyncWorker.WORK_NAME_PERIODIC)
        workManager.cancelUniqueWork(SyncWorker.WORK_NAME_IMMEDIATE)
    }
}
