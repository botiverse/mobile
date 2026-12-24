package build.raft.app.shared

import android.os.SystemClock
import android.view.KeyEvent
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline Profile generator for the current Compose Multiplatform UI (#wg-mobile-feedback:#391).
 *
 * Exercises the real signed-in app shell (`MainActivity` -> `RaftAppShellActivity`) on a
 * non-debuggable, non-minified profileable build (`-PraftAlphaBaselineProfile=true`, release
 * submodule variants) so `profman` emits unobfuscated class/method descriptors that R8 maps into
 * `assets/dexopt/baseline.prof` for `release`, `play`, and `raftAlphaOptimized` builds.
 *
 * Captured critical user journeys (per iteration, starting from a cold process kill):
 * 1. Cold start to Home (`RaftAppShellActivity` durable + live sidebar/home render)
 * 2. Enter a channel (`ThreadPage` push transition + first message-list compose/layout/draw)
 * 3. Scroll up into older messages and scroll back down (`LazyColumn` recycling + rich rows)
 * 4. Enter a reply thread (帖子) from a message's reply pill, scroll, and open the soft keyboard
 *    (`ThreadComposerPage` focus + IME viewport insets)
 * 5. Return to Home, enter a Direct Message (私信), scroll up/down, and open the soft keyboard
 *
 * Regenerate `compose/androidApp/src/main/baseline-prof.txt` in one command (device/emulator
 * signed into `build.raft.app.alpha` on a server that has at least one message-rich channel with
 * a reply thread and one DM):
 * ```
 * bash scripts/android/record-baseline-profile.sh
 * ```
 *
 * Optional instrumentation arguments (also forwarded by `record-baseline-profile.sh`):
 * - `-e baselineProfileTargetPackage build.raft.app.alpha` (default)
 * - `-e baselineProfileChannelName <channel>` (default: first row under Channels)
 * - `-e baselineProfileDmName <dm>` (default: first row under Direct Messages)
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGeneratorTest {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generateComposeStartupAndConversationProfile() {
        val args = InstrumentationRegistry.getArguments()
        val targetPackage =
            args.getString(ARG_TARGET_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_TARGET_PACKAGE
        val requestedChannelName = args.getString(ARG_CHANNEL_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        val requestedDmName = args.getString(ARG_DM_NAME)?.trim()?.takeIf { it.isNotEmpty() }
        val maxIterations = args.getString(ARG_MAX_ITERATIONS)?.toIntOrNull()?.coerceIn(1, 15) ?: DEFAULT_MAX_ITERATIONS
        val stableIterations =
            (args.getString(ARG_STABLE_ITERATIONS)?.toIntOrNull() ?: DEFAULT_STABLE_ITERATIONS)
                .coerceIn(1, maxIterations)

        rule.collect(
            packageName = targetPackage,
            maxIterations = maxIterations,
            stableIterations = stableIterations,
            includeInStartupProfile = false,
            filterPredicate = { ruleLine ->
                !ruleLine.contains("Landroidx/test/") &&
                    !ruleLine.contains("Landroidx/benchmark/")
            },
        ) {
            // 1. Cold start to Home.
            pressHome()
            startActivityAndWait()
            dismissNotificationPermissionIfShown(device)
            waitForSignedInHome(device, targetPackage)
            SystemClock.sleep(HOME_SETTLE_MS)

            // 2. Enter channel + scroll up & down.
            val channelTarget = findChannelRow(device, targetPackage, requestedChannelName)
                ?: throw AssertionError(
                    "Could not find a channel row on Home (requested=${requestedChannelName ?: "<first>"}). " +
                        "Ensure $targetPackage is signed into a server with at least one channel."
                )
            channelTarget.click()
            waitForConversationScreen(device, targetPackage, label = "channel")
            SystemClock.sleep(CONVERSATION_SETTLE_MS)
            scrollConversationUpAndDown(device, upSwipes = 2, downSwipes = 3)

            // 3. Enter reply thread (帖子) + scroll + open keyboard.
            val replyOpened = openReplyThreadFromChannel(device, targetPackage)
            if (!replyOpened) {
                throw AssertionError(
                    "Could not open a reply thread (帖子) from the channel. Ensure the channel contains at " +
                        "least one message with replies (or a visible message supporting Reply in thread)."
                )
            }
            waitForReplyThreadScreen(device, targetPackage)
            SystemClock.sleep(REPLY_SETTLE_MS)
            scrollConversationUpAndDown(device, upSwipes = 1, downSwipes = 1)
            openAndDismissComposerKeyboard(device, targetPackage, label = "reply thread")

            // Back out of reply thread -> channel -> Home.
            navigateBackToHome(device, targetPackage)

            // 4. Enter Direct Message (私信) + scroll up & down + open keyboard.
            val dmTarget = findDmRow(device, targetPackage, requestedDmName)
                ?: throw AssertionError(
                    "Could not find a Direct Message row on Home (requested=${requestedDmName ?: "<first>"}). " +
                        "Ensure the signed-in server has at least one Direct Message."
                )
            dmTarget.click()
            waitForConversationScreen(device, targetPackage, label = "direct message")
            SystemClock.sleep(CONVERSATION_SETTLE_MS)
            scrollConversationUpAndDown(device, upSwipes = 1, downSwipes = 1)
            openAndDismissComposerKeyboard(device, targetPackage, label = "direct message")

            navigateBackToHome(device, targetPackage)
            pressHome()
        }
    }

    private fun dismissNotificationPermissionIfShown(device: UiDevice) {
        val allowButton =
            device.wait(
                Until.findObject(By.res(PERMISSION_ALLOW_RES_ID)),
                PERMISSION_POLL_MS,
            )
        if (allowButton != null) {
            allowButton.click()
            device.waitForIdle()
            SystemClock.sleep(500L)
        }
    }

    private fun waitForSignedInHome(device: UiDevice, targetPackage: String) {
        val deadline = SystemClock.uptimeMillis() + HOME_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (device.hasObject(By.res(PERMISSION_ALLOW_RES_ID))) {
                dismissNotificationPermissionIfShown(device)
            }
            if (
                device.hasObject(By.pkg(targetPackage).text(SIGN_IN_PATTERN)) ||
                device.hasObject(By.pkg(targetPackage).text(CHOOSE_SERVER_PATTERN))
            ) {
                throw AssertionError(
                    "$targetPackage is not signed into a selected server (Sign-in or Choose-server screen shown). " +
                        "Sign in once on the device before running scripts/android/record-baseline-profile.sh."
                )
            }
            if (isOnHomeScreen(device, targetPackage)) {
                device.waitForIdle()
                return
            }
            SystemClock.sleep(250L)
        }
        throw AssertionError("Timed out waiting for Home screen in $targetPackage.")
    }

    private fun isOnHomeScreen(device: UiDevice, targetPackage: String): Boolean {
        if (findComposerTarget(device, targetPackage) != null) {
            return false
        }
        val hasHomeTabs =
            device.hasObject(By.pkg(targetPackage).text(HOME_TAB_PATTERN)) &&
                device.hasObject(By.pkg(targetPackage).text(ACTIVITY_TAB_PATTERN))
        val hasHomeSection =
            device.hasObject(By.pkg(targetPackage).text(CHANNELS_HEADER_PATTERN)) ||
                device.hasObject(By.pkg(targetPackage).text(DM_HEADER_PATTERN))
        return hasHomeTabs || hasHomeSection
    }

    private fun findChannelRow(
        device: UiDevice,
        targetPackage: String,
        requestedName: String?,
    ): UiObject2? {
        if (requestedName != null) {
            device.wait(Until.findObject(By.pkg(targetPackage).text(requestedName)), ELEMENT_WAIT_MS)?.let { return it }
            repeat(3) {
                swipeHomeDown(device)
                device.findObject(By.pkg(targetPackage).text(requestedName))?.let { return it }
            }
            return null
        }
        repeat(3) { attempt ->
            val header =
                device.wait(Until.findObject(By.pkg(targetPackage).text(CHANNELS_HEADER_PATTERN)), ELEMENT_WAIT_MS)
            if (header != null) {
                val dmHeaderTopY =
                    device.findObject(By.pkg(targetPackage).text(DM_HEADER_PATTERN))?.visibleBounds?.top
                val candidate =
                    findFirstRowBelowHeader(
                        device = device,
                        targetPackage = targetPackage,
                        headerBottomY = header.visibleBounds.bottom,
                        maxBottomY = dmHeaderTopY,
                    )
                if (candidate != null) return candidate
            }
            if (attempt < 2) {
                swipeHomeDown(device)
            }
        }
        return null
    }

    private fun findDmRow(
        device: UiDevice,
        targetPackage: String,
        requestedName: String?,
    ): UiObject2? {
        if (requestedName != null) {
            device.findObject(By.pkg(targetPackage).text(requestedName))?.let { return it }
            repeat(MAX_HOME_SCROLL_ATTEMPTS) {
                swipeHomeDown(device)
                device.findObject(By.pkg(targetPackage).text(requestedName))?.let { return it }
            }
            return null
        }
        repeat(MAX_HOME_SCROLL_ATTEMPTS + 1) { attempt ->
            val header = device.findObject(By.pkg(targetPackage).text(DM_HEADER_PATTERN))
            if (header != null) {
                val candidate =
                    findFirstRowBelowHeader(
                        device = device,
                        targetPackage = targetPackage,
                        headerBottomY = header.visibleBounds.bottom,
                        maxBottomY = null,
                    )
                if (candidate != null) return candidate
                // Header is near the bottom of the viewport: scroll slightly further to expose its first row.
                swipeHomeDown(device)
                device.findObject(By.pkg(targetPackage).text(DM_HEADER_PATTERN))?.let { refreshed ->
                    findFirstRowBelowHeader(
                        device = device,
                        targetPackage = targetPackage,
                        headerBottomY = refreshed.visibleBounds.bottom,
                        maxBottomY = null,
                    )?.let { return it }
                }
            }
            if (attempt < MAX_HOME_SCROLL_ATTEMPTS) {
                swipeHomeDown(device)
            }
        }
        return null
    }

    private fun findFirstRowBelowHeader(
        device: UiDevice,
        targetPackage: String,
        headerBottomY: Int,
        maxBottomY: Int?,
    ): UiObject2? {
        val navCutoffY = minOf((device.displayHeight * 0.86).toInt(), maxBottomY ?: Int.MAX_VALUE)
        val candidates =
            device.findObjects(By.pkg(targetPackage).clazz("android.widget.TextView"))
                .filter { obj ->
                    val text = obj.text?.trim().orEmpty()
                    val bounds = obj.visibleBounds
                    text.isNotEmpty() &&
                        bounds.top >= headerBottomY + 8 &&
                        bounds.bottom <= navCutoffY &&
                        bounds.left < (device.displayWidth * 0.65).toInt() &&
                        !SECTION_OR_COUNT_SKIP_PATTERN.matcher(text).matches()
                }
                .sortedWith(compareBy<UiObject2>({ it.visibleBounds.top }, { it.visibleBounds.left }))
        return candidates.firstOrNull()
    }

    private fun waitForConversationScreen(device: UiDevice, targetPackage: String, label: String) {
        val deadline = SystemClock.uptimeMillis() + CONVERSATION_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (findComposerTarget(device, targetPackage) != null) {
                device.waitForIdle()
                return
            }
            SystemClock.sleep(250L)
        }
        throw AssertionError("Timed out waiting for $label conversation screen (composer not found).")
    }

    private fun waitForReplyThreadScreen(device: UiDevice, targetPackage: String) {
        val deadline = SystemClock.uptimeMillis() + CONVERSATION_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val hasReplyCue =
                device.hasObject(By.pkg(targetPackage).text(REPLY_THREAD_HEADER_PATTERN)) ||
                    device.hasObject(By.pkg(targetPackage).text(REPLY_COMPOSER_PLACEHOLDER_PATTERN))
            if (hasReplyCue && findComposerTarget(device, targetPackage) != null) {
                device.waitForIdle()
                return
            }
            SystemClock.sleep(250L)
        }
        throw AssertionError(
            "Timed out waiting for reply thread (帖子) screen (expected Thread/消息列 header or reply composer)."
        )
    }

    private fun findComposerTarget(device: UiDevice, targetPackage: String): UiObject2? =
        device.findObject(By.pkg(targetPackage).clazz("android.widget.EditText"))
            ?: device.findObject(By.pkg(targetPackage).text(COMPOSER_PLACEHOLDER_PATTERN))

    private fun openReplyThreadFromChannel(device: UiDevice, targetPackage: String): Boolean {
        // First look for an existing reply-count pill (e.g. "2 replies" / "1 reply" / "2 条回复").
        repeat(3) { attempt ->
            val replyPill = device.findObject(By.pkg(targetPackage).text(REPLY_PILL_PATTERN))
            if (replyPill != null) {
                replyPill.click()
                device.waitForIdle()
                return true
            }
            if (attempt < 2) {
                val width = device.displayWidth
                val height = device.displayHeight
                device.swipe(width / 2, (height * 0.35).toInt(), width / 2, (height * 0.72).toInt(), SCROLL_STEPS)
                device.waitForIdle()
                SystemClock.sleep(600L)
            }
        }
        // Fallback: long-press a visible message row and tap "Reply in thread" / "回复".
        val messageRow =
            device.findObjects(By.pkg(targetPackage).clazz("android.widget.TextView"))
                .firstOrNull { obj ->
                    val bounds = obj.visibleBounds
                    val text = obj.text?.trim().orEmpty()
                    text.length >= 4 &&
                        bounds.top > (device.displayHeight * 0.20).toInt() &&
                        bounds.bottom < (device.displayHeight * 0.75).toInt()
                }
                ?: return false
        val centerX = messageRow.visibleBounds.centerX()
        val centerY = messageRow.visibleBounds.centerY()
        device.swipe(centerX, centerY, centerX, centerY, 45)
        device.waitForIdle()
        val replyAction =
            device.wait(Until.findObject(By.pkg(targetPackage).text(REPLY_ACTION_PATTERN)), ELEMENT_WAIT_MS)
                ?: return false
        replyAction.click()
        device.waitForIdle()
        return true
    }

    private fun scrollConversationUpAndDown(device: UiDevice, upSwipes: Int, downSwipes: Int) {
        val width = device.displayWidth
        val height = device.displayHeight
        repeat(upSwipes) {
            device.swipe(width / 2, (height * 0.32).toInt(), width / 2, (height * 0.76).toInt(), SCROLL_STEPS)
            device.waitForIdle()
            SystemClock.sleep(SCROLL_SETTLE_MS)
        }
        repeat(downSwipes) {
            device.swipe(width / 2, (height * 0.76).toInt(), width / 2, (height * 0.32).toInt(), SCROLL_STEPS)
            device.waitForIdle()
            SystemClock.sleep(SCROLL_SETTLE_MS)
        }
    }

    private fun openAndDismissComposerKeyboard(device: UiDevice, targetPackage: String, label: String) {
        val composer = findComposerTarget(device, targetPackage)
            ?: throw AssertionError("Could not find composer input to open keyboard in $label.")
        composer.click()
        device.waitForIdle()
        SystemClock.sleep(KEYBOARD_SETTLE_MS)
        if (!isSoftKeyboardVisible(device)) {
            findComposerTarget(device, targetPackage)?.click()
            device.waitForIdle()
            SystemClock.sleep(KEYBOARD_SETTLE_MS)
        }
        if (!isSoftKeyboardVisible(device)) {
            throw AssertionError(
                "Soft keyboard (IME) did not open after tapping composer in $label. " +
                    "On emulators, ensure `settings put secure show_ime_with_hard_keyboard 1` is set."
            )
        }
        // Exercise live text-input composition and immediately clear the typed character so no draft remains.
        device.pressKeyCode(KeyEvent.KEYCODE_A)
        SystemClock.sleep(250L)
        device.pressKeyCode(KeyEvent.KEYCODE_DEL)
        device.waitForIdle()
        SystemClock.sleep(300L)
        if (isSoftKeyboardVisible(device)) {
            // Dismiss the soft keyboard while remaining on the conversation screen.
            device.pressBack()
            device.waitForIdle()
            SystemClock.sleep(600L)
        }
    }

    private fun isSoftKeyboardVisible(device: UiDevice): Boolean =
        runCatching {
            device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")
        }.getOrDefault(false)

    private fun navigateBackToHome(device: UiDevice, targetPackage: String) {
        repeat(4) {
            if (isOnHomeScreen(device, targetPackage)) {
                device.waitForIdle()
                return
            }
            device.pressBack()
            device.waitForIdle()
            SystemClock.sleep(700L)
        }
        if (!isOnHomeScreen(device, targetPackage)) {
            throw AssertionError("Failed to return to Home screen in $targetPackage after pressing Back.")
        }
    }

    private fun swipeHomeDown(device: UiDevice) {
        val width = device.displayWidth
        val height = device.displayHeight
        device.swipe(width / 2, (height * 0.74).toInt(), width / 2, (height * 0.30).toInt(), SCROLL_STEPS)
        device.waitForIdle()
        SystemClock.sleep(600L)
    }

    private companion object {
        private const val ARG_TARGET_PACKAGE = "baselineProfileTargetPackage"
        private const val ARG_CHANNEL_NAME = "baselineProfileChannelName"
        private const val ARG_DM_NAME = "baselineProfileDmName"
        private const val ARG_MAX_ITERATIONS = "baselineProfileMaxIterations"
        private const val ARG_STABLE_ITERATIONS = "baselineProfileStableIterations"

        private const val DEFAULT_TARGET_PACKAGE = "build.raft.app.alpha"
        private const val DEFAULT_MAX_ITERATIONS = 5
        private const val DEFAULT_STABLE_ITERATIONS = 3

        private const val PERMISSION_ALLOW_RES_ID = "com.android.permissioncontroller:id/permission_allow_button"
        private const val PERMISSION_POLL_MS = 1_000L
        private const val HOME_WAIT_MS = 15_000L
        private const val HOME_SETTLE_MS = 2_000L
        private const val ELEMENT_WAIT_MS = 5_000L
        private const val CONVERSATION_WAIT_MS = 12_000L
        private const val CONVERSATION_SETTLE_MS = 2_000L
        private const val REPLY_SETTLE_MS = 1_500L
        private const val SCROLL_STEPS = 32
        private const val SCROLL_SETTLE_MS = 700L
        private const val KEYBOARD_SETTLE_MS = 1_200L
        private const val MAX_HOME_SCROLL_ATTEMPTS = 12

        private val SIGN_IN_PATTERN: Pattern = Pattern.compile("Sign in to Raft|登录 Raft|Sign in through.*")
        private val CHOOSE_SERVER_PATTERN: Pattern = Pattern.compile("Choose server|选择服务器")
        private val HOME_TAB_PATTERN: Pattern = Pattern.compile("Home|主页|首页")
        private val ACTIVITY_TAB_PATTERN: Pattern = Pattern.compile("Activity|动态")
        private val CHANNELS_HEADER_PATTERN: Pattern = Pattern.compile("Channels|频道")
        private val DM_HEADER_PATTERN: Pattern = Pattern.compile("Direct Messages|Direct messages|私信")
        private val COMPOSER_PLACEHOLDER_PATTERN: Pattern =
            Pattern.compile("Message(\\s.*)?|Reply.*|发消息.*|发送消息.*|给\\s*@.*发消息|输入消息.*|在消息列中回复.*|回复.*")
        private val REPLY_THREAD_HEADER_PATTERN: Pattern =
            Pattern.compile("Thread|消息列|话题|スレッド")
        private val REPLY_COMPOSER_PLACEHOLDER_PATTERN: Pattern =
            Pattern.compile("Reply.*|在消息列中回复.*|回复.*")
        private val REPLY_PILL_PATTERN: Pattern =
            Pattern.compile("^\\d+\\s*(repl(y|ies)|条回复|件の返信)$", Pattern.CASE_INSENSITIVE)
        private val REPLY_ACTION_PATTERN: Pattern =
            Pattern.compile("Reply in thread|Reply|在消息列中回复|在话题中回复|回复")
        private val SECTION_OR_COUNT_SKIP_PATTERN: Pattern =
            Pattern.compile("^(\\d+|Channels|频道|Direct Messages|Direct messages|私信|Saved|已保存|已收藏|Drafts|草稿|Home|主页|首页|Activity|动态|Tasks|任务|Search|搜索|More|更多|Members|成员|Add channel|添加频道|No channels yet|还没有频道|No direct messages yet|还没有私信)$")
    }
}
