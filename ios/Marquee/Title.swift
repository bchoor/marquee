// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

struct TitleScreen:View {
    let basic:Movie
    enum Part:Hashable { case episodes, similar, cast }
    @Environment(Store.self) private var store
    @Environment(\.horizontalSizeClass) private var width
    @Environment(\.dismiss) private var dismiss
    @State private var whole:Movie?
    @State private var loading = true
    @State private var season = 1
    @State private var picked:Episode?
    @State private var part = Part.episodes
    @State private var similar = [Movie]()
    @State private var finder = Finder()
    @State private var sources = false
    @State private var keeping:Keeping?
    @State private var adding = false
    @State private var wide = false

    private var movie:Movie { whole ?? basic }
    private var show:Bool { movie.videos?.contains { $0.season != nil } == true }
    private var seasons:[Int] { Set((movie.videos ?? []).compactMap(\.season)).sorted { ($0 == 0 ? .max : $0) < ($1 == 0 ? .max : $1) } }
    private var video:String { picked?.id ?? movie.id }
    private var waits:Bool { movie.type == "series" && picked == nil }

    var body:some View {
        ScrollViewReader { page in ScrollView {
            VStack(alignment:.leading,spacing:22) {
                Hero(movie:movie) {
                    Name(movie:movie)
                    Facts(movie:movie,seasons:show ? seasons.filter { $0 > 0 }.count : nil)
                    if let text = movie.description { Blurb(text:text) }
                    actions
                    if !wide { SourceLine(finder:finder,local:store.local(video)) { sources = true } }
                }
                HStack(alignment:.top,spacing:20) {
                    parts
                    if wide && !waits {
                        SourceList(finder:finder,movie:movie,typing:{
                            // Once the keyboard is up, the list starts at the top of what it leaves free
                            Task { try? await Task.sleep(for:.seconds(0.4)); withAnimation { page.scrollTo("sources",anchor:.top) } }
                        }) { store.play(movie,picked,$0,chosen:true) }
                            .padding(18).background(Look.surface,in:RoundedRectangle(cornerRadius:22)).frame(width:380).padding(.trailing,Look.edge)
                            .background(alignment:.top) { Color.clear.frame(height:1).id("sources").padding(.top,-84) }
                    }
                }
            }.padding(.bottom,40)
        } }
        .scrollIndicators(.hidden).scrollDismissesKeyboard(.immediately).ignoresSafeArea(edges:.top).background(Look.page)
        .onGeometryChange(for:Bool.self) { $0.size.width > 860 } action: { wide = $0 }
        .toolbarBackground(.hidden,for:.navigationBar)
        .toolbar {
            ToolbarItem(placement:.topBarTrailing) { ShareLink(item:movie.name).tint(Look.text) }
            ToolbarItem(placement:.topBarTrailing) {
                Menu("More",systemImage:"ellipsis") {
                    Button(store.seen(video) ? "Mark as not watched" : "Mark as watched",systemImage:"eye") { store.setSeen(movie,picked,!store.seen(video)) }.disabled(waits)
                    if show {
                        let on = store.account.following?.contains(movie.id) == true
                        Button(on ? "Stop keeping next episodes" : "Keep next episodes ready",systemImage:on ? "xmark" : "arrow.down.to.line") { store.follow(movie,!on) }
                    }
                }.tint(Look.text)
            }
        }
        .sheet(isPresented:$sources) {
            ScrollView { VStack(spacing:16) {
                SheetTitle(title:"Sources")
                SourceList(finder:finder,movie:movie,titled:false) { stream in sources = false; store.play(movie,picked,stream,chosen:true) }
            }.padding(20) }.scrollDismissesKeyboard(.immediately).background(Look.surface).presentationDetents([.large]).presentationBackground(Look.surface)
        }
        .sheet(item:$keeping) { KeepSheet(item:$0) }
        .task {
            whole = await store.details(basic.type,basic.id)
            if let next = store.current(movie), show { picked = next; season = next.season ?? 1 } else if !show { part = .similar }
            loading = false
            similar = await API.shared.similar(movie,store.account.sources)
        }
        .task(id:[loading ? "" : video,"\(store.cellular)"]) {
            guard !loading, !waits else { return }
            await finder.find(movie,picked,store.account.sources,store.purpose)
        }
        .onChange(of:store.playing?.video) { _,now in
            // Back from the player: go on where it stopped
            if now == nil, show, let next = store.current(movie) { picked = next; season = next.season ?? season }
        }
    }

    private var actions:some View {
        HStack(spacing:10) {
            let spot = store.spot(movie,video)
            Button { store.play(movie,picked,finder.ranked.line) } label: {
                Label([(spot?.position ?? 0) > 0 ? "Resume" : "Play",picked?.code].compactMap { $0 }.joined(separator:" "),systemImage:"play.fill")
            }.buttonStyle(PlayStyle(wide:width != .regular)).disabled(loading || waits).accessibilityIdentifier("play")
            if show {
                Button {
                    adding = true
                    Task { store.follow(movie,true); await store.keepNext(movie,after:before); adding = false }
                } label: {
                    if adding { ProgressView() } else { Label("Next \(store.downloads.rules.ahead)",systemImage:"arrow.down.to.line") }
                }.buttonStyle(QuietStyle()).disabled(adding || waits)
            } else {
                Button("Download",systemImage:"arrow.down.to.line") { keeping = Keeping(movie:movie,episode:picked) }
                    .labelStyle(.iconOnly).buttonStyle(QuietStyle(round:true)).disabled(loading || waits)
            }
            ListButton(movie:movie)
        }
    }
    /// Counting starts at the episode picked now
    private var before:Episode? {
        guard let picked, let all = movie.videos, let i = all.firstIndex(where:{ $0.id == picked.id }), i > 0 else { return nil }
        return all[i-1]
    }

    private var parts:some View {
        VStack(alignment:.leading,spacing:14) {
            HStack(spacing:4) {
                if show { tab(.episodes,"Episodes") }
                if !similar.isEmpty { tab(.similar,"Similar") }
                if movie.cast?.isEmpty == false { tab(.cast,"Cast") }
                Spacer(minLength:0)
                if show && part == .episodes && seasons.count > 1 {
                    Menu {
                        Picker("Season",selection:$season) { ForEach(seasons,id:\.self) { Text($0 == 0 ? "Specials" : "Season \($0)") } }
                    } label: {
                        HStack(spacing:6) { Text(season == 0 ? "Specials" : "Season \(season)"); Image(systemName:"chevron.down").font(.caption.bold()) }
                            .font(.subheadline.weight(.semibold)).foregroundStyle(Look.text).padding(.horizontal,16).frame(height:40).background(Look.raised,in:Capsule())
                    }
                }
            }.padding(.horizontal,Look.edge)
            switch part {
            case .episodes:
                if loading { ProgressView().frame(maxWidth:.infinity).padding(40) }
                LazyVStack(spacing:6) {
                    ForEach((movie.videos ?? []).filter { $0.season == season }) { episode in
                        EpisodeRow(movie:movie,episode:episode,on:episode.id == picked?.id && wide) {
                            if wide { picked = episode } else { store.play(movie,episode,episode.id == picked?.id ? finder.ranked.line : []) }
                        } keep: { keeping = Keeping(movie:movie,episode:episode) }
                    }
                }.padding(.horizontal,Look.edge-10)
            case .similar: PosterGrid(movies:similar)
            case .cast:
                VStack(alignment:.leading,spacing:12) { ForEach(movie.cast ?? [],id:\.self) { Text($0) } }.padding(.horizontal,Look.edge)
            }
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
    private func tab(_ one:Part,_ name:String) -> some View {
        Button { part = one } label: {
            Text(name).font(.subheadline.weight(.semibold)).foregroundStyle(part == one ? Look.ink : Look.text)
                .padding(.horizontal,16).frame(height:40).background(part == one ? Look.peach : .clear,in:Capsule()).contentShape(Capsule())
        }.buttonStyle(.plain).accessibilityAddTraits(part == one ? .isSelected : [])
    }
}

/// Three lines, all of it on a tap
struct Blurb:View {
    let text:String
    @State private var open = false
    var body:some View {
        Text(text).font(.subheadline).lineLimit(open ? nil : 3).onTapGesture { withAnimation { open.toggle() } }
    }
}

struct EpisodeRow:View {
    let movie:Movie
    let episode:Episode
    let on:Bool
    let open:() -> Void
    let keep:() -> Void
    @Environment(Store.self) private var store
    var body:some View {
        let spot = store.spot(movie,episode.id)
        HStack(spacing:12) {
            Button(action:open) {
                HStack(spacing:12) {
                    Art(address:episode.thumbnail,title:episode.code,pixels:420).frame(width:132,height:75)
                        .overlay(alignment:.bottom) { if let spot, spot.position > 0 { Bar(value:spot.position/spot.duration,height:3).padding(6) } }
                        .clipShape(RoundedRectangle(cornerRadius:10))
                    VStack(alignment:.leading,spacing:3) {
                        Text("\(episode.number ?? 0) · \(episode.title)").font(.subheadline.weight(.semibold)).lineLimit(2)
                        Text(detail(spot)).font(.footnote).foregroundStyle(Look.muted).lineLimit(2)
                    }
                    Spacer(minLength:0)
                }.contentShape(Rectangle())
            }.buttonStyle(RowPress()).disabled(!episode.aired)
            KeepMark(video:episode.id,keep:keep).disabled(!episode.aired)
        }
        .padding(10).background(on ? Look.raised : .clear,in:RoundedRectangle(cornerRadius:16))
        .opacity(episode.aired ? 1 : 0.5)
        .contextMenu {
            Button(store.seen(episode.id) ? "Mark as not watched" : "Mark as watched",systemImage:"eye") { store.setSeen(movie,episode,!store.seen(episode.id)) }
        }
    }
    private func detail(_ spot:ProgressEntry?) -> String {
        if !episode.aired, let day = episode.released?.prefix(10) { return "Airs \(day)" }
        let state = spot.flatMap { $0.position > 0 ? $0.left : nil } ?? (store.seen(episode.id) ? "Watched" : nil)
        return [state,episode.overview].compactMap { $0 }.joined(separator:". ")
    }
}
/// Arrow, ring or tick: not here, on its way, here
struct KeepMark:View {
    let video:String
    let keep:() -> Void
    @Environment(Store.self) private var store
    var body:some View {
        let item = store.downloads.item(video)
        Button(action:keep) {
            Group {
                switch item?.state {
                case nil: Image(systemName:"arrow.down.to.line")
                case .ready: Image(systemName:"checkmark").foregroundStyle(Look.go)
                case .failed: Image(systemName:"exclamationmark.triangle").foregroundStyle(Look.warn)
                case .running,.paused,.shrinking:
                    let part = item?.part ?? 0
                    Circle().stroke(Look.raised,lineWidth:3).overlay {
                        Circle().trim(from:0,to:max(0.04,part)).stroke(Look.accent,style:.init(lineWidth:3,lineCap:.round)).rotationEffect(.degrees(-90))
                    }.frame(width:20,height:20)
                }
            }.font(.body.weight(.semibold)).frame(width:44,height:44).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(item == nil ? "Download" : item?.ready == true ? "On this device" : "Downloading")
    }
}
