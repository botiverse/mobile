package build.raft.app.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HandsUpdateArchTest {
    @Test
    fun prefersInstalledArm64NativeLibraryDirOverX86HostSupportedAbis() {
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/arm64",
                supportedAbis = arrayOf("x86_64", "arm64-v8a"),
            ),
        )
    }

    @Test
    fun resolvesStandardArm64PhoneNativeLibraryDir() {
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/arm64",
                supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"),
            ),
        )
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/arm64",
                supportedAbis = emptyArray(),
            ),
        )
    }

    @Test
    fun stripsTrailingSlashesAndHandlesCaseInsensitiveSegments() {
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/arm64/",
                supportedAbis = arrayOf("x86_64", "arm64-v8a"),
            ),
        )
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = " /data/app/~~abc/build.raft.app-xyz/lib/ARM64/// ",
                supportedAbis = arrayOf("x86_64"),
            ),
        )
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/arm64-v8a",
                supportedAbis = arrayOf("x86_64"),
            ),
        )
    }

    @Test
    fun resolvesX8664ArmAndX86NativeLibraryDirs() {
        assertEquals(
            "x86_64",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/x86_64",
                supportedAbis = arrayOf("x86_64", "arm64-v8a"),
            ),
        )
        assertEquals(
            "armeabi-v7a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/arm",
                supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"),
            ),
        )
        assertEquals(
            "armeabi-v7a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/armeabi-v7a/",
                supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"),
            ),
        )
        assertEquals(
            "x86",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/x86",
                supportedAbis = arrayOf("x86_64", "x86"),
            ),
        )
        assertEquals(
            "riscv64",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/riscv64",
                supportedAbis = arrayOf("riscv64"),
            ),
        )
    }

    @Test
    fun fallsBackToFirstNonBlankSupportedAbiWhenNativeLibraryDirIsMissingOrUnknown() {
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = null,
                supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"),
            ),
        )
        assertEquals(
            "x86_64",
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/unknown",
                supportedAbis = arrayOf("x86_64", "arm64-v8a"),
            ),
        )
        assertEquals(
            "arm64-v8a",
            resolveHandsUpdateArch(
                nativeLibraryDir = "   ",
                supportedAbis = arrayOf("", "  ", "arm64-v8a"),
            ),
        )
        assertEquals(
            "x86_64",
            resolveHandsUpdateArch(
                nativeLibraryDir = "///",
                supportedAbis = arrayOf("x86_64"),
            ),
        )
        assertNull(
            resolveHandsUpdateArch(
                nativeLibraryDir = null,
                supportedAbis = emptyArray(),
            ),
        )
        assertNull(
            resolveHandsUpdateArch(
                nativeLibraryDir = "/data/app/~~abc/build.raft.app-xyz/lib/unknown",
                supportedAbis = arrayOf("", "   "),
            ),
        )
    }
}
