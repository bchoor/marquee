// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// The big picture at the top of Home and of a title's page. The words sit in the faded part, never on bare art.
struct Hero<Words:View>:View {
    let movie:Movie
    /// The height of the bars over the picture. On an upright iPad they reach further down than in landscape
    var bars:CGFloat = 0
    @ViewBuilder let words:Words
    @Environment(\.horizontalSizeClass) private var width
    var body:some View {
        let wide = width == .regular
        VStack(alignment:.leading,spacing:14) { words }
            .frame(maxWidth:wide ? 460 : .infinity,alignment:.leading)
            .padding(.horizontal,Look.edge).padding(.top,wide ? max(90,bars+12) : 312)
            .frame(maxWidth:.infinity,alignment:.leading)
            .background(alignment:.top) {
                Art(address:movie.background ?? movie.poster,pixels:wide ? 2200 : 1400)
                    .frame(height:wide ? 560 : 440)
                    // Artwork often carries the title's own lettering, so it is gone where the words begin
                    .overlay {
                        LinearGradient(stops:wide ? [.init(color:Look.page.opacity(0.45),location:0),.init(color:.clear,location:0.3),
                                                     .init(color:Look.page.opacity(0.6),location:0.75),.init(color:Look.page,location:1)]
                                                  : [.init(color:Look.page.opacity(0.75),location:0),.init(color:Look.page.opacity(0.65),location:0.22), // behind the gold logo
                                                     .init(color:.clear,location:0.4),.init(color:Look.page.opacity(0.94),location:0.72),
                                                     .init(color:Look.page,location:0.85)],startPoint:.top,endPoint:.bottom)
                    }
                    .overlay {
                        if wide {
                            LinearGradient(stops:[.init(color:Look.page.opacity(0.97),location:0),.init(color:Look.page.opacity(0.9),location:0.4),
                                                  .init(color:.clear,location:0.85)],startPoint:.leading,endPoint:.trailing)
                        }
                    }
                    .ignoresSafeArea(edges:.top)
            }
    }
}
struct Name:View {
    let movie:Movie
    var body:some View {
        Text(movie.name).font(.system(size:40,weight:.bold)).lineLimit(3).minimumScaleFactor(0.6).accessibilityAddTraits(.isHeader)
    }
}

struct HomeScreen:View {
    @Binding var settings:Bool
    @Environment(Store.self) private var store
    @Environment(\.horizontalSizeClass) private var width
    @State private var keeping:Keeping?
    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:30) {
                hero
                if !store.resumes.isEmpty {
                    Rail(title:"Continue watching",count:store.resumes.count,items:store.resumes) { ResumeCard(item:$0) }
                }
                let here = Kept.group(store.downloads.ready)
                if !here.isEmpty {
                    Rail(title:"On this \(Screen.here.name)",count:here.count,items:here) { PosterLink(movie:$0.movie) }
                }
                if !store.account.saved.isEmpty {
                    Rail(title:"My List",count:store.account.saved.count,items:Array(store.account.saved.prefix(30))) { PosterLink(movie:$0) }
                }
                ForEach(store.shelves) { shelf in Rail(title:shelf.name,kind:Store.title(shelf.type),items:shelf.movies) { PosterLink(movie:$0) } }
            }.padding(.bottom,40)
            .overlay(alignment:.top) {
                if width != .regular {
                    HStack {
                        Logo()
                        Spacer()
                        WhoMenu(settings:$settings) {
                            HStack(spacing:8) {
                                Face(who:store.account.profile,size:34)
                                Text(store.account.profile.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                                Image(systemName:"chevron.down").font(.caption.weight(.bold)).foregroundStyle(Look.muted)
                            }.padding(.leading,5).padding(.trailing,13).frame(minHeight:44).background(.ultraThinMaterial,in:Capsule()).contentShape(Capsule())
                        }
                    }.padding(.horizontal,Look.edge).padding(.top,62)
                }
            }
        }
        .scrollIndicators(.hidden).ignoresSafeArea(edges:.top)
        .refreshable { await store.loadHome() }
        .toolbar(.hidden,for:.navigationBar)
        .sheet(item:$keeping) { KeepSheet(item:$0) }
    }
    @ViewBuilder private var hero:some View {
        if let up = store.resumes.first {
            Hero(movie:up.movie) {
                Text(["Continue",up.episode?.code].compactMap { $0 }.joined(separator:" · ").uppercased())
                    .font(.footnote.weight(.bold)).kerning(0.6).foregroundStyle(Look.accent)
                NavigationLink(value:up.movie) { Name(movie:up.movie) }.buttonStyle(.plain)
                Facts(movie:up.movie)
                if width == .regular, let text = up.movie.description { Text(text).lineLimit(3) }
                actions(up.movie,up.episode,label:up.entry.position > 0 ? "Resume · " + up.entry.left : "Play " + (up.episode?.code ?? ""))
            }
        } else if let top = store.shelves.first?.movies.first {
            Hero(movie:top) {
                NavigationLink(value:top) { Name(movie:top) }.buttonStyle(.plain)
                Facts(movie:top)
                HStack(spacing:10) {
                    NavigationLink(value:top) { Label(top.type == "series" ? "See episodes" : "See more",systemImage:"info.circle") }
                        .buttonStyle(PlayStyle(wide:width != .regular))
                    ListButton(movie:top)
                }
            }
        } else if store.loading {
            ProgressView().controlSize(.large).frame(maxWidth:.infinity).padding(.top,320)
        } else {
            Notice(icon:"puzzlepiece.extension",title:"Nothing to show yet",text:"None of this account’s add-ons answered. Pull down to try again.").padding(.top,220)
        }
    }
    private func actions(_ movie:Movie,_ episode:Episode?,label:String) -> some View {
        HStack(spacing:10) {
            Button { store.play(movie,episode) } label: { Label(label,systemImage:"play.fill") }
                .buttonStyle(PlayStyle(wide:width != .regular))
            Button("Download",systemImage:"arrow.down.to.line") { keeping = Keeping(movie:movie,episode:episode) }
                .labelStyle(.iconOnly).buttonStyle(QuietStyle(round:true))
            ListButton(movie:movie)
        }
    }
}
struct ListButton:View {
    let movie:Movie
    @Environment(Store.self) private var store
    var body:some View {
        let on = store.saved(movie)
        Button(on ? "Remove from My List" : "Add to My List",systemImage:on ? "checkmark" : "plus") { store.toggleSaved(movie) }
            .labelStyle(.iconOnly).buttonStyle(QuietStyle(round:true)).contentTransition(.symbolEffect(.replace))
            .sensoryFeedback(.selection,trigger:on)
    }
}
struct ResumeCard:View {
    let item:Resume
    @Environment(Store.self) private var store
    @Environment(\.horizontalSizeClass) private var width
    var body:some View {
        Button { store.play(item.movie,item.episode) } label: {
            VStack(alignment:.leading,spacing:3) {
                Art(address:item.episode?.thumbnail ?? item.movie.background ?? item.movie.poster,title:item.movie.name)
                    .aspectRatio(16/9,contentMode:.fit)
                    .overlay(alignment:.bottom) { if item.part > 0 { Bar(value:item.part).padding(10) } }
                    .overlay(alignment:.topTrailing) {
                        if store.downloads.item(item.entry.video_id ?? item.id)?.ready == true {
                            Label("On device",systemImage:"checkmark").font(.caption2.weight(.semibold)).foregroundStyle(Look.go)
                                .padding(.horizontal,9).padding(.vertical,5).background(Look.goBack,in:Capsule()).padding(8)
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius:Look.corner)).padding(.bottom,5)
                Text(item.movie.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                Text(item.note).font(.footnote).foregroundStyle(Look.muted).lineLimit(1)
            }.frame(width:width == .regular ? 264 : 232)
        }.buttonStyle(RowPress())
        .contextMenu {
            NavigationLink(value:item.movie) { Label("Go to title",systemImage:"info.circle") }
            Button("Remove from this row",systemImage:"xmark",role:.destructive) {
                store.drop(item.movie)
            }
        }
    }
}

struct DiscoverScreen:View {
    @Environment(Store.self) private var store
    @State private var kind = "movie"
    var body:some View {
        ScrollView {
            VStack(alignment:.leading,spacing:26) {
                if store.kinds.count <= 4 {
                    Segments(options:store.kinds.map { ($0,Store.title($0)) },picked:$kind).padding(.horizontal,Look.edge).frame(maxWidth:520)
                } else {
                    Picker("Kind",selection:$kind) { ForEach(store.kinds,id:\.self) { Text(Store.title($0)) } }.padding(.horizontal,Look.edge)
                }
                KindRows(kind:kind)
            }.padding(.vertical,8)
        }.navigationTitle("Discover")
    }
}
struct KindRows:View {
    let kind:String
    @Environment(Store.self) private var store
    var body:some View {
        let rows = store.shelves.filter { $0.type == kind }
        if rows.isEmpty {
            if store.loading { ProgressView().frame(maxWidth:.infinity).padding(60) }
            else { Notice(icon:"square.stack",title:"No \(Store.title(kind).lowercased()) here",text:"None of this account’s add-ons list any.") }
        }
        if rows.count == 1 { PosterGrid(movies:rows[0].movies) }
        else { ForEach(rows) { shelf in Rail(title:shelf.name,items:shelf.movies) { PosterLink(movie:$0) } } }
    }
}
struct KindScreen:View {
    let kind:String
    var body:some View {
        ScrollView { VStack(alignment:.leading,spacing:26) { KindRows(kind:kind) }.padding(.vertical,8) }.navigationTitle(Store.title(kind))
    }
}
struct ListScreen:View {
    @Environment(Store.self) private var store
    var body:some View {
        ScrollView {
            if store.account.saved.isEmpty { Notice(icon:"bookmark",title:"My List is empty",text:"Tap + on a title to keep it here.") }
            PosterGrid(movies:store.account.saved).padding(.vertical,8)
        }.navigationTitle("My List")
    }
}
struct SearchScreen:View {
    @Environment(Store.self) private var store
    @State private var text = ""
    @State private var found = [Movie]()
    @State private var busy = false
    var body:some View {
        ScrollView {
            if busy && found.isEmpty { ProgressView().padding(60) }
            else if !text.isEmpty && found.isEmpty { Notice(icon:"magnifyingglass",title:"No matches",text:"Check the spelling, or try fewer words.") }
            else if text.isEmpty { Notice(icon:"magnifyingglass",title:"Find a film or show") }
            PosterGrid(movies:found).padding(.vertical,8)
        }
        .navigationTitle("Search").searchable(text:$text,prompt:"Films and shows").autocorrectionDisabled()
        .task(id:text) {
            let words = text.trimmingCharacters(in:.whitespaces)
            guard !words.isEmpty else { found = []; busy = false; return }
            busy = true
            // Waits for a pause in the typing
            do { try await Task.sleep(for:.milliseconds(350)) } catch { return }
            let answer = await API.shared.search(words,store.account.sources)
            guard !Task.isCancelled else { return }
            found = answer
            busy = false
        }
    }
}
