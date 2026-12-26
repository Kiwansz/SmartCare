package com.example.smartcare.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.smartcare.data.AppointmentRepository
import com.example.smartcare.data.AuthRepository
import java.util.concurrent.TimeUnit

/**
 * Keeps the phone's appointment reminders (the day before, one hour before) in step with the
 * clinic's bookings while the app is closed.
 *
 * [ApptReminders] sets the alarms when a patient screen loads the appointments. On its own that
 * misses a booking made or changed by staff, a patient who has not opened the app since, and a
 * phone restart (Android drops every alarm when the phone turns off). So a background job loads
 * the patient's appointments about every 30 minutes, and once when the phone is back on, and
 * sets the alarms again. Only Log out (or a staff account signing in) removes them.
 */
object ReminderSync {

    private const val PERIODIC = "appointment_reminder_sync"
    private const val ONCE = "appointment_reminder_sync_once"
    private const val EVERY_MINUTES = 30L

    // No "network connected" constraint: Android only counts a network once it has reached
    // Google's check server, which emulators and many campus Wi-Fi networks never do, so the
    // job would never run there. Without internet the job fails fast and WorkManager retries it.

    /** A patient is signed in: keep the reminders fresh in the background. Safe to call often. */
    fun start(context: Context) {
        val request = PeriodicWorkRequestBuilder<ReminderSyncWorker>(EVERY_MINUTES, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** One refresh now (used after a restart). */
    fun runOnce(context: Context) {
        val request = OneTimeWorkRequestBuilder<ReminderSyncWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE, ExistingWorkPolicy.REPLACE, request)
    }

    /** Logout, or nobody signed in: stop the background refresh. */
    fun stop(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(PERIODIC)
            cancelUniqueWork(ONCE)
        }
    }
}

/** Loads the signed-in patient's appointments and sets their phone reminders again. */
class ReminderSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val account = AuthRepository.loadCurrentAccount().getOrElse { return Result.retry() }
        if (account == null) {
            // Signed out without pressing Log out (for example "Remember me" was off and the app
            // was opened again). Keep the reminders already set, from the list saved on the
            // phone; they can't be refreshed until the patient signs in again.
            ApptReminders.restore(applicationContext)
            ReminderSync.stop(applicationContext)
            return Result.success()
        }
        if (account.role != "PATIENT") {
            // A staff account: this phone should hold no patient reminders.
            ApptReminders.clear(applicationContext)
            ReminderSync.stop(applicationContext)
            return Result.success()
        }
        val appointments = AppointmentRepository.getMyAppointments().getOrElse { return Result.retry() }
        ApptReminders.sync(applicationContext, appointments)
        return Result.success()
    }
}

/**
 * Android removes every alarm when the phone restarts. On boot the saved reminders are set again
 * straight away (no internet needed), then refreshed from the clinic. The same happens after an
 * app update, so reminders set by the old version follow the new version's rules.
 */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        ApptReminders.restore(context)
        ReminderSync.runOnce(context)
    }
}
