package build.raft.app.shared

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.RaftAppRatingPromptDistribution
import build.raft.app.data.RaftStoreReviewCallback
import build.raft.app.data.RaftStoreReviewHost
import build.raft.app.data.RaftStoreReviewRequester
import com.google.android.play.core.review.ReviewManagerFactory
import java.lang.ref.WeakReference

/**
 * The Google Play In-App Review prompt behind the shared rating prompt
 * ([build.raft.app.data.RaftRatingPrompt] decides when, at most once per device). This source set
 * (and the Play In-App Review library) is in the `play` build type only: a build Google Play did not
 * install can never show the prompt. Every other build type compiles its own no-op copy
 * (src/debug, src/alpha, src/connectedTest, src/release).
 *
 * [RaftStoreReviewRequester.requestReview] runs on the main thread:
 * 1. Verifies the app was actually installed by Google Play (`com.android.vending`), rejecting
 *    sideloaded `play` APKs with `excluded_distribution` without burning `requested = true`.
 * 2. Waits for `manager.requestReviewFlow()` to succeed and verifies an activity is still resumed
 *    before launching `launchReviewFlow(...)` and calling `callback.onRequested("google_play")`.
 *    Failures report `store_flow_failed` / `host_unavailable` so a later eligible moment can retry.
 */
internal object RaftAndroidStoreReview {
    private const val LOG_TAG = "RaftStoreReview"
    private const val GOOGLE_PLAY_INSTALLER_PACKAGE = "com.android.vending"

    @Volatile
    private var installed = false

    @Volatile
    private var resumedActivity: WeakReference<Activity>? = null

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
                    if (resumedActivity?.get() === activity) resumedActivity = null
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            }
        )
        RaftStoreReviewHost.requester = RaftStoreReviewRequester { callback -> requestReview(callback) }
    }

    private fun currentActivity(): Activity? =
        resumedActivity?.get()?.takeUnless { it.isFinishing || it.isDestroyed }

    private fun isInstalledFromGooglePlay(context: Context): Boolean =
        runCatching {
            val pm = context.packageManager
            val installer =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    pm.getInstallSourceInfo(context.packageName).installingPackageName
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstallerPackageName(context.packageName)
                }
            installer == GOOGLE_PLAY_INSTALLER_PACKAGE
        }.getOrDefault(false)

    private fun requestReview(callback: RaftStoreReviewCallback) {
        val activity = currentActivity()
        if (activity == null) {
            callback.onSkipped("host_unavailable")
            return
        }
        val appContext = activity.applicationContext
        if (!isInstalledFromGooglePlay(appContext)) {
            RaftAppLog.d(LOG_TAG, "store_review_skipped reason=excluded_distribution")
            callback.onSkipped("excluded_distribution")
            return
        }
        val manager =
            runCatching { ReviewManagerFactory.create(appContext) }
                .onFailure {
                    RaftAppLog.d(LOG_TAG, "store_review_manager_init_failed error=${it.javaClass.simpleName}")
                }
                .getOrNull()
        if (manager == null) {
            callback.onSkipped("store_flow_failed")
            return
        }
        manager.requestReviewFlow().addOnCompleteListener { request ->
            if (!request.isSuccessful) {
                RaftAppLog.d(LOG_TAG, "store_review_flow_unavailable error=${request.exception?.javaClass?.simpleName}")
                callback.onSkipped("store_flow_failed")
                return@addOnCompleteListener
            }
            // The person may have moved on meanwhile: launch over whatever is resumed now, or not at all.
            val host = currentActivity()
            if (host == null) {
                callback.onSkipped("host_unavailable")
                return@addOnCompleteListener
            }
            val launched =
                runCatching { manager.launchReviewFlow(host, request.result) }
                    .onFailure {
                        RaftAppLog.d(LOG_TAG, "store_review_launch_failed error=${it.javaClass.simpleName}")
                    }
                    .isSuccess
            if (!launched) {
                callback.onSkipped("store_flow_failed")
                return@addOnCompleteListener
            }
            RaftAppLog.d(LOG_TAG, "store_review_flow_launched")
            callback.onRequested(RaftAppRatingPromptDistribution.GooglePlay.wire)
        }
    }
}
