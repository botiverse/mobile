package build.raft.app.core.data.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import build.raft.app.BuildConfig
import java.security.MessageDigest

/**
 * Whether this install may send automatic reports (device ping, crashes, ANRs, system kills,
 * WebView renderer deaths) to Hands. Two cases may not:
 * - the build was given no Hands address (`SLOCK_HANDS_BASE_URL`): only our own workflows pass one,
 *   so a build from this public source does not report to our Hands app;
 * - the APK was modified and signed again by someone else: it still carries our address, but its
 *   signer is not in `SLOCK_HANDS_SIGNER_SHA256`.
 *
 * Reports are still recorded on the device, as under privacy mode. Feedback a person writes and
 * update checks do not depend on the signer.
 */
internal object RaftHandsReporting {
    @Volatile private var cached: String? = null

    /** Null when reports may be sent, else the reason they may not (for the log). */
    fun blockedReason(context: Context): String? {
        val reason =
            cached
                ?: handsReportingBlockedReason(
                    baseUrl = BuildConfig.HANDS_BASE_URL,
                    officialSigners = BuildConfig.HANDS_SIGNER_SHA256,
                    installedSigners = { installedSignerSha256(context) },
                ).orEmpty().also { cached = it }
        return reason.ifEmpty { null }
    }

    private fun installedSignerSha256(context: Context): Set<String> =
        context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo
            ?.apkContentsSigners
            .orEmpty()
            .map { signer ->
                MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
            }
            .toSet()
}

/**
 * [officialSigners] is a comma-separated list of certificate SHA-256 digests; blank means the build
 * does not check its signer (alpha and local builds use debug keys). When the signer cannot be read
 * the reports go out: losing an official build's crashes is worse than getting a stray one.
 */
internal fun handsReportingBlockedReason(
    baseUrl: String,
    officialSigners: String,
    installedSigners: () -> Set<String>,
): String? {
    if (baseUrl.isBlank()) return "no_hands_address"
    val official = officialSigners.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    if (official.isEmpty()) return null
    val installed = runCatching(installedSigners).getOrDefault(emptySet())
    return if (installed.isEmpty() || installed.any { it in official }) null else "unofficial_signer"
}
