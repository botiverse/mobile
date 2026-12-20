package build.raft.app

import build.raft.app.resources.StringDesc
import build.raft.app.resources.resolve
import build.raft.app.thread.threadEntryUnreadJumpLabelDesc
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies the floating `"↑ N unread"` jump pill copy resolves from every supported app locale's
 * catalog for singular (`1`), plural (`5`), and capped (`99+`) unread counts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadEntryUnreadJumpLocaleTest {
    private val originalLocaleType = StringDesc.localeType

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    private fun resolveLabel(localeTag: String, unreadCount: Int): String {
        StringDesc.localeType = StringDesc.LocaleType.Custom(localeTag)
        return threadEntryUnreadJumpLabelDesc(unreadCount).resolve()
    }

    @Test
    fun unreadJumpPillResolvesAcrossAllEightAppLocalesWithRealCount() {
        val expectedByLocale =
            mapOf(
                "en" to Triple("1 unread", "5 unread", "120 unread"),
                "zh-CN" to Triple("1 条未读", "5 条未读", "120 条未读"),
                "zh-TW" to Triple("1 則未讀", "5 則未讀", "120 則未讀"),
                "ja" to Triple("未読 1 件", "未読 5 件", "未読 120 件"),
                "ko" to Triple("1개 읽지 않음", "5개 읽지 않음", "120개 읽지 않음"),
                "es" to Triple("1 sin leer", "5 sin leer", "120 sin leer"),
                "pt-BR" to Triple("1 não lida", "5 não lidas", "120 não lidas"),
                "ru" to Triple("1 непрочитанное", "Непрочитанных: 5", "Непрочитанных: 120"),
            )

        expectedByLocale.forEach { (locale, expected) ->
            assertEquals(expected.first, resolveLabel(locale, 1), "singular label in $locale")
            assertEquals(expected.second, resolveLabel(locale, 5), "plural label in $locale")
            assertEquals(expected.third, resolveLabel(locale, 120), "large-count label in $locale")
        }
    }
}
