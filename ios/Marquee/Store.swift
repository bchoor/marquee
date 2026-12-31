// SPDX-License-Identifier: GPL-3.0-or-later
import Network
import Observation
import SwiftUI

/// What the player opens. With no sources yet, it finds them itself.
struct PlayItem:Identifiable {
    let id = UUID()
    let movie:Movie
    var episode:Episode?
    var streams = [Stream]()
    var live = false
    var video:String { episode?.id ?? movie.id }
}
struct Resume:Identifiable {
    let movie:Movie
    let entry:ProgressEntry
    var episode:Episode?
    var id:String { movie.id }
    var part:Double { entry.duration > 0 ? entry.position/entry.duration : 0 }
    var note:String {
        let time = entry.position > 0 && entry.duration > entry.position ? entry.left : nil
        return [episode?.code,time ?? (entry.position > 0 ? nil : "Up next")].compactMap { $0 }.joined(separator:" · ")
    }
}

/// The sources of one film or episode, filled in as add-ons answer
@MainActor @Observable final class Finder {
    private(set) var rows = [Stream]()
    private(set) var notes = [Int:String]()
    private(set) var ranked = Ranked()
    private(set) var busy = false
    private(set) var video = ""
    private var found = [Int:[Stream]]()
    func find(_ movie:Movie,_ episode:Episode?,_ sources:[Source],_ purpose:Purpose) async {
        let id = episode?.id ?? movie.id
        let screen = Screen.here, minutes = movie.minutes
        busy = true
        video = id
        found = [:]; rows = []; notes = [:]; ranked = Ranked()
        for await answer in API.shared.streams(sources,type:movie.type,id:id) {
            guard !Task.isCancelled else { return }
            found[answer.index] = answer.streams
            notes[answer.index] = answer.note
            // Answers keep the add-ons' own order, whoever is fastest
            let all = found.sorted { $0.key < $1.key }.flatMap(\.value)
            let sorted = await Task.detached(priority:.userInitiated) { Ranking.make(all,purpose,screen,minutes:minutes) }.value
            guard !Task.isCancelled else { return }
            rows = all
            ranked = sorted
        }
        busy = false
    }
    func rank(_ purpose:Purpose,_ minutes:Int?) async -> Ranked {
        let all = rows, screen = Screen.here
        return await Task.detached(priority:.userInitiated) { Ranking.make(all,purpose,screen,minutes:minutes) }.value
    }
}

@MainActor @Observable final class Store {
    enum Phase { case opening, locked, choosing, open }
    enum Page:Hashable { case home, discover, live, downloads, search, list, kind(String) }
    private(set) var phase = Phase.opening
    private(set) var accounts = [Provider:Account]()
    private(set) var provider = Provider(rawValue:UserDefaults.standard.string(forKey:"activeProvider") ?? "") ?? .nuvio
    private(set) var shelves = [Shelf]()
    private(set) var resumes = [Resume]()
    private(set) var loading = false
    private(set) var cellular = false
    var failure:String?
    var page = Page.home
    /// A title a link asked for, until its page opens
    var asked:Movie?
    var playing:PlayItem?
    let downloads = Shelfkeeper()
    private var whole = [String:Movie]()
    private var saving:Task<Void,Never>?
    private let network = NWPathMonitor()

    var account:Account {
        get { accounts[provider] ?? Account(profile:Profile(profile_index:0,name:"",uses_primary_addons:nil),sources:[],saved:[],progress:[:],recent:[]) }
        set { guard accounts[provider] != nil else { return }; accounts[provider] = newValue; keep(newValue,provider) }
    }
    var purpose:Purpose { .watch(cellular:cellular) }
    /// The kinds of title the add-ons list, in their order: films and shows first
    var kinds:[String] {
        var seen = ["movie","series"]
        for shelf in shelves where !seen.contains(shelf.type) && shelf.type != "tv" && shelf.type != "channel" { seen.append(shelf.type) }
        return seen
    }
    static func title(_ kind:String) -> String { kind == "movie" ? "Movies" : kind == "series" ? "Shows" : kind.capitalized }

    // MARK: Accounts
    func open() async {
        guard phase == .opening || phase == .locked else { return }
        network.pathUpdateHandler = { path in
            let expensive = path.usesInterfaceType(.cellular)
            Task { @MainActor [weak self] in self?.cellular = expensive }
        }
        network.start(queue:.global(qos:.utility))
        do {
            for one in Provider.allCases { accounts[one] = try await Vault.shared.load(one) }
            #if DEBUG
            if accounts[provider] == nil, let sample = Sample.account() { accounts[provider] = sample }
            #endif
            if accounts[provider] == nil, let other = accounts.keys.first { provider = other }
            phase = accounts.isEmpty ? .choosing : .open
        } catch { phase = .locked }
    }
    func use(_ one:Provider,_ value:Account? = nil) {
        if let value { accounts[one] = value; keep(value,one) }
        guard accounts[one] != nil else { return }
        provider = one
        UserDefaults.standard.set(one.rawValue,forKey:"activeProvider")
        shelves = []; resumes = []; whole = [:]
        phase = .open
        page = .home
    }
    func choose() { phase = .choosing }
    func cancelChoosing() { if !accounts.isEmpty { phase = .open } }
    func disconnect() {
        let one = provider, live = account.liveID
        accounts[one] = nil
        keep(nil,one)
        Task { if let live { try? await LiveFiles.shared.removeProfile(live) }; try? FileManager.default.removeItem(at:Self.homeFile(one)) }
        if let other = accounts.keys.first { use(other) } else { shelves = []; resumes = []; phase = .choosing }
    }
    private func keep(_ value:Account?,_ one:Provider) {
        let before = saving
        saving = Task {
            await before?.value
            do { try await Vault.shared.save(value,one) }
            catch { failure = "Couldn’t save to this device’s keychain. Unlock it and try again." }
        }
    }

    // MARK: Home
    private nonisolated static func homeFile(_ one:Provider) -> URL { URL.cachesDirectory.appending(path:"home-\(one.slot).json") }
    /// The last rows show at once, then each add-on's fresh rows take their place
    func loadHome() async {
        guard phase == .open, !loading else { return }
        loading = true
        defer { loading = false }
        let one = provider, sources = account.sources
        if shelves.isEmpty {
            let kept = await Task.detached { (try? Data(contentsOf:Self.homeFile(one))).flatMap { try? JSONDecoder().decode([Shelf].self,from:$0) } ?? [] }.value
            if provider == one { shelves = kept }
        }
        async let resuming:Void = loadResumes()
        let rows = await API.shared.rows(sources)
        var fresh = [Int:Shelf]()
        let kept = !shelves.isEmpty
        await withTaskGroup(of:(Int,Shelf?).self) { group in
            for (i,row) in rows.enumerated() { group.addTask { (i,await API.shared.shelf(row)) } }
            for await (i,shelf) in group {
                fresh[i] = shelf
                // With kept rows on screen, wait for the full set so nothing jumps
                if provider == one, !kept { shelves = fresh.sorted { $0.key < $1.key }.map(\.value) }
            }
        }
        guard provider == one else { return }
        if !fresh.isEmpty {
            let done = fresh.sorted { $0.key < $1.key }.map(\.value)
            shelves = done
            Task.detached(priority:.utility) { try? JSONEncoder().encode(done).write(to:Self.homeFile(one),options:.atomic) }
        }
        await resuming
    }
    func loadResumes() async {
        let entries = account.progress.values.sorted { ($0.last_watched ?? 0) > ($1.last_watched ?? 0) }.prefix(20)
        let known = account.recent + account.saved, sources = account.sources, one = provider
        var out = [Resume]()
        for entry in entries {
            let basic = known.first { $0.id == entry.content_id }
            let full = await details(basic?.type ?? entry.content_type ?? "movie",entry.content_id,sources)
            guard let movie = full ?? basic, !movie.name.isEmpty else { continue }
            out.append(Resume(movie:movie,entry:entry,episode:movie.videos?.first { $0.id == entry.video_id }))
            guard provider == one, !Task.isCancelled else { return }
        }
        resumes = out
    }
    func details(_ type:String,_ id:String,_ sources:[Source]? = nil) async -> Movie? {
        let key = type + "/" + id
        if let kept = whole[key] { return kept }
        guard let found = await API.shared.info(type,id,sources ?? account.sources) else { return nil }
        whole[key] = found
        return found
    }

    // MARK: My List and progress
    func saved(_ movie:Movie) -> Bool { account.saved.contains { $0.id == movie.id } }
    func toggleSaved(_ movie:Movie) {
        var slim = movie
        slim.videos = nil
        if saved(movie) { account.saved.removeAll { $0.id == movie.id } } else { account.saved.insert(slim,at:0) }
    }
    func seen(_ video:String) -> Bool { account.watched?.contains(video) == true }
    func setSeen(_ movie:Movie,_ episode:Episode?,_ on:Bool) {
        let video = episode?.id ?? movie.id
        var next = account
        if on { finish(&next,movie,episode) } else { next.watched?.remove(video) }
        account = next
        downloads.seen(video,on)
        Task { await loadResumes() }
    }
    /// Watched to the end: the next episode comes up, or the title leaves Continue watching
    private func finish(_ to:inout Account,_ movie:Movie,_ episode:Episode?) {
        to.watched = (to.watched ?? []).union([episode?.id ?? movie.id])
        // An older episode ticked off later doesn't move the place in the show
        if let spot = to.progress[movie.id]?.video_id, let episode, spot != episode.id, to.watched?.contains(spot) != true { return }
        if let up = after(movie,episode) {
            to.progress[movie.id] = ProgressEntry(content_id:movie.id,video_id:up.id,position:0,duration:0,
                                                  last_watched:Date().timeIntervalSince1970*1000,content_type:movie.type)
        } else { to.progress[movie.id] = nil }
    }
    func spot(_ movie:Movie,_ video:String) -> ProgressEntry? {
        account.progress[movie.id].flatMap { ($0.video_id ?? movie.id) == video ? $0 : nil }
    }
    /// The episode to go on with: the one in progress, else the first unseen one
    func current(_ movie:Movie) -> Episode? {
        let all = movie.videos ?? []
        if let id = account.progress[movie.id]?.video_id, let match = all.first(where:{ $0.id == id }) { return match }
        let proper = all.filter { ($0.season ?? 0) > 0 && $0.aired }
        return proper.first { !seen($0.id) } ?? proper.first ?? all.first
    }
    func after(_ movie:Movie,_ episode:Episode?) -> Episode? {
        guard let episode, let all = movie.videos, let i = all.firstIndex(where:{ $0.id == episode.id }), i+1 < all.count, all[i+1].aired else { return nil }
        return all[i+1]
    }
    func remember(_ item:PlayItem,_ time:Double,_ length:Double) {
        guard !item.live, length > 60, time.isFinite else { return }
        var next = account
        var slim = item.movie
        slim.videos = nil
        next.recent.removeAll { $0.id == slim.id }
        next.recent.insert(slim,at:0)
        next.recent = Array(next.recent.prefix(40))
        let now = Date().timeIntervalSince1970*1000
        // The credits count as the end
        if time >= length*0.95 {
            finish(&next,item.movie,item.episode)
        } else if time > 30 {
            next.progress[slim.id] = ProgressEntry(content_id:slim.id,video_id:item.video,position:time*1000,duration:length*1000,last_watched:now,content_type:slim.type)
        }
        account = next
        if time >= length*0.95 {
            downloads.seen(item.video,true)
            if next.following?.contains(slim.id) == true { Task { await keepNext(item.movie,after:item.episode) } }
        }
    }

    // MARK: Playing and keeping
    /// The copy on this device when there is one
    func local(_ video:String) -> Stream? {
        guard let item = downloads.item(video), let file = downloads.file(video) else { return nil }
        var stream = Stream(url:file,label:"On this \(Screen.here.name)")
        stream.quality = item.quality
        stream.picture = item.picture
        stream.byteCount = item.bytes
        return stream
    }
    func play(_ movie:Movie,_ episode:Episode? = nil,_ streams:[Stream] = []) {
        let video = episode?.id ?? movie.id
        playing = PlayItem(movie:movie,episode:episode,streams:local(video).map { [$0] } ?? streams)
    }
    /// Keeps the next few episodes on the device, only where a small copy exists
    func keepNext(_ movie:Movie,after episode:Episode?) async {
        guard let all = movie.videos, downloads.rules.ahead > 0 else { return }
        let from = episode.flatMap { one in all.firstIndex { $0.id == one.id } }.map { $0+1 } ?? 0
        await keep(movie,Array(all.dropFirst(from).filter { $0.aired && ($0.season ?? 0) > 0 }.prefix(downloads.rules.ahead)))
    }
    @discardableResult func keep(_ movie:Movie,_ episodes:[Episode]) async -> Int {
        let rules = downloads.rules, sources = account.sources
        var added = 0
        for episode in episodes where downloads.item(episode.id) == nil {
            let finder = Finder()
            await finder.find(movie,episode,sources,.keep(rules.size))
            guard let best = finder.ranked.best.first else { continue }
            if !downloads.add(movie,episode,best,size:rules.size,wifiOnly:rules.wifiOnly) { break }
            added += 1
        }
        return added
    }
    func follow(_ movie:Movie,_ on:Bool) {
        var all = account.following ?? []
        if on { all.insert(movie.id) } else { all.remove(movie.id) }
        account.following = all
    }
    /// A copy that failed looks for a fresh link, since links go stale
    func retry(_ item:Download) async {
        let finder = Finder()
        await finder.find(item.movie,item.episode,account.sources,.keep(item.size))
        guard let best = finder.ranked.best.first ?? finder.ranked.closest else { downloads.problem = "No source answered for \(item.name)."; return }
        downloads.remove(item.id)
        downloads.add(item.movie,item.episode,best,size:item.size,wifiOnly:item.wifiOnly,shrinks:item.goal != nil && finder.ranked.best.isEmpty)
    }
}
