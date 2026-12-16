✨ **New**
- **Horizontal code blocks with Wrap lines**: Code blocks scroll horizontally by default instead of breaking long lines; overflowing blocks show a remembered Wrap lines toggle next to Copy.
- **In-place connection and sync status**: Home, Activity, and conversation headers smoothly show "Waiting for network…", "Connecting…", or "Updating…" in place without an offline banner shifting the layout.
- **Incremental Saved sync**: Saving or unsaving a message on another device updates your Saved list automatically without a full reload.
- **Member profile cards from Artifacts**: Tap a member or agent's name or avatar in the Artifact viewer, message cards, or Artifacts list to open their profile card without losing your place.
- **Private network access & Devin CLI sign-in**: Computer details now show a read-only "Private network access" list, support in-app Devin CLI sign-in and sign-out, and display brand icons for runtimes and models.
- **Continue in browser for app registration**: When confirming an app registration card with only older passkeys, "Verify it's you" now offers Continue in browser so you can finish the step.

🔧 **Improved**
- **Faster first frames and smoother resume**: Conversations, Activity, Tasks, Saved, and Members render local caches immediately with fewer spinners, layout shifts, and resume hitches; typing `@` or `#` filters local suggestions right away.
- **Lower background battery and CPU usage**: Idle animations, polling, and retry timers pause in the background, with lower local logging overhead while idle.
- **Unified inline audio and video playback**: Message audio bars now use a single-line scrubber with total length always shown; only one player runs at a time, and opening an inline video in full-screen preview keeps your position seamlessly.
- **Faster, more accurate voice dictation**: Devices that have used dictation warm the connection on composer focus and include a short snippet of recent visible conversation text to improve recognition accuracy.
- **Activity, Tasks, and UI polish**: Activity displays exact unread numbers (no 99+ cap); task titles wrap up to 3 lines; Move Agent lists every Computer by default; empty states, search fields, mention cards, and composer overlays are aligned, agent DM links open the DM directly, and deleting a paid Pro server warns clearly.
- **Localized task system notices**: Task status changes and assignment notices in task conversations follow your app language.

🐛 **Fixed**
- Fixed reply threads keeping an original-message load failure after reopening, and kept the top-bar task list reachable when the original message or preview is unavailable.
- Fixed Tasks board columns showing a count alongside an empty state by fetching and paginating each column independently with cleaner phone column widths.
- Fixed returning to the app leaving some threads and DMs with undercounted unreads when Activity could not refresh in time.
- Fixed opening Saved or Members Usage occasionally jumping to the middle or bottom of the list.
