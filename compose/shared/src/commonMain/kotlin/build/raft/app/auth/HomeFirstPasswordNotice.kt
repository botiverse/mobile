package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import build.raft.app.data.FIRST_PASSWORD_HOME_NOTIFICATION_ID
import build.raft.app.data.FirstPasswordNoticeDismissalRuntime
import build.raft.app.data.FirstPasswordNoticeDismissalStore
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.app.settings.RaftSettingsLink
import build.raft.app.settings.RaftSettingsLinkTarget
import build.raft.app.settings.SettingsDestinationAccount

internal const val SETTINGS_ACCOUNT_SIGNED_IN_DEVICES_ANCHOR = "signed-in-devices"

internal val FirstPasswordSignedInDevicesSettingsLink =
    RaftSettingsLink(
        serverSlug = null,
        webTab = "account",
        destinationKey = SettingsDestinationAccount,
        section = SETTINGS_ACCOUNT_SIGNED_IN_DEVICES_ANCHOR,
    )

internal val FirstPasswordSignedInDevicesSettingsTarget =
    RaftSettingsLinkTarget(
        switchToServerId = null,
        destinationKey = SettingsDestinationAccount,
    )

internal class HomeFirstPasswordNoticeUi(
    /** The notification center's security entry while a recent first password has not been dismissed; null otherwise. */
    val item: RaftHomeNotificationItem?,
    val dismiss: () -> Unit,
)

/** The entry's words, resolved; [body] carries the formatted local date-time. */
internal class FirstPasswordNoticeCopy(
    val title: String,
    val body: String,
    val view: String,
)

/**
 * Web `useFirstPasswordNotification` (`botiverse/slock #19756`): a warning with the shield, listed
 * in the account-security slot right after a pending two-step verification reset, full body never
 * truncated, bell wears the security marker while visible, AND dismissible (persisted by
 * `first-password-set:<setAt>`). Primary action (`View`) opens Settings › Account › Signed-in devices.
 */
internal fun firstPasswordNoticeItem(
    setAt: String?,
    dismissed: Boolean,
    copy: FirstPasswordNoticeCopy,
): RaftHomeNotificationItem? {
    val cleanSetAt = setAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (dismissed) return null
    return RaftHomeNotificationItem(
        id = FIRST_PASSWORD_HOME_NOTIFICATION_ID,
        title = copy.title,
        body = copy.body,
        actionLabel = copy.view,
        targetId = cleanSetAt,
        kind = RaftHomeNotificationKind.Warning,
        icon = RaftHomeNotificationIcon.ShieldAlert,
        security = true,
        dismissible = true,
    )
}

/** An ISO time in the reader's zone (medium date + local clock); the raw value if unreadable. */
@Composable
internal fun firstPasswordNoticeLocalTime(iso: String, timeContext: RaftTimeContext? = null): String =
    raftLocalizedMediumDateTime(iso, timeContext)

@Composable
internal fun firstPasswordNoticeCopy(time: String): FirstPasswordNoticeCopy =
    FirstPasswordNoticeCopy(
        title = stringResource(Res.string.home_first_password_notice_title),
        body = stringResource(Res.string.home_first_password_notice_body, time),
        view = stringResource(Res.string.home_action_view),
    )

/**
 * "A password was added" notice for the Home notification center (`botiverse/slock #19756`):
 * driven by `firstPasswordSetAt` from `GET /api/auth/me` or password `POST /api/auth/login`, with
 * persistent dismissal keyed by `(accountId, first-password-set:<setAt>)`.
 */
@Composable
internal fun rememberHomeFirstPasswordNotice(
    accountId: String?,
    firstPasswordSetAt: String?,
    dismissalStore: FirstPasswordNoticeDismissalStore = FirstPasswordNoticeDismissalRuntime.defaultStore(),
): HomeFirstPasswordNoticeUi {
    val revision by dismissalStore.revision.collectAsState()
    val cleanAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanSetAt = firstPasswordSetAt?.trim()?.takeIf { it.isNotEmpty() }
    val dismissed =
        remember(dismissalStore, cleanAccountId, cleanSetAt, revision) {
            cleanAccountId != null && cleanSetAt != null && dismissalStore.isDismissed(cleanAccountId, cleanSetAt)
        }
    val item =
        if (cleanAccountId != null && cleanSetAt != null && !dismissed) {
            firstPasswordNoticeItem(
                setAt = cleanSetAt,
                dismissed = false,
                copy = firstPasswordNoticeCopy(firstPasswordNoticeLocalTime(cleanSetAt)),
            )
        } else {
            null
        }
    return HomeFirstPasswordNoticeUi(
        item = item,
        dismiss = {
            if (cleanAccountId != null && cleanSetAt != null) {
                dismissalStore.dismiss(cleanAccountId, cleanSetAt)
            }
        },
    )
}
