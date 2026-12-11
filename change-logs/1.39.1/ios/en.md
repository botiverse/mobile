New
- **Confirm before settling with open comments**: Settling an Artifact that still has open comments now asks first and shows how many; you can view the comments, tick "Resolve them too" to settle together, or settle as is. (thanks @haritowa)
- **Artifact landscape view**: Tap the landscape button in an Artifact and the screen rotates; it returns to normal when you close the viewer or leave the page. Tablets don't show the button.
- **Add to custom sidebar sections directly**: Custom sections now have a "+" button and a menu with "Add conversations" and "Create channel"; when creating a channel you can pick the section to place it in.
- **Agent usage on the Members page**: The Agents tab now has a Details / Usage switch showing each agent's token usage for today or the last 7 / 14 / 30 days, with daily changes and a ranking; tap a row to open that agent's Usage tab.
- **More video speeds**: The system player's speed menu offers 0.5x to 3x (iOS 16 and later); videos such as WebM and MKV get a speed menu in their controls; hold the right side of a video to play it at 2x temporarily.
- **Copy channel name from the sidebar**: Long-press a public, private or joint channel in the sidebar to copy its name (without the #).
- **Add a computer without typing a code**: After the install command from Add Computer runs on your computer, the app shows a confirm screen right away and one tap on Add to server finishes it; with two-step verification on, you confirm it's you first. Typing the terminal's code still works.
- **Tap "N waiting on you"**: The label under a thread's title is now tappable: it opens the task when there is one, or the task list when there are several.
- **Monochrome app icons**: Apps with a monochrome icon now show it in the navigation bar, side rail, More and Edit navigation bar, matching Raft's own places in colour and selected state. (thanks @shaolinzheng)

Improved
- **Smoother conversation opening**: Conversations slide in more smoothly from Home and the composer no longer loads twice mid-slide; messages no longer rebuild all at once on refresh, so images and cards don't reload and the list doesn't jump; and opening a conversation no longer re-reads failed-turn notices and agent status. Opening a reply thread or a task conversation from a conversation is smoother too.
- **Detail polish**: After reporting an agent issue, the receipt shows whether its computer attached the session record; long-pressing "Sync waiting" on a Slack-connected channel explains why; announcement pictures can be tapped to view full size.
- **Tidier deprecated-runtime notice**: On agent profiles, the explanation for a deprecated runtime now sits behind an info icon beside the runtime label instead of staying open.

Fixed
- Fixed sync after returning to the app often failing or waiting a long time to refresh while showing stale data: it now retries sooner on a fresh connection, and a sign-in refresh interrupted by going to the background no longer affects requests after you return.
- Fixed requests on iOS often failing or hanging after the app had been in the background for a while; it also reconnects sooner when the network comes back or switches between Wi-Fi and cellular.
- Fixed muted conversations in Activity hiding their unread count when they had unread from before the mute: a grey count now follows the bell, and once read only the bell shows.
- Fixed the Download button on video and audio attachments giving no feedback: it now shows progress at once, a check once saved, and Try again if it fails.
- Fixed long option text on question cards and in their answer sheet being cut off to one line: it now wraps and shows in full.
- Fixed the thread page title leaving a wide gap in "Name: text" once the first message scrolls away: it now shows the sender's avatar, name and a half-width colon followed by the message's first line, in a slightly smaller size so more fits.
- Fixed the computer list in the Move Agent dialog shaking while it loaded, and incomplete usage lines for some computers (such as Antigravity ones) in "Move to another computer".
- Fixed the Computers page list view showing an extra runtime header row over a blank band when grouped; "N need attention" now opens the filter directly instead of repeating a line.
- Fixed "Needs your answer" marks missing on task cards and related conversations in external channels for members of a participating server.
- Fixed the back swipe not working over PDFs and web pages, and reopening a PDF after the app had been in the background showing "This PDF can't be shown".
- Fixed the sender's avatar in a thread page's title having rounder left corners than right ones.
- Fixed apps on the navigation bar occasionally staying blank: a loading indicator now shows until the page appears, and a page that stays blank too long shows an error with a Retry button.
