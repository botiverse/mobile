package build.raft.app.data

import android.os.Looper

internal actual fun isPlatformMainThread(): Boolean =
    try {
        val mainLooper = Looper.getMainLooper()
        mainLooper != null && Looper.myLooper() === mainLooper
    } catch (_: Throwable) {
        false
    }
