✨ **New**
- **Voice dictation for everyone**: Members on every server can now tap the mic in the composer to turn speech into text as they talk, then review it before sending (not available to guests).

🔧 **Improved**
- **Smoother transitions, foreground resume & lighter background sync**: Reduced frame drops and redundant redraws when opening reply threads, task conversations, or switching chats, and sped up foreground resume; realtime heartbeats now track visible conversations to avoid unnecessary background syncs on quiet chats.
- **Upgraded Select Text & cleaner message menu**: Select Text now opens in clean Plain Text with Markdown syntax stripped and a top toggle to switch between Plain text and Markdown; copy actions are grouped together in the message menu and the retired "New message menu (Beta)" setting has been removed; task hand-off cards and task titles and descriptions can now be long-pressed to select and copy text.
- **More reliable voice dictation send**: Sending once speech has settled stays instant, while sending mid-sentence briefly finishes capturing trailing words before sending so the end of a sentence is not cut off.
- **Automatic recovery for truncated previews**: When a truncated Activity preview fails to load its full message body, Raft now silently retries with short backoff, recovers on foreground return or reconnect, and offers an inline Retry button if it still fails.
- **Artifact comment drafts in Drafts**: Unsubmitted Artifact review comments now appear in the sidebar Drafts list and count alongside conversation drafts; tap one to reopen that Artifact's comments and continue.
- **Questions waiting on you stand out**: Agent questions awaiting your answer are now flagged live in the Activity header ("x unread · x to answer"), conversation rows, thread summaries, task cards, and sidebar rows.
- **Smaller app size**: Removed retired mobile Agent Voice call components to significantly reduce download size while keeping voice dictation fully intact.
- **UI, accessibility & copy polish**: Activity's header no longer shows the in-progress count; the Agent Usage tab matches the web; offline, error, and warning banners now share one soft semantic banner style; phone dialog sheet bottom links (such as "Connect your other servers") now render below an "or" divider as a full-width navigation row; updated `Pi (Legacy SDK)` migration guidance, Computer bulk restart copy, and VoiceOver reading on popovers, menus, and panels.

🐛 **Fixed**
- Fixed tapping a failed-to-send item in Drafts landing at the bottom of the conversation instead of scrolling to and highlighting the failed message bubble.
- Fixed consecutive "Log in with Raft" flows in the in-app browser being blocked within 10 seconds, fixed "Open in browser" after a declined sign-in opening an expired authorize URL, and fixed Install App "Continue setup" and profile app links opening outside Raft.
- Fixed Activity items briefly reappearing after bulk-marking Done or flashing away when a refresh ran after a live message moved a conversation up.
- Fixed reply threads falsely showing "Conversation unavailable" during local cache cleanup, added clear loading feedback and safe cancellation for slow-network inline references when leaving or opening pickers, and fixed external-channel thread references opening in your own server when channel names differ or you are not in the sender's server.
- Fixed the Install App dialog not locking when its card is withdrawn or closed while open, fixed agent paused status clearing early before the server releases it (with localized hold log entries), and auto-centered the preselected computer when opening Move Agent.
- Fixed an extra blank band above the page header on iPhone Duo's outer screen, and fixed inline task-reference chip backgrounds and tap targets shifting right when preceded by an inline formula or inline image in the same paragraph.
