package build.raft.app.shared

import android.content.Context
import android.os.Build
import java.util.Locale

/**
 * Resolves the ABI to request from Hands for the running Android APK.
 *
 * Prefer the installed APK's own native library directory (`applicationInfo.nativeLibraryDir`,
 * whose final directory segment is the Android PackageManager instruction set name such as
 * `arm64`, `x86_64`, `arm`, or `x86`) over [Build.SUPPORTED_ABIS]. On `x86_64` environments running
 * an `arm64-v8a` APK under binary translation (Chromebooks, WSA, x86_64 tablets, and `x86_64`
 * Android containers with ARM translation), `Build.SUPPORTED_ABIS` lists `x86_64` first even though
 * the installed APK runs as `arm64-v8a`, which otherwise causes Hands `updates/check?arch=x86_64`
 * to return 404 on `arm64-v8a`-only releases.
 */
internal fun handsUpdateArchForRuntime(context: Context): String? =
    resolveHandsUpdateArch(
        nativeLibraryDir = runCatching { context.applicationInfo?.nativeLibraryDir }.getOrNull(),
        supportedAbis = Build.SUPPORTED_ABIS ?: emptyArray(),
    )

internal fun resolveHandsUpdateArch(
    nativeLibraryDir: String?,
    supportedAbis: Array<String>,
): String? {
    val installedAbi =
        nativeLibraryDir
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() }
            ?.substringAfterLast('/')
            ?.lowercase(Locale.ROOT)
            ?.let(::mapNativeLibraryDirSegmentToAbi)
    if (installedAbi != null) {
        return installedAbi
    }
    return supportedAbis.firstNotNullOfOrNull { abi -> abi.trim().takeIf { it.isNotEmpty() } }
}

private fun mapNativeLibraryDirSegmentToAbi(segment: String): String? =
    when (segment) {
        "arm64", "arm64-v8a" -> "arm64-v8a"
        "x86_64" -> "x86_64"
        "arm", "armeabi-v7a" -> "armeabi-v7a"
        "x86" -> "x86"
        "riscv64" -> "riscv64"
        else -> null
    }
