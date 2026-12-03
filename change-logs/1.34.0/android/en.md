✨ **New**
- **Tasks unread dot & DM tasks**: The Tasks entry in the bottom bar, rail, and Server panel now shows an unread dot when followed task conversations have unread replies, clearing as soon as you read or unfollow them; Tasks now includes your DM tasks, and multi-select filters across Tasks and Search use removable tags.
- **Forward destination filter**: Forwarding or sharing to a conversation now includes a Destinations filter below search to narrow by Private chats, Channels, or Threads & tasks without clearing already-picked targets.
- **Tactile feedback**: Added subtle haptics when adding a reaction, completing a task, submitting an Action Card, starting or ending voice dictation, crossing the Activity swipe or pull-to-refresh threshold, moving stepped sliders, and on delayed action failures; follows system touch-feedback settings.
- **Antigravity usage auto-refresh**: The Computers list shows synced Antigravity usage directly and refreshes automatically when opening the card, returning to the app, or signing in.

🔧 **Improved**
- **5 places in the bottom bar**: Phones now support 5 places in the bottom navigation bar.
- **Message action sheet**: The message long-press sheet drags up smoothly to expand, opens full height for Select text and Add reaction, and returns to its previous height when going back.
- **Voice dictation improvements**: Silently ignores accidental taps under 0.5 seconds, stops with a notice when the microphone produces no audio signal at all (for example, muted or busy), shows a 60-second limit countdown, and clarifies network-error messages.
- **Faster launch, reconnect & background catch-up**: Cold start shares a single sign-in check; visible screens load ahead of background refreshes after reconnecting; Worker timeline, Saved items, and channel Files silently catch up on foreground return.
- **Agent migration & stuck-tool notices**: Move Agent warns about running Workers without blocking confirmation and explains pass-1 copying-ahead status; the stuck-tool notice now fits on one line with an inline Stop button.
- **UI & layout refinements**: Refined Home sidebar unread indicators (grey dot for unjoined channels, message + thread counts for muted channels, quiet muted DM mentions), server switcher spacing, answered question card layout, task conversation headers, the wide Activity Close (×) button, and the Settings Keyboard shortcuts Customize row.

🐛 **Fixed**
- Fixed in-app Artifact pages dropping to a sign-in screen after returning from the background, and fixed missing press feedback on Artifact cards with cover previews.
- Fixed tapping near small message controls (Show translation, reactions, task chips, attachments) accidentally opening the reply thread, and fixed the hover toolbar covering the first line of follow-up messages.
- Fixed items disappearing immediately when returning to Activity Unread, empty threads bouncing back after being marked Done, and a small scroll jump at the start of message history.
- Fixed Korean 2-set, Pinyin, and Kana composition splitting or getting overwritten in question card "Other" and form fields, and fixed Home taps doing nothing during slow sign-in restore on a recovering network.
- Fixed forwarding staying stuck after "The destination list changed", eligible target-server members being blocked from answering shared-channel question cards, and in-app delta updates failing if you leave the Check for updates screen while preparing.
