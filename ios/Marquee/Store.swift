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
    /// The first source was picked by hand, so its language is no reason to leave it
    var chosen = false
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
            let all = found.sorted { $0.key < $1.key }.flatMap(\.value), known = Ears.all
            let sorted = await Task.detached(priority:.userInitiated) { Ranking.make(Ears.mark(all,known),purpose,screen,minutes:minutes) }.value
            guard !Task.isCancelled else { return }
            rows = all
            ranked = sorted
        }
        busy = false
    }
    /// A file is being opened to see how long it is
    var measuring:Bool { looks > 0 }
    private var looks = 0
    /// Minutes: the title's own, else what one of its files turned out to run
    func length(_ minutes:Int?) -> Int? {
        minutes ?? rows.lazy.compactMap { Ears.all[$0.print]?.length }.first.map { Int(($0/60).rounded()) }
    }
    /// Opens one file when nothing else says how long it is
    func measure(_ one:Stream,_ minutes:Int?) async {
        guard one.byteCount != nil, one.mbps(length(minutes)) == nil, one.wait != .download else { return }
        looks += 1
        defer { looks -= 1 }
        if let seen = await Probe.look(one) { Ears.keep(seen.tracks,seen.length,of:one) }
    }
    /// Ranks for a download. What comes first is opened to see its real tracks, and gives way when it lacks the language.
    func settle(_ purpose:Purpose,_ minutes:Int?) async -> Ranked {
        var now = await rank(purpose,minutes)
        for _ in 0..<3 {
            guard !Task.isCancelled, let top = now.pick, top.wait != .download else { break }
            let unmeasured = top.byteCount != nil && top.mbps(length(minutes)) == nil
            guard top.heard == nil || unmeasured else { break }
            let seen = await Probe.look(top)
            // One that won't say how long it is isn't asked twice
            guard let seen, top.heard == nil || seen.length != nil else { break }
            Ears.keep(seen.tracks,seen.length,of:top)
            now = await rank(purpose,minutes)
        }
        return now
    }
    /// The list as it stands for a download of this size: at once from what is known, then from the files' own tracks
    func aim(_ purpose:Purpose,_ minutes:Int?) async {
        let quick = await rank(purpose,minutes)
        guard !Task.isCancelled else { return }
        ranked = quick
        let blind = quick.pick.map { $0.byteCount != nil && $0.wait != .download && $0.mbps(length(minutes)) == nil } ?? false
        if blind { looks += 1 }
        defer { if blind { looks -= 1 } }
        // A dial still moving passes many sizes; only the one it stops at is worth opening files for
        guard (try? await Task.sleep(for:.milliseconds(500))) != nil else { return }
        let sure = await settle(purpose,minutes)
        if !Task.isCancelled { ranked = sure }
    }
    func rank(_ purpose:Purpose,_ minutes:Int?) async -> Ranked {
        let all = rows, known = Ears.all, screen = Screen.here, minutes = length(minutes)
        return await Task.detached(priority:.userInitiated) { Ranking.make(Ears.mark(all,known),purpose,screen,minutes:minutes) }.value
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
    /// The account's profiles, once they are known
    private(set) var people = [Profile]()
    private var others = [Int:Account]()
    private(set) var loading = false
    private var loadingFor:Seat?
    private(set) var cellular = false
    var failure:String?
    var page = Page.home
    /// A title a link asked for, until its page opens
    var asked:Movie?
    var playing:PlayItem?
    let downloads = Shelfkeeper()
    /// Each title's sources filter, until the app closes
    var sifts = [String:Sift]()
    private var whole = [String:Movie]()
    private var saving:Task<Void,Never>?
    /// The account's service still takes changes from this device
    private(set) var signedIn = true
    private(set) var traktName:String?
    /// Set when an account has to be signed in to again
    var renewing:Provider?
    private var telling:Task<Void,Never>?
    private var edits = 0
    private var turn = 0
    private var lastRead = Date.distantPast
    private var finished:UUID?
    private var lastSpot = ""
    private let network = NWPathMonitor()

    var account:Account {
        get { accounts[provider] ?? Account(profile:Profile(profile_index:0,name:"",uses_primary_addons:nil),sources:[],saved:[],progress:[:],recent:[]) }
        set { guard accounts[provider] != nil else { return }; accounts[provider] = newValue; keep(newValue,provider) }
    }
    var seat:Seat { Seat(provider:provider,profile:account.profile.id) }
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
            others = try await Vault.shared.others()
            // A Trakt sign-in from before profiles could be switched is the open profile's
            if let mine = accounts[.nuvio], let old = try await Vault.shared.pass("trakt-"+Provider.nuvio.slot) {
                try await Vault.shared.keep(old,Trakt.slot(Seat(provider:.nuvio,profile:mine.profile.id)))
                try await Vault.shared.keep(nil,"trakt-"+Provider.nuvio.slot)
            }
            #if DEBUG
            if let sample = Sample.account() { accounts[provider] = sample }
            #endif
            if accounts[provider] == nil, let other = accounts.keys.first { provider = other }
            phase = accounts.isEmpty ? .choosing : .open
        } catch { phase = .locked }
    }
    func use(_ one:Provider,_ value:Account? = nil,switching:Bool = false) {
        if var value {
            let old = accounts[one]
            if one == .nuvio {
                // An account saved before owners were noted counts as the same one
                let same = old.map { $0.owner == nil || $0.owner == value.owner } ?? true
                if !same { others = [:]; people = [] }
                else if let old, old.profile.id != value.profile.id { others[old.profile.id] = old }
            }
            // What only this device knows about the profile outlives a new sign-in and a switch
            if let kept = old?.profile.id == value.profile.id ? old : others.removeValue(forKey:value.profile.id) {
                value.channels = kept.channels; value.liveID = kept.liveID; value.following = kept.following
            }
            if one == .nuvio { let now = others; Task { try? await Vault.shared.save(others:now) } }
            accounts[one] = value
            keep(value,one)
        }
        // Changes made since the sign-in ended belong to this account only when it is the same one again
        let again = value != nil && renewing == one
        let fresh = value != nil && !again && !switching
        guard accounts[one] != nil else { return }
        provider = one
        UserDefaults.standard.set(one.rawValue,forKey:"activeProvider")
        shelves = []; resumes = []; whole = [:]
        phase = .open
        page = .home
        renewing = nil
        lastRead = fresh || switching ? .now : .distantPast
        Task { if fresh { await Outbox.shared.forget(one) }; await refresh() }
    }
    func choose(again:Bool = false) { renewing = again ? provider : nil; phase = .choosing }
    func cancelChoosing() { renewing = nil; if !accounts.isEmpty { phase = .open } }
    /// Who can watch here. Only Nuvio has more than one profile
    func meet() async {
        guard provider == .nuvio, signedIn, let found = try? await Nuvio.shared.people(), provider == .nuvio else { return }
        people = found
        if let mine = found.first(where:{ $0.id == account.profile.id }), mine != account.profile { account.profile = mine }
    }
    /// Another profile of the same account, with everything that is its own: add-ons, list, places, marks and Trakt
    func become(_ who:Profile,_ pin:String?) async throws {
        await telling?.value
        await flush()
        use(.nuvio,try await Nuvio.shared.load(who,pin:pin,fresh:false),switching:true)
    }
    func disconnect() {
        let one = provider, all = [account] + (one == .nuvio ? Array(others.values) : [])
        accounts[one] = nil
        keep(nil,one)
        Task {
            await Outbox.shared.forget(one)
            for slot in one.slots { try? await Vault.shared.keep(nil,slot) }
            for who in all {
                let seat = Seat(provider:one,profile:who.profile.id)
                await Trakt.shared.leave(seat)
                if let live = who.liveID { try? await LiveFiles.shared.removeProfile(live) }
                try? FileManager.default.removeItem(at:Self.homeFile(seat))
            }
            if one == .nuvio { try? await Vault.shared.save(others:[:]) }
        }
        if one == .nuvio { others = [:]; people = [] }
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
    private nonisolated static func homeFile(_ one:Seat) -> URL { URL.cachesDirectory.appending(path:"home-\(one.provider.slot)-\(one.profile).json") }
    /// The last rows show at once, then each add-on's fresh rows take their place
    func loadHome() async {
        let one = seat
        guard phase == .open, loadingFor != one else { return }
        loading = true
        loadingFor = one
        defer { if loadingFor == one { loading = false; loadingFor = nil } }
        let sources = account.sources
        if shelves.isEmpty {
            let kept = await Task.detached { (try? Data(contentsOf:Self.homeFile(one))).flatMap { try? JSONDecoder().decode([Shelf].self,from:$0) } ?? [] }.value
            if seat == one { shelves = kept }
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
                if seat == one, !kept { shelves = fresh.sorted { $0.key < $1.key }.map(\.value) }
            }
        }
        guard seat == one else { return }
        if !fresh.isEmpty {
            let done = fresh.sorted { $0.key < $1.key }.map(\.value)
            shelves = done
            Task.detached(priority:.utility) { try? JSONEncoder().encode(done).write(to:Self.homeFile(one),options:.atomic) }
        }
        await resuming
    }
    func loadResumes() async {
        let entries = account.progress.values.sorted { ($0.last_watched ?? 0) > ($1.last_watched ?? 0) }.prefix(20)
        let known = account.recent + account.saved, sources = account.sources, one = seat
        var out = [Resume]()
        turn += 1
        let mine = turn
        for entry in entries {
            let basic = known.first { $0.id == entry.content_id }
            let full = await details(basic?.type ?? entry.content_type ?? "movie",entry.content_id,sources)
            guard let movie = full ?? basic, !movie.name.isEmpty else { continue }
            let episode = movie.videos?.first { $0.id == entry.video_id }
            if entry.done {
                // Finished elsewhere: the next one is up
                guard let up = after(movie,episode) else { continue }
                out.append(Resume(movie:movie,entry:entry.next(up.id),episode:up))
            } else { out.append(Resume(movie:movie,entry:entry,episode:episode)) }
            guard seat == one, turn == mine, !Task.isCancelled else { return }
        }
        guard seat == one, turn == mine else { return }
        resumes = out
    }
    func details(_ type:String,_ id:String,_ sources:[Source]? = nil) async -> Movie? {
        let key = type + "/" + id
        if let kept = whole[key] { await unpack(kept); return kept }
        guard let found = await API.shared.info(type,id,sources ?? account.sources) else { return nil }
        whole[key] = found
        await unpack(found)
        return found
    }
    /// A show's packed marks can only be read against its episode list
    private func unpack(_ movie:Movie) async {
        let one = seat
        guard let field = account.fields?[movie.id], account.unpacked?[movie.id] != field, let videos = movie.videos, !videos.isEmpty else { return }
        guard let marks = await Task.detached(operation:{ Marks.watched(field,Marks.order(videos)) }).value,
              seat == one, account.fields?[movie.id] == field else { return }
        var next = account
        next.watched = (next.watched ?? []).subtracting(videos.map(\.id)).union(marks)
        next.unpacked = (next.unpacked ?? [:]).merging([movie.id:field]) { $1 }
        account = next
    }

    // MARK: Sync
    /// Notes a change for the account and for Trakt, and sends it as soon as they can be reached
    private func tell(_ what:Change.What,_ movie:Movie,_ episode:Episode? = nil,_ time:Double = 0,_ length:Double = 0) {
        edits += 1
        var slim = movie
        slim.videos = nil
        let targets:[Change.Target] = what == .started ? [.trakt] : [.account,.trakt]
        let some = targets.map { Change(to:$0,provider:provider,profile:account.profile.id,what:what,movie:slim,video:episode?.id ?? movie.id,
                                        season:episode?.season,number:episode?.number,time:time*1000,length:length*1000) }
        let before = telling
        // Leaving the app right after a change still sends it
        var pass = UIBackgroundTaskIdentifier.invalid
        let end = { if pass != .invalid { UIApplication.shared.endBackgroundTask(pass); pass = .invalid } }
        pass = UIApplication.shared.beginBackgroundTask { end() }
        telling = Task {
            await before?.value
            await Outbox.shared.add(some)
            Task { await flush(); end() }
        }
    }
    private func flush() async { await Outbox.shared.flush(accounts.mapValues(\.sources)) }
    /// Sends what waits, then takes over what changed on other devices
    func refresh(now:Bool = false) async {
        guard phase == .open else { return }
        await telling?.value
        await flush()
        let one = seat
        signedIn = await one.provider.hasPass()
        traktName = await Trakt.shared.name(one)
        if people.isEmpty || now { Task { await meet() } }
        guard now || Date().timeIntervalSince(lastRead) > 60, playing == nil, seat == one, let held = accounts[one.provider] else { return }
        lastRead = .now
        let before = edits
        // A service that hasn't taken every change yet would bring the old state back
        var reading:Reading?, trakt:Trakt.Held?
        if signedIn, await !Outbox.shared.holds(one,.account) {
            do { reading = one.provider == .nuvio ? try await Nuvio.shared.read(held.profile.id) : try await Stremio.shared.read() }
            catch { signedIn = await one.provider.hasPass() }
        }
        if traktName != nil, await !Outbox.shared.holds(one,.trakt) { trakt = try? await Trakt.shared.read(one,since:held.traktStamp) }
        guard reading != nil || trakt != nil, before == edits, playing == nil, seat == one, let current = accounts[one.provider] else { return }
        let next = await Task.detached { [reading,trakt] in current.taking(reading,trakt) }.value
        guard before == edits, playing == nil, seat == one else { return }
        account = next
        await loadResumes()
    }
    func leaveTrakt() async {
        let one = seat
        await Outbox.shared.forget(one,.trakt)
        await Trakt.shared.leave(one)
        guard seat == one else { return }
        var next = account
        next.traktSeen = nil; next.traktList = nil; next.traktStamp = nil
        account = next
        await refresh(now:true)
    }

    // MARK: My List and progress
    func saved(_ movie:Movie) -> Bool { account.saved.contains { $0.id == movie.id } }
    func toggleSaved(_ movie:Movie) {
        var slim = movie
        slim.videos = nil
        var next = account
        if saved(movie) { next.unlist(movie.id); tell(.unlisted,movie) } else { next.saved.insert(slim,at:0); tell(.listed,movie) }
        account = next
    }
    /// Takes the title off Continue watching, everywhere
    func drop(_ movie:Movie) {
        account.progress[movie.id] = nil
        tell(.dropped,movie)
        Task { await loadResumes() }
    }
    func seen(_ video:String) -> Bool { account.watched?.contains(video) == true || account.traktSeen?.contains(video) == true }
    func setSeen(_ movie:Movie,_ episode:Episode?,_ on:Bool) {
        let video = episode?.id ?? movie.id
        var next = account
        if on { finish(&next,movie,episode) } else { next.watched?.remove(video); next.traktSeen?.remove(video) }
        account = next
        tell(on ? .seen : .unseen,movie,episode)
        downloads.seen(video,on)
        Task { await loadResumes() }
    }
    /// Watched to the end: the next episode comes up, or the title leaves Continue watching
    private func finish(_ to:inout Account,_ movie:Movie,_ episode:Episode?) {
        to.watched = (to.watched ?? []).union([episode?.id ?? movie.id])
        // A watched film leaves My List, as on the TV
        if movie.type == "movie" { to.unlist(movie.id) }
        // An older episode ticked off later doesn't move the place in the show
        if let spot = to.progress[movie.id]?.video_id, let episode, spot != episode.id, to.watched?.contains(spot) != true { return }
        if let up = after(movie,episode) {
            to.progress[movie.id] = ProgressEntry(content_id:movie.id,video_id:up.id,position:0,duration:0,
                                                  last_watched:Date().timeIntervalSince1970*1000,content_type:movie.type)
        } else { to.progress[movie.id] = nil }
    }
    func spot(_ movie:Movie,_ video:String) -> ProgressEntry? {
        account.progress[movie.id].flatMap { ($0.video_id ?? movie.id) == video && !$0.done ? $0 : nil }
    }
    /// The episode to go on with: the one in progress, else the first unseen one
    func current(_ movie:Movie) -> Episode? {
        let all = movie.videos ?? []
        if let entry = account.progress[movie.id], let match = all.first(where:{ $0.id == entry.video_id }) {
            if !entry.done { return match }
            if let up = after(movie,match) { return up }
        }
        let proper = all.filter { ($0.season ?? 0) > 0 && $0.aired }
        return proper.first { !seen($0.id) } ?? proper.first ?? all.first
    }
    func after(_ movie:Movie,_ episode:Episode?) -> Episode? {
        guard let episode, let all = movie.videos, let i = all.firstIndex(where:{ $0.id == episode.id }), i+1 < all.count, all[i+1].aired else { return nil }
        return all[i+1]
    }
    func started(_ item:PlayItem,_ time:Double,_ length:Double) {
        if !item.live, length > 60 { tell(.started,item.movie,item.episode,time,length) }
    }
    /// The place is kept here as the film plays, and sent on when the player is left
    func remember(_ item:PlayItem,_ time:Double,_ length:Double,leaving:Bool = false) {
        guard !item.live, length > 60, time.isFinite else { return }
        let done = time >= length*ProgressEntry.end
        var next = account
        var slim = item.movie
        slim.videos = nil
        next.recent.removeAll { $0.id == slim.id }
        next.recent.insert(slim,at:0)
        next.recent = Array(next.recent.prefix(40))
        let now = Date().timeIntervalSince1970*1000
        // The credits count as the end
        if done {
            finish(&next,item.movie,item.episode)
        } else if time > 30 {
            next.progress[slim.id] = ProgressEntry(content_id:slim.id,video_id:item.video,position:time*1000,duration:length*1000,last_watched:now,content_type:slim.type)
        }
        account = next
        if done, finished != item.id {
            finished = item.id
            tell(.finished,item.movie,item.episode,time,length)
        } else if !done, leaving, time > 30, lastSpot != "\(item.id) \(Int(time))" {
            lastSpot = "\(item.id) \(Int(time))"
            tell(.spot,item.movie,item.episode,time,length)
        }
        if done {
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
    /// On its way here, and worth opening before another source is looked for
    func coming(_ video:String) -> Bool {
        guard let item = downloads.item(video), !item.ready else { return false }
        if case .failed = item.state { return false }
        return item.file != nil || !(cellular && item.wifiOnly)
    }
    func play(_ movie:Movie,_ episode:Episode? = nil,_ streams:[Stream] = [],chosen:Bool = false) {
        let video = episode?.id ?? movie.id
        // One on its way is found by the player, which waits for its first bytes
        playing = PlayItem(movie:movie,episode:episode,streams:local(video).map { [$0] } ?? (coming(video) && !chosen ? [] : streams),chosen:chosen)
    }
    /// Keeps the next few episodes on the device, only where a small copy exists
    /// Says why when nothing was added.
    @discardableResult func keepNext(_ movie:Movie,after episode:Episode?) async -> String? {
        guard let all = movie.videos, downloads.rules.ahead > 0 else { return nil }
        let from = episode.flatMap { one in all.firstIndex { $0.id == one.id } }.map { $0+1 } ?? 0
        let next = Array(all.dropFirst(from).filter { $0.aired && ($0.season ?? 0) > 0 }.prefix(downloads.rules.ahead))
        if await keep(movie,next) > 0 { return nil }
        if let full = downloads.problem { downloads.problem = nil; return full }
        return next.allSatisfy { downloads.item($0.id) != nil } ? "These are already in your downloads." : "No small copy was found. Use the arrow beside an episode to pick one."
    }
    @discardableResult func keep(_ movie:Movie,_ episodes:[Episode]) async -> Int {
        let rules = downloads.rules, sources = account.sources, rate = rules.rate(film:false)
        var added = 0
        for episode in episodes where downloads.item(episode.id) == nil {
            let finder = Finder()
            await finder.find(movie,episode,sources,.keep(rate))
            guard let best = await finder.settle(.keep(rate),movie.minutes).best.first else { continue }
            if !downloads.add(movie,episode,best,rate:rate,wifiOnly:rules.wifiOnly) { break }
            added += 1
        }
        return added
    }
    func follow(_ movie:Movie,_ on:Bool) {
        var all = account.following ?? []
        if on { all.insert(movie.id) } else { all.remove(movie.id) }
        account.following = all
    }
    /// A copy that failed looks for a fresh link, since links go stale. The same file goes on with what is already here.
    func retry(_ item:Download) async {
        let finder = Finder(), rate = item.rate ?? downloads.rules.rate(film:item.film)
        await finder.find(item.movie,item.episode,account.sources,.keep(rate))
        if item.parts == true {
            if let same = finder.rows.first(where:{ $0.byteCount == item.bytes && !$0.extraHeaders }) { downloads.renew(item.id,same); return }
            if finder.rows.isEmpty { downloads.resume(item.id); return }
        }
        guard let best = await finder.settle(.keep(rate),item.movie.minutes).pick else { downloads.problem = "No source answered for \(item.name)."; return }
        downloads.remove(item.id)
        downloads.add(item.movie,item.episode,best,rate:rate,wifiOnly:item.wifiOnly,whole:item.goal == nil)
    }
}
