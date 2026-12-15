@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker
import build.raft.app.data.CodexRealtimeTransportRegistry
import build.raft.app.shared.AndroidAppScopeRealtimeOwner
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the microphone and the call alive while Raft is in the background during a Codex Realtime voice
 * call (#wg-mobile-sync:#480): a `microphone` foreground service with an ongoing-call notification whose
 * Hang up ends the call. Started from the foreground when the call starts (Android 14 needs that for a
 * microphone service), stopped when the call's media is released.
 */
class AndroidCodexRealtimeCallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANG_UP) {
            RaftAppLog.d(LOG_TAG, "notification_hang_up")
            (CodexRealtimeTransportRegistry.currentOrNull() as? AndroidCodexRealtimeTransport)?.requestHangUp()
            // A Hang up from a notification left behind by a service that is gone: nothing to keep running.
            if (instance.get() == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        // Always promote first: a started foreground service that never calls startForeground crashes the app.
        val promoted =
            runCatching {
                val notification = notification(this)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                RaftStartupPhaseMarker.foregroundServiceStarted(this)
            }.onFailure { error ->
                RaftAppLog.w(LOG_TAG, "call_service_start_failed errorType=${error::class.simpleName}")
            }.isSuccess
        instance.set(this)
        if (!promoted || !wanted) {
            stopNow()
        } else {
            AndroidAppScopeRealtimeOwner.onBackgroundServiceStateChanged("voice_call_service_started")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        RaftStartupPhaseMarker.foregroundServiceStopped(this)
        instance.compareAndSet(this, null)
        AndroidAppScopeRealtimeOwner.onBackgroundServiceStateChanged("voice_call_service_destroyed")
        super.onDestroy()
    }

    private fun stopNow() {
        instance.compareAndSet(this, null)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        RaftStartupPhaseMarker.foregroundServiceStopped(this)
        AndroidAppScopeRealtimeOwner.onBackgroundServiceStateChanged("voice_call_service_stopped")
        stopSelf()
    }

    companion object {
        private const val LOG_TAG = "RaftCodexRealtimeCall"
        internal const val CHANNEL_ID = "raft-agent-voice-call-v1"
        private const val NOTIFICATION_ID = 0x52564331 // "RVC1"
        internal const val ACTION_HANG_UP = "build.raft.app.action.HANG_UP_AGENT_VOICE_CALL"

        private val instance = AtomicReference<AndroidCodexRealtimeCallService?>(null)

        /** A call wants the service; read by a pending start once it has promoted itself. */
        @Volatile
        private var wanted = false

        /**
         * True while the microphone foreground service is running or its start is pending.
         * Keeps the app-scope realtime socket alive for sideband `agent:codex_realtime:event`
         * (`closed`, captions) while the user is on a voice call in the background. Always false
         * on Play builds (where this service is stripped from the manifest).
         */
        internal val active: Boolean
            get() = wanted || instance.get() != null

        /** True when the start was accepted; a refusal (background start) only costs the background. */
        fun start(context: Context): Boolean {
            val appContext = context.applicationContext
            // The Play build strips this service from its manifest (no Play Console FGS declaration yet):
            // the call then runs in the foreground only, and no foreground service is started.
            if (!isDeclared(appContext)) {
                RaftAppLog.i(LOG_TAG, "call_service_not_declared foreground_only=true")
                return false
            }
            wanted = true
            return runCatching {
                ContextCompat.startForegroundService(
                    appContext,
                    Intent(appContext, AndroidCodexRealtimeCallService::class.java),
                )
            }.onSuccess {
                AndroidAppScopeRealtimeOwner.onBackgroundServiceStateChanged("voice_call_service_start_requested")
            }.onFailure { error ->
                wanted = false
                AndroidAppScopeRealtimeOwner.onBackgroundServiceStateChanged("voice_call_service_start_failed")
                RaftAppLog.w(LOG_TAG, "call_service_request_failed errorType=${error::class.simpleName}")
            }.isSuccess
        }

        /** Whether this build's merged manifest declares the service (Hands builds yes, Play no). */
        internal fun isDeclared(context: Context): Boolean =
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getServiceInfo(
                    ComponentName(context, AndroidCodexRealtimeCallService::class.java),
                    0,
                )
            }.isSuccess

        /** Never `stopService` here: a start still pending would crash; it stops itself once promoted. */
        fun stop(context: Context) {
            wanted = false
            val current = instance.get()
            if (current != null) {
                current.stopNow()
            } else {
                AndroidAppScopeRealtimeOwner.onBackgroundServiceStateChanged("voice_call_service_stopped")
            }
        }

        internal fun setActiveForTests(value: Boolean) {
            wanted = value
        }

        internal fun resetForTests() {
            wanted = false
            instance.set(null)
        }

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.raft_agent_voice_call_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.raft_agent_voice_call_channel_description)
                    setShowBadge(false)
                }
            )
        }

        private fun notification(context: Context): Notification {
            ensureChannel(context)
            val open =
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    PendingIntent.getActivity(
                        context,
                        NOTIFICATION_ID,
                        launch,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                }
            val hangUp =
                PendingIntent.getService(
                    context,
                    NOTIFICATION_ID + 1,
                    Intent(context, AndroidCodexRealtimeCallService::class.java).setAction(ACTION_HANG_UP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle(context.getString(R.string.raft_agent_voice_call_notification_title))
                .setContentText(context.getString(R.string.raft_agent_voice_call_notification_text))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .apply { open?.let { setContentIntent(it) } }
                .addAction(0, context.getString(R.string.raft_agent_voice_call_notification_hang_up), hangUp)
                .build()
        }
    }
}
