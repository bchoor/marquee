// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// The title's page under the player while the film plays at the top
struct Beneath:View {
    let item:PlayItem
    let stream:Stream?
    let open:(Episode) -> Void
    let change:([Stream]) -> Void
    let leave:(Movie) -> Void
    @Environment(Store.self) private var store
    @State private var whole:Movie?
    @State private var similar = [Movie]()
    @State private var season:Int?
    @State private var finder = Finder()
    @State private var choosing = false
    @State private var keeping:Keeping?
    private var movie:Movie { whole ?? item.movie }
    private var seasons:[Int] { Set((movie.videos ?? []).compactMap(\.season)).sorted { ($0 == 0 ? .max : $0) < ($1 == 0 ? .max : $1) } }

    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:26) {
                VStack(alignment:.leading,spacing:14) {
                    VStack(alignment:.leading,spacing:4) {
                        Text(movie.name).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                        if let episode = item.episode { Text(episode.code + " · " + episode.title).font(.headline).foregroundStyle(Look.muted) }
                    }
                    if !item.live {
                        Facts(movie:movie)
                        if let text = item.episode?.overview ?? movie.description, !text.isEmpty { Blurb(text:text) }
                        HStack(spacing:10) {
                            ListButton(movie:movie)
                            KeepButton(video:item.video,size:46) { keeping = Keeping(movie:movie,episode:item.episode) }.buttonStyle(QuietStyle(round:true))
                        }
                        source
                    }
                }.padding(.horizontal,Look.edge)
                if seasons.count > 0, let season { episodes(season) }
                else if !similar.isEmpty {
                    VStack(alignment:.leading,spacing:12) {
                        Text("Similar").font(.title3.bold()).padding(.horizontal,Look.edge)
                        ScrollView(.horizontal) {
                            LazyHStack(alignment:.top,spacing:12) {
                                ForEach(similar) { one in Button { leave(one) } label: { Poster(movie:one) }.buttonStyle(RowPress()).frame(width:118).accessibilityLabel(one.name) }
                            }.padding(.horizontal,Look.edge)
                        }.scrollIndicators(.hidden)
                    }
                }
            }.padding(.vertical,18).frame(maxWidth:900).frame(maxWidth:.infinity)
        }
        .background(Look.page)
        .task(id:item.movie.id) {
            guard !item.live else { return }
            whole = await store.details(item.movie.type,item.movie.id)
            season = item.episode?.season
            if seasons.isEmpty { similar = await API.shared.similar(movie,store.account.sources) }
        }
        .onChange(of:item.episode?.id) { season = item.episode?.season }
        .sheet(item:$keeping) { KeepSheet(item:$0) }
        .sheet(isPresented:$choosing) {
            ScrollView { VStack(spacing:16) {
                SheetTitle(title:"Sources")
                SourceList(finder:finder,movie:movie,titled:false) { choosing = false; change($0) }
            }.padding(20) }.scrollDismissesKeyboard(.immediately).background(Look.surface).presentationDetents([.large]).presentationBackground(Look.surface)
                .task { if finder.video != item.video { await finder.find(movie,item.episode,store.account.sources,store.purpose) } }
        }
    }
    /// What plays now, and the way to another
    private var source:some View {
        Button { choosing = true } label: {
            HStack(spacing:10) {
                if let stream {
                    PictureTag(picture:stream.picture)
                    Text([stream.quality,stream.byteCount.map(gigabytes),stream.url.isFileURL ? "on this \(Screen.here.name)" : "playing now"].compactMap { $0 }.joined(separator:" · ")).lineLimit(1)
                } else { Text("Sources") }
                Spacer(minLength:0)
                Text("Change").foregroundStyle(Look.peach)
            }.font(.subheadline).padding(.horizontal,14).frame(minHeight:48).background(Look.surface,in:RoundedRectangle(cornerRadius:Look.corner))
        }.buttonStyle(RowPress()).accessibilityIdentifier("change-source")
    }
    private func episodes(_ now:Int) -> some View {
        VStack(alignment:.leading,spacing:10) {
            HStack {
                Text("Episodes").font(.title3.bold())
                Spacer()
                if seasons.count > 1 {
                    Menu {
                        Picker("Season",selection:Binding(get:{ now },set:{ season = $0 })) { ForEach(seasons,id:\.self) { Text($0 == 0 ? "Specials" : "Season \($0)") } }
                    } label: {
                        HStack(spacing:6) { Text(now == 0 ? "Specials" : "Season \(now)"); Image(systemName:"chevron.down").font(.caption.bold()) }
                            .font(.subheadline.weight(.semibold)).foregroundStyle(Look.text).padding(.horizontal,16).frame(height:40).background(Look.raised,in:Capsule())
                    }
                }
            }.padding(.horizontal,Look.edge)
            LazyVStack(spacing:6) {
                ForEach((movie.videos ?? []).filter { $0.season == now }) { one in
                    EpisodeRow(movie:movie,episode:one,on:one.id == item.episode?.id) { if one.id != item.episode?.id { open(one) } } keep: { keeping = Keeping(movie:movie,episode:one) }
                }
            }.padding(.horizontal,Look.edge-10)
        }
    }
}

/// One source of a live channel, as its row reads
struct SourceFace:Equatable { let title:String; let note:String; let on:Bool }

/// Under a live channel: what is on, its sources, then the other channels of its group
struct LiveBeneath:View {
    let item:PlayItem
    let index:Int
    let sources:[SourceFace]
    let pick:(Int) -> Void
    let tune:(PlayItem) -> Void
    @Environment(Store.self) private var store
    @EnvironmentObject private var tv:LiveModel
    @State private var mine:LiveRow?
    @State private var others = [LiveRow]()
    private struct Ask:Equatable { let id:String; let revision:Int }
    private var group:String { mine?.channel.group ?? "" }
    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:24) {
                VStack(alignment:.leading,spacing:6) {
                    Text(item.movie.name).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                    if let now = mine?.current {
                        Text(now.title).font(.headline).foregroundStyle(Look.muted)
                        Bar(value:min(1,max(0,Date().timeIntervalSince(now.start)/now.end.timeIntervalSince(now.start))),height:4).padding(.top,4)
                    }
                    if let next = mine?.next { Text("Next, \(next.start.formatted(date:.omitted,time:.shortened)): \(next.title)").font(.footnote).foregroundStyle(Look.muted) }
                }
                if item.streams.count > 1 {
                    VStack(alignment:.leading,spacing:8) {
                        Text("Sources").font(.title3.bold())
                        ForEach(Array(sources.enumerated()),id:\.offset) { i,one in
                            Button { if !one.on { pick(i) } } label: {
                                HStack(spacing:12) {
                                    Image(systemName:one.on ? "play.circle.fill" : "play.circle").font(.title2).foregroundStyle(one.on ? Look.accent : Look.muted)
                                    VStack(alignment:.leading,spacing:3) {
                                        Text(one.title).font(.subheadline.weight(.semibold))
                                        Text(one.note).font(.footnote).foregroundStyle(one.on ? Look.peach : Look.muted)
                                    }
                                    Spacer(minLength:0)
                                }.padding(.horizontal,14).padding(.vertical,6).frame(minHeight:50).background(one.on ? Look.raised : Look.surface,in:RoundedRectangle(cornerRadius:Look.corner)).contentShape(Rectangle())
                            }.buttonStyle(RowPress()).accessibilityIdentifier("source-\(i+1)")
                        }
                    }
                }
                if !others.isEmpty { VStack(alignment:.leading,spacing:8) {
                    Text(group.isEmpty ? "Channels" : group).font(.title3.bold())
                    LazyVStack(spacing:0) {
                        ForEach(others) { row in
                            Button { tune(LiveModel.item(row.channel)) } label: {
                                HStack(spacing:14) {
                                    Art(address:row.channel.logo?.absoluteString,title:String(row.channel.name.prefix(3)).uppercased(),pixels:200).frame(width:64,height:44).clipShape(RoundedRectangle(cornerRadius:8))
                                    VStack(alignment:.leading,spacing:3) {
                                        Text(row.channel.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                                        if let now = row.current { Text(now.title).font(.footnote).foregroundStyle(Look.muted).lineLimit(1) }
                                    }
                                    Spacer(minLength:0)
                                }.padding(.vertical,8).contentShape(Rectangle())
                            }.buttonStyle(RowPress())
                        }
                    }
                } }
            }.padding(.horizontal,Look.edge).padding(.vertical,18).frame(maxWidth:900).frame(maxWidth:.infinity)
        }
        .background(Look.page)
        .task(id:Ask(id:item.movie.id,revision:tv.revision)) {
            while !Task.isCancelled {
                let now = await LiveModel.around(item.movie.id,tv.feeds,store.account.channels)
                guard !Task.isCancelled else { return }
                (mine,others) = now
                do { try await Task.sleep(for:.seconds(60)) } catch { return }
            }
        }
    }
}
// The player redraws several times a second. The page under it only needs to when what plays changes.
extension Beneath:@MainActor Equatable {
    static func == (a:Self,b:Self) -> Bool { a.item.video == b.item.video && a.stream?.id == b.stream?.id }
}
extension LiveBeneath:@MainActor Equatable {
    static func == (a:Self,b:Self) -> Bool { a.item.video == b.item.video && a.index == b.index && a.sources == b.sources }
}
