// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

@MainActor final class LiveModel:ObservableObject {
    @Published private(set) var feeds = [TVFeed]()
    @Published private(set) var busy = false
    @Published private(set) var ready = false
    @Published var notice:String?
    @Published var issue:String?
    @Published var revision = 0
    private var profile:UUID?
    func load(_ id:UUID) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        do {
            feeds = try await LiveFiles.shared.read(id)
            profile = id
            ready = true
            revision += 1
        } catch { issue = "Couldn’t read saved playlists. Unlock your device and try again." }
    }
    @discardableResult func change(_ change:LiveFiles.Change) async -> Bool {
        guard let profile, !busy, ready else { return false }
        busy = true
        notice = nil
        issue = nil
        defer { busy = false }
        do {
            feeds = try await LiveFiles.shared.apply(change,to:feeds,profile:profile)
            revision += 1
            if case .save(let input) = change, let saved = feeds.first(where:{ $0.id == input.id }) {
                notice = "Saved \(saved.channels.count) channels" + (saved.skipped == 0 ? "." : ". Skipped \(saved.skipped) invalid or duplicate entries.")
            }
            return true
        } catch let e as LiveError { issue = e.rawValue }
        catch let e as URLError {
            issue = e.code == .appTransportSecurityRequiresSecureConnection ? "iOS requires HTTPS for this address." :
                "Couldn’t refresh. Check the address, network and server certificate."
        } catch { issue = "Couldn’t save changes. Your previous list is unchanged." }
        return false
    }
    /// A channel, ready to play
    nonisolated static func item(_ channel:TVChannel) -> PlayItem {
        PlayItem(movie:Movie(id:channel.id.uuidString,type:"tv",name:channel.name),streams:[Stream(url:channel.url,label:channel.name)],live:true)
    }
    /// A channel and the others in its group, with what is on
    nonisolated static func around(_ id:String,_ feeds:[TVFeed],_ sources:[Source]) async -> (mine:LiveRow?,others:[LiveRow]) {
        let all = await page(feeds,sources,LiveQuery()).rows
        guard let mine = all.first(where:{ $0.id.uuidString == id }) else { return (nil,[]) }
        return (mine,all.filter { $0.channel.group == mine.channel.group && $0.id != mine.id })
    }
    nonisolated static func page(_ feeds:[TVFeed],_ sources:[Source],_ query:LiveQuery) async -> LivePage {
        await LivePage.make(feeds,manual:sources.enumerated().compactMap { index,source in
            guard let url = M3U.address(source.url) else { return nil }
            return TVChannel(name:source.name ?? "Live",url:url,group:"Direct",favorite:source.liveFavorite == true,manualIndex:index)
        },query:query,now:Date())
    }
}

private struct TVEditor:Identifiable {
    var id = UUID()
    var feed:TVFeed?
    var direct = false
    var name = ""
    var address = ""
    var guide = ""
}

struct LiveSettings:View {
    @EnvironmentObject private var model:LiveModel
    @Environment(Store.self) private var store
    private var account:Account { get { store.account } nonmutating set { store.account = newValue } }
    @State private var editor:TVEditor?
    @State private var removal:TVFeed?
    var body:some View {
        List {
            Group {
                Section {
                    Button { model.issue = nil; editor = TVEditor() } label: {
                        Label("Add playlist",systemImage:"plus.circle.fill")
                    }.disabled(!model.ready || model.busy)
                    if model.busy { ProgressView("Updating playlists…") }
                    if let notice = model.notice { Text(notice).font(.footnote) }
                    if let issue = model.issue {
                        Text(issue).foregroundStyle(Look.warn)
                        if !model.ready, let id = account.liveID {
                            Button("Retry") { Task { await model.load(id) } }
                        }
                    }
                } header: { Text("M3U playlists") } footer: {
                    Text("Add an M3U or M3U8 channel list you have permission to use. Refresh replaces a list only after a successful import.")
                }
                ForEach(model.feeds) { feed in
                    Section {
                        VStack(alignment:.leading,spacing:5) {
                            Text(feed.name).font(.headline)
                            HStack {
                                Text("\(feed.channels.count) channels")
                                if let date = feed.refreshed { Text(date,style:.relative) }
                            }.font(.caption).foregroundStyle(Look.muted)
                            if feed.guideWarning {
                                Text("Guide unavailable or no matching programs. Showing any previously saved listings.").font(.caption).foregroundStyle(Look.warn)
                            } else if feed.guide != nil { Text("XMLTV guide").font(.caption).foregroundStyle(Look.muted) }
                        }
                        HStack {
                            Button("Edit") {
                                model.issue = nil
                                editor = TVEditor(feed:feed,name:feed.name,address:feed.url.absoluteString,guide:feed.guide?.absoluteString ?? "")
                            }
                            Spacer()
                            Button("Refresh") { Task { await model.change(.save(feed)) } }
                            Spacer()
                            Button("Remove",role:.destructive) { removal = feed }
                        }.buttonStyle(.borderless).disabled(model.busy)
                    }
                }
                Section {
                    Button { model.issue = nil; editor = TVEditor(direct:true) } label: {
                        Label("Add direct channel",systemImage:"play.rectangle")
                    }
                    ForEach(account.channels.indices,id:\.self) { i in
                        Text(account.channels[i].name ?? "Live")
                    }.onDelete { account.channels.remove(atOffsets:$0) }
                } header: { Text("Direct channels") } footer: {
                    Text("Use a single video or HLS address here. Swipe left to remove a channel.")
                }
            }.listRowBackground(Look.surface)
        }.sheetList().navigationTitle("Live TV")
        .sheet(item:$editor) { data in TVForm(model:model,draft:data) }
        .alert("Remove playlist?",isPresented:Binding(get:{ removal != nil },set:{ if !$0 { removal = nil } }),presenting:removal) { feed in
            Button("Remove",role:.destructive) { Task { await model.change(.delete(feed.id)) } }
            Button("Cancel",role:.cancel) {}
        } message: { feed in Text("Remove \(feed.name), its channels, favorites and guide from this profile?") }
    }
}

private struct TVForm:View {
    @ObservedObject var model:LiveModel
    @Environment(Store.self) private var store
    @State var draft:TVEditor
    @State private var visible = false
    @Environment(\.dismiss) private var dismiss
    private func field(_ label:String,_ text:Binding<String>) -> some View {
        Group {
            if visible { TextField(label,text:text) }
            else { SecureField(label,text:text) }
        }.accessibilityIdentifier(label).autocorrectionDisabled().textInputAutocapitalization(.never).keyboardType(.URL)
    }
    private func save() {
        guard let url = M3U.address(draft.address) else { model.issue = LiveError.address.rawValue; return }
        let name = M3U.label(draft.name)
        guard !name.isEmpty else { model.issue = "Choose a name without a private address."; return }
        if draft.direct {
            store.account.channels.append(Source(url:url.absoluteString,enabled:true,name:name))
            dismiss()
            return
        }
        let guide = M3U.address(draft.guide)
        if !draft.guide.isEmpty && guide == nil { model.issue = LiveError.address.rawValue; return }
        let feed = TVFeed(id:draft.feed?.id ?? UUID(),name:name,url:url,guide:guide)
        Task { if await model.change(.save(feed)) { dismiss() } }
    }
    var body:some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name",text:$draft.name).accessibilityIdentifier("live-name")
                    field(draft.direct ? "Channel URL" : "Playlist URL",$draft.address)
                    if !draft.direct { field("XMLTV URL (optional)",$draft.guide) }
                    Toggle("Show addresses",isOn:$visible)
                } footer: {
                    Text("Prefer HTTPS. Plain HTTP is unencrypted. Never include login details." +
                         (draft.direct ? "" : " XMLTV supports .xml and .xml.gz."))
                }
                if let issue = model.issue { Text(issue).foregroundStyle(Look.warn) }
                if model.busy { ProgressView("Importing…") }
            }.disabled(model.busy).sheetList()
            .navigationTitle(draft.direct ? "Direct channel" : draft.feed == nil ? "Add playlist" : "Edit playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement:.cancellationAction) { Button("Cancel") { dismiss() }.disabled(model.busy) }
                ToolbarItem(placement:.confirmationAction) {
                    Button("Save",action:save).disabled(model.busy || draft.name.isEmpty || draft.address.isEmpty)
                }
            }
        }.interactiveDismissDisabled(model.busy)
    }
}

struct LiveGuide:View {
    @EnvironmentObject private var model:LiveModel
    @Environment(Store.self) private var store
    private var account:Account { get { store.account } nonmutating set { store.account = newValue } }
    @State private var page = LivePage()
    @State private var query = LiveQuery()
    @State private var warning:TVChannel?
    private struct Request:Equatable {
        let query:LiveQuery
        let revision:Int
        let direct:[Source]
    }
    private func open(_ channel:TVChannel) {
        store.playing = LiveModel.item(channel)
    }
    private func row(_ item:LiveRow) -> some View {
        let channel = item.channel
        return HStack(spacing:12) {
            Button {
                if channel.url.scheme?.lowercased() == "http" { warning = channel }
                else { open(channel) }
            } label: {
                HStack(spacing:12) {
                    Image(systemName:"play.circle.fill").font(.title).foregroundStyle(Look.accent)
                    VStack(alignment:.leading,spacing:5) {
                        Text(channel.name).font(.headline)
                        if let current = item.current {
                            Text(current.title).font(.subheadline)
                            ProgressView(value:min(1,max(0,Date().timeIntervalSince(current.start)/current.end.timeIntervalSince(current.start))))
                                .accessibilityLabel("Program progress")
                        }
                        if let next = item.next {
                            HStack { Text(next.start,style:.time); Text(next.title).lineLimit(1) }.font(.caption)
                        }
                        Text(channel.manualIndex == nil ? item.feed + " · " + channel.group : "Direct")
                            .font(.caption).foregroundStyle(Look.muted)
                    }
                    Spacer(minLength:0)
                }.frame(minHeight:48).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityIdentifier("live-play-"+channel.name)
            Button {
                if let i = channel.manualIndex, account.channels.indices.contains(i), M3U.address(account.channels[i].url) == channel.url {
                    account.channels[i].liveFavorite = !channel.favorite
                } else if channel.manualIndex == nil { Task { await model.change(.favorite(channel.id)) } }
            } label: {
                Image(systemName:channel.favorite ? "star.fill" : "star").frame(width:44,height:44)
            }.buttonStyle(.borderless).disabled(model.busy)
                .accessibilityLabel((channel.favorite ? "Unfavorite " : "Favorite ") + channel.name)
        }
    }
    var body:some View {
        NavigationStack {
            List {
                Group {
                    if let issue = model.issue, !model.ready {
                        Text(issue).foregroundStyle(Look.warn)
                    } else if !model.ready { ProgressView() }
                    else if model.feeds.isEmpty && account.channels.isEmpty {
                        VStack(spacing:12) {
                            Image(systemName:"tv").font(.largeTitle)
                            Text("Your guide is empty").font(.headline)
                            Text("Add a playlist in Settings → Live TV.").foregroundStyle(Look.muted)
                        }.multilineTextAlignment(.center).frame(maxWidth:.infinity).padding(.vertical,40).listRowSeparator(.hidden)
                    } else {
                        HStack {
                            Menu {
                                Picker("Groups",selection:$query.group) {
                                    Text("All groups").tag("")
                                    ForEach(page.groups,id:\.self) { Text($0).tag($0) }
                                }
                            } label: { Label(query.group.isEmpty ? "All groups" : query.group,systemImage:"line.3.horizontal.decrease.circle") }
                            .accessibilityIdentifier("live-groups")
                            Spacer()
                            Button { query.favorites.toggle() } label: {
                                Label("Favorites",systemImage:query.favorites ? "star.fill" : "star")
                            }.accessibilityValue(query.favorites ? "On" : "Off")
                        }.buttonStyle(.borderless).frame(minHeight:44)
                        if page.rows.isEmpty { Text("No matching channels").foregroundStyle(Look.muted) }
                        ForEach(page.rows) { item in row(item) }
                    }
                }.listRowBackground(Color.clear)
            }.listStyle(.plain).scrollContentBackground(.hidden).background(Look.page).navigationTitle("Live TV")
            .searchable(text:$query.search,placement:.navigationBarDrawer(displayMode:.always),prompt:"Channels, groups or programs")
            .task(id:Request(query:query,revision:model.revision,direct:account.channels)) {
                while !Task.isCancelled {
                    do { try await Task.sleep(for:.milliseconds(140)) } catch { return }
                    let fresh = await LiveModel.page(model.feeds,account.channels,query)
                    guard !Task.isCancelled else { return }
                    page = fresh
                    if !fresh.groups.contains(query.group) && !query.group.isEmpty { query.group = "" }
                    do { try await Task.sleep(for:.seconds(60)) } catch { return }
                }
            }
            .alert("Unencrypted channel",isPresented:Binding(get:{ warning != nil },set:{ if !$0 { warning = nil } }),presenting:warning) { channel in
                Button("Play once") { open(channel) }
                Button("Cancel",role:.cancel) {}
            } message: { _ in Text("This HTTP stream can be observed or modified on the network. Only continue if you trust it.") }
        }
    }
}
