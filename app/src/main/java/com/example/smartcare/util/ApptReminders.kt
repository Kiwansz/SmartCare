package com.example.smartcare.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.smartcare.MyAppointmentsActivity
import com.example.smartcare.R
import com.example.smartcare.data.PatientAppointment
import com.example.smartcare.ui.ApptKit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Appointment reminders on the patient's own phone: one the day before and one an hour
 * before each active appointment.
 *
 * They are local alarms, so no server is needed. [sync] is called whenever the app loads the
 * patient's appointments, and replaces everything it scheduled before, so booking,
 * cancelling and rescheduling are picked up the next time the app is opened. While the app is
 * closed, [ReminderSync] calls it from the background. The list of reminders is also saved on
 * the phone, so [restore] can set them again after a restart without internet or a login. The
 * alarms are exact, so they go off on time even while the phone sleeps (see [setAlarm]).
 */
object ApptReminders {

    const val CHANNEL_ID = "appointment_reminders"
    private const val PREFS = "appt_reminders"
    private const val KEY_SCHEDULED = "scheduled_codes"
    private const val KEY_SAVED = "saved_reminders"
    private const val KEY_ASKED = "asked_permission"

    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val HOUR_MS = 60 * 60 * 1000L

    // Extras for the receiver
    internal const val EXTRA_KIND = "kind"
    internal const val EXTRA_DOCTOR = "doctor"
    internal const val EXTRA_TIME = "time"
    internal const val EXTRA_CODE = "code"
    internal const val EXTRA_ID = "id"

    /** One reminder notification: when it goes off and what it says. */
    internal data class Reminder(
        val at: Long,
        val appointmentId: Int,
        val kind: Int,
        val doctor: String,
        val time: String,
        val checkinCode: String
    ) {
        val requestCode get() = appointmentId * 2 + kind
    }

    /** The reminders still to come for [appointments]: the day before and an hour before each active one. */
    internal fun reminders(appointments: List<PatientAppointment>, now: Long): List<Reminder> =
        appointments
            .filter { it.bookingStatus in ApptKit.ACTIVE_BOOKING }
            .flatMap { a ->
                val start = DateText.millis(a.slotStart) ?: return@flatMap emptyList()
                listOf(KIND_DAY to DAY_MS, KIND_HOUR to HOUR_MS).map { (kind, before) ->
                    Reminder(start - before, a.appointmentId, kind, a.doctorName, DateText.time(a.slotStart), a.checkinCode)
                }
            }
            .filter { it.at > now }

    /** Replaces every reminder with the ones for [appointments] (only active, future ones count). */
    fun sync(context: Context, appointments: List<PatientAppointment>) =
        schedule(context, reminders(appointments, System.currentTimeMillis()))

    /** Sets the saved reminders again (after a restart, or when the app was force-stopped). */
    fun restore(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = decode(prefs.getString(KEY_SAVED, null))
        schedule(context, saved.filter { it.at > System.currentTimeMillis() })
    }

    /** Removes every reminder (used on logout so the next person on this phone gets none). */
    fun clear(context: Context) = schedule(context, emptyList())

    @Synchronized // a screen and the background job can both get here
    private fun schedule(context: Context, reminders: List<Reminder>) {
        val app = context.applicationContext
        val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        prefs.getStringSet(KEY_SCHEDULED, emptySet()).orEmpty().forEach { code ->
            code.toIntOrNull()?.let { alarms.cancel(pendingIntent(app, it, null)) }
        }

        reminders.forEach { r ->
            val extras = Intent().apply {
                putExtra(EXTRA_KIND, r.kind)
                putExtra(EXTRA_ID, r.appointmentId)
                putExtra(EXTRA_DOCTOR, r.doctor)
                putExtra(EXTRA_TIME, r.time)
                putExtra(EXTRA_CODE, r.checkinCode)
            }
            setAlarm(alarms, r.at, pendingIntent(app, r.requestCode, extras))
        }
        prefs.edit()
            .putStringSet(KEY_SCHEDULED, reminders.map { it.requestCode.toString() }.toSet())
            .putString(KEY_SAVED, encode(reminders))
            .apply()
    }

    internal fun encode(reminders: List<Reminder>): String = buildJsonArray {
        reminders.forEach { r ->
            add(buildJsonObject {
                put("at", r.at)
                put("id", r.appointmentId)
                put("kind", r.kind)
                put("doctor", r.doctor)
                put("time", r.time)
                put("code", r.checkinCode)
            })
        }
    }.toString()

    /** The saved list; anything unreadable is skipped. */
    internal fun decode(text: String?): List<Reminder> {
        if (text.isNullOrBlank()) return emptyList()
        val array = runCatching { Json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            Reminder(
                at = o["at"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null,
                appointmentId = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                kind = o["kind"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                doctor = o["doctor"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                time = o["time"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                checkinCode = o["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        }
    }

    /** True when Android 13+ still needs the user to allow notifications. */
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    /** Asks only once, so a patient who says no is not nagged on every visit. */
    fun shouldAskPermission(context: Context): Boolean {
        if (!needsPermission(context)) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ASKED, false)) return false
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        return true
    }

    /**
     * An exact alarm, so "Appointment in 1 hour" really comes an hour before. On Android 12+ an
     * inexact alarm set many hours ahead may be delivered up to an hour late, which is the
     * appointment time itself. If exact alarms are not allowed (only possible on Android 12, where
     * the user can turn them off), it falls back to an inexact one.
     */
    private fun setAlarm(alarms: AlarmManager, at: Long, operation: PendingIntent) {
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
                return
            } catch (_: SecurityException) {
                // Permission taken away just now: fall back below.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
    }

    private fun pendingIntent(context: Context, code: Int, extras: Intent?): PendingIntent {
        val intent = Intent(context, ApptReminderReceiver::class.java)
        extras?.extras?.let { intent.putExtras(it) }
        return PendingIntent.getBroadcast(
            context, code, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    internal fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = context.getString(R.string.notif_channel_desc) }
        )
    }

    internal const val KIND_DAY = 0
    internal const val KIND_HOUR = 1
}

/** Shows the reminder notification when its alarm goes off. */
class ApptReminderReceiver : BroadcastReceiver() {

    @SuppressLint("MissingPermission") // checked with needsPermission() below
    override fun onReceive(context: Context, intent: Intent) {
        if (ApptReminders.needsPermission(context)) return
        ApptReminders.ensureChannel(context)

        val kind = intent.getIntExtra(ApptReminders.EXTRA_KIND, ApptReminders.KIND_DAY)
        val id = intent.getIntExtra(ApptReminders.EXTRA_ID, 0)
        val doctor = intent.getStringExtra(ApptReminders.EXTRA_DOCTOR).orEmpty()
        val time = intent.getStringExtra(ApptReminders.EXTRA_TIME).orEmpty()
        val code = intent.getStringExtra(ApptReminders.EXTRA_CODE).orEmpty()

        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MyAppointmentsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = context.getString(R.string.notif_body, doctor, time, code)
        val notification = NotificationCompat.Builder(context, ApptReminders.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sc_bell)
            .setContentTitle(context.getString(
                if (kind == ApptReminders.KIND_HOUR) R.string.notif_title_hour else R.string.notif_title_day))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(id * 2 + kind, notification)
    }
}
