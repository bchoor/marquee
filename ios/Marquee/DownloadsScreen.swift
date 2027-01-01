// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// A film, or all the kept episodes of one show
struct Kept:Identifiable {
    let movie:Movie
    let items:[Download]
    var id:String { movie.id }
    static func group(_ items:[Download]) -> [Kept] {
        var order = [String](), all = [String:[Download]]()
        for item in items { if all[item.movie.id] == nil { order.append(item.movie.id) }; all[item.movie.id,default:[]].append(item) }
        return order.map { id in
            Kept(movie:all[id]![0].movie,items:all[id]!.sorted { ($0.episode?.season ?? 0,$0.episode?.number ?? 0) < ($1.episode?.season ?? 0,$1.episode?.number ?? 0) })
        }
    }
}

struct DownloadsScreen:View {
    @Environment(Store.self) private var store
    private let columns = [GridItem(.adaptive(minimum:330),spacing:12)]
    var body:some View {
        let keeper = store.downloads, coming = keeper.coming, ready = Kept.group(keeper.ready)
        ScrollView {
            VStack(alignment:.leading,spacing:24) {
                space.padding(.horizontal,Look.edge)
                if keeper.items.isEmpty {
                    Notice(icon:"arrow.down.to.line",title:"Nothing here yet",text:"Tap the arrow on a film or an episode. Marquee picks a small copy that looks good on this \(Screen.here.name).")
                }
                if !coming.isEmpty {
                    Heading(title:"In progress",count:coming.count)
                    LazyVGrid(columns:columns,spacing:12) { ForEach(coming) { CopyCard(item:$0) } }.padding(.horizontal,Look.edge)
                }
                if !ready.isEmpty {
                    Heading(title:"Ready to watch",count:ready.count)
                    LazyVGrid(columns:columns,spacing:12) {
                        ForEach(ready) { group in
                            if group.items.count == 1 { CopyCard(item:group.items[0]) }
                            else { NavigationLink { KeptShow(id:group.id) } label: { ShowCard(group:group) }.buttonStyle(RowPress()) }
                        }
                    }.padding(.horizontal,Look.edge)
                }
            }.padding(.vertical,8)
        }
        .navigationTitle("Downloads")
        .alert("Downloads",isPresented:Binding(get:{ keeper.problem != nil },set:{ if !$0 { keeper.problem = nil } })) { Button("OK",role:.cancel) {} } message: { Text(keeper.problem ?? "") }
    }
    private var space:some View {
        let keeper = store.downloads, used = Double(keeper.used), coming = Double(keeper.onTheWay), limit = Double(keeper.limit)
        return VStack(alignment:.leading,spacing:12) {
            HStack(alignment:.firstTextBaseline,spacing:8) {
                Text(keeper.used == 0 ? "0 GB" : gigabytes(keeper.used)).font(.title.bold())
                Text("of \(keeper.rules.limit) GB").foregroundStyle(Look.muted)
                Spacer()
                NavigationLink { StorageScreen() } label: { Label("Storage",systemImage:"slider.horizontal.3").font(.subheadline.weight(.semibold)).padding(.horizontal,16).frame(height:42).background(Look.raised,in:Capsule()) }
                    .buttonStyle(.plain).accessibilityIdentifier("storage")
            }
            GeometryReader { box in
                HStack(spacing:0) {
                    Look.accent.frame(width:box.size.width*min(1,used/limit))
                    Look.peach.frame(width:box.size.width*min(max(0,1-used/limit),coming/limit))
                    Look.raised
                }.clipShape(Capsule())
            }.frame(height:9)
            HStack(spacing:14) {
                key(Look.accent,"Ready")
                if coming > 0 { key(Look.peach,"On the way, " + gigabytes(keeper.onTheWay)) }
            }
        }
    }
    private func key(_ color:Color,_ text:String) -> some View {
        HStack(spacing:6) { Circle().fill(color).frame(width:8,height:8); Text(text).font(.footnote).foregroundStyle(Look.muted) }
    }
}
struct KeptShow:View {
    let id:String
    @Environment(Store.self) private var store
    var body:some View {
        let items = Kept.group(store.downloads.ready).first { $0.id == id }?.items ?? []
        ScrollView {
            LazyVGrid(columns:[GridItem(.adaptive(minimum:330),spacing:12)],spacing:12) { ForEach(items) { CopyCard(item:$0,name:$0.episode.map { $0.code + " · " + $0.title }) } }.padding(Look.edge)
        }.background(Look.page).navigationTitle(items.first?.movie.name ?? "Downloads")
    }
}
struct ShowCard:View {
    let group:Kept
    var body:some View {
        HStack(spacing:14) {
            Art(address:group.movie.poster,title:group.movie.name,pixels:300).frame(width:56,height:84).clipShape(RoundedRectangle(cornerRadius:8))
            VStack(alignment:.leading,spacing:4) {
                Text(group.movie.name).font(.headline).lineLimit(2)
                Text("\(group.items.count) episodes · " + gigabytes(group.items.reduce(0) { $0 + $1.bytes })).font(.footnote).foregroundStyle(Look.muted)
            }
            Spacer(minLength:0)
            Image(systemName:"chevron.right").foregroundStyle(Look.muted).frame(width:44)
        }.padding(12).background(Look.surface,in:RoundedRectangle(cornerRadius:18)).contentShape(Rectangle())
    }
}
struct CopyCard:View {
    let item:Download
    var name:String?
    @Environment(Store.self) private var store
    var body:some View {
        let keeper = store.downloads
        VStack(spacing:12) {
            HStack(spacing:14) {
                Button { if item.ready { play() } } label: {
                    HStack(spacing:14) {
                        Art(address:item.movie.poster,title:item.movie.name,pixels:300).frame(width:56,height:84).clipShape(RoundedRectangle(cornerRadius:8))
                        VStack(alignment:.leading,spacing:4) {
                            Text(name ?? item.name).font(.headline).lineLimit(2)
                            status
                            if !item.ready { Bar(value:item.part).padding(.top,4) }
                        }
                        Spacer(minLength:0)
                    }.contentShape(Rectangle())
                }.buttonStyle(RowPress())
                if item.ready { act(item.pinned ? "Kept" : "Play",item.pinned ? "pin.fill" : "play.fill") { play() } }
            }
            if !item.ready {
                HStack(spacing:8) {
                    if case .failed = item.state { wide("Try again","arrow.clockwise") { Task { await store.retry(item) } } }
                    else { wide("Watch now","play.fill",play).accessibilityIdentifier("watch-now") }
                    switch item.state {
                    case .running,.shrinking: act("Pause","pause.fill",filled:true) { keeper.pause(item.id) }
                    case .paused: act("Go on",item.file == nil ? "arrow.down.to.line" : "arrow.clockwise",filled:true) { keeper.resume(item.id) }
                    default: EmptyView()
                    }
                    act("Cancel","xmark",filled:true) { keeper.remove(item.id) }
                }
            }
        }
        .padding(12).background(Look.surface,in:RoundedRectangle(cornerRadius:18))
        .contextMenu {
            if item.ready { Button(item.pinned ? "Stop keeping" : "Keep until I remove it",systemImage:item.pinned ? "pin.slash" : "pin") { keeper.pin(item.id) } }
            NavigationLink(value:item.movie) { Label("Go to title",systemImage:"info.circle") }
            Button("Remove from this \(Screen.here.name)",systemImage:"trash",role:.destructive) { keeper.remove(item.id) }
        }
    }
    private func play() {
        Task { store.play(await store.details(item.movie.type,item.movie.id) ?? item.movie,item.episode) }
    }
    private func wide(_ name:String,_ icon:String,_ run:@escaping () -> Void) -> some View {
        Button(action:run) {
            Label(name,systemImage:icon).font(.subheadline.weight(.semibold)).foregroundStyle(Look.ink).frame(maxWidth:.infinity,minHeight:44).background(.white,in:Capsule()).contentShape(Capsule())
        }.buttonStyle(.plain)
    }
    private func act(_ name:String,_ icon:String,filled:Bool = false,_ run:@escaping () -> Void) -> some View {
        Button(name,systemImage:icon,action:run).labelStyle(.iconOnly).font(filled ? .body.weight(.semibold) : .title3).frame(width:44,height:44)
            .background(filled ? Look.raised : .clear,in:Circle()).contentShape(Rectangle()).buttonStyle(.plain)
    }
    private var status:some View {
        let size = gigabytes(item.bytes), keeper = store.downloads, here = item.bytes > 0 ? progress(item.received,item.bytes) : gigabytes(item.received)
        let aim = keeper.aim(item).map { ", will be about " + gigabytes($0) } ?? ""
        let (text,color):(String,Color) = switch item.state {
        case .running: (item.received == 0 ? (item.wifiOnly && store.cellular ? "Waiting for Wi-Fi" : "Starting") + (item.bytes > 0 ? " · \(size)" : "") : here + (keeper.left(item).map { " · about \($0) min left" } ?? ""),Look.muted)
        case .shrinking where keeper.playing == item.id: ("Gets smaller after you watch",Look.muted)
        case .shrinking: (keeper.resting ? "Waits for a charger, then gets smaller" : (item.shrunk.map { "Making it smaller · \(Int($0*100))%" } ?? "Waits to be made smaller") + aim,Look.muted)
        case .paused where item.file != nil: ("Paused before getting smaller · \(size)",Look.muted)
        case .paused: ("Paused · " + here,Look.muted)
        case .failed(let why): (why,Look.warn)
        case .ready: stays(size)
        }
        return Text(text).font(.footnote).foregroundStyle(color).lineLimit(2)
    }
    private func stays(_ size:String) -> (String,Color) {
        if item.pinned { return (size + " · kept until you remove it",Look.muted) }
        guard let day = store.downloads.leaves(item) else { return (size,Look.muted) }
        let left = Int((day.timeIntervalSinceNow/86400).rounded(.up))
        let when = left <= 0 ? "leaves today" : left == 1 ? "leaves tomorrow" : "leaves in \(left) days"
        if item.watched != nil { return (size + " · watched, " + when,Look.warn) }
        return (left <= 5 ? "\(size) · \(when)" : [size,item.note ?? item.quality].compactMap { $0 }.joined(separator:" · "),left <= 5 ? Look.warn : Look.muted)
    }
}

struct StorageScreen:View {
    @Environment(Store.self) private var store
    @State private var step = 3.0
    @State private var free:Int64 = 0
    var body:some View {
        let keeper = store.downloads
        let sizes = steps(keeper), limit = sizes[min(sizes.count-1,Int(step))]
        ScrollView {
            VStack(alignment:.leading,spacing:24) {
                Panel {
                    VStack(alignment:.leading,spacing:10) {
                        HStack { Text("Marquee may use"); Spacer(); Text("\(limit) GB").fontWeight(.bold).foregroundStyle(Look.peach) }
                        Slider(value:$step,in:0...Double(max(1,sizes.count-1)),step:1) { Text("Space") } onEditingChanged: { if !$0 { keeper.rules.limit = limit } }.tint(Look.accent).id(sizes.count)
                        Text("Room for about \(Int(Double(limit)/(keeper.rules.films*2))) movies. This \(Screen.here.name) has \(gigabytes(free)) free.").font(.footnote).foregroundStyle(Look.muted)
                    }
                }
                Panel(title:"Clearing up") {
                    Setting(title:"Remove watched") { pick("Remove watched",at:\.watchedDays,[0:"Right away",1:"After 1 day",2:"After 2 days",7:"After a week",-1:"Only when full"]) }
                    Setting(title:"Remove unwatched") { pick("Remove unwatched",at:\.unwatchedDays,[7:"After a week",30:"After 30 days",90:"After 90 days",-1:"Only when full"]) }
                    Setting(title:"Keep next episodes ready",note:"When a small copy exists") { pick("Next episodes",at:\.ahead,[1:"1",2:"2",3:"3",5:"5"]) }
                }
                Text("When space runs out, watched copies go first, then the oldest. Kept ones stay.").font(.footnote).foregroundStyle(Look.muted).padding(.horizontal,4).padding(.top,-14)
                Panel(title:"Download size") {
                    SizeDial(title:"Episodes",rate:Binding(get:{ keeper.rules.episodes },set:{ keeper.rules.episodes = $0 })) { "A 1 hour episode is about \(gigabytes(Int64($0*1e9))). A 30 minute one, \(gigabytes(Int64($0*5e8)))." }
                    SizeDial(title:"Movies",rate:Binding(get:{ keeper.rules.films },set:{ keeper.rules.films = $0 })) { "A 2 hour movie is about \(gigabytes(Int64($0*2e9)))." }
                }
                Text("Anything bigger gets made smaller on this \(Screen.here.name). You can change the size for any one download.").font(.footnote).foregroundStyle(Look.muted).padding(.horizontal,4).padding(.top,-14)
                Panel {
                    Setting(title:"Make files smaller") { Text("Above 20% battery").foregroundStyle(Look.muted) }
                    Setting(title:"Wi-Fi only") { Toggle("Wi-Fi only",isOn:Binding(get:{ keeper.rules.wifiOnly },set:{ keeper.rules.wifiOnly = $0 })).labelsHidden().tint(Look.accent) }
                }
            }.padding(Look.edge).frame(maxWidth:680).frame(maxWidth:.infinity)
        }
        .background(Look.page).navigationTitle("Storage and quality").navigationBarTitleDisplayMode(.inline)
        .task {
            free = await Task.detached { (try? URL.homeDirectory.resourceValues(forKeys:[.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? 0 }.value
            step = Double(steps(keeper).lastIndex { $0 <= keeper.rules.limit } ?? 0)
        }
    }
    /// Never offers more than the device has
    private func steps(_ keeper:Shelfkeeper) -> [Int] {
        let room = Int((free + keeper.used)/1_000_000_000)
        return [5,10,15,25,40,60,100,150,250,500].filter { $0 <= max(5,room) || $0 == keeper.rules.limit }
    }
    private func pick(_ name:String,at path:WritableKeyPath<KeepRules,Int>,_ options:[Int:String]) -> some View {
        Picker(name,selection:Binding(get:{ store.downloads.rules[keyPath:path] },set:{ store.downloads.rules[keyPath:path] = $0 })) {
            ForEach(options.keys.sorted { ($0 < 0 ? .max : $0) < ($1 < 0 ? .max : $1) },id:\.self) { Text(options[$0]!).tag($0) }
        }
    }
}
/// Gigabytes an hour, with what that comes to
struct SizeDial:View {
    let title:String
    @Binding var rate:Double
    let note:(Double) -> String
    @State private var moving:Double?
    var body:some View {
        let now = moving ?? rate
        VStack(alignment:.leading,spacing:8) {
            HStack { Text(title); Spacer(); Text(hourly(now)).fontWeight(.bold).foregroundStyle(Look.peach) }
            Slider(value:Binding(get:{ now },set:{ moving = $0 }),in:KeepRules.dial,step:0.05) { Text(title) } onEditingChanged: { if !$0, let moving { rate = moving; self.moving = nil } }
                .tint(Look.accent).accessibilityValue(hourly(now))
            Text(note(now)).font(.footnote).foregroundStyle(Look.muted)
        }
    }
}
