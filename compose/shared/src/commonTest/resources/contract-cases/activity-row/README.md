# Activity row contract cases

The rules an Activity row is kept by between inbox answers, written once
as cases that web, the app (Kotlin Multiplatform) and the server run. Task:
#triage:#244 (the inbox redesign: snapshot + ordered events). Same format
family as [`../unread/`](../unread/README.md); this directory has its own
schema.

- **`position`**: the per-row position rule. A served row says what it has
  counted up to (its `latestActivitySeq`, P). The client applies live
  messages above P, ignores one it already applied, and re-reads **that one
  row** (`GET /api/channels/inbox?ids=<row>`, never the list) when a message
  at or below P was not applied by it, when an answer arrives after a commit
  order inversion, or when the row has no position.
- **`predicate`**: does a live message count as unread on its row for this
  viewer, and does it light the @.
- **`sync_inbox_row`**: how a GET /api/sync/changes `inbox_row` change
  (`SyncInboxRowChange`, inbox_row capability) applies to the held row. An
  upsert is an `answer` step (the same merge; its row may carry `readSeq`),
  a delete a `syncDelete` step. Shared: `applySyncInboxRowChange`. What the
  server sends when (the message arm holding a row, the cursor's message
  position) is server-only and pinned by
  `packages/server/src/routes/syncChanges.inboxRows.api.test.ts`
  (`sync_own_message_m_advances`, `sync_held_row_not_sent_m_stops` there).
- **`read_state_fold`**: how the read-state ledger's accepted state for the
  row's conversation becomes the row's read seq and Mark as Unread ceiling
  (slock#15307 ↔ mobile#4924). Each client folds it itself (web
  `inboxRowReadSeq.ts` `takeLedgerReadEvents`, the app's ledger); there is no
  shared function, so the shared check validates these cases and the client
  loaders run them. See [The fold rule](#the-fold-rule-read_state_fold).
- **`left_out`**: what an answer that leaves the row out does to it, after a
  live message on this client may have moved it forward
  (#raft-architecture:#66). Shared: `activityRowLeftOut`. See
  [The left-out rule](#the-left-out-rule-left_out).
- **`sync_inbox_pull`**: what an `inbox_row.v2` pull answer
  (`capabilities=inbox_row.v2`) or a bootstrap's first-window inbox answer does
  to the client's sync cursor, the rows it holds and its next request
  (#raft-architecture:#67, #68): `held`, the `rows_unavailable` backoff,
  `not_listed`, `historyCutoff`, `excludes`, `syncCursor`, `state: off`.
  Shared: `reduceInboxRowsPull` (`inboxRowsPull.ts`). Web and the app each
  consume v2 in their own store and pass these cases (Tenny c9436c2e: one
  contract, no shared core). What the server sends for them (`inboxRows`
  off / held / ok with `excludes`, `historyCutoff`, `not_listed` and when) is
  pinned by `packages/server/src/routes/syncChanges.inboxRowsV2.api.test.ts`,
  which checks each answer against the pull step of the case it feeds. See
  [The pull rule](#the-pull-rule-sync_inbox_pull).
- **`sync_inbox_stream_only`**: what the stream-only rule adds to it
  (#raft-architecture:#67 §6, server flag `activity_stream_only_v0`, stated
  on every v2 answer as `inboxRows.streamOnly`): the list read is a bootstrap
  only; the client's own triggers, pages, own actions, a filtered view and
  time passing (the no-answer watchdog) on its cursor, rows, totals and next
  request; the two lanes, what the client already knows shown before the row
  lane brings it, and the difference event when the answer comes. Shared:
  `reduceInboxRowsPull` too. See
  [The stream-only rule](#the-stream-only-rule-sync_inbox_stream_only).
- **`inplace_check`**: the in-place reconcile check
  (`activity:inplace_check`) a client records when a row re-read's answer
  comes, and above all when that answer is behind the row: which row is
  judged, the result's name, and whether the check is sampled. Telemetry
  only; the row itself follows the position rule. See
  [The in-place check rule](#the-in-place-check-rule-inplace_check).

Shared implementation: [`reduceActivityRow`](../../src/activityRowPosition.ts)
and [`activityLiveUnread`](../../src/activityUnreadPredicate.ts) in
`@botiverse/raft-shared`. Web applies them with the server flag
`inbox_row_position_v1` on (step 2, `packages/web/src/store/inboxRowPosition.ts`);
off, web keeps its earlier live patch.

Plain JSON, no dependencies: `case.schema.json` (JSON Schema 2020-12) and one
case per file in `cases/`.

## A case

```json
{
  "formatVersion": 1,
  "id": "reverse_commit_live_after_answer",
  "rule": "position",
  "title": "101 commits before 100; the answer at 101 misses 100, and live 100 arrives after it: re-read the row once",
  "status": "agreed",
  "given": { "row": { "unreadCount": 0, "hasMention": false, "position": "99", "mentionOnly": false } },
  "steps": [
    { "act": "answer", "row": { "unreadCount": 1, "hasMention": false, "position": "101", "mentionOnly": false } },
    { "act": "liveMessage", "seq": "100", "counts": true, "mentionsViewer": false },
    { "act": "answer", "row": { "unreadCount": 2, "hasMention": false, "position": "101", "mentionOnly": false } }
  ],
  "expect": { "row": { "unreadCount": 2, "position": "101" }, "reread": true }
}
```

| Field | Meaning |
| --- | --- |
| `formatVersion` | `1`. See [Versioning](#versioning). |
| `id` | The file name without `.json`, `snake_case`. Predicate cases start with `predicate_`. |
| `rule` | `position`, `predicate`, `sync_inbox_row`, `read_state_fold`, `left_out`, `sync_inbox_pull`, `sync_inbox_stream_only`, `joint_live` or `inplace_check`. |
| `title`, `why` | What the case says, and why the rule is so. |
| `status` | `agreed`, or `pending-product-decision`: not agreed between the sides yet (see [Not agreed yet](#not-agreed-yet)). |
| `sources` | Where web / app / server implement it today. Documentation only. |
| `knownGaps` | An agreed rule a side does not follow yet: `{client, reason, followUp}` (`client`: `web`, `app`, `server`). That side skips the case and reports the reason. |
| `given` | `position`, `sync_inbox_row`, `read_state_fold`, `left_out`, `inplace_check`, `joint_live` (with `messageId`): `row`, the row as its last answer delivered it (nothing applied yet). `predicate`: `viewer {type, id}`, `scope`, `message`. `sync_inbox_pull`: `session {cursor, rows, totals?}`, the client's cursor (`null`: none yet) and the rows it holds. `sync_inbox_stream_only`: the same, plus `streamOnly?` (the latest answer said true; absent: false), `loadedThrough?` (where the loaded pages end, an activity time; absent or `null`: the end of the list) and `received?` (the row ids received from the stream or the bootstrap since the last bootstrap). |
| `steps` | `position`, `sync_inbox_row`, `read_state_fold`, `left_out`, `sync_inbox_pull`, `sync_inbox_stream_only`, `joint_live`, `inplace_check` (`liveMessage`, `answer`, `read`, `localRead`): acts in order. `predicate`: always `[]`. |
| `checkpoints` | `position`, `sync_inbox_row`, `left_out`: `{afterStep (1-based), row?, reread?}`; `sync_inbox_row` and `left_out` also `removed?`. `read_state_fold`: `{afterStep, row?, events?}`. `joint_live`: `{afterStep, row?, reread?}`. `sync_inbox_pull`, `sync_inbox_stream_only`: `{afterStep, session}`. `inplace_check`: `{afterStep, row?, checks?}`. |
| `expect` | `position`: `{row?, reread}`. `sync_inbox_row`, `left_out`: `{row?, reread, removed?}`. `read_state_fold`: `{row?}`. `joint_live`: `{row, reread?}` (`reread`: a live message was placed for a re-read). `predicate`: `{verdict}`. `sync_inbox_pull`, `sync_inbox_stream_only`: `{session}`. `inplace_check`: `{row?, checks}` (`checks`: the last step's). |
| `decision` | Pending cases only: `{question, owner, candidates[]}`. |

### The row (`given.row`, an `answer`'s `row`)

`{unreadCount, hasMention, position, mentionOnly, readSeq?}`: the served row's unread
inputs. `position` is its `latestActivitySeq`, or `null` when the server could
not pair it with the row's latest message: such a row takes no live patch.
`readSeq` (optional, an answer's row): the read position served with it (the
row's `maxReadSeq`); merged as a read is, so the row keeps the higher read seq
and a Mark as Unread ceiling still holds. `messageId` (`joint_live` only, required
there; also in an expected `row`): the row's latest message (a thread's
`latestActivityMessageId`, a channel or DM's `lastMessageId`). `messageAt`
(`joint_live` only, required there, `null`: unknown; also in an expected `row`):
that message's server-stored createdAt (a channel or DM's `lastMessageAt`, a
thread's `lastActivityAt`). `replyCount` (`joint_live` only, optional): a thread
row's reply count; absent, a channel or DM row.

### Seqs are decimal strings

Every seq in a case (a row's `position`, a `liveMessage`'s or a `read`'s
`seq`, an expected `position`) is a canonical decimal string
(`^(0|[1-9][0-9]*)$`), as the server sends `latestActivitySeq`.
`messages.seq` is a 64-bit bigserial, and a floating-point number loses
precision past 2^53. Loaders keep seqs as strings or exact 64-bit integers
(BigInt, Kotlin `Long`) and compare them exactly, never as `Number`/`Double`.
`seq_above_2_53` (9007199254740993 vs 9007199254740992) fails a float
compare. The shared reducer takes and returns decimal strings and compares
them with `compareActivityRowSeq`. A
`mentionOnly` row (a mention with nothing else unread) has the highest
mention seq as its position.

### Acts (`position`)

`act` is the discriminator (kotlinx.serialization: `classDiscriminator = "act"`).

| Act | Fields | Meaning |
| --- | --- | --- |
| `liveMessage` | `seq`, `counts` (`true`/`false`/`null`), `mentionsViewer`, `messageId` and `createdAt` (`joint_live` only, required there; `createdAt` `null`: the event has none) | A live message of the row's conversation arrives, with the predicate's verdict for it. `counts: null` = it cannot be judged (re-read the row). |
| `answer` | `row` | An inbox answer with this row arrives (a list read or a single-row re-read). |
| `read` | `seq` | The viewer's read up to `seq` is applied (a persisted read, a read change's `refSeq`). |
| `localRead` | `seq`, `messageId?` (`joint_live` only) | position, `joint_live` and `inplace_check` only: a read made here, not yet persisted (a local read hold). It covers the applied seqs at or below seq and never a live message above it. A loader without a local hold applies it as read. `joint_live`: the read of the message the row shows, held by its id (`seq` is display only). |
| `markUnread` | none | The viewer marks the conversation unread (the read cursor moves back). |
| `recount` | `seq`, `throughSeq`, `unreadCount`, `hasMention` | position only: the client re-counts the conversation from its loaded messages under the read cursor it holds (web: a read-state projection after a message load, a live message or a gap sync) and would raise the row shown read. Judged by `seq`, the newest message it COUNTED: at or below the row's read seq the row stays read; past it, the row takes the re-count's unread and @. `throughSeq`, the newest message it LOADED (a quiet line, the viewer's own), is never compared. Only the raise of a row shown read is this act's. A loader that does not re-count from loaded messages (the app) skips it. |
| `syncDelete` | `position` (seq or `null`), `reason` (`done`/`left`/`not_listed`) | `sync_inbox_row` only: an `inbox_row` delete arrives. |
| `leftOut` | `by` (`firstWindow`/`rowRead`) | `left_out` only: an answer that leaves the row out arrives: a first-window list answer (offset 0), or a single-row re-read asked for this row that the client accepts as decisive (rule `left_out` 3: after its retries while the view may be behind). |
| `readState` | `readStateVersion`, `maxReadSeq`, `markedUnread?` (only `true`) | `read_state_fold` only: the ledger is offered this read state (a `read_state:updated`, a sync read change, a served row's `readState`); a version at or below the one held is stale. Then the fold runs. |
| `readStateGone` | none | `read_state_fold` only: the ledger holds no read state for the conversation any more (a served row's `readState` absent: the cursor row was deleted, e.g. access lost). Then the fold runs. |
| `pull` | `cursor`, `inboxRows? {version: 2, state, excludes?, streamOnly?}`, `changes`, `inboxReset? {reason}`, `retryAfterMs?`, `historyCutoff?`, `inboxTotals?`, `logSeq?`, `totalsPending? {from, retryAfterMs}` | `sync_inbox_pull` and `sync_inbox_stream_only` only: a v2 pull answer arrives (stream-only: the row lane's). One step is the whole pull: every page of it (`hasMore`), judged after the last. `changes` are its `inbox_row` changes in order: an upsert is a pull row with `op: "upsert"`, a delete `{op: "delete", id, position, reason}`. Other entities are not modelled. `streamOnly`: the server's `activity_stream_only_v0` for the viewer (absent: false). `logSeq` (stream-only): the highest `seq` of all its changes, whatever their entity; absent: it had none, or the case does not need it. `totalsPending` (stream-only): the totals this pull asked for wait for their position (rule 8). |
| `snapshot` | `syncCursor` (cursor or `null`), `retryAfterMs?`, `rows`, `totals?`, `hasMore?` | `sync_inbox_pull` and `sync_inbox_stream_only` only: a bootstrap's first-window inbox answer (offset 0) arrives. `hasMore` (stream-only): the list goes on past it; absent: it ends here. |
| `snapshotSent` | none | `sync_inbox_stream_only` only: a bootstrap's first-window read goes out; its answer is the next `snapshot`. Left out: it went out just before its answer. |
| `logPull` | `cursor`, `changes` | `sync_inbox_stream_only` only: a log-lane answer arrives (a pull without inbox_row.v2), with only the changes the row lane needs to know of: `{entity: "conversation", id, seq}`, `{entity: "scope", op: "removed", id, seq}`, `{entity: "channel", op: "delete", id, seq}`. The log lane applies every other entity itself; that is not modelled. |
| `knownRead` | `id`, `seq` | `sync_inbox_stream_only` only: a read of that row up to `seq` that the client knows: one made on another device (from the log lane or the socket, once the fold took it), or the viewer's own below what the row shows. The viewer's own read of all the row shows is `ownAction` `markRead`. |
| `snapshotFailed` | none | `sync_inbox_pull` and `sync_inbox_stream_only` only: a bootstrap's first-window read fails. |
| `excludedRow` | `id`, `row` (with its `kind`; `null`: no longer listed) | `sync_inbox_stream_only` only: a row the pull excludes, as the client now shows it by its own rule: its list read answered, a read the client knows, or a live message on a held joint row (then not also a `liveUnread`). |
| `pullSent` | none | `sync_inbox_stream_only` only: a row-lane pull goes out, with the `totalsFrom` the rule gives it at that time. Its answer is the next `pull` or `pullFailed`. Left out: it was sent without `totalsFrom`. |
| `page` | `rows`, `hasMore?` | `sync_inbox_stream_only` only: a later page (offset > 0) of the All list arrives. |
| `trigger` | `trigger` (`socket`/`reconnect`/`foreground`) | `sync_inbox_stream_only` only: something asks for a pull. |
| `wait` | `ms` | `sync_inbox_stream_only` and `joint_live` only: time passes with nothing else happening. The cases' only clock. |
| `pullFailed` | none | `sync_inbox_stream_only` only: a pull gets no answer at all (network error, timeout, 5xx). |
| `liveUnread` | `id`, `seq?`, `kind?` (`joint`), `counts?`, `mentionsViewer?`, `moves?`, `at?` | `sync_inbox_stream_only` only: a live message arrives for that row, with the predicate's verdict as on a `liveMessage` (absent: it counts, no mention, it moves the row) and its createdAt (`at`). `seq`: the message's seq as the socket event carries it; with it the message applies to the held row at once (rule 12), and a pull answer is then expected to reflect it (rule 10). `kind`: the message's conversation is one the pull excludes (joint), its row held or not: no expected seq. |
| `ownAction` | `action` (`markRead`/`done`/`markAllRead`), `id` (not for `markAllRead`) | `sync_inbox_stream_only` only: the viewer's own action, applied at once. |
| `ownActionAccepted` | `action`, `id` (as `ownAction`) | `sync_inbox_stream_only` only: the server accepted that action. Only for a joint row, and for `markAllRead` once the server has applied it, does it do anything (rule 8, totals asked for). |
| `ownActionFailed` | `action`, `id` (as `ownAction`) | `sync_inbox_stream_only` only: that action failed. |
| `filteredList` | `ids` | `sync_inbox_stream_only` only: a filtered view's own list answer (its entry read or a re-read) arrives with the rows it shows. |
| `leaveFilteredView` | none | `sync_inbox_stream_only` only: back to All. |

The rule, in full (design doc "Fact 1"):

1. Live `seq > P` and not applied: apply it (count it if `counts`; a mention
   lights the @). An applied `seq` lower than one already applied since the
   last answer is an **inversion**.
2. Live `seq > P` already applied: ignore it (the same message again).
3. Live `seq <= P`: re-read the row (it may have committed after a higher seq).
   Since the applied set resets on every answer, a copy of a seq an answer
   already covered also re-reads (`duplicate_covered_by_answer_rereads`).
4. A row with `position: null`: every live message re-reads it.
5. An answer at `Pa < P`: keep the row. Otherwise take the answer and apply
   again the seqs applied above `Pa`; those at or below `Pa` are trusted as
   counted in it, unless an inversion was seen: then re-read the row. An
   older answer is kept out whether or not a live message came first
   (`older_answer_kept`, `older_answer_kept_no_live`).
6. A mention-only row: a counted message above it, a counted mention
   included, makes it a normal unread row; a mention that does not count (a
   muted conversation) lights the @ and keeps it mention-only.
7. A read at or past the shown position clears the unread and @. A read below
   it, on a mention-only row, or on a row without a position, re-reads the row.
   Either way the applied seqs at or below the read no longer count, so an
   answer below them does not count them again (`read_then_answer_below_applied`).
   A read covers only what is at or below it: an answer with a message past
   the read keeps its unread (`read_covers_only_its_activity`, #15049).
   The row keeps the highest seq read (its **read seq**, raised by every read
   or read ack, never lowered by an older one, and kept across answers). An
   answer at a position at or below the read seq counted only read messages
   (the server computed it before the read reached it): its unread and @ are
   dropped (`answer_before_read_lands`, `answer_before_read_lands_no_live`).
   A mention-only answer is taken as it is: its @ does not follow the read
   cursor on every server path (`answer_mention_only_after_read_keeps_at`).
   A Mark as Unread clears the read seq and keeps it as a ceiling: a read at
   or below the ceiling (a late ack of a read from before the mark) does not
   raise the read seq; a read above it lifts the ceiling and records as usual
   (`mark_unread_then_late_read_ack`).
   A live message at or below the read seq (a read from another device
   reached this client before the message did) is read: applied as rule 1
   says (it moves the row, a repeat of it is ignored) but it does not count
   or light the @, the read seq included (`live_at_or_below_read_seq_read_first`,
   `live_at_or_below_read_seq_equal`). Only the read seq does this, never a
   Mark as Unread's ceiling: after a mark, a late message counts
   (`live_at_or_below_read_seq_after_mark_unread_counts`).

8. A live message with `moves: false` (past a channel or DM mute) does not
   move the row: RisingWave keeps it at its last message before the mute.
   Without a mention of the viewer it changes nothing and re-reads nothing
   (`muted_message_leaves_row`). A mention lights the @ and is applied
   without becoming the shown position, so an answer behind it keeps the @
   and a read past it clears it (`muted_mention_lights_without_moving`); on a
   mention-only row it moves the row as rule 6 says. `moves` is absent (true)
   on every other step.

### The sync rule (`sync_inbox_row`)

1. An upsert is an answer (rule 5): ignored only when its position is below
   the row's delivered position; an equal one replaces
   (`sync_upsert_equal_position_replaces`, `sync_upsert_below_ignored`). The
   read seq is the higher of the row's and the upsert's `readSeq`, so what the
   upsert counts at or below it stays read.
2. A delete applies when its `position` is `null` (`left`:
   `sync_delete_left_unconditional`) or at or past the position the row shows
   (a live message applied above its answer included); below it, a newer
   message brought the row back and it is kept
   (`sync_delete_done_below_activity_kept`).
3. The server sends at most one change per row id per response, so a client
   never has to order an upsert against a delete of the same row.
4. `not_listed` (`inbox_row.v2` only, `position` always `null`): the row is
   not listed for the viewer any more for a reason with no change of its own
   (unfollow, an undone Done, a task deleted or moved, a thread or task row
   under a channel the viewer lost). It applies as `left`: removed whatever it
   shows (`sync_delete_not_listed_removed`).

### The pull rule (`sync_inbox_pull`)

Contract: #raft-architecture:#67 §0–4 (totals, §4: rule 9). Every v2 answer states what it served in `inboxRows`. A pull row is
`{id, kind?, activityAt, position, unreadCount?, hasMention?, mentionOnly?}`:
`kind` (`joint`/`object`) marks a row a pull may not speak for, `activityAt`
its latest activity time. Per row the pull applies `sync_inbox_row` (an upsert
is an answer, a delete as rule 2 and 4); a row's activity time only moves
forward.

1. **`held`**: the server could not read the rows. Keep the cursor (it
   returns `since` unchanged with no changes; a held answer whose cursor
   differs is still kept at the cursor held) and the rows; pull again after
   `retryAfterMs`; read no list (`pull_held_keeps_cursor`).
2. **`inboxReset: rows_unavailable`** (past the 30 s hold): keep showing the
   rows held and bootstrap with backoff: at once (or after `retryAfterMs` if
   the answer has one), then 5 s, 15 s, 60 s, capped at 60 s
   (`INBOX_ROWS_BOOTSTRAP_BACKOFF_MS`). A successful bootstrap starts the
   backoff over (`pull_rows_unavailable_keeps_rows_and_backs_off`,
   `pull_rows_unavailable_waits_retry_after`). Any other reset bootstraps after
   `retryAfterMs` (or at once) as before.
3. **`not_listed`** in a pull removes that row and leaves the others
   (`pull_not_listed_delete_removes_row`).
4. **`historyCutoff`**: drop the rows the answer speaks for whose activity time
   is before it; a row at the cutoff stays. A row ageing out of the window
   gets no change of its own, so the client applies the window by time
   (`pull_history_cutoff_drops_older_rows`).
5. **`excludes: ["joint", "object"]`**: the answer says nothing about those
   rows. They stay as the client's list reads left them (`activity:changed`
   for objects, the joint triggers), and the history cutoff does not drop them
   either (`pull_excludes_keeps_joint_and_object_rows`).
6. **`syncCursor`** (a bootstrap: cold start, manual refresh, `inboxReset`):
   the first-window read sends `since=` the cursor the client holds (none on
   a cold start; `next.since`). The server answers `syncCursor` = the older of
   `since` and its own position H, compared part by part (with no `since`, H;
   a `since` it cannot parse or from another epoch: `null` with
   `retryAfterMs`, never H alone). Take it as it is and pull at once. Held
   cursor older than H: the pull resumes from it, so the other entities'
   changes after it are not skipped
   (`snapshot_since_held_cursor_older_resumes_from_it`). H older: the pull
   replays changes already applied, harmlessly
   (`snapshot_since_server_position_older_replay_harmless`). `null`: read the
   first window again after `retryAfterMs`; never take a cursor first and
   read the list second (`snapshot_null_sync_cursor_rereads_first_window`).
   Absent (a server before v2): the v1 loop.
7. **The cursor may be older than the content, never newer.** A pull from a
   snapshot's cursor may re-send a row the snapshot holds; a whole-row upsert
   merged by position makes it harmless: an older one is ignored, an equal one
   replaces (`snapshot_cursor_older_than_content_redelivery_harmless`).
8. **`state: off`**: the flag is off for this viewer. Keep the rows in list
   mode; the cursor goes on for the other entities. The flag is turned on per
   server while clients are open, so ask the capability again on every
   bootstrap (cold start, manual refresh, reconnect: a snapshot in list mode
   is followed by a pull at once) and otherwise no more often than every
   10 minutes (`INBOX_ROWS_LIST_MODE_RECHECK_MS`); the other pulls leave it out
   (`pull_state_off_list_mode`). An `ok` answer in list mode switches back to
   sync and bootstraps, since the rows came from list reads
   (`pull_state_ok_after_off_bootstraps`).
9. **`inboxTotals`** (§4, Tenny 547281f9 option (i)): the viewer's totals for
   All (`totalCount`, `totalUnreadCount`, `activeUnreadCount`, `groups`,
   `objectCount`, `objectUnreadCount`), at the answer's cursor or later, never
   earlier. A pull with at least one `inbox_row` change carries them; any other,
   and a held answer, does not (a first window's own counts cover the
   bootstrap, so the pull after it has nothing to add).
   Replace the client's totals with them as they are: no arithmetic from the
   changes applied, no list read to correct them
   (`pull_totals_replace_local_totals`). A pull without them, and a held
   answer, keep the client's (`pull_without_totals_keeps_totals`). A first
   window's own counts replace them too, and a later pull's newer totals
   then replace those (`snapshot_totals_then_bootstrap_pull_totals`). Between
   pulls a live message may move the shown count by one; the next totals
   overwrite it. Filtered views keep the counts of their own list read. In
   list mode the list reads own the totals.

How a first window merges with the rows it leaves out is the list rule
(`left_out`), not this one: here a snapshot's rows apply as answers and none
is removed. `next` is what the client asks next (`pull` from `cursor`,
`snapshot` with `since`, or `none`: the next event or the usual schedule
pulls), after `afterMs`; the cases have no clock. In list mode `pull` is the
pull that asks the capability again.

### The stream-only rule (`sync_inbox_stream_only`)

Contract: #raft-architecture:#67 §6 and §6.2c (Tenny 0591334c, 1d798247,
305d82f7, daef4b18). The server states its flag `activity_stream_only_v0` on
every v2 answer, per viewer, as `inboxRows.streamOnly` (absent: false). The
client follows this rule only while the latest answer says true **and** its
state is `ok` or `held` (in sync mode); otherwise the pull rule above with
today's list triggers. With it, the list read is a bootstrap only, plus
paging and a filtered view's own list. Shared: `reduceInboxRowsPull`
(`inboxStreamOnly`), constants in `inboxRowsPull.ts`.

1. **The switch** (§6.0). `streamOnly` true → false, or the state going
   `off`: back to list mode at once, with one first-window read (a bootstrap,
   `since=` the cursor held) and every one of today's triggers back on; the
   rows stay shown until it answers (`stream_only_flag_off_returns_to_list_mode`,
   `stream_only_pull_state_off_returns_to_list_mode`). false → true: take a
   snapshot, then follow this rule (the same case, step 6). `off` with
   `streamOnly: true` stays list mode (`stream_only_off_state_stays_list_mode`).
2. **Pull, never a list read.** A socket event, a reconnect, the foreground,
   a log-lane `conversation` change and a row the position rule would re-read
   (rule 14) pull the row lane at once (`stream_only_reconnect_pulls_no_list_read`;
   after a held answer, below; while pulls fail, rule 6); with nothing
   new the client still pulls every 60 s (`INBOX_STREAM_ONLY_FLOOR_PULL_MS`;
   the app: only in the foreground with Activity visible, at once on return).
   **A reconnect after a lost connection** (Tenny 28f7c71c) asks for its pull
   after a uniform 0 to `INBOX_STREAM_ONLY_LOST_CONNECTION_PULL_SPREAD_MS`
   (10 s), once per reconnect: a crash or full restart drops every client of a
   task within a second, and each retries about a second later. Lost: the
   transport closed, failed or stopped answering under the socket (web:
   socket.io's disconnect reason `transport close`, `ping timeout`,
   `transport error`, `parse error`; a drain's transport close is one too). A
   clean close (the server closed the socket, `io server disconnect`, after
   which the client already waits 1–5 s to reconnect) pulls at once, as does
   the foreground. A pull sent during the wait (the foreground, a socket
   event) stands for the reconnect's: none follows when the wait ends. The
   reconnect's reads of the excluded rows (below) do not wait for it. The
   wait comes before the `trigger` step, so the cases (which have no socket)
   are unchanged.
   A `held` pull keeps cursor, rows and totals and pulls after `retryAfterMs`
   (`stream_only_held_keeps_rows_and_totals_no_list_read`). **Until then
   nothing here pulls sooner** (Tenny b98d3dbe): not a socket event, the log
   lane, an ask for totals (it goes with that pull) or a first window read
   meanwhile. A reconnect or the foreground pulls once at once; if that one
   fails, the next waits for the later of the held time and rule 6's step. An
   `ok` answer ends the wait (`stream_only_held_waits_for_retry_after`).
   **The rows the pull excludes** (joint, object) are read alone, never from
   the first window (Tenny b98d3dbe, 3c99d26e). After a reconnect both kinds
   are read, **whatever the client holds** (Tenny ff1571e2, 1deb2ef6): a
   conversation whose first row came meanwhile is held by no one, and that a
   viewer has no such row is the server's answer, never the client's guess.
   The joint rows in one read of theirs (`GET /channels/inbox?scope=joint`:
   the viewer's joint channels and the threads and tasks under them,
   `{items, hasMore}`, newest first), the object rows in one of theirs
   (`?scope=artifacts`, the one app that has any), which is also what
   `activity:changed` asks for. One reconnect reads each once. A joint row a
   live message asks for is still read by id (`?ids=`).
   A held joint row the joint answer leaves out: with `hasMore` and no newer
   than the answer's last row, it may be past it and stays as it is; else it
   is asked for by id, and only that read says it is gone
   (`inboxJointRowsLeftOut`). A server that does not know `scope=joint`
   answers the whole first window: its joint rows are taken, nothing else of
   it, and no other row is dropped. That costs a first window per
   reconnecting client, so the client never checks for `scope=joint`; the
   rule is on the flag instead (Tenny 11082b88): `activity_stream_only_v0`
   is turned on only where the server runs a release that carries
   `scope=joint` (slock#19657), and if a server is rolled back below that
   release the flag goes off first. The object list has no joint row, so it
   neither drops one nor asks for it; its conversation totals (0) are never
   taken; its `hasMore` bounds object rows only. A page not visible reads
   nothing. Shared: `INBOX_EXCLUDED_READS_AFTER_A_GAP`
   (`stream_only_reconnect_reads_excluded_rows_alone`).
3. **A gap is only what the server says** (§6.1): `inboxReset` keeps the rows
   shown and bootstraps with `since=` the cursor held
   (`stream_only_reset_bootstraps_with_held_since`).
4. **A bootstrap keeps only the first window** (§6.2c (b)): the loaded pages
   beyond it are dropped and read again when scrolled to, and the received
   keys (rule 7) are cleared (`stream_only_bootstrap_drops_loaded_tail`).
5. **`syncCursor: null`** (§6.1, §6.2c (c)): show the rows, re-read the first
   window after the longer of `retryAfterMs` and the backoff step (5 s, 15 s,
   60 s, capped; reset by a non-null answer)
   (`stream_only_null_cursor_rereads_first_window_with_backoff`). Meanwhile
   pulls go on from the cursor held and their changes and totals apply, but
   the client is not caught up (`caughtUp: false`) and each re-read sends the
   cursor it holds then (`stream_only_null_cursor_pulls_other_entities_keeps_rereading`).
6. **No answer at all** (§6.0, §6.2c (d), §6.5 (4)): 30 s
   (`INBOX_ROWS_HELD_BOUND_MS`) with no pull answer, counted from the first
   pull without one, is `rows_unavailable`: keep the rows, bootstrap with the
   §2 backoff (`stream_only_no_answer_past_held_bound_is_rows_unavailable`,
   `stream_only_outage_bootstraps_30s_after_its_first_failed_pull`). So one
   failed pull after a quiet minute reads no list
   (`stream_only_failed_pull_after_a_quiet_minute_reads_no_list`). An `ok` or a
   held answer ends the 30 s (`stream_only_held_resets_no_answer_watchdog`), a
   first window does not. Within the bound a failed
   pull is retried as a pull. **Failed pulls back off** (§6.5 (3), Tenny
   7c5f878f): 5 s, 15 s, then every 60 s, counted apart from the first window's
   backoff, and within the bound never later than the bound. Only a pull
   answered `ok` starts them over, not a first window, a held answer or an
   error; a held answer still says when to pull next. A first window that
   answers while pulls fail is followed by a pull after that step, not at
   once. Meanwhile nothing on the page pulls sooner (a socket event, the log
   lane, an ask for totals); a reconnect or the foreground does, and starts
   nothing over
   (`stream_only_failing_pulls_back_off_first_windows_do_not_reset`,
   `stream_only_only_an_ok_pull_resets_the_failure_backoff`).
7. **Pages** (§6.2b). A stream upsert for a row sorting after the loaded
   pages (older activity than `loadedThrough`) is held, not shown, until a
   page reaches it; one with new activity inside them is shown at once
   (`stream_only_upsert_beyond_loaded_pages_held_until_paged`). A page never
   overwrites a row received from the stream or the bootstrap since the last
   bootstrap, even one whose page copy is newer, and never brings back one the
   stream deleted; any other page row is added
   (`stream_only_page_never_overwrites_stream_row`,
   `stream_only_page_never_resurrects_deleted_row`).
8. **Totals** (§6.2). The shown totals are the last `inboxTotals`, whole; a
   pull without them and a held one keep them
   (`stream_only_totals_absent_keeps_last`). Only two local moves: a counted
   live message nudges `totalUnreadCount`, and only it, up by one (rule 12: with
   the row's own +1 when it is on a held row;
   `stream_only_live_nudge_overwritten_by_totals`), and the viewer's own
   action moves the totals and its group's counts by that row's contribution
   (Mark read: its unread off `totalUnreadCount`, `activeUnreadCount` and its
   group's `unreadCount`; Done: also one off `totalCount` and its group's
   `count`; a live message no answer has counted yet comes off
   `totalUnreadCount` only), rolled back exactly on failure with no list read,
   the live messages since kept
   (`stream_only_own_action_and_live_messages_together`,
   `stream_only_own_mark_read_adjusts_totals_until_next_totals`,
   `stream_only_own_action_failure_rolls_back`). Mark all read sets
   `totalUnreadCount`, `activeUnreadCount` and every group's `unreadCount`
   to 0 and reads the rows the stream covers; excluded (joint, object) rows
   stay as they are (`stream_only_mark_all_read_zeroes_until_next_totals`).
   **From then on no `inboxTotals` are taken** (#raft-architecture:#115): they
   may be from before the write. Live messages still nudge. Once the server has
   applied it (`ownActionAccepted`: after a 202, when its read mutation is
   settled, not when the 202 came), the next row-lane pull asks for totals as
   below, and the answer that ends an ask sent since then replaces the shown
   ones; totals beside `totalsPending` do not
   (`stream_only_mark_all_read_takes_no_totals_until_its_own`). An ask that ends
   without totals, or a bootstrap, ends the wait too. A failure goes back to the
   newest totals not taken, and then asks for totals
   (`stream_only_mark_all_read_failed_goes_back_to_newest_totals`).
   **A joint row** is not in the stream, so its own change moves the badge with
   it (`excludedRow`, Tenny 541e4e04): when a held joint row's unread changes
   here, by a read the client knows or by its own list read,
   `totalUnreadCount`, and only it, moves by the difference in the same step
   (`stream_only_joint_row_read_moves_badge`,
   `stream_only_joint_row_list_read_moves_badge`). A joint row first held, and
   any object row (counted in `objectCount` and `objectUnreadCount`), moves
   nothing. A held joint row's live message is an `excludedRow` too, with the
   row's new unread; a `liveUnread` for it moves the badge alone, so a client
   sends one of the two.
   **Totals asked for** (Tenny a2bb5866). A joint row and `inboxTotals` have no
   order between them: totals that already have the change count it twice, older
   ones put it back. So after a joint row's unread changed here for any reason,
   the next row-lane pull adds `totalsFrom=now`: the server then sends
   `inboxTotals` even with no row change, counted with everything committed
   before the request, and that answer is final
   (`stream_only_joint_read_already_in_totals_asks_again`,
   `stream_only_joint_read_then_older_totals_asks_again`). A live message for a
   joint row not held counts too, though only the badge moved
   (`stream_only_joint_live_message_asks_for_totals`). The viewer's own action
   on a joint row asks once the server accepted it (`ownActionAccepted`).
   The read model is behind a position taken just now, so the answer to `now`
   is a normal one (its rows, their totals, `held`, `retryAfterMs`: as without
   the ask) plus `totalsPending {from, retryAfterMs}`: the client repeats the
   ask with `totalsFrom=<from>` (opaque) on its next pull at or after that
   time. Totals that come with rows meanwhile are shown and do not end the ask,
   nor does any answer to a pull that carried no `totalsFrom`
   (`stream_only_asked_totals_pending_rows_go_on`). An answer to a pull that
   carried it without `totalsPending` ends it: with the asked `inboxTotals`,
   which replace the shown ones whole (a joint row's move made meanwhile too;
   only a stream row's live message no answer has yet stays on top, rule 15),
   or with nothing, from an older server, and the next `inboxTotals` decide
   (`stream_only_asked_totals_ignored_by_old_server`). At most 6 repeats
   (`INBOX_TOTALS_ASK_REPEATS`; the server gives the delays, the client
   counts): still pending after the last, the client keeps what it shows and
   asks at the next joint change (`stream_only_asked_totals_stop_after_6_repeats`).
   With no answer, or when a bootstrap drops it, the ask is sent again as it
   was. One ask at a time and 5 s between two starts (`INBOX_TOTALS_ASK_GAP_MS`;
   a repeat is no start), the first at once; changes meanwhile are covered by
   one more with `now` after it (`stream_only_asked_totals_one_at_a_time_5s_apart`).
   Shared: `next.totalsFrom`, and `inboxPullTotalsFrom` for a pull sent for
   another reason.
   **An object row's** own Mark read or Done moves only `objectUnreadCount`
   (by one, if it was unread: it counts rows, not their events) and, for Done,
   `objectCount` by one
   (`stream_only_own_action_on_object_row_moves_object_counts`).
   The next `inboxTotals` overwrite every local move. A row ageing out of the
   history window is dropped, but the totals keep counting it until the next
   `inboxTotals`: a known, accepted gap a client must not fix locally
   (`stream_only_history_cutoff_totals_wait_for_pull`, `knownGaps` client
   `server`).
9. **A filtered view** (§6.2c (e)): its entry read is its list; rows it shows
   follow the stream (a delete takes one out); a stream upsert of a row it does
   not show re-reads its list, at most once every 5 s from its last read
   (`INBOX_FILTERED_VIEW_REREAD_MS`); back to All reads nothing, since All kept
   following the stream (`stream_only_filtered_view_rereads_on_unseen_row_5s`).
10. **A pull before the row's change** (§6.5 (15), Tenny 9b4a2726). A socket
    message event carries its `seq` and conversation (`liveUnread` with `seq`);
    the client keeps, per conversation, the highest such seq not yet reflected.
    A pull answer reflects it when it carries an upsert for that row with
    `position` (`latestActivitySeq`) at or past it, or the row held has reached
    it. An `ok` answer that does not pulls again after 1 s, 2 s, then 4 s
    (`INBOX_STREAM_ONLY_REPULL_MS`, three tries, separate from the §2 backoff),
    then stops (rule 15) and leaves it to the next socket event or the 60 s
    floor. Until then the message stays on its row and on top of each
    `inboxTotals`, so older totals do not take the badge back down. A `held`
    answer, an `ok` one with `retryAfterMs` (the server is not done: pull again
    then, however often; `stream_only_ok_with_retry_after_spends_no_try`), and
    pulls while a first window owes a `syncCursor`, spend no try; a bootstrap starts the expectations over
    (`stream_only_pull_before_row_change_repulls_and_keeps_nudge`). A row the
    pull excludes (joint, object: held with its `kind`) never sets an expected
    seq: the stream never brings it, and its position and the message's seq are
    in two sequences (Tenny, #67 03bfa492; same case, row `j`). Nor does a
    socket message the client knows is a joint conversation's before it holds
    the row (`liveUnread` with `kind: "joint"`, from the message's
    conversation; row `k`). A `liveUnread` with no `kind` for a row not held is
    a covered conversation's: expected as before.
11. **Two lanes** (§6.0b, Tenny 5b8b52ff). The **log lane** pulls without
    inbox_row.v2, on a cursor of its own (`logCursor`), and applies every
    other entity at once. The **row lane** pulls with it, on `cursor`, and
    takes only the `inbox_row` changes, `inboxTotals`, `inboxRows`,
    `inboxReset`, `historyCutoff` and `retryAfterMs` (and how far it has got:
    `logSeq`). Neither waits for the other, retries because of it, or moves its
    cursor; a first window's `syncCursor` (and `since=`) is the row lane's. One
    thing is required between them: **every `conversation` change, `channel`
    delete and channel `scope` removed in the log lane MUST ask for a row-lane
    pull at once** (rule 13's healing rests on it). All
    the rules above are the row lane's
    (`stream_only_lanes_do_not_move_each_other`). The read model may stop the
    row lane for seconds: what the client already knows shows at once (12, 13),
    what only the server can tell waits (a row not held, the totals, the rest
    of a partial read).
12. **A live message of a held row shows at once** (§6.5 (5), Tenny aab67081),
    the viewer's own included, by the position rule as it is: the row takes its
    position and time (so its place), +1 if it counts, the @. The badge moves
    by the row's own +1, never one without the other
    (`stream_only_live_message_applies_to_held_row_at_once`). The row's group,
    `activeUnreadCount` and the group counts wait for `inboxTotals`. For a row
    not held no row is made up: only the nudge, until the stream brings it
    (`stream_only_live_message_row_not_held_waits_for_stream`). An answer at or
    past the row's last one stands, with the live messages it does not have on
    top; an older one is ignored. A `done` hold (`done_frontier_hold`) reads
    only the row and its frontier, which a row-lane upsert carries as a list
    answer does, so it applies to these answers as it is.
13. **A read the client knows shows at once** too; the totals give back only
    the +1s it read and wait for the server for the rest
    (`stream_only_known_read_applies_at_once`). One below what the row shows
    leaves a remainder the client cannot compute: the row stays as it is
    (Lagoon 49d19308), the row lane pulls, its answer decides
    (`stream_only_partial_read_keeps_row_and_pulls`).
    **A conversation lost or deleted** (log lane: `scope` removed, `channel`
    delete) takes its own row out at once; the threads and tasks under it wait
    for the row lane, since the server still lists a followed thread of a
    public channel one left. (This rule is about Activity rows only: what else
    the client keeps of the channel, such as its tasks page, goes by its own
    rule.) They stay for one row-lane answer, about 3 s; while
    the row lane is held, longer, at most until its 30 s bound
    (`rows_unavailable`) bootstraps. No answer brings the row back until the row lane
    has got as far as that change (its highest `logSeq` so far >= the change's
    `seq`), and from there the answer decides. Never compare the row change's
    own `seq`: the server sends a row under the first change that named it, so
    one given back can carry a lower seq than the loss
    (`stream_only_lost_conversation_goes_at_once_older_answer_does_not_return_it`).
    The row lane already past it: the removal changes nothing
    (`stream_only_removal_the_row_lane_already_passed_changes_nothing`). A first
    window carries no seq: one requested before the removal was known does not
    bring the row back, one requested after decides
    (`stream_only_first_window_requested_before_removal_does_not_return_row`).
    Known window: changes commit out of `seq` order now and then, so a removal
    can commit after the row lane passed its `seq`, and is then taken as already
    covered: the row stays until the row lane's own delete for it. It heals
    itself: every log-lane change asks for a row-lane pull at once, so it lasts
    at most that one pull (longer only while the read model holds it).
14. **The position rule's re-read** (`ambiguous_seq`, `inversion`,
    `null_position`, `unjudged`, `partial_read`) **is a row-lane pull** here,
    never `?ids=` or the list: the stream sends a row again for each message or
    read that commits, a late one included
    (`stream_only_reread_asks_row_lane_pull`). A message at or below what the
    row's answer counted shows and nudges nothing; one that cannot be placed
    (no position, not judged) nudges if it counts, as for a row not held.
15. **A message no answer ever brings.** When rule 10's tries run out the
    server has answered for every message it has. The row goes back to what its
    last answer left (position, time, unread, @), without the live messages,
    and the badge gives back their +1s at the same moment, with or without
    `inboxTotals`; reads known here stay
    (`stream_only_message_never_brought_is_taken_back_with_its_nudge`).
16. **The difference event.** What the client showed on its own, against the
    row-lane answer that settles it: the in-place check of
    [`inplace_check`](#the-in-place-check-rule-inplace_check), event
    `activity:inplace_check`, scope `sync_row` (the app's `checkSyncRow`
    records under it today). Every name below is a `result` of that one event,
    never an event of its own. Expected results only: no client emits these from
    this rule yet. Judged only for a row with something of the client's own on
    it (a live message, a read, the viewer's own Mark read), once per answer:
    the row shown just before the answer against the row with the answer taken.
    - Nothing is recorded, since nothing is wrong: an answer **ahead** of the
      row (newer messages are news; settled), one **older** than the row's last
      (ignored; still open), the answer to a **partial read** (settled), a row
      without a position on either side, and any row only the stream moved.
    - The answer is at the row's position and has the client's reads: the
      **full judgment**. `match` (`noop`, sampled), or what differs, `unread`,
      `mention`, joined by `+` (`conflict`, always sent).
    - The answer is **behind** what the client showed (a live message above it,
      or a read it was computed before): `match_up_to_answer` or
      `<drift>_up_to_answer`, `merged`, `noop`, always sent. It is not a
      difference, and at most one per row and answer, only while something of
      the client's own is open; the next full judgment says `afterUpToAnswer` and is always
      sent, as in `inplace_check` rule 2.
    - The message **taken back** (rule 15): a full judgment of the row shown
      against what is left, a `conflict` (`position`, with `unread` and
      `mention` as they apply).
    - **`absent`**: a `not_listed` delete took out a row a live message had
      raised. **`returned`**: a row taken out for a lost conversation came back
      (not `appeared`, which is a row the client did not have).
      By name only (`noop`, always sent): the stream cannot tell them from a
      newer action. The delete that confirms a loss is a `match`; a `done` or
      `left` delete says why, and records nothing.
    - **`taken_back_then_brought`**: after rule 15 the row lane serves the row
      at a message taken back: the server had it, and it was taken back too
      early (the person saw +1, -1, +1). **`taken_back_then_passed`**: the row
      comes past it instead, so whether the server has that message cannot be
      told. By name only (`noop`, always sent), once per taking back, also for a
      row not held when only the badge was nudged, and beside that answer's own
      check if it has one. The two together over the messages taken back say
      whether rule 15 is right (Tenny dad0ee2d). A `delete` of the row or a
      bootstrap ends the wait, recording nothing
      (`stream_only_message_taken_back_then_brought`).

    Names a client may already use and these cases do not: `served_ahead` (with
    its follow-up) and `expired`; a client may go on recording them where this
    says nothing is recorded, outside the cases' `checks`
    (`stream_only_sync_row_check_local_against_answer`,
    `stream_only_sync_row_check_row_taken_out`).

`wait` is the cases' clock: the watchdog and the 5 s bound count from it, and a
case's given state starts at the moment of its last answer.

### The joint live rule (`joint_live`)

The position rule does not take a joint conversation's row: its seqs are in
another server's space than its live messages' (#raft-architecture:#67).
**A joint row has no seq comparable between its live messages and its served
row**: the socket's seq and the stored one are two sequences (Lagoon), so no
step compares them. The client patches such a row in place, and a list
answer's served seq cannot say whether the answer has a live message or a read
made here: a row still without them can compare at, past or below them. So
everything is by message id, then by the server-stored createdAt, with one
fallback bound (`JOINT_LIVE_KEEP_MS`, 90 s; web: the stale-list bound
`INBOX_LOCAL_MUTATION_HOLD_MS`). Reference: `placeJointLive` and
`reduceActivityJointRow` (packages/shared/src/activityJointRow.ts).

1. Where a live message goes (`placeJointLive`, Tenny 9959d843): a message
   whose id is the row's latest message's is a duplicate: dropped. A different
   id whose createdAt is strictly after the row's latest message's
   (`messageAt`; both the server's stored created_at, never a client clock or
   receive time) is applied: the predicate decides whether it adds one, and it
   becomes the row's latest message. Otherwise (the same time or older, or
   either time missing) the row is not patched: the client re-reads (web: the
   list, refused `joint`; the app: the row) and the answer decides.
   created_at is the transaction's start, so near-simultaneous messages may
   arrive older: re-read, which is fine (Ray). Non-joint rows keep the seq
   gate.
2. An answer leaves the row as the live message showed it until it carries
   that message (by id; a thread: or a higher reply count than the row showed
   with it); then the answer is taken. The kept count is the live one only
   when a live raise counted (`counts: true`): a live message that did not
   count (false or null) keeps its message and takes the answer's count, as
   web and the app do (Tenny 31826b2c, point 2); a raise that counted stays
   the kept count over later live messages that do not, within the bound
   (Tenny 8d7b996f). Past the bound from the
   latest live message, the answer is taken as it is (artin's unread, read,
   unread flip).
3. A read here (`localRead`, the open conversation) shows the row read and
   holds it read against answers at the message read (by id) that do not have
   the read yet, and against answers at an older message (by `messageAt`, or
   with a time unknown). The hold ends when an answer shows the row read at
   that message, when an answer has a newer message (by `messageAt`), or past
   the bound (AndyLok, #67 ac9589e7).
4. A read made elsewhere (`read`: another device or tab, a
   `read_state:updated` or a sync conversation read) names only its seq, no
   message: no step compares that seq with the row (Tenny 0fef0874). The row
   stays as shown and, while it shows unread or an @, is re-read (`reread`);
   the answer decides (`jointSeqReadRereads`), so a newer message the row
   has is never cleared by a read that did not see it (web:
   applyReadStateUpdate). A Done made elsewhere on a joint row is the same:
   [activity-done](../activity-done/README.md) `remote_done` `cannotTell`.

`wait` moves the clock. `joint_row_keeps_live_unread_until_answer_carries_message_id`,
`joint_thread_takes_answer_with_more_replies`,
`joint_row_live_not_counted_keeps_message_takes_served_count`,
`joint_row_read_elsewhere_by_seq_rereads`.

### The in-place check rule (`inplace_check`)

A client checks the rows it patched in place against the answers that come
after (`activity:inplace_check`, `slock.state.transition` domain `inbox`;
reading guide: `docs/observability/reading-telemetry.md`, "How much of a row
did the answer cover?"). These cases pin the check on a row re-read's answer
(`?ids=`, scope `row`), whatever its trigger (`ambiguous_seq`, `row_unjudged`,
`position_audit`, ...). The row itself is kept by the position rule; the
check only reports. Rule agreed by Tenny in #raft-architecture:#81
(option A, fd900748; the mark, 8e6dea96).

1. **An answer behind the row** (its position older than the row's shown
   position): the check judges the **merged** row (the row once the answer
   is taken, the answer plus the live messages applied above its position)
   against the row shown, never the raw answer. That is verified only up to
   the answer: the part above it is this client's own live messages, equal by
   construction. So the result is `match_up_to_answer`, or the drift
   (`unread`, `mention`, `position`, joined by `+`) with `_up_to_answer`,
   with `;answer_behind=1;merged=<unreadCount>/<position>` in the detail. It
   is always sent (sample rate 1), never counted as a plain match, and its
   outcome is always `noop`, its drift included: conflict counts are for full
   judgments only, and a difference up to the answer is read by the result
   name (Tenny, 56812907). Only an
   audit (`position_audit`) still reads its row once more for it
   (`followup=behind`); any other re-read asks for no follow-up.
2. **The mark.** A row with an `_up_to_answer` check is marked, in memory only
   (never persisted; lost with the process). The next **full judgment** of
   the row (a check whose result is `match` or a drift without
   `_up_to_answer`, by a row re-read, a list answer or a sync row) is always
   sent (sample rate 1), says `;after_up_to_answer=1`, and clears the mark.
   Another `_up_to_answer` check keeps the mark and does not carry it; a
   check that judges nothing (`expired`, `not_judged`, `served_ahead` and its
   follow-up or expiry) leaves it as it is, and so do `absent` and
   `appeared`, which say nothing about the row's values (Tenny, 56812907).
3. Otherwise as before: a plain match is sampled (one in the client's
   sample); a drift is always sent.
4. **An answer behind the read this client sent** (`localRead` in these cases;
   the answer's `readSeq` below it): not judged, before rules 1 and 2. The
   result is `not_judged`, `cause: read_model_behind`
   (`inbox.inplace.not_judged_cause`), outcome `noop`, sent always, or by the
   sample when the answer says what the row shows. The row stays read where the
   read covers it. An audit reads its row again about 35 s later, until an
   answer has the read; that answer is judged by the rules above, and a
   difference then is a conflict. The last look says when the read never came
   (web: `inbox.inplace.behind_exhausted`), so late reads can be counted
   (Tenny, c8f9177b). With no read sent, nothing is waited for
   (Tenny, #raft-architecture:#67 590bd425, 8797581b). A client counts a read
   as sent only once it is queued or on its way, never because it meant to
   read; one that failed was not sent.

A check in a case: `{result, cause?, outcome, answerBehind, merged?, afterUpToAnswer,
reported}` (`outcome`: `noop` or `conflict`); `merged` (`{unreadCount, position}`) with `answerBehind` only;
`reported`: `always` (sample rate 1) or `sampled` (a client may drop it by
its sample; if sent, with its sample rate). `checks` lists what the step
recorded for the row, in order; `[]`: nothing (a live message records no
row re-read check). The shared check runs the cases through a reference
judge on the shared rule's rows (`judgeInPlaceAnswer` in
`activityRowContractCaseRunner.ts`); no product code shares it.
`inplace_check_answer_behind_match_up_to_answer`,
`inplace_check_answer_behind_judges_merged_drift`,
`inplace_check_answer_behind_sent_read_not_judged`,
`inplace_check_answer_with_sent_read_is_judged`,
`inplace_check_no_read_sent_difference_is_conflict`.

### The left-out rule (`left_out`)

A list answer speaks only for the rows it covers (Tenny, #raft-architecture:#66).

1. A live message that moves the row's shown position forward on this client
   (a row inserted from a live event, or a listed row lifted by a live
   message: no distinction) notes that position (the row's
   **live-moved seq**, the highest such). An answer that delivers a position
   at or past it covers the move and clears the note; an older one (rule 5)
   leaves it.
2. A first-window answer that leaves out a row with a live-moved seq is
   silent on it: the row is neither demoted nor removed. The client keeps it
   once per such answer, as it shows, at its place by its activity time, and
   re-reads that one row (`?ids=`; web: trigger `catch_up_retry`)
   (`left_out_lifted_row_kept_and_reread`).
3. The row read decides: listed, the row merges as any answer (rule 5) and
   stays (`left_out_row_read_lists_it_stays`); left out, the row is not
   listed for the viewer any more and is removed, with no list re-read
   (`left_out_row_read_omits_it_removed`). `rowRead` here means a row read
   the client accepts as decisive. A row read alone cannot tell "not listed
   for this viewer" from "the view has not caught up with the write yet" (an
   inserted row, or a Done row a message brings back, is simply absent from a
   lagging view), so while the view may still be behind the client re-asks
   the row instead of removing it (web: up to `ROW_INSERT_RETRIES` more row
   reads, as for an inserted row; the inbox answer carries no position the
   view has read up to that could decide sooner). The row read that leaves
   it out after the last retry is the decisive one.
4. A first window that leaves out a row with no live move outstanding: the
   rule does not keep it (the case's `removed: true`); the answer's list
   stands, and a client that keeps its loaded tail past the window still does.
5. The criterion is the position, not time. A client keeps a fallback time
   bound of its own so a row whose re-read keeps failing is not kept forever
   (web: the stale-list bound, 90 s from the latest move,
   `LIVE_MOVED_KEEP_MS`); the cases have no clock.

This replaces web's earlier keep of rows inserted from `thread:updated` only
(`takeInsertedRowKeep`, kept once, then a list re-read on `row_missing`).

### The fold rule (`read_state_fold`)

After each `readState` or `readStateGone`, the client folds what its ledger
accepted for the conversation, once per accepted version, against the row's
read seq:

1. Nothing accepted any more, or an accepted version older than the last
   folded one (the cursor row was deleted and began again): **`forget`**. The
   fold and the row's read seq and ceiling go, so a new v1 is not ignored
   (`fold_state_gone_forgets`).
2. Nothing new (no accepted state, or a version at or below the last folded
   one): **`[]`** (`fold_same_or_older_version_ignored`).
3. Marked unread: **`["markUnread"]`** (`fold_marked_unread_flag`).
4. A cursor below the last folded cursor or below the row's read seq,
   whichever is higher: a Mark as Unread elsewhere (the server rewinds the
   cursor and sends no flag), **`["markUnread", "read"]`**
   (`fold_rewind_without_flag_is_mark_unread`; below the row's read seq raised
   here by a read never folded: `fold_own_send_then_rewind_below_row_read_seq`).
   A false alarm only drops the read seq; a missed mark would hide an unread.
5. Otherwise **`["read"]`** at the accepted `maxReadSeq`.

`markUnread` and `read` are the row's reducer events (rule 7), applied through
the row reducer: a folded read also reads the live seqs applied at or below it,
so an answer below them does not count them again
(`fold_read_and_applied_live_seqs`).

The rule has no clock: a row is kept by its positions alone, never by how long
ago something happened. A client that holds a row read for a while (a local
read hold) must not depend on that hold to keep a late, older answer out
(`older_answer_kept_without_hold`).

### Predicate inputs

`scope`: `rowKind` (`channel`, `dm`, `thread`, `task`), `threadFollowed`
(thread/task rows; absent = true), `activityMuted` (channel/DM rows; a live
message is past the mute boundary), `readOnArrival` (the client reads it as it
arrives: open at the bottom with the read saved, a queued read, a read hold).

`message`: `senderType`, `senderId`, `messageType` (`chat`/`system`),
`causalActorType`, `causalActorId`, `systemSubtype` (`null` = none; **absent**
= the event did not carry the system provenance), `countsUnread` (`false`: a
history-only notice; absent = true), `quietForPeople` (absent = false),
`mentions [{type, id}]`.

### Expectations

- `row`: what the row shows; only the listed keys are asserted. `position` is
  the shown `latestActivitySeq`: the delivered one, or the highest seq applied
  above it. `readSeq` / `readSeqCeiling`: the row's read seq and Mark as Unread
  ceiling, `null` for none.
- `events` (`read_state_fold` checkpoints, after a `readState` or
  `readStateGone`): what that fold gave the row, `[]`, a list of
  `markUnread` / `read`, or `"forget"`.
- `removed` (`sync_inbox_row`): the row is no longer held.
- `session` (`sync_inbox_stream_only`): as for `sync_inbox_pull`, plus
  `streamOnly` (the client follows the stream-only rule), `caughtUp`,
  `loadedThrough`, `filteredView` (`null`: All; else `{ids?, rereadAfterMs?}`,
  the rows it shows and the re-read it asks this long from now, `null`: none
  due), each row's `unreadCount?`, `hasMention?`, `activityAt?` and `shown?` (within
  the loaded pages), `logCursor` (the log lane's; `cursor` is the row lane's),
  `order` (the ids All shows, newest `activityAt` first), `excludedReads`
  (`{joint, ids, objects}`: whether this step reads the joint rows alone, the
  joint rows it reads by id, and whether it reads the object rows alone, rule 2), `checks` (what the
  step recorded, rule 16; `[]`: nothing), and
  `next` may leave `afterMs` out (only the request, its `since` and its `totalsFrom` asserted).
- `session` (`sync_inbox_pull`): `{cursor?, mode?, rows?, excludes?, next?}`,
  only the listed keys asserted. `rows` is exactly the set held (any order),
  each `{id, position?}`; `mode` is `sync` or `list` (after `off`); `next` is
  `{request: pull|snapshot|none, afterMs}`.
- `reread`: some step since the case started asked to re-read this one row.
  It does not say which request (agreed with the app): a client asserts that
  it asked for a single-row re-read of the case's row, not the list.
- `verdict`: `{counts, mention, moves}`. `counts: null` = cannot be judged
  from the event; the row is re-read. `moves: false` = the message does not
  become the row's latest activity (past a channel or DM mute, a mention
  included): the client passes it to the position rule as the step's `moves`
  (rule 8).
- `flagOn` (predicate cases): `{ "<flag>": { verdict } }`, the verdict where a
  read-side flag is on for the reader's server, given only where it differs
  from `verdict` (which is then the flag-off rule). The rule reads no flag: a
  loader passes the flag's answer in (shared `activityLiveUnread`'s `rules`)
  and asserts both states. Only `people_activity_rows_v0` today
  (`rules.peopleActivityRows`, #proj-raft-ui:#321).

## Not agreed yet

Where the sides differ and nobody has chosen yet, the case is
`"status": "pending-product-decision"` with no `expect`. The status covers
both a product question and two clients that behave differently where nobody
has said which is right; the name is kept so the app's loader decodes it as
before. `decision.candidates` records each candidate's full expectation
(`expect`, and `checkpoints` part-way) and who behaves like it today
(`currentBehaviourOf`: `web`, `app`, `server`); `decision.owner` says who
decides. Loaders never count it as passed for the rule and report the
question; each side runs its own candidate and fails when it stops being what
it does, so the difference stays visible. Once decided, move the chosen
expectation to the top level, set `"status": "agreed"`, record it below, and
add a `knownGaps` entry for the side that still differs (it then turns red
there until fixed).

Open: none today.

A web `knownGaps` entry here is about web with `inbox_row_position_v1` on
(`inboxRowPosition.ts`), the path that follows these cases. The only ones today
are the `inbox_row.v2` cases outside stream-only (`sync_inbox_pull`, web and
app, follow-up "#raft-architecture:#68 consumers"): web shows such rows only in
stream-only, whose cases all run through its store
(`packages/web/tests/inboxStreamOnlyContract.test.ts`; the app still has gaps
there, follow-up "#raft-architecture:#67 stage 3 consumers"). Web runs the `inplace_check` cases through its store
and its own check (#raft-architecture:#82). Where web's flag-off live patch
(`inboxInPlaceUnread.ts`, kept as it was while the flag is off) differs,
web's loader lists the case in its own `FLAG_OFF_DIFFERS`, not here.

## Decisions

| Date | Who | Where | Cases | Decision | Differs today |
| --- | --- | --- | --- | --- | --- |
| 2026-11-14 | Tenny | #14988 review | `predicate_channel_own_caused_system`, `predicate_dm_own_caused_system` | A system message the viewer caused does not count, on any row kind (RisingWave). | web flag-off live patch (thread rows only) |
| 2026-11-14 | Tenny | #14988 review | `predicate_channel_uncounted_subtype`, `predicate_channel_self_unfollow_subtype` | `channel.self_unfollow_thread` and `task.deleted_summary` do not count, on any row kind (RisingWave). | web flag-off live patch (thread rows only) |
| 2026-11-14 | Tenny | #14988 review | `predicate_muted_channel_message` | A new message in a muted conversation does not count (RisingWave muted prefix). | web flag-off live patch (no mute input) |
| 2026-11-14 | Tenny | #14993 review | `read_then_answer_below_applied` | A read covers the live seqs applied at or below it: an answer below them does not count them again (shared `applyRead`). | none (shared reducer since #14993) |
| 2026-11-14 | Tenny | #14988 review | `predicate_muted_channel_mention` | A mention in a muted conversation lights the @ and does not count (RisingWave). | web flag-off live patch |
| 2026-11-16 | Tenny | #triage:#244 | `predicate_muted_channel_message`, `predicate_muted_channel_mention`, `muted_message_leaves_row`, `muted_mention_lights_without_moving` | Follow RisingWave: past a mute no message moves a row with a pre-mute message (`moves: false`); a mention lights its @; a mention-only row still moves. Judged in place, no list re-read. | web flag-off live patch (re-reads the list on a mention) |
| 2026-11-17 | Scout, Lagoon | #triage:#244, #15301 review | `answer_before_read_lands`, `answer_before_read_lands_no_live`, `answer_mention_only_after_read_keeps_at`, `mark_unread_then_late_read_ack` | The row keeps its read seq; an answer at or below it has nothing unread, so an answer computed before a read and arriving after it does not bring the unread back (shared `mergeAnswer`). A mention-only answer is not cleared by it. Mark as Unread clears it and keeps a ceiling a late read ack cannot raise it past. | web meets it with its store's read projection (`inboxReadProjection.ts`, `projectionCoversActivity`), not yet through the shared read seq |
| 2026-11-17 | Tenny | #triage:#244 (sync inbox rows, PR1) | `sync_upsert_equal_position_replaces`, `sync_upsert_below_ignored`, `sync_delete_done_below_activity_kept`, `sync_delete_left_unconditional` | An `inbox_row` upsert goes through the answer merge (read seq and ceiling: the higher of old and new; other fields from the new row). A delete applies at a null position or at or past the shown position. One change per row id per response. | no client applies `inbox_row` yet (web and app: capability not sent) |
| 2026-11-26 | Kirby | #proj-raft-ui:bcf8659e (71732dab), #proj-raft-ui:#319 | `predicate_thread_quiet_line_stays`, `predicate_thread_quiet_line_mentioning_viewer`, `predicate_channel_quiet_line_stays`, `predicate_channel_quiet_line_mentioning_viewer` | One quiet-line rule for every row kind: a line quiet for people (`quietForPeople`) does not move a person's thread, channel or DM row unless it personally mentions them, as on a task row (shared `peopleRowMessageMoves`). Other kinds that do not count still move those rows. | RisingWave people views until Ray's rebuild (#proj-notification:#5); web flag-off live patch for thread rows until #proj-raft-ui:#318 |
| 2026-11-27 | Kirby, Tenny | raft-chat README (line 69), #proj-raft-ui:#321 (Tenny 7ecafaa4) | `predicate_channel_uncounted_subtype`, `predicate_channel_self_unfollow_subtype`, `predicate_thread_self_unfollow_subtype`, `predicate_thread_task_deleted_summary_subtype`, `predicate_channel_history_only_notice`, `predicate_thread_history_only_notice`, `predicate_channel_agent_only_line`, `predicate_channel_history_only_mentioning_viewer` | Kirby's rule on every row: order a row by the last message of a kind that counts as unread. With `people_activity_rows_v0` on, a person's thread, channel and DM rows follow the whole people predicate, as task rows: a history-only, agents-only or noise line does not move the row, preview it or bring back its Done (`flagOn`: `moves: false`); their own message and a personal mention still do. The earlier `moves: true` only mirrored RisingWave (`rw_target_latest_v4`), it was not a product decision. Flag off: `moves: true` as before. Agents' rows are not affected. | RisingWave people views until Ray's `_full` variants (#proj-notification:#5) |
| 2026-12-08 | Tenny | #raft-architecture:01d79dc0 (551b7bcc), #raft-architecture:#66 | `left_out_lifted_row_kept_and_reread`, `left_out_row_read_lists_it_stays`, `left_out_row_read_omits_it_removed` | A list answer speaks only for the rows it covers: a row a live message moved forward (inserted or lifted) that a first window leaves out is kept as it shows and re-read alone; the row read decides, "not listed" included (removed). Keyed on the position the live message moved it to; a time bound only as the client's fallback. One rule for inserted and lifted rows. | none (ported in `botiverse/mobile#6621`) |
| 2026-12-08 | Tenny | #raft-architecture:#67 (1577829c, f87c373a, c9436c2e), #68 | `sync_delete_not_listed_removed`, `pull_held_keeps_cursor`, `pull_rows_unavailable_keeps_rows_and_backs_off`, `pull_rows_unavailable_waits_retry_after`, `pull_not_listed_delete_removes_row`, `pull_history_cutoff_drops_older_rows`, `pull_excludes_keeps_joint_and_object_rows`, `snapshot_null_sync_cursor_rereads_first_window`, `snapshot_cursor_older_than_content_redelivery_harmless`, `pull_state_off_list_mode`, `pull_state_ok_after_off_bootstraps`, `snapshot_since_held_cursor_older_resumes_from_it`, `snapshot_since_server_position_older_replay_harmless` | `inbox_row.v2` §0–3 as cases before either client implements it: a held answer keeps the cursor; `rows_unavailable` keeps the rows and backs off; `not_listed` removes; the client applies `historyCutoff` by time; `excludes` rows are kept from list reads; the snapshot's `syncCursor` is never newer than its rows nor than the `since` the bootstrap sends (Tenny c8d6b7c8: the older of the two, server-side), `null` re-reads it; `off` is list mode, re-asked on a bootstrap or every 10 minutes, and `ok` brings the client back with a snapshot. Totals (§4) later. | web and app (knownGaps, follow-up #raft-architecture:#68 consumers), except the app runs `sync_delete_not_listed_removed` since mobile#6723 (knownGap removed); server sends `held` / `rows_unavailable` with slock#18683, the rest not yet |
| 2026-12-09 | Tenny | #raft-architecture:#67 (547281f9, §4 option (i)) | `pull_totals_replace_local_totals`, `pull_without_totals_keeps_totals`, `snapshot_totals_then_bootstrap_pull_totals` | `inboxTotals`: a pull with an `inbox_row` change carries the totals at its cursor or later; the client replaces its totals with them as they are, with no arithmetic and no list read; without them, or on a held answer, it keeps its own. | web and app (knownGaps, follow-up #raft-architecture:#68 consumers); server not yet (#raft-architecture:#67 server step 4) |
| 2026-12-10 | Tenny | #raft-architecture:#67 (0591334c, 1d798247, 305d82f7, daef4b18; §6, §6.2c) | the 21 `stream_only_*` cases | Stage 3, stream-only behind `activity_stream_only_v0`, stated per viewer on every v2 answer as `inboxRows.streamOnly`: the list read is a bootstrap only (plus paging and a filtered view's list); triggers only pull, 60 s floor; a gap is only an `inboxReset`; a bootstrap keeps only the first window; a null `syncCursor` backs off while pulls go on; no answer past 30 s is `rows_unavailable`, a held answer resets that; the stream wins over a page; totals move locally only by a live nudge and own actions (Mark all read included), rolled back on failure; a filtered view re-reads at most every 5 s on a row it does not show. | web and app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers); the history-cutoff totals lag is accepted (knownGaps server) |
| 2026-12-10 | Tenny | #raft-architecture:#67 (9b4a2726, 47362d9e; contract v19 §6.5 (15)) | `stream_only_pull_before_row_change_repulls_and_keeps_nudge` | Stream-only: a pull that answers before the row's change is in the stream pulls again after 1 s, 2 s, 4 s (separate from the §2 backoff), then stops; the live nudge stays on top of `inboxTotals` until the change arrives or the tries run out; `held` and a null cursor spend no try. | web and app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-10 | Lagoon, Scout | #raft-architecture:#67 (class A, the local read hold) | `read_then_newer_live_answer_at_old_position_keeps_it`, `local_read_hold_does_not_cover_newer_live`, `local_read_hold_covers_live_at_or_below_it` | A read, persisted or held here (`localRead`, new act), covers the applied seqs at or below it and never a live message that arrives above it: an answer at the old position, computed before the read or after it, shows that message as unread. | app until botiverse/mobile#6703 (its vendored copy skips `localRead` cases until synced) |
| 2026-12-10 | Tenny | #raft-architecture:#67 (52bcc443; 03bfa492; AndyLok ac9589e7; Lagoon 67760816) | `joint_row_keeps_live_unread_until_answer_carries_message_id`; `stream_only_pull_before_row_change_repulls_and_keeps_nudge` (row `j`) | A joint row is judged by message id, never by seq across the two spaces: its live count is kept until an answer carries the live message, a read here is held until an answer has it, only a same-id live message is a duplicate; 90 s fallback bound (`JOINT_LIVE_KEEP_MS`). An excluded row never sets a stream-only `expected`. | web (this change); app since mobile#6705 (76f451df, 1.39.0; knownGaps removed) |
| 2026-12-10 | Tenny | #raft-architecture:#67 (9959d843, a0310958) | `joint_row_keeps_live_unread_until_answer_carries_message_id` (steps 3, 4, 6, 7, 12, 16, 20, 24), `joint_thread_takes_answer_with_more_replies`; `stream_only_pull_before_row_change_repulls_and_keeps_nudge` (row `k`) | A joint row has no comparable seq between live and served: a live message is placed by id, then by the server's createdAt (strictly after the row's latest message's: applied; the same time, older or a time missing: re-read), never by seq. A read hold also holds over an older message's answer, and ends only on a newer one by time. A thread's reply count is its other anchor. A socket message known to be a joint conversation's sets no stream-only `expected`, its row held or not. | web (this change); app since mobile#6705 (76f451df, 1.39.0; knownGaps removed) |
| 2026-12-12 | Tenny | #raft-architecture:#67 (ce33cbad, 7ff778c3) | `live_at_or_below_read_seq_read_first`, `live_at_or_below_read_seq_equal`, `live_at_or_below_read_seq_after_mark_unread_counts` | A live message at or below the row's read seq is applied with `counts: false`, `mention: false` (shared `applyLive`): a read from another device that lands before the message's `message:new` leaves it read. Not under a Mark as Unread's ceiling (the read seq is cleared then): a late message counts. Web's flag-off legacy patch follows it in the same change (`liveUnreadFields`: the scope's accepted read, not marked unread), and the drift check marks such a patch `;read_before=1`. | app until the mobile port (its vendored copy runs these cases once synced) |
| 2026-12-13 | Tenny | #raft-architecture:#67 (31826b2c point 2, dac8875c) | `joint_row_live_not_counted_keeps_message_takes_served_count` | A joint row's keep holds the live count only when a live raise counted: a live message that did not count (false or null) keeps its message over an answer without it and takes the answer's count (the shared reducer used to keep the whole row). Not the #67 root cause (a stale stored read-state projection, fixed separately). | web (this change: its store driver sends a non-counting message as the viewer's own); app (knownGaps, after sync) |
| 2026-12-13 | Tenny | #raft-architecture:#67 (8d7b996f) | `local_read_hold_quiet_line_recount_keeps_read` | A client re-count that would raise a row shown read is judged by the newest message it counted (`recount`, new act, `seq`), never by the newest one it loaded (`throughSeq`): a quiet line loaded past a read held here does not bring the read messages back. | app skips `recount` (no client re-count, Lagoon 6ddbf85a) |
| 2026-12-13 | Tenny | #raft-architecture:#67 (f9020bd2) | `local_read_hold_answer_past_shown_keeps_read_until_past_ack` | A read hold is bounded by the read's own cursor, not by the row as shown: the read moves the cursor past a quiet line the row does not show, so an answer past the shown position can be one the read covered. Before the read's ack no answer ends the hold (a live counted message past the read, a failed write or the deadline does); after it, only an answer past the ack's `maxReadSeq` does. | app (this change, mobile); web (follow-up: its store driver sends the quiet line and holds the read-all until the `read`; web's in-flight read hold keeps a served answer from ending it before its own ack, and another device's read is not that ack, Tenny 19269854) |
| 2026-12-13 | Tenny | #raft-architecture:#81 (fd900748 option A, 8e6dea96) | `inplace_check_answer_behind_match_up_to_answer`, `inplace_check_answer_behind_judges_merged_drift` | A row re-read's answer behind the row, whatever the trigger, judges the merged row: `match_up_to_answer` / `<drift>_up_to_answer`, `answer_behind=1`, the merged values, always sent with outcome noop (56812907); only an audit reads its row once more. The row's next full judgment is always sent with `after_up_to_answer=1`, then the in-memory mark is cleared; another partial check, `absent` and `appeared` keep it. | none: web since slock#19032 (its loader runs both cases, #raft-architecture:#82); app since mobile#6824 |
| 2026-12-20 | Tenny, Lagoon, Scout | #raft-architecture:#67 (Tenny 5b8b52ff, aab67081, dad0ee2d; Lagoon 49d19308) | the 15 new cases of stream-only rules 10-16; changed: `stream_only_pull_before_row_change_repulls_and_keeps_nudge` (the held rows show the message while they wait), `stream_only_live_nudge_overwritten_by_totals` (wording), `snapshot_totals_then_bootstrap_pull_totals` (its second pull carries a row change) | Two lanes: the rows are pulled on their own cursor and nothing else waits for them. A live message or a read of a held row, and the loss of a conversation, show at once; the row lane's answer at or past it stands. No row is made up, no single row or list is re-read. A message no answer brings goes back off the row and the badge together; if the row lane serves it after all, that is recorded. The difference is recorded as `activity:inplace_check`, scope `sync_row`. The server sends `inboxTotals` only with an `inbox_row` change: it cannot tell a bootstrap's pull. | web and app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-20 | Tenny | #raft-architecture:#67 (590bd425, 8797581b), #raft-architecture:#101 | `inplace_check_answer_behind_sent_read_not_judged`, `inplace_check_answer_with_sent_read_is_judged`, `inplace_check_no_read_sent_difference_is_conflict` | A row check whose answer is from before the read this client sent is `not_judged`, cause `read_model_behind`, and an audit looks again about 35 s later; an answer that has the read is judged, and with no read sent every difference is a conflict. | web: none (this change). app: until it records the read it sent and the one answered |
| 2026-12-20 | Tenny | #raft-architecture:#67 (541e4e04) | `stream_only_joint_row_read_moves_badge`, `stream_only_joint_row_list_read_moves_badge` | Stream-only: when a held joint row's own unread changes locally (a read the client knows, or its list read brings another unread), the badge moves at once by that row's own difference, and the next `inboxTotals` overwrites: row and badge move together, as for other rows. | web and app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-20 | Tenny, Scout | #raft-architecture:#67 (a2bb5866, 59b1b03b) | `stream_only_joint_read_already_in_totals_asks_again`, `stream_only_joint_read_then_older_totals_asks_again`, `stream_only_joint_live_message_asks_for_totals`, `stream_only_asked_totals_one_at_a_time_5s_apart`, `stream_only_asked_totals_ignored_by_old_server`, `stream_only_asked_totals_pending_rows_go_on`, `stream_only_asked_totals_stop_after_6_repeats`, `stream_only_own_action_on_object_row_moves_object_counts`; changed: `stream_only_pull_before_row_change_repulls_and_keeps_nudge` (its last pull is sent with the ask of its two joint messages) | Stream-only: after a joint row's unread changed, a pull asks for totals counted with everything committed before it (`totalsFrom=now`), and those are final; waiting for them (`totalsPending`) holds no row; one at a time, 5 s apart, at most 6 repeats. An own Mark read or Done on an object row moves only the object counts, by one row: the shared reducer took the row's unread off the conversations' counts too. No earlier case stated the old numbers. | web and app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-20 | Tenny, Scout | #raft-architecture:#67 (7c5f878f, c84218de) | `stream_only_failing_pulls_back_off_first_windows_do_not_reset`, `stream_only_only_an_ok_pull_resets_the_failure_backoff`, `stream_only_failed_pull_after_a_quiet_minute_reads_no_list`, `stream_only_outage_bootstraps_30s_after_its_first_failed_pull`; changed: `stream_only_no_answer_past_held_bound_is_rows_unavailable` (after the first window the pull waits 60 s, not 0), `stream_only_held_resets_no_answer_watchdog` (the 30 s start at the first failure after the held answer) | Stream-only: failed pulls back off (5, 15, 60 s) and only a pull answered `ok` starts them over. A first window did, so with only the pull failing a client sent 12-14 pulls and read 2 whole lists a minute; now one of each. The 30 s without an answer count from the first failed pull, not from the last answer: one failed pull after a quiet minute read the whole list. | web and app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-20 | Tenny, Scout | #raft-architecture:#67 (b98d3dbe, 3c99d26e) | `stream_only_held_waits_for_retry_after`, `stream_only_reconnect_reads_excluded_rows_alone`; changed: `stream_only_held_keeps_rows_and_totals_no_list_read`, `stream_only_only_an_ok_pull_resets_the_failure_backoff` (a socket event after a held answer waits 2 s, not 0), `stream_only_lanes_do_not_move_each_other` (the log lane's too) | Stream-only: after a held answer nothing pulls before its `retryAfterMs` but a reconnect or the foreground, once. After a reconnect the joint rows held are read by id and the object rows by their own list, never the first window. | app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-20 | Tenny, Scout | #raft-architecture:#67 (ff1571e2, 1deb2ef6) | changed: `stream_only_reconnect_reads_excluded_rows_alone` (the joint rows by their own list, not by id, and both kinds read whatever is held; step 8) | Stream-only: after a reconnect a client always reads the joint rows (`scope=joint`) and the object rows (`scope=artifacts`), each alone and once. It read only what it held, so a joint or object row whose first event came while it was away never showed. | app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-21 | Tenny | #raft-architecture:#67 (28f7c71c) | none (timing before the `trigger` step) | Stream-only rule 2: the row-lane pull of a reconnect after a lost connection waits a uniform 0–5 s (`INBOX_STREAM_ONLY_LOST_CONNECTION_PULL_SPREAD_MS`); a pull sent meanwhile stands for it. A clean close and the foreground pull at once. Web and app use the same window. | app (follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-21 | Tenny | #raft-architecture:#67 (db8da425) | none (timing before the `trigger` step) | The lost-connection spread is 0–10 s, not 0–5 s: list mode's inbox rate after a crash is the only load production is known to survive, so parity with it is the target. At 1,217 clients a 0–5 s spread averaged about 2× list mode's inbox Postgres rate. Staging slows between 40 and 70 pulls/s, and one crashed task (321 clients) is ≈64 pulls/s at 5 s and ≈32 at 10 s. A socket event or the foreground during the wait still pulls at once. | app (same window, follow-up #raft-architecture:#67 stage 3 consumers) |
| 2026-12-24 | Tenny | #triage:#988 (2f53fc56), #raft-architecture:#115 | `stream_only_mark_all_read_takes_no_totals_until_its_own`, `stream_only_mark_all_read_failed_goes_back_to_newest_totals`; changed: `stream_only_mark_all_read_zeroes_until_next_totals` (accepted and asked for before the totals overwrite) | Stream-only: `inboxTotals` from before a Mark all read is applied are not taken. From the click until the totals asked for after it was accepted, the shown ones stay, with live messages on top; a failure goes back to the newest ones not taken. | app (knownGaps, follow-up #raft-architecture:#67 stage 3 consumers) |
