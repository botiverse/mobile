import UIKit
import XCTest
import shared

final class RaftIosSideActionItemsTests: XCTestCase {
    override func setUpWithError() throws {
        // RaftIosSideActionItems is iOS 27.1 only (the host draws columns there).
        guard #available(iOS 27.1, *) else { throw XCTSkip("iOS 27.1 or later") }
    }

    private let column = """
    {"version":1,
     "primary":[{"id":"back","label":"Back","systemSymbol":"chevron.backward","enabled":true,"attention":false}],
     "actions":[{"id":"thread-search","label":"Search","systemSymbol":"magnifyingglass","enabled":true,"attention":false},
                {"id":"thread-settings","label":"Settings","systemSymbol":"gearshape","enabled":true,"attention":true,"attentionDescription":"2 new"},
                {"id":"thread-timeline","label":"Timeline","systemSymbol":"list.bullet","enabled":true,"attention":false},
                {"id":"thread-follow","label":"Follow","systemSymbol":"bell","enabled":false,"attention":true,"attentionDescription":"New replies"},
                {"id":"thread-delete","label":"Delete","systemSymbol":"trash","enabled":true,"attention":false}],
     "visibleActionIds":["thread-search","thread-settings"],
     "overflowActionIds":["thread-timeline","thread-follow","thread-delete"],
     "overflowLabel":"More Actions",
     "overflowAttention":false}
    """

    @available(iOS 27.1, *)
    func testBackLeadsAndTheActionsFollowInListedOrderWithTheOverflowLast() throws {
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: column, onTap: { _ in }))

        XCTAssertEqual(items.leading.map(\.primaryAction?.identifier.rawValue), ["back"])
        XCTAssertEqual(items.leading.map(\.accessibilityLabel), ["Back"])
        XCTAssertEqual(items.trailing.count, 3)
        XCTAssertEqual(items.trailing.prefix(2).map(\.primaryAction?.identifier.rawValue), ["thread-search", "thread-settings"])
        XCTAssertNotNil(items.trailing[1].badge, "an action that wants attention wears the indicator")
        XCTAssertEqual(items.trailing[1].accessibilityValue, "2 new", "VoiceOver reads why")
        XCTAssertNil(items.trailing[0].badge)
        XCTAssertNil(items.trailing[0].accessibilityValue)

        let more = items.trailing[2]
        XCTAssertNil(more.primaryAction)
        XCTAssertEqual(more.accessibilityLabel, "More Actions")
        XCTAssertNil(more.badge, "overflowAttention is false in this column")
        let rows = try XCTUnwrap(more.menu?.children as? [UIAction])
        XCTAssertEqual(rows.map(\.identifier.rawValue), ["thread-timeline", "thread-follow", "thread-delete"])
        XCTAssertEqual(rows.map(\.title), ["Timeline", "Follow", "Delete"])
        XCTAssertFalse(rows[0].attributes.contains(.disabled))
        XCTAssertTrue(rows[1].attributes.contains(.disabled))
        XCTAssertEqual(rows.map(\.subtitle), [nil, "New replies", nil], "a row that wants attention says so")
        XCTAssertEqual(rows.map { $0.attributes.contains(.destructive) }, [false, false, true])

        for item in items.leading + items.trailing {
            XCTAssertNotNil(item.image)
        }
    }

    @available(iOS 27.1, *)
    func testNoOverflowNoEllipsisAndADisabledButtonStaysDisabled() throws {
        let json = """
        {"primary":[{"id":"back","label":"Back","systemSymbol":"chevron.backward","enabled":false}],
         "actions":[{"id":"home-bell","label":"Notifications","systemSymbol":"bell","enabled":true}],
         "visibleActionIds":["home-bell"],"overflowActionIds":[]}
        """
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: json, onTap: { _ in }))

        XCTAssertFalse(items.leading[0].isEnabled)
        XCTAssertEqual(items.trailing.map(\.primaryAction?.identifier.rawValue), ["home-bell"])
    }

    /// A symbol the system lacks makes no items, so the page keeps drawing its column (Back too).
    @available(iOS 27.1, *)
    func testAnUnknownSymbolMakesNoItems() {
        let json = """
        {"primary":[{"id":"back","label":"Back","systemSymbol":"chevron.backward","enabled":true}],
         "actions":[{"id":"x","label":"X","systemSymbol":"no.such.symbol.raft","enabled":true}],
         "visibleActionIds":[],"overflowActionIds":["x"]}
        """
        XCTAssertNil(RaftIosSideActionItems.make(json: json, onTap: { _ in }))
    }

    /// With 5 tabs in the vertical bar and Back + 2 visible + 3 overflow (would be 9 slots),
    /// the second visible action moves to the top of ⋯ so buttons + tabs stay at 8 slots and its
    /// attention indicator propagates to ⋯ (#4581 pt5 / dm:@artin:#127).
    @available(iOS 27.1, *)
    func testFiveTabsCapButtonsAtEightSlotsAndPropagateAttentionToOverflow() throws {
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: column, tabCount: 5, onTap: { _ in }))

        XCTAssertEqual(items.leading.map(\.primaryAction?.identifier.rawValue), ["back"])
        XCTAssertEqual(items.trailing.count, 2, "1 visible action + ⋯ = 2 trailing; 1 + 2 + 5 tabs = 8 slots")
        XCTAssertEqual(items.trailing[0].primaryAction?.identifier.rawValue, "thread-search")

        let more = items.trailing[1]
        XCTAssertNil(more.primaryAction)
        XCTAssertEqual(more.accessibilityLabel, "More Actions")
        XCTAssertNotNil(more.badge, "demoted Settings wants attention so ⋯ wears the indicator")
        XCTAssertEqual(more.accessibilityValue, "2 new, New replies")

        let rows = try XCTUnwrap(more.menu?.children as? [UIAction])
        XCTAssertEqual(
            rows.map(\.identifier.rawValue),
            ["thread-settings", "thread-timeline", "thread-follow", "thread-delete"],
            "demoted visible action leads the ⋯ menu in listed order"
        )
        XCTAssertEqual(rows[0].subtitle, "2 new")
    }

    /// With 5 tabs and Back + 2 visible + 0 overflow, total is exactly 8 slots so no ⋯ is added.
    @available(iOS 27.1, *)
    func testFiveTabsAndExactlyEightSlotsStaysFlatWithoutOverflow() throws {
        let json = """
        {"primary":[{"id":"back","label":"Back","systemSymbol":"chevron.backward","enabled":true,"attention":false}],
         "actions":[{"id":"thread-search","label":"Search","systemSymbol":"magnifyingglass","enabled":true,"attention":false},
                    {"id":"thread-settings","label":"Settings","systemSymbol":"gearshape","enabled":true,"attention":false}],
         "visibleActionIds":["thread-search","thread-settings"],
         "overflowActionIds":[],
         "overflowLabel":"More Actions",
         "overflowAttention":false}
        """
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: json, tabCount: 5, onTap: { _ in }))

        XCTAssertEqual(items.leading.count, 1)
        XCTAssertEqual(items.trailing.map(\.primaryAction?.identifier.rawValue), ["thread-search", "thread-settings"])
    }

    /// With 4 tabs and Back + 2 visible + 3 overflow, total is 1 + 3 + 4 = 8 slots so both visible
    /// actions stay beside ⋯.
    @available(iOS 27.1, *)
    func testFourTabsKeepTwoVisibleActionsBesideOverflow() throws {
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: column, tabCount: 4, onTap: { _ in }))

        XCTAssertEqual(items.leading.count, 1)
        XCTAssertEqual(items.trailing.count, 3)
        XCTAssertEqual(items.trailing.prefix(2).map(\.primaryAction?.identifier.rawValue), ["thread-search", "thread-settings"])
        let rows = try XCTUnwrap(items.trailing[2].menu?.children as? [UIAction])
        XCTAssertEqual(rows.map(\.identifier.rawValue), ["thread-timeline", "thread-follow", "thread-delete"])
    }

    /// Shell root (0 primary) with 5 tabs + 2 visible + 1 overflow = 0 + 3 + 5 = 8 slots.
    @available(iOS 27.1, *)
    func testShellRootWithFiveTabsKeepsTwoVisibleActionsAndOverflow() throws {
        let json = """
        {"primary":[],
         "actions":[{"id":"home-search","label":"Search","systemSymbol":"magnifyingglass","enabled":true,"attention":false},
                    {"id":"home-bell","label":"Notifications","systemSymbol":"bell","enabled":true,"attention":false},
                    {"id":"home-more","label":"Settings","systemSymbol":"gearshape","enabled":true,"attention":false}],
         "visibleActionIds":["home-search","home-bell"],
         "overflowActionIds":["home-more"],
         "overflowLabel":"More Actions",
         "overflowAttention":false}
        """
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: json, tabCount: 5, onTap: { _ in }))

        XCTAssertTrue(items.leading.isEmpty)
        XCTAssertEqual(items.trailing.count, 3)
        XCTAssertEqual(items.trailing.prefix(2).map(\.primaryAction?.identifier.rawValue), ["home-search", "home-bell"])
        let rows = try XCTUnwrap(items.trailing[2].menu?.children as? [UIAction])
        XCTAssertEqual(rows.map(\.identifier.rawValue), ["home-more"])
    }

    /// Even when tabs + Back fill the full 8-slot budget (actionSlots == 0), keep ⋯ with all
    /// page actions so no action disappears silently.
    @available(iOS 27.1, *)
    func testZeroActionSlotsStillKeepsOverflowMenuWithAllActions() throws {
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: column, tabCount: 7, onTap: { _ in }))

        XCTAssertEqual(items.leading.map(\.primaryAction?.identifier.rawValue), ["back"])
        XCTAssertEqual(items.trailing.count, 1)
        let more = items.trailing[0]
        XCTAssertNil(more.primaryAction)
        let rows = try XCTUnwrap(more.menu?.children as? [UIAction])
        XCTAssertEqual(
            rows.map(\.identifier.rawValue),
            ["thread-search", "thread-settings", "thread-timeline", "thread-follow", "thread-delete"]
        )
    }

    /// Visible bar buttons stay icon-only (`primaryAction.title == ""`), while `menuRepresentation`
    /// provides a titled `UIAction` with glyph, attributes, and attention subtitle so UIKit's
    /// system "…" overflow menu (e.g. when the keyboard shrinks iPhone Duo's outer-screen vertical
    /// bar) shows localized labels instead of blank rows (#711 / Hands 7ca5ea27).
    @available(iOS 27.1, *)
    func testBarButtonsStayIconOnlyWhileProvidingTitledMenuRepresentation() throws {
        let json = """
        {"version":1,
         "primary":[{"id":"back","label":"返回","systemSymbol":"chevron.backward","enabled":true,"attention":false}],
         "actions":[{"id":"thread-tasks","label":"任务","systemSymbol":"checklist","enabled":true,"attention":false},
                    {"id":"thread-settings","label":"设置","systemSymbol":"gearshape","enabled":true,"attention":true,"attentionDescription":"2 new"},
                    {"id":"thread-mute","label":"静音","systemSymbol":"bell.slash","enabled":false,"attention":false},
                    {"id":"thread-delete","label":"删除","systemSymbol":"trash","enabled":true,"attention":false},
                    {"id":"thread-timeline","label":"时间线","systemSymbol":"list.bullet","enabled":true,"attention":false}],
         "visibleActionIds":["thread-tasks","thread-settings","thread-mute","thread-delete"],
         "overflowActionIds":["thread-timeline"],
         "overflowLabel":"更多操作",
         "overflowAttention":false}
        """
        var tapped: [String] = []
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: json, onTap: { tapped.append($0) }))

        XCTAssertEqual(items.leading.count, 1)
        let back = items.leading[0]
        XCTAssertEqual(back.primaryAction?.title, "", "bar button stays icon-only")
        let backMenuRep = try XCTUnwrap(back.menuRepresentation as? UIAction)
        XCTAssertEqual(backMenuRep.identifier.rawValue, "back")
        XCTAssertEqual(backMenuRep.title, "返回")
        XCTAssertNotNil(backMenuRep.image)
        XCTAssertNil(backMenuRep.subtitle)
        XCTAssertFalse(backMenuRep.attributes.contains(.disabled))
        XCTAssertFalse(backMenuRep.attributes.contains(.destructive))

        XCTAssertEqual(items.trailing.count, 5, "4 visible actions + ⋯")
        let visibleItems = Array(items.trailing.prefix(4))
        for item in visibleItems {
            XCTAssertEqual(item.primaryAction?.title, "", "visible bar buttons stay icon-only")
        }

        let menuReps = try visibleItems.map { try XCTUnwrap($0.menuRepresentation as? UIAction) }
        XCTAssertEqual(menuReps.map(\.identifier.rawValue), ["thread-tasks", "thread-settings", "thread-mute", "thread-delete"])
        XCTAssertEqual(menuReps.map(\.title), ["任务", "设置", "静音", "删除"])
        XCTAssertEqual(menuReps.map(\.subtitle), [nil, "2 new", nil, nil])
        XCTAssertEqual(menuReps.map { $0.attributes.contains(.disabled) }, [false, false, true, false])
        XCTAssertEqual(menuReps.map { $0.attributes.contains(.destructive) }, [false, false, false, true])
        for rep in menuReps {
            XCTAssertNotNil(rep.image)
        }

        // Verify invoking the menuRepresentation action forwards the tap by id.
        let perform = NSSelectorFromString("performWithSender:target:")
        if menuReps[0].responds(to: perform) {
            menuReps[0].perform(perform, with: nil, with: nil)
            XCTAssertEqual(tapped, ["thread-tasks"])
        }

        let more = items.trailing[4]
        let moreMenuRep = try XCTUnwrap(more.menuRepresentation as? UIMenu)
        XCTAssertEqual(moreMenuRep.title, "更多操作")
        XCTAssertNotNil(moreMenuRep.image)
        XCTAssertNil(moreMenuRep.subtitle)
        let moreMenuRepRows = try XCTUnwrap(moreMenuRep.children as? [UIAction])
        XCTAssertEqual(moreMenuRepRows.map(\.identifier.rawValue), ["thread-timeline"])
        XCTAssertEqual(moreMenuRepRows.map(\.title), ["时间线"])
    }

    /// When `overflowLabel` is absent, `more.menuRepresentation` falls back to `"More"`, and when
    /// attention items live in overflow, `more.menuRepresentation` carries their attention subtitle
    /// and titled child actions.
    @available(iOS 27.1, *)
    func testOverflowMenuRepresentationFallbackTitleAndAttentionSubtitle() throws {
        let json = """
        {"version":1,
         "primary":[],
         "actions":[{"id":"thread-search","label":"Search","systemSymbol":"magnifyingglass","enabled":true,"attention":false},
                    {"id":"thread-settings","label":"Settings","systemSymbol":"gearshape","enabled":true,"attention":true,"attentionDescription":"2 new"}],
         "visibleActionIds":["thread-search"],
         "overflowActionIds":["thread-settings"],
         "overflowAttention":false}
        """
        let items = try XCTUnwrap(RaftIosSideActionItems.make(json: json, onTap: { _ in }))

        XCTAssertEqual(items.trailing.count, 2)
        let more = items.trailing[1]
        let moreMenuRep = try XCTUnwrap(more.menuRepresentation as? UIMenu)
        XCTAssertEqual(moreMenuRep.title, "More")
        XCTAssertNotNil(moreMenuRep.image)
        XCTAssertEqual(moreMenuRep.subtitle, "2 new")
        let moreMenuRepRows = try XCTUnwrap(moreMenuRep.children as? [UIAction])
        XCTAssertEqual(moreMenuRepRows.map(\.title), ["Settings"])
        XCTAssertEqual(moreMenuRepRows.map(\.subtitle), ["2 new"])
    }
}
