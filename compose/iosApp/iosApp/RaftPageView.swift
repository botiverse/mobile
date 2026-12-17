import Foundation
import SwiftUI

/// SwiftUI root of a page stack: a `RaftIosNavigationHostViewController` wrapping a
/// `UINavigationController` whose root is the page for [pageName] (a `RaftPageViewController`
/// hosting the CMP page, see `RaftPageControllerFactory`). Further pages are pushed on the hosted
/// navigation controller, while stack-level overlays (such as iPhone Duo's persistent vertical
/// tab bar) are hosted as sibling child view controllers of the container.
struct RaftPageView: UIViewControllerRepresentable {
    var pageName: String
    var data: [String: Any]

    func makeUIViewController(context: Context) -> RaftIosNavigationHostViewController {
        let page = RaftPageControllerFactory.controller(pageName: pageName, pageData: data)
        return RaftIosNavigationHostViewController(rootViewController: page)
    }

    func updateUIViewController(_ uiViewController: RaftIosNavigationHostViewController, context: Context) {}
}
