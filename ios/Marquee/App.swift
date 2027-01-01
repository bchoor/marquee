// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

final class Launch:NSObject,UIApplicationDelegate {
    /// iPhone screens stand upright; the player also lies down
    @MainActor static var turns = UIDevice.current.userInterfaceIdiom == .pad ? UIInterfaceOrientationMask.all : .portrait
    func application(_ app:UIApplication,supportedInterfaceOrientationsFor window:UIWindow?) -> UIInterfaceOrientationMask { Self.turns }
    func application(_ app:UIApplication,handleEventsForBackgroundURLSession id:String,completionHandler:@escaping () -> Void) {
        Transfers.shared.attach(completionHandler)
    }
}

@main
struct MarqueeApp:App {
    @UIApplicationDelegateAdaptor(Launch.self) private var launch
    @State private var store = Store()
    @StateObject private var tv = LiveModel()
    @Environment(\.scenePhase) private var phase
    var body:some Scene {
        WindowGroup {
            Group {
                switch store.phase {
                case .opening: Look.page.ignoresSafeArea()
                case .locked:
                    VStack(spacing:16) {
                        Notice(icon:"lock.fill",title:"Can’t open your saved account",text:"Unlock this device, then try again.")
                        Button("Try again") { Task { await store.open() } }.buttonStyle(PlayStyle(wide:false))
                    }.frame(maxWidth:.infinity,maxHeight:.infinity).background(Look.page)
                case .choosing: Connect()
                case .open: Tabs().id(store.provider)
                }
            }
            .environment(store).environmentObject(tv)
            .foregroundStyle(Look.text).tint(Look.accent).preferredColorScheme(.dark)
            .task { await store.open(); await store.refresh() }
            .task { await store.downloads.run() }
            .onChange(of:phase) { if phase != .inactive { store.downloads.front(phase == .active) }; if phase == .active { Task { await store.refresh() } } }
            .onOpenURL { link in Task { await store.follow(link) } }
            .alert("Something went wrong",isPresented:Binding(get:{ store.failure != nil },set:{ if !$0 { store.failure = nil } })) {
                Button("OK",role:.cancel) {}
            } message: { Text(store.failure ?? "") }
            .fullScreenCover(item:Binding(get:{ store.playing },set:{ store.playing = $0 })) { item in
                PlayerScreen(first:item).environment(store)
            }
        }
    }
}

extension Store {
    /// marquee://downloads, marquee://title/movie/<id>
    func follow(_ link:URL) async {
        guard phase == .open, link.scheme == "marquee" else { return }
        let parts = link.pathComponents.filter { $0 != "/" }
        switch link.host() {
        case "home": page = .home
        case "discover": page = .discover
        case "downloads": page = .downloads
        case "live": page = .live
        case "search": page = .search
        case "title" where parts.count == 2:
            guard let movie = await details(parts[0],parts[1]) else { return }
            page = .home
            asked = movie
        default: break
        }
    }
}

struct Tabs:View {
    @Environment(Store.self) private var store
    @EnvironmentObject private var tv:LiveModel
    @Environment(\.horizontalSizeClass) private var width
    @State private var settings = false
    private var wide:Bool { width == .regular }
    var body:some View {
        @Bindable var store = store
        TabView(selection:$store.page) {
            Tab("Home",systemImage:"house",value:Store.Page.home) { Pages { HomeScreen(settings:$settings) } }
            Tab("Discover",systemImage:"safari",value:Store.Page.discover) { Pages { DiscoverScreen() } }
            Tab("Live TV",systemImage:"tv",value:Store.Page.live) { LiveGuide() }
            if wide {
                ForEach(store.kinds,id:\.self) { kind in
                    Tab(Store.title(kind),systemImage:kind == "movie" ? "film" : kind == "series" ? "play.tv" : "square.stack",value:Store.Page.kind(kind)) {
                        Pages { KindScreen(kind:kind) }
                    }
                }
                Tab("My List",systemImage:"bookmark",value:Store.Page.list) { Pages { ListScreen() } }
            }
            Tab("Downloads",systemImage:"arrow.down.to.line",value:Store.Page.downloads) { Pages { DownloadsScreen() } }
            Tab(value:Store.Page.search,role:.search) { Pages { SearchScreen() } }
        }
        .tabViewStyle(.sidebarAdaptable)
        .defaultAdaptableTabBarPlacement(.sidebar)
        .tabViewSidebarHeader { Text("Marquee").font(.title.bold()).frame(maxWidth:.infinity,alignment:.leading).padding(.bottom,10) }
        .tabViewSidebarBottomBar {
            Button { settings = true } label: {
                HStack(spacing:12) { Face(name:store.account.profile.name,size:34); Text(store.account.profile.name).font(.headline); Spacer() }
                    .contentShape(Rectangle())
            }.buttonStyle(.plain).padding().accessibilityIdentifier("settings")
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .sheet(isPresented:$settings) { SettingsScreen() }
        .task {
            if store.account.liveID == nil { store.account.liveID = UUID() }
            if let id = store.account.liveID { await tv.load(id) }
        }
        .task { await store.loadHome() }
    }
}

struct Face:View {
    let name:String
    var size:CGFloat = 42
    var body:some View {
        Text(name.prefix(1).uppercased()).font(.system(size:size*0.45,weight:.bold)).foregroundStyle(Look.ink)
            .frame(width:size,height:size).background(Look.accent,in:Circle())
    }
}

/// One tab's stack: any title in it opens its page
struct Pages<Content:View>:View {
    @ViewBuilder let content:Content
    @Environment(Store.self) private var store
    @State private var path = NavigationPath()
    var body:some View {
        NavigationStack(path:$path) {
            content.background(Look.page)
                .navigationDestination(for:Movie.self) { TitleScreen(basic:$0) }
        }
        .onChange(of:store.asked,initial:true) {
            guard let movie = store.asked, store.page == .home else { return }
            store.asked = nil
            path = NavigationPath([movie])
        }
    }
}
