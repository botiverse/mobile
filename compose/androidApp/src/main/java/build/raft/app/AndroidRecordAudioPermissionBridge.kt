@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.mapAndroidRecordAudioPermission
import build.raft.dictation.core.DictationMicPermissionState
import build.raft.app.shared.RaftActivityPageOpens
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal enum class AndroidRecordAudioPermissionOutcome {
    Granted,
    Denied,
    NoForegroundActivity,
}

/**
 * Process-scoped bridge that tracks the foreground [Activity] and awaits runtime
 * [Manifest.permission.RECORD_AUDIO] results from [build.raft.app.shared.RaftCmpActivity]
 * and [MainActivity] for voice dictation and own-origin WebView audio capture.
 */
internal object AndroidRecordAudioPermissionBridge {
    private const val LOG_TAG = "RaftRecordAudio"
    const val REQUEST_RECORD_AUDIO_CODE = 4208

    private val lock = Any()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var installed = false

    @Volatile
    private var resumedActivity: WeakReference<Activity>? = null

    /** Set once a runtime RECORD_AUDIO request in this process came back denied (`mic_permission_state`). */
    @Volatile
    private var deniedByRequest = false

    private var pendingRequest: CompletableDeferred<Boolean>? = null
    private var pendingActivity: WeakReference<Activity>? = null

    fun install(application: Application) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    resumedActivity = WeakReference(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumedActivity?.get() === activity) {
                        resumedActivity = null
                    }
                }

                override fun onActivityDestroyed(activity: Activity) {
                    val toFail =
                        synchronized(lock) {
                            if (pendingActivity?.get() === activity) {
                                pendingActivity = null
                                pendingRequest.also { pendingRequest = null }
                            } else {
                                null
                            }
                        }
                    toFail?.complete(false)
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            }
        )
    }

    /**
     * Delivers an Activity's permission callback to any pending audio-capture permission request.
     * Returns true when [requestCode] was owned by this bridge.
     */
    fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ): Boolean {
        if (requestCode != REQUEST_RECORD_AUDIO_CODE) return false
        val audioIndex = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        val granted =
            audioIndex >= 0 &&
                audioIndex < grantResults.size &&
                grantResults[audioIndex] == PackageManager.PERMISSION_GRANTED
        if (audioIndex >= 0) deniedByRequest = !granted
        val deferred =
            synchronized(lock) {
                pendingActivity = null
                pendingRequest.also { pendingRequest = null }
            }
        deferred?.complete(granted)
        return true
    }

    /** Prompt-free `mic_permission_state` snapshot (see [mapAndroidRecordAudioPermission]). */
    fun recordAudioPermissionState(appContext: Context): DictationMicPermissionState {
        val granted =
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        val rationale =
            !granted &&
                resumedActivity?.get()?.let {
                    ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
                } == true
        return mapAndroidRecordAudioPermission(
            granted = granted,
            deniedByRequestThisProcess = deniedByRequest,
            shouldShowRationale = rationale,
        )
    }

    suspend fun ensureRecordAudioPermission(appContext: Context): Boolean =
        requestRecordAudioPermissionOutcome(appContext) == AndroidRecordAudioPermissionOutcome.Granted

    suspend fun requestRecordAudioPermissionOutcome(appContext: Context): AndroidRecordAudioPermissionOutcome {
        val granted =
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) return AndroidRecordAudioPermissionOutcome.Granted

        val activity = currentForegroundActivity()
        if (activity == null) {
            RaftAppLog.w(LOG_TAG, "record_audio_permission_unavailable reason=no_foreground_activity")
            return AndroidRecordAudioPermissionOutcome.NoForegroundActivity
        }

        val deferred = CompletableDeferred<Boolean>()
        val previous =
            synchronized(lock) {
                val prior = pendingRequest
                pendingRequest = deferred
                pendingActivity = WeakReference(activity)
                prior
            }
        previous?.complete(false)

        mainHandler.post {
            if (activity.isFinishing || activity.isDestroyed) {
                val toFail =
                    synchronized(lock) {
                        if (pendingRequest === deferred) {
                            pendingActivity = null
                            pendingRequest = null
                            deferred
                        } else {
                            null
                        }
                    }
                toFail?.complete(false)
            } else {
                ActivityCompat.requestPermissions(
                    activity,
                    arrayOf(Manifest.permission.RECORD_AUDIO),
                    REQUEST_RECORD_AUDIO_CODE,
                )
            }
        }

        val approved =
            try {
                deferred.await()
            } catch (cancelled: CancellationException) {
                synchronized(lock) {
                    if (pendingRequest === deferred) {
                        pendingRequest = null
                        pendingActivity = null
                    }
                }
                throw cancelled
            }
        return if (approved) {
            AndroidRecordAudioPermissionOutcome.Granted
        } else {
            AndroidRecordAudioPermissionOutcome.Denied
        }
    }

    private fun currentForegroundActivity(): Activity? {
        resumedActivity?.get()?.takeUnless { it.isFinishing || it.isDestroyed }?.let { return it }
        val topTaskId = resumedActivity?.get()?.taskId
        if (topTaskId != null) {
            RaftActivityPageOpens.Process.topHost(topTaskId)
                ?.takeUnless { it.isFinishing || it.isDestroyed }
                ?.let { return it }
        }
        return null
    }
}
