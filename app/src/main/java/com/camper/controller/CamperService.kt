package com.camper.controller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the link to the camper alive and turns firmware alarm flags into phone notifications.
 * Runs as a foreground service so Android does not stop it while the screen is off.
 */
class CamperService : Service() {

    companion object {
        private const val CHANNEL_STATUS = "camper_status"
        private const val CHANNEL_ALERT = "camper_alert"
        private const val ID_STATUS = 1
        private const val ID_ALARM = 2
        private const val ID_LINK = 3
        private const val LINK_LOST_AFTER_MS = 60_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: Job? = null
    private var linkJob: Job? = null

    // Alarm bits the user has already been told about. A bit drops out when the camper clears it.
    private var alerted = 0
    private var lastStatusText = ""
    private var disconnectedSince = 0L
    private var linkAlerted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, "Camper connection", NotificationManager.IMPORTANCE_LOW)
        )
        val alert = NotificationChannel(CHANNEL_ALERT, "Camper alerts", NotificationManager.IMPORTANCE_HIGH)
        alert.enableVibration(true)
        nm.createNotificationChannel(alert)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val first = buildStatus("Connecting to the camper...")
        startForeground(ID_STATUS, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)

        val ble = CamperBle.get(this)
        ble.start()

        if (watchJob == null) {
            watchJob = scope.launch {
                ble.state.collect { onState(it) }
            }
        }
        if (linkJob == null) {
            disconnectedSince = System.currentTimeMillis()
            linkJob = scope.launch {
                while (true) {
                    delay(10_000)
                    checkLink(ble.state.value)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        CamperBle.get(this).stop()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // State handling
    // ------------------------------------------------------------------
    private fun onState(s: CamperState) {
        val now = System.currentTimeMillis()
        if (s.link == Link.Connected) {
            disconnectedSince = 0L
            if (linkAlerted) {
                linkAlerted = false
                getSystemService(NotificationManager::class.java).cancel(ID_LINK)
            }
        } else if (disconnectedSince == 0L) {
            disconnectedSince = now
        }

        updateStatusNotification(s)

        val sec = s.security ?: return
        // Everything the camper is flagging right now or has latched since we last looked.
        val current = (sec.active or sec.latched) and Protocol.ALARM_MASK
        val fresh = current and alerted.inv()
        if (fresh != 0) {
            val activeNow = (fresh and sec.active) != 0
            val names = Protocol.alarmNames(fresh).joinToString(", ")
            val title = if ((fresh and Protocol.OPENING_MASK) != 0) "Camper alarm" else "Camper warning"
            val text = if (activeNow) names else "While you were away: $names"
            postAlert(ID_ALARM, title, text)
        }
        alerted = (alerted or fresh) and current
    }

    /** Called every 10 s: warn if the link has been down a while and the camper is in Traveling mode. */
    private fun checkLink(s: CamperState) {
        if (s.link == Link.Connected || linkAlerted || disconnectedSince == 0L) return
        val mode = s.security?.mode ?: return
        if (mode != Protocol.MODE_TRAVELING) return
        if (System.currentTimeMillis() - disconnectedSince < LINK_LOST_AFTER_MS) return
        linkAlerted = true
        postAlert(ID_LINK, "Lost contact with the camper", "No Bluetooth link for over a minute while in Traveling mode.")
    }

    private fun updateStatusNotification(s: CamperState) {
        val text = when (s.link) {
            Link.Connected -> summary(s)
            Link.NoDevice -> "No camper chosen: open the app, Settings, Find camper"
            Link.BluetoothOff -> "Bluetooth is off"
            Link.Searching -> "Looking for the camper..."
            Link.Stopped -> "Stopped"
            Link.NeedsJoin -> "Press the join button on the controller, then open the app and tap Connect"
        }
        if (text == lastStatusText) return
        lastStatusText = text
        getSystemService(NotificationManager::class.java).notify(ID_STATUS, buildStatus(text))
    }

    private fun summary(s: CamperState): String {
        val sec = s.security
        val parts = ArrayList<String>()
        if (sec != null) {
            parts.add(Protocol.MODE_NAMES.getOrElse(sec.mode) { "?" })
            val open = Protocol.CONTACT_NAMES.filterIndexed { i, _ -> (sec.contacts and (1 shl i)) != 0 }
            parts.add(if (open.isEmpty()) "all closed" else "open: " + open.joinToString(", "))
        }
        s.power?.let { parts.add(String.format("%.2f V", it.mainV)) }
        return parts.joinToString(" · ")
    }

    // ------------------------------------------------------------------
    // Notifications
    // ------------------------------------------------------------------
    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun buildStatus(text: String): Notification =
        Notification.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Camper")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun postAlert(id: Int, title: String, text: String) {
        val n = Notification.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(id, n)
    }
}
