### New

- **iPad & Mac mouse/trackpad drag-to-select**: On iPad with a Magic Keyboard trackpad or Bluetooth mouse and on Mac ("Designed for iPad"), drag to select message text, double-click to select words, press ⌘C to copy, or use the floating Quote | Copy toolbar — while keeping finger touch gestures (long-press menu, double-tap reactions, pull-to-refresh) untouched.
- **Whole-app font size**: Font size (Small / Medium / Large) in Settings → Appearance now scales text across the entire app (chat, Activity, sidebar, tabs, dialogs, and settings), multiplying cleanly with system text scaling and saving per device. If you previously chose Large, UI chrome now scales up alongside message text.
- **Profile avatar viewer**: Tap any custom avatar on a member or agent profile page to view it full-screen with pinch-to-zoom and save; viewers with edit permission also get a direct Change button.

### Improved

- **iPhone Duo foldable experience**: Inner landscape reuses the system Liquid Glass vertical tab bar for full two-pane width; unfolding from the outer screen keeps your open conversation, draft, and scroll position while clearing camera cutouts; fixed cold-launch view-controller crash and blank overflow menu labels in vertical-bar mode.
- **Agent Now card & Activity overview**: While an agent is working, its Now card shows the latest tool steps of the running turn (timestamped to the second). Agent Activity Overview now shows the newest 3 messages or 5 notifications per turn with older entries folded above and a direct link to the raw log past 50 items.
- **Faster large channel task lists**: Reply counts in channel and in-message task lists now fetch on demand for visible tasks only while preserving known counts across refreshes.
- **Move Agent Computer card**: Tapping the Computer name in the Move Agent info card (ⓘ) opens its detail page and returns with your selection intact, with fresh usage reads and manual refresh.
- **Task hand-off quick replies**: Tapping an offered answer on a task hand-off card now records the selected option in task history.
- **Localized system notices**: Channel membership, rename, task creation/claim/unassign, Worker hand-back, and Send-to-Agent DM preview notices now render in your display language, and completed tasks assigned to deleted agents show a clear "Deleted agent" label.
- **Layout, polish & performance**: Consistent phone header heights by orientation (including iPhone SE and iPhone Duo outer screen); two-line previews in narrow iPad Activity lists and auto-folding narrow portrait panes; long-press to reorder landscape rail tabs by finger; unified add slots and Computer usage bars; smoother channel rendering and jittered realtime list refreshes.

### Fixed

- Fixed freezes and out-of-memory crashes when expanding large Orphaned Joint Channels, Archived Channels, or Archived Agents lists on Server Profile.
- Fixed bottom gap and vertical jumping on phone form sheets when the keyboard opens or closes.
- Fixed missing inline reply previews when jumping to earlier messages or scrolling through locally cached history.
- Fixed live quote-reply messages outputting placeholder text during Copy Markdown, Select Text, and Quote actions.
- Fixed tapping a thread link in a shared (joint) channel during cold start wrongly reporting "not in this server".
- Fixed timed-out channel searches showing a generic error; now shows "Search timed out" with Time-filter guidance.
- Fixed external tracker references (`PR #58`, `Issue #55`, `MR #58`) turning into Raft task chips.
- Aligned failed-send rows in Drafts with normal draft rows (tap to reopen/retry, long-press menu to delete).
- Improved error classification and guidance when an agent folder is unreachable or a migration cannot write to disk.
- Defaulted the Timezone picker in Settings → Language & Region to the device timezone instead of UTC when unset.
