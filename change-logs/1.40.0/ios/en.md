✨ **New**
- **Jump to unread**: Opening a chat with unread messages off screen shows a top "↑ N unread" pill (up to "99+") to jump straight to the first unread message.
- **Rescan runtimes**: Tap Rescan on the Computer page or ↻ beside Runtime in agent forms to detect upgraded CLIs and refresh models right away.
- **Invalid credential status**: Refused, unrenewable agent credentials show "Raft credential invalid" with an error light and Retry instead of Online.
- **Expand Artifacts on iPad**: Expand an Artifact in the iPad split column across the full row with one tap; tap again or go back to restore.

🔧 **Improved**
- **Smoother transitions**: Chats and tasks slide in faster with instant headers; top-bar spinners stay hidden during background syncs over loaded content, and server switches no longer flash skeleton rows.
- **Reply-thread root translation**: The top message in a reply thread supports automatic and manual translation, Show original, and Retry without covering text while translating.
- **Floating mention card, task editor, and card Close**: Out-of-channel mention prompts float above the composer without shifting messages; tasks use one pencil button for title and description; and card Close is an × in the header with 1.5s Undo.
- **Unified avatars, compact headers, and sidebar**: Avatars share one rounded-square style without clipping; shorter screens (iPhone SE, iPhone Duo outer display) use a compact header; and sidebar/Home rows drop the duplicate square "needs your answer" mark.
- **Computer and agent setup**: Externally managed runtimes show current and latest versions, failed upgrades explain timeout or permission errors, runtime forms use design-system spacing, create-agent cards preselect suggested model/effort, and Built-in Pi models are updated.
- **Localized notices**: Agent migration push titles and task claim/unassign lines follow your app language, and migration DMs no longer mix Chinese and English.

🐛 **Fixed**
- **No more list and Undo flickers**: Activity Done/Unfollow, message delete, To-answer close, and question card submit transition without flashing old rows, deleted text, or blank forms; rapid sidebar edits and task updates no longer snap back; new messages stay visible while history loads; and read dots, badges, drafts, and stopped workers no longer bounce.
- **Accurate Activity unread counts**: Fixed unread mismatches on mentions in open chats, reads racing new arrivals, quiet system/own messages, and missed thread replies; rapid Done taps queue per server and never fire after switching accounts or servers.
- **Cold-start auth and pull-to-refresh**: Slow cold starts no longer time out token renewal early and stall Activity; pulling to refresh cancels loads stuck over 10s.
- **Card Undo on leave**: Leaving a chat or backgrounding during a card Undo countdown (such as Stamp Approve) sends the action right away; changed cards refresh and ask to press again; reopened approval cards work again.
- **Server-switch tab bar and iPad sidebar**: Switching servers shows the new server's tab bar right away; tapping Activity or Chat on a collapsed iPad rail re-expands the list beside your open chat.
- **Artifact audio/PiP, swipe-back, and iPad Desktop Mode**: Closing an Artifact or backgrounding stops audio and closes PiP video right away; Back or edge-swipe closes full-screen Markdown tables or images first; and ⋯ menus show Desktop Mode only where offered, omit Float Window in iPad split view, and fit Desktop Mode pages to the iPad column.
- **No upfront photo prompt and clearer permissions**: System photo picking works without asking for Photo Library permission up front, even when access is denied or limited; denied Photos or Camera prompts explain the needed OS permission with Open settings.
- **Select text, task editor, and UI fixes**: Select text keeps selections on swipe-down with bottom-edge scroll; the task editor no longer jumps with the keyboard; and notification edges, credit rounding, Copy info reset, and narrow-width crashes are fixed.
