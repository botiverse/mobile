package build.raft.app.data

// GENERATED from src/commonTest/resources/contract-cases/saved-message-sync/ (byte-exact; checked by
// SavedMessageSyncVectorCopyTest). commonTest has no portable resource reader, so the vectors are
// embedded here to run on every target (Android/JVM, Desktop, and iOS).

/** The slock commit the vectors were copied at (`SOURCE_SHA`). */
internal const val SAVED_MESSAGE_SYNC_VECTORS_SHA: String = "a34861e7bbb812301a04fdfcf513580903a4e6db"

/** `savedMessageSync.vectors.json` as vendored. */
internal const val SAVED_MESSAGE_SYNC_VECTORS_JSON: String = """{
  "//": "Cross-platform behavioral vectors for `saved_message` in GET /api/sync/changes (#raft-architecture:#84). Both @botiverse/raft-shared (Web/Desktop) and botiverse/mobile (Kotlin) replay these cases.",
  "cases": [
    {
      "id": "snapshot-orders-newest-first-with-id-tiebreak",
      "why": "Initial snapshot replaces state, clears needsSnapshot, and orders by savedAt DESC then messageId DESC",
      "initial": { "entries": [], "needsSnapshot": true },
      "steps": [
        {
          "kind": "snapshot",
          "rows": [
            { "messageId": "00000000-0000-4000-8000-000000000001", "channelId": "c1", "savedAt": "2026-12-15T10:00:00.000Z" },
            { "messageId": "00000000-0000-4000-8000-000000000003", "channelId": "c2", "savedAt": "2026-12-15T10:05:00.000Z" },
            { "messageId": "00000000-0000-4000-8000-000000000002", "channelId": "c1", "savedAt": "2026-12-15T10:05:00.000Z" }
          ]
        }
      ],
      "expected": {
        "needsSnapshot": false,
        "lastAction": "none",
        "orderedIds": [
          "00000000-0000-4000-8000-000000000003",
          "00000000-0000-4000-8000-000000000002",
          "00000000-0000-4000-8000-000000000001"
        ]
      }
    },
    {
      "id": "upsert-and-delete-apply-in-order-idempotently",
      "why": "New save prepends, duplicate upsert does not duplicate, delete removes saved item, deleting absent id is a no-op",
      "initial": {
        "entries": [
          { "messageId": "00000000-0000-4000-8000-000000000001", "channelId": "c1", "savedAt": "2026-12-15T10:00:00.000Z" }
        ],
        "needsSnapshot": false
      },
      "steps": [
        {
          "kind": "pull",
          "pull": {
            "reset": null,
            "savedReset": null,
            "changes": [
              {
                "seq": 10,
                "entity": "saved_message",
                "id": "00000000-0000-4000-8000-000000000002",
                "op": "upsert",
                "row": { "messageId": "00000000-0000-4000-8000-000000000002", "channelId": "c2", "savedAt": "2026-12-15T10:01:00.000Z" }
              },
              {
                "seq": 11,
                "entity": "saved_message",
                "id": "00000000-0000-4000-8000-000000000002",
                "op": "upsert",
                "row": { "messageId": "00000000-0000-4000-8000-000000000002", "channelId": "c2", "savedAt": "2026-12-15T10:01:00.000Z" }
              },
              {
                "seq": 12,
                "entity": "saved_message",
                "id": "00000000-0000-4000-8000-000000000001",
                "op": "delete"
              },
              {
                "seq": 13,
                "entity": "saved_message",
                "id": "00000000-0000-4000-8000-000000000099",
                "op": "delete"
              }
            ]
          }
        }
      ],
      "expected": {
        "needsSnapshot": false,
        "lastAction": "none",
        "orderedIds": [
          "00000000-0000-4000-8000-000000000002"
        ]
      }
    },
    {
      "id": "saved-reset-access-lost-applies-changes-then-requests-resnapshot",
      "why": "On savedReset access_lost, the pull's own saved_message changes still apply, needsSnapshot flips true, and a subsequent snapshot replaces stale inaccessible entries",
      "initial": {
        "entries": [
          { "messageId": "00000000-0000-4000-8000-000000000001", "channelId": "c-lost", "savedAt": "2026-12-15T09:00:00.000Z" }
        ],
        "needsSnapshot": false
      },
      "steps": [
        {
          "kind": "pull",
          "pull": {
            "reset": null,
            "savedReset": { "reason": "access_lost", "snapshots": ["saved"] },
            "changes": [
              {
                "seq": 20,
                "entity": "saved_message",
                "id": "00000000-0000-4000-8000-000000000002",
                "op": "upsert",
                "row": { "messageId": "00000000-0000-4000-8000-000000000002", "channelId": "c-kept", "savedAt": "2026-12-15T10:00:00.000Z" }
              }
            ]
          }
        }
      ],
      "expected": {
        "needsSnapshot": true,
        "lastAction": "resnapshot",
        "orderedIds": [
          "00000000-0000-4000-8000-000000000002",
          "00000000-0000-4000-8000-000000000001"
        ]
      }
    },
    {
      "id": "full-stream-reset-requests-resnapshot-preserving-rows-until-loaded",
      "why": "Shared stream reset (too_old / forced) marks needsSnapshot and returns resnapshot without wiping UI before snapshot lands",
      "initial": {
        "entries": [
          { "messageId": "00000000-0000-4000-8000-000000000001", "channelId": "c1", "savedAt": "2026-12-15T10:00:00.000Z" }
        ],
        "needsSnapshot": false
      },
      "steps": [
        {
          "kind": "pull",
          "pull": {
            "reset": { "reason": "too_old" },
            "savedReset": null,
            "changes": []
          }
        }
      ],
      "expected": {
        "needsSnapshot": true,
        "lastAction": "resnapshot",
        "orderedIds": [
          "00000000-0000-4000-8000-000000000001"
        ]
      }
    },
    {
      "id": "hydration-selects-uncached-ids-in-saved-order-with-limit",
      "why": "Batch hydration skips locally cached message bodies and caps the request at the requested limit",
      "initial": {
        "entries": [
          { "messageId": "00000000-0000-4000-8000-000000000001", "channelId": "c1", "savedAt": "2026-12-15T10:00:00.000Z" },
          { "messageId": "00000000-0000-4000-8000-000000000002", "channelId": "c1", "savedAt": "2026-12-15T10:02:00.000Z" },
          { "messageId": "00000000-0000-4000-8000-000000000003", "channelId": "c2", "savedAt": "2026-12-15T10:04:00.000Z" },
          { "messageId": "00000000-0000-4000-8000-000000000004", "channelId": "c2", "savedAt": "2026-12-15T10:06:00.000Z" }
        ],
        "needsSnapshot": false
      },
      "steps": [],
      "hydration": {
        "cachedMessageIds": ["00000000-0000-4000-8000-000000000003"],
        "limit": 2,
        "expectedIds": [
          "00000000-0000-4000-8000-000000000004",
          "00000000-0000-4000-8000-000000000002"
        ]
      },
      "expected": {
        "needsSnapshot": false,
        "lastAction": "none",
        "orderedIds": [
          "00000000-0000-4000-8000-000000000004",
          "00000000-0000-4000-8000-000000000003",
          "00000000-0000-4000-8000-000000000002",
          "00000000-0000-4000-8000-000000000001"
        ]
      }
    },
    {
      "id": "hydration-omitted-id-removes-stale-entry",
      "why": "A saved message that aged out of the plan's history window gets no log row: when GET /api/channels/saved?ids= omits a requested id, treat asked-not-returned as a delete while keeping unrequested entries",
      "initial": {
        "entries": [
          { "messageId": "00000000-0000-4000-8000-000000000001", "channelId": "c1", "savedAt": "2026-09-01T10:00:00.000Z" },
          { "messageId": "00000000-0000-4000-8000-000000000002", "channelId": "c1", "savedAt": "2026-12-15T10:00:00.000Z" },
          { "messageId": "00000000-0000-4000-8000-000000000003", "channelId": "c2", "savedAt": "2026-12-15T10:05:00.000Z" }
        ],
        "needsSnapshot": false
      },
      "steps": [
        {
          "kind": "hydrate",
          "requestedIds": [
            "00000000-0000-4000-8000-000000000002",
            "00000000-0000-4000-8000-000000000001"
          ],
          "returnedIds": [
            "00000000-0000-4000-8000-000000000002"
          ]
        }
      ],
      "expected": {
        "needsSnapshot": false,
        "lastAction": "none",
        "orderedIds": [
          "00000000-0000-4000-8000-000000000003",
          "00000000-0000-4000-8000-000000000002"
        ]
      }
    }
  ]
}
"""
