// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import UIKit

/// The sidebar fills its focused row with the accent, and the system writes on it in white.
/// This writes on the gold in ink, as everywhere else. SwiftUI has no setting for it, so the
/// rows come through the sidebar's own delegate, which passes everything else on to SwiftUI's.
struct SidebarInk:UIViewControllerRepresentable {
    func makeUIViewController(context:Context) -> Finder { Finder() }
    func updateUIViewController(_ finder:Finder,context:Context) { finder.attach() }

    final class Finder:UIViewController {
        private var ink:Ink?
        override func viewDidAppear(_ animated:Bool) { super.viewDidAppear(animated); attach() }
        func attach() {
            guard let bar = tabBarController, !(bar.sidebar.delegate is Ink) else { return }
            ink = Ink(bar.sidebar.delegate)
            bar.sidebar.delegate = ink
            bar.tabs.forEach { bar.sidebar.reconfigureItem(for:$0) }
        }
    }
    final class Ink:NSObject,UITabBarController.Sidebar.Delegate {
        private weak var first:(any UITabBarController.Sidebar.Delegate)?
        init(_ first:(any UITabBarController.Sidebar.Delegate)?) { self.first = first }
        override func responds(to call:Selector!) -> Bool { super.responds(to:call) || first?.responds(to:call) == true }
        override func forwardingTarget(for call:Selector!) -> Any? { first?.responds(to:call) == true ? first : super.forwardingTarget(for:call) }

        func tabBarController(_ bar:UITabBarController,sidebar:UITabBarController.Sidebar,itemFor request:UITabSidebarItem.Request) -> UITabSidebarItem {
            let item = first?.tabBarController?(bar,sidebar:sidebar,itemFor:request) ?? UITabSidebarItem(request:request)
            if let list = item.contentConfiguration as? UIListContentConfiguration {
                item.contentConfiguration = Row(list:list).updated(for:item.configurationState)
            }
            return item
        }
    }
    /// The system's own row. It asks for a new one whenever the focus moves, so the ink never stays behind
    struct Row:UIContentConfiguration {
        let list:UIListContentConfiguration
        var shown:UIListContentConfiguration
        init(list:UIListContentConfiguration) { self.list = list; shown = list }
        func makeContentView() -> UIView & UIContentView { RowView(self) }
        func updated(for state:UIConfigurationState) -> Row {
            var row = self
            row.shown = list.updated(for:state)
            if (state as? UICellConfigurationState)?.isFocused == true {
                row.shown.textProperties.color = UIColor(Look.ink)
                row.shown.imageProperties.tintColor = UIColor(Look.ink)
            }
            return row
        }
    }
    final class RowView:UIView,UIContentView {
        private let list:UIListContentView
        var configuration:UIContentConfiguration { didSet { if let row = configuration as? Row { list.configuration = row.shown } } }
        init(_ row:Row) {
            list = UIListContentView(configuration:row.shown)
            configuration = row
            super.init(frame:.zero)
            preservesSuperviewLayoutMargins = true
            list.translatesAutoresizingMaskIntoConstraints = false
            addSubview(list)
            NSLayoutConstraint.activate([list.leadingAnchor.constraint(equalTo:leadingAnchor),list.trailingAnchor.constraint(equalTo:trailingAnchor),
                                         list.topAnchor.constraint(equalTo:topAnchor),list.bottomAnchor.constraint(equalTo:bottomAnchor)])
        }
        required init?(coder:NSCoder) { nil }
    }
}
