// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Observation
import UIKit

/// One film or episode kept on this device
struct Download:Codable,Identifiable,Equatable {
    enum State:Codable,Equatable { case running, paused, shrinking, ready, failed(String) }
    let id:String
    let movie:Movie
    let episode:Episode?
    var quality,picture,sound:String?
    /// Gigabytes an hour it was picked for
    var rate:Double?
    var wifiOnly:Bool
    var state = State.running
    var bytes:Int64
    var received:Int64 = 0
    var file:String?
    var link:URL?
    var agent:String?
    /// The source sends any piece that is asked for, so it can be watched while it comes; nil until it has answered
    var parts:Bool?
    var added = Date()
    var watched:Date?
    /// Kept until the person removes it
    var pinned = false
    /// Gigabytes an hour it may take; nil keeps the file as it is
    var goal:Double?
    var shrunk:Double?
    /// What shrinking did
    var note:String?
    /// How far the step it is in has come
    var part:Double { state == .shrinking || file != nil ? shrunk ?? 0 : bytes > 0 ? Double(received)/Double(bytes) : 0 }
    var ready:Bool { state == .ready }
    var film:Bool { episode == nil }
    var name:String { episode.map { movie.name + " · " + $0.code } ?? movie.name }
}

struct KeepRules:Codable,Equatable {
    var limit:Int
    var watchedDays = 2
    var unwatchedDays = 30
    var ahead = 3
    /// Gigabytes an hour
    var episodes:Double
    var films:Double
    var wifiOnly = true
    /// What the dials go through: below this the picture falls apart, above it a phone or tablet shows no more
    static let dial = 0.35...3.0
    func rate(film:Bool) -> Double { film ? films : episodes }
    mutating func set(_ rate:Double,film:Bool) { if film { films = rate } else { episodes = rate } }

    init(_ screen:Screen) {
        limit = screen.pad ? 60 : 25
        episodes = CopySize.smaller.cap(screen)
        films = CopySize.balanced.cap(screen)
    }
    /// Rules kept by an older version lack what came later
    static func read(_ data:Data,_ screen:Screen) -> KeepRules {
        struct Kept:Decodable { let limit,watchedDays,unwatchedDays,ahead:Int?, episodes,films:Double?, size:CopySize?, wifiOnly:Bool? }
        var out = KeepRules(screen)
        guard let old = try? JSONDecoder().decode(Kept.self,from:data) else { return out }
        out.limit = old.limit ?? out.limit
        out.watchedDays = old.watchedDays ?? out.watchedDays
        out.unwatchedDays = old.unwatchedDays ?? out.unwatchedDays
        out.ahead = old.ahead ?? out.ahead
        out.episodes = old.episodes ?? out.episodes
        out.films = old.films ?? old.size?.cap(screen) ?? out.films
        out.wifiOnly = old.wifiOnly ?? out.wifiOnly
        return out
    }
}

/// The files, their list on disk and the system's background transfers. Nothing here runs on the screen thread.
final class Transfers:NSObject,URLSessionDownloadDelegate,@unchecked Sendable {
    enum Event:Sendable { case progress(String,Int64,Int64), shape(String,Bool,Int64), done(String,String,Int64), failed(String,String), stopped(String) }
    static let shared = Transfers()
    static let folder:URL = {
        var url = URL.applicationSupportDirectory.appending(path:"Downloads",directoryHint:.isDirectory)
        try? FileManager.default.createDirectory(at:url,withIntermediateDirectories:true,
            attributes:[.protectionKey:FileProtectionType.completeUntilFirstUserAuthentication])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
        return url
    }()
    let events:AsyncStream<Event>
    private let send:AsyncStream<Event>.Continuation
    private let files = DispatchQueue(label:"downloads.files",qos:.utility)
    private let lock = NSLock()
    private var told = [String:Date]()
    private var finished:(() -> Void)?
    /// The files that come in pieces, by name
    private var parts = [String:PartFile]()
    /// What each running piece has brought so far
    private var flying = [String:Int64]()
    private var pump:(id:String,pump:Pump)?
    private lazy var session:URLSession = {
        let c = URLSessionConfiguration.background(withIdentifier:"marquee.downloads")
        c.sessionSendsLaunchEvents = true
        c.isDiscretionary = false
        c.httpMaximumConnectionsPerHost = 2
        return URLSession(configuration:c,delegate:self,delegateQueue:nil)
    }()
    private override init() {
        (events,send) = AsyncStream.makeStream()
        super.init()
    }
    private var list:URL { Self.folder.appending(path:"list.json") }

    func read() async -> [Download] {
        await withCheckedContinuation { done in
            files.async {
                let kept = (try? Data(contentsOf:self.list)).flatMap { try? JSONDecoder().decode([Download].self,from:$0) } ?? []
                done.resume(returning:kept)
            }
        }
    }
    func write(_ items:[Download]) {
        files.async {
            guard let data = try? JSONEncoder().encode(items) else { return }
            try? data.write(to:self.list,options:[.atomic,.completeFileProtectionUntilFirstUserAuthentication])
        }
    }
    func delete(_ names:[String]) {
        files.async { for name in names { try? FileManager.default.removeItem(at:Self.folder.appending(path:name)) } }
    }
    /// The transfers the system still holds after a restart
    func running() async -> Set<String> { Set(await session.allTasks.compactMap(\.taskDescription).map { Self.split($0).id }) }
    func attach(_ done:@escaping () -> Void) {
        lock.withLock { finished = done }
        _ = session
    }

    private func resumeFile(_ id:String) -> URL { Self.folder.appending(path:Self.safe(id) + ".resume") }
    static func safe(_ id:String) -> String { String(id.map { $0.isLetter || $0.isNumber ? $0 : "-" }) }
    /// A piece's name is the download's own, with the first byte behind it
    private static func split(_ name:String) -> (id:String,from:Int64?) {
        guard let mark = name.lastIndex(of:"#"), let from = Int64(name[name.index(after:mark)...]) else { return (name,nil) }
        return (String(name[..<mark]),from)
    }
    /// What a server says it is sending: the first byte, and the size of the whole
    static func range(_ http:HTTPURLResponse) -> (from:Int64,total:Int64)? {
        guard let text = http.value(forHTTPHeaderField:"Content-Range"), text.hasPrefix("bytes "), let slash = text.lastIndex(of:"/"),
              let total = Int64(text[text.index(after:slash)...]), let from = Int64(text.dropFirst(6).prefix { $0.isNumber }) else { return nil }
        return (from,total)
    }
    private static func ending(_ http:URLResponse?,_ asked:URL?) -> String {
        [(http?.suggestedFilename ?? "") as NSString,(asked?.path ?? "") as NSString]
            .map { $0.pathExtension.lowercased() }.first { ["mkv","mp4","m4v","mov","webm","avi","ts","m2ts"].contains($0) } ?? "mkv"
    }

    // MARK: Files in pieces
    /// Opens a file on disk at the first call, so not from the screen thread unless it is known to be open
    func part(_ id:String) -> PartFile? { part(named:PartFile.name(id)) ?? PartFile.kept(id).map(hold) }
    func part(named name:String) -> PartFile? { lock.withLock { parts[name] } }
    private func hold(_ part:PartFile) -> PartFile {
        lock.withLock {
            if let have = parts[PartFile.name(part.id)] { return have }
            parts[PartFile.name(part.id)] = part
            return part
        }
    }
    func forget(_ id:String) { lock.withLock { if pump?.id != id { parts[PartFile.name(id)] = nil } } }
    /// Small enough that little is lost when one is cut off, and never more than the system likes to hold
    private static func step(_ total:Int64) -> Int64 { max(16_000_000,total/120) }

    func start(_ item:Download) {
        guard let link = item.link else { return }
        files.async {
            let kept = self.resumeFile(item.id)
            if let data = try? Data(contentsOf:kept) {
                try? FileManager.default.removeItem(at:kept)
                self.run(self.session.downloadTask(withResumeData:data),item.id,item.bytes)
            } else if item.parts == false {
                self.run(self.session.downloadTask(with:self.ask(item,link)),item.id,item.bytes)
            } else if let part = self.part(item.id) {
                self.fill(part)
            } else { Task { await self.look(item,link) } }
        }
    }
    private func ask(_ item:Download,_ link:URL) -> URLRequest {
        var request = URLRequest(url:link)
        request.allowsCellularAccess = !item.wifiOnly
        if let agent = item.agent { request.setValue(agent,forHTTPHeaderField:"User-Agent") }
        return request
    }
    private func run(_ task:URLSessionDownloadTask,_ name:String,_ bytes:Int64) {
        task.taskDescription = name
        if bytes > 0 { task.countOfBytesClientExpectsToReceive = bytes }
        task.resume()
    }
    /// Asks for the first two bytes: the answer says how long the file is and whether it can come in pieces
    private func look(_ item:Download,_ link:URL) async {
        var request = ask(item,link)
        request.setValue("bytes=0-1",forHTTPHeaderField:"Range")
        request.timeoutInterval = 15
        guard let (body,answer) = try? await URLSession.shared.bytes(for:request), let http = answer as? HTTPURLResponse else {
            // Nobody there now, or waiting for Wi-Fi: the system asks for the first piece when it can, app open or not
            request.setValue("bytes=0-\(Self.step(item.bytes)-1)",forHTTPHeaderField:"Range")
            run(session.downloadTask(with:request),item.id + "#0",Self.step(item.bytes))
            return
        }
        body.task.cancel()
        guard http.statusCode == 206, let range = Self.range(http), range.total > 1_000_000 else {
            send.yield(.shape(item.id,false,0))
            run(session.downloadTask(with:ask(item,link)),item.id,item.bytes)
            return
        }
        files.async { if let part = self.shape(item,link,http,range.total) { self.fill(part) } }
    }
    private func shape(_ item:Download,_ link:URL,_ http:HTTPURLResponse,_ total:Int64) -> PartFile? {
        guard let part = PartFile(.init(id:item.id,total:total,ending:Self.ending(http,link),link:link,
                                        direct:http.url == link ? nil : http.url,agent:item.agent,wifiOnly:item.wifiOnly)).map(hold) else {
            send.yield(.failed(item.id,"There was no room to save it")); return nil
        }
        send.yield(.shape(item.id,true,total))
        return part
    }
    /// Hands everything still missing to the system, which goes on without the app
    private func fill(_ part:PartFile) {
        guard lock.withLock({ pump?.id != part.id }) else { return }
        send.yield(.shape(part.id,true,part.total))
        guard !part.complete else { whole(part); return }
        for span in part.missing(Self.step(part.total)) {
            var request = part.request()
            request.setValue("bytes=\(span.from)-\(span.to-1)",forHTTPHeaderField:"Range")
            run(session.downloadTask(with:request),part.id + "#\(span.from)",span.to-span.from)
        }
    }
    private func whole(_ part:PartFile) {
        let name = Self.safe(part.id) + "." + part.ending, home = Self.folder.appending(path:name)
        do {
            try? FileManager.default.removeItem(at:home)
            try FileManager.default.moveItem(at:part.place,to:home)
            try? FileManager.default.removeItem(at:PartFile.paper(part.id))
            forget(part.id)
            send.yield(.done(part.id,name,part.total))
        } catch { send.yield(.failed(part.id,"There was no room to save it")) }
    }
    /// From here on the download follows what is being watched. Nil when there is nothing in pieces to read.
    func watch(_ id:String) async -> PartFile? {
        await withCheckedContinuation { done in
            files.async {
                guard let part = self.part(id), !part.complete else { done.resume(returning:nil); return }
                self.follow(id,part)
                done.resume(returning:part)
            }
        }
    }
    private func follow(_ id:String,_ part:PartFile) {
        guard lock.withLock({ self.pump?.id }) != id else { return }
        rest()
        cut(id)
        let pump = Pump(part) { [weak self] in self?.tell(id,part) } done: { [weak self] why in
            guard let self else { return }
            self.files.async {
                guard self.lock.withLock({ () -> Bool in defer { if self.pump?.id == id { self.pump = nil } }; return self.pump?.id == id }) else { return }
                if let why { self.send.yield(.failed(id,why)) } else { self.whole(part) }
            }
        }
        lock.withLock { self.pump = (id,pump) }
    }
    /// Watching stopped, or the app was left: the system takes over again
    func leave() { files.async { self.rest() } }
    private func rest() {
        guard let old = lock.withLock({ () -> (id:String,pump:Pump)? in defer { pump = nil }; return pump }) else { return }
        old.pump.stop()
        if let part = part(named:PartFile.name(old.id)) { fill(part) }
    }
    private func tell(_ id:String,_ part:PartFile) {
        guard due(id) else { return }
        send.yield(.progress(id,min(part.total,part.got + lock.withLock { flying.filter { Self.split($0.key).id == id }.reduce(0) { $0 + $1.value } }),part.total))
    }
    private func due(_ id:String) -> Bool {
        lock.withLock {
            guard Date().timeIntervalSince(told[id] ?? .distantPast) > 0.5 else { return false }
            told[id] = Date()
            return true
        }
    }
    /// Stops the system's pieces of a download, and is done when they are. What they had of their piece is lost. Only on the files queue.
    private func cut(_ id:String) {
        let done = DispatchSemaphore(value:0)
        session.getAllTasks { all in
            for task in all { if let (own,from) = task.taskDescription.map(Self.split), own == id, from != nil { task.cancel() } }
            done.signal()
        }
        done.wait()
        lock.withLock { flying = flying.filter { Self.split($0.key).id != id } }
    }
    /// The same file from a fresh link, with all that is here already
    func renew(_ id:String,_ link:URL,_ agent:String?,_ then:@escaping @MainActor () -> Void) {
        files.async {
            self.part(id)?.renew(link,agent)
            Task { @MainActor in then() }
        }
    }
    /// Stops a transfer; with keep, what has come so far is picked up again later
    func stop(_ id:String,keep:Bool) {
        files.async {
            if let old = self.lock.withLock({ () -> Pump? in defer { if self.pump?.id == id { self.pump = nil } }; return self.pump?.id == id ? self.pump?.pump : nil }) { old.stop() }
            self.cut(id)
            guard !keep else { return }
            self.lock.withLock { () -> PartFile? in defer { self.parts[PartFile.name(id)] = nil }; return self.parts[PartFile.name(id)] }?.fail()
            for one in [Self.folder.appending(path:PartFile.name(id)),PartFile.paper(id),self.resumeFile(id)] { try? FileManager.default.removeItem(at:one) }
        }
        Task {
            for task in await session.allTasks where task.taskDescription == id {
                guard keep, let download = task as? URLSessionDownloadTask else { task.cancel(); continue }
                if let data = await download.cancelByProducingResumeData() { files.async { try? data.write(to:self.resumeFile(id)) } }
            }
        }
    }

    func urlSession(_ s:URLSession,downloadTask task:URLSessionDownloadTask,didWriteData:Int64,totalBytesWritten got:Int64,totalBytesExpectedToWrite whole:Int64) {
        guard let name = task.taskDescription else { return }
        let (id,from) = Self.split(name)
        guard from != nil else { if due(id) { send.yield(.progress(id,got,whole)) }; return }
        lock.withLock { flying[name] = got }
        // After a restart the file is opened here, for what came before
        if let part = part(id) { tell(id,part) } else if due(id) { send.yield(.progress(id,got,(task.response as? HTTPURLResponse).flatMap(Self.range)?.total ?? whole)) }
    }
    func urlSession(_ s:URLSession,downloadTask task:URLSessionDownloadTask,didFinishDownloadingTo place:URL) {
        guard let name = task.taskDescription else { return }
        let (id,from) = Self.split(name)
        let http = task.response as? HTTPURLResponse
        let size = ((try? place.resourceValues(forKeys:[.fileSizeKey]))?.fileSize).map(Int64.init) ?? 0
        lock.withLock { flying[name] = nil }
        guard let http, (200..<300).contains(http.statusCode) else {
            // The short-lived address ran out; the add-on's own link gives a new one
            if from != nil, let part = part(id), part.fallBack() { files.async { self.cut(id); self.fill(part) }; return }
            if from != nil { files.async { self.cut(id) } }
            send.yield(.failed(id,"The source refused it (HTTP \(http?.statusCode ?? 0))")); return
        }
        if let from, http.statusCode == 206, let range = Self.range(http) {
            let known = part(id), part = known ?? first(id,http,range.total,task)
            guard let part, range.total == part.total, range.from == from else { files.async { self.cut(id) }; send.yield(.failed(id,"The source changed this file")); return }
            guard part.write(place,at:from) else { files.async { self.cut(id) }; send.yield(.failed(id,"There was no room to save it")); return }
            tell(id,part)
            files.async {
                if known == nil { self.fill(part) }
                else if part.complete, self.lock.withLock({ self.pump?.id != id }) { self.whole(part) }
            }
            return
        }
        // A page saying "sorry" arrives as a success too
        guard http.mimeType?.hasPrefix("text/") != true, size > 1_000_000 else {
            send.yield(.failed(id,"The source sent no video")); return
        }
        let file = Self.safe(id) + "." + Self.ending(http,task.originalRequest?.url)
        let home = Self.folder.appending(path:file)
        do {
            try? FileManager.default.removeItem(at:home)
            try FileManager.default.moveItem(at:place,to:home)
            send.yield(.done(id,file,size))
        } catch { send.yield(.failed(id,"There was no room to save it")) }
    }
    /// The first piece came without the app having asked anything before
    private func first(_ id:String,_ http:HTTPURLResponse,_ total:Int64,_ task:URLSessionTask) -> PartFile? {
        guard let asked = task.originalRequest, let link = asked.url else { return nil }
        let part = PartFile(.init(id:id,total:total,ending:Self.ending(http,link),link:link,direct:http.url == link ? nil : http.url,
                                  agent:asked.value(forHTTPHeaderField:"User-Agent"),wifiOnly:!asked.allowsCellularAccess))
        return part.map(hold)
    }
    func urlSession(_ s:URLSession,task:URLSessionTask,didCompleteWithError error:Error?) {
        guard let name = task.taskDescription, let error = error as? URLError else { return }
        let (id,from) = Self.split(name)
        lock.withLock { flying[name] = nil }
        if error.code == .cancelled { if from == nil { send.yield(.stopped(id)) }; return }
        if from != nil { files.async { self.cut(id) } } else if let data = error.downloadTaskResumeData { files.async { try? data.write(to:self.resumeFile(id)) } }
        send.yield(.failed(id,error.code == .cannotWriteToFile ? "There was no room to save it" : "The connection was lost"))
    }
    func urlSessionDidFinishEvents(forBackgroundURLSession s:URLSession) {
        let done = lock.withLock { let f = finished; finished = nil; return f }
        DispatchQueue.main.async { done?() }
    }
}

@MainActor @Observable final class Shelfkeeper {
    private(set) var items = [Download]()
    var rules:KeepRules { didSet { if rules != oldValue { keepRules(); tidy() } } }
    private(set) var loaded = false
    /// What is being played is never removed
    var playing:String? {
        didSet {
            guard playing != oldValue else { return }
            // The full file is being watched, so making it smaller waits
            if let playing, desk.current == playing { desk.stop(playing) }
            tidy()
            shrink()
        }
    }
    var problem:String?
    @ObservationIgnored private let desk = ShrinkDesk()
    @ObservationIgnored private let card = WorkCard()
    @ObservationIgnored private var tries = [String:Int]()
    /// When each download had how much, over the last half minute
    @ObservationIgnored private var steps = [String:[(at:Date,got:Int64)]]()
    @ObservationIgnored private var measuring = Set<String>()
    /// Shrinking is held back until there is power for it
    private(set) var resting = false
    static let rulesKey = "downloads.rules"

    init() {
        rules = UserDefaults.standard.data(forKey:Self.rulesKey).map { KeepRules.read($0,Screen.here) } ?? KeepRules(Screen.here)
    }
    private func keepRules() {
        if let data = try? JSONEncoder().encode(rules) { UserDefaults.standard.set(data,forKey:Self.rulesKey) }
    }
    var ready:[Download] { items.filter(\.ready) }
    var coming:[Download] { items.filter { !$0.ready } }
    var used:Int64 { ready.reduce(0) { $0 + $1.bytes } }
    var onTheWay:Int64 { coming.reduce(0) { $0 + max($1.bytes,$1.received) } }
    var limit:Int64 { Int64(rules.limit)*1_000_000_000 }
    func item(_ id:String) -> Download? { items.first { $0.id == id } }
    func file(_ id:String) -> URL? {
        guard let item = item(id), item.ready, let file = item.file else { return nil }
        return Transfers.folder.appending(path:file)
    }

    func run() async {
        guard !loaded else { return }
        items = await Transfers.shared.read()
        let held = await Transfers.shared.running()
        NotificationCenter.default.addObserver(forName:UIDevice.batteryStateDidChangeNotification,object:nil,queue:.main) { [weak self] _ in
            MainActor.assumeIsolated { self?.shrink() }
        }
        for item in items where item.state == .running && !held.contains(item.id) { Transfers.shared.start(item) }
        loaded = true
        tidy()
        shrink()
        for await event in Transfers.shared.events { take(event) }
    }
    private func change(_ id:String,save:Bool = true,_ edit:(inout Download) -> Void) {
        guard let i = items.firstIndex(where:{ $0.id == id }) else { return }
        edit(&items[i])
        if save { Transfers.shared.write(items) }
    }
    /// Minutes until a download is here, once its pace is known
    func left(_ item:Download) -> Int? {
        guard item.state == .running, let all = steps[item.id], let first = all.first, let last = all.last, last.got > first.got,
              last.at.timeIntervalSince(first.at) > 4, Date().timeIntervalSince(last.at) < 10 else { return nil }
        let pace = Double(last.got-first.got)/last.at.timeIntervalSince(first.at)
        return max(1,Int((Double(item.bytes-item.received)/pace/60).rounded()))
    }
    /// What a copy will come to once it is made smaller, when the title's length is known
    func aim(_ item:Download) -> Int64? { item.goal.flatMap { goal in item.movie.minutes.map { Int64(goal*Double($0)/60*1e9) } } }
    private func take(_ event:Transfers.Event) {
        defer { show() }
        switch event {
        case .progress(let id,let got,let whole):
            guard item(id)?.state == .running else { return }
            let now = Date()
            steps[id] = (steps[id] ?? []).filter { now.timeIntervalSince($0.at) < 30 && $0.got <= got } + [(now,got)]
            change(id,save:false) { $0.received = got; if whole > 0 { $0.bytes = whole } }
        case .shape(let id,let parts,let total):
            change(id) { $0.parts = parts; if total > 0 { $0.bytes = total } }
        case .done(let id,let file,let size):
            guard item(id) != nil else { Transfers.shared.delete([file]); return }
            change(id) { $0.state = $0.goal == nil ? .ready : .shrinking; $0.file = file; $0.bytes = size; $0.received = size; $0.link = nil; $0.agent = nil }
            tidy()
            measure(id)
        case .failed(let id,let why): change(id) { $0.state = .failed(why) }
        case .stopped(let id): change(id) { if $0.state == .running { $0.state = .paused } }
        }
    }

    /// Adds a copy, making room first. False when it can't fit without touching a kept one.
    @discardableResult func add(_ movie:Movie,_ episode:Episode?,_ stream:Stream,rate:Double,wifiOnly:Bool,whole:Bool = false) -> Bool {
        let id = episode?.id ?? movie.id
        if let old = item(id), old.ready || old.state == .running || old.state == .shrinking { return true }
        remove(id)
        let bytes = stream.byteCount ?? 0
        guard makeRoom(bytes) else {
            problem = "\(gigabytes(bytes)) doesn’t fit in the \(rules.limit) GB Marquee may use on this \(Screen.here.name). Raise the limit or remove something you kept."
            return false
        }
        var slim = movie
        slim.videos = nil
        var item = Download(id:id,movie:slim,episode:episode,quality:stream.quality,picture:stream.picture,sound:stream.sound,
                            rate:rate,wifiOnly:wifiOnly,bytes:bytes,link:stream.url,agent:stream.userAgent)
        if !whole { item.goal = rate }
        items.insert(item,at:0)
        Transfers.shared.write(items)
        Transfers.shared.start(item)
        show(ask:true)
        return true
    }
    func pause(_ id:String) {
        guard let item = item(id) else { return }
        defer { show() }
        steps[id] = nil
        change(id) { $0.state = .paused }
        if item.state == .shrinking { desk.stop(id) } else { Transfers.shared.stop(id,keep:true) }
    }
    func resume(_ id:String) {
        if item(id)?.file != nil { change(id) { $0.state = .shrinking }; shrink(); return }
        change(id) { $0.state = .running }
        if let item = item(id) { Transfers.shared.start(item) }
        show(ask:true)
    }
    /// Goes on with the same file from a fresh link
    func renew(_ id:String,_ stream:Stream) {
        change(id) { $0.link = stream.url; $0.agent = stream.userAgent }
        Transfers.shared.renew(id,stream.url,stream.userAgent) { [weak self] in self?.resume(id) }
    }

    // MARK: Watching before it is all here
    /// Something to play for a download that is on its way: the part that is here, the whole file when it waits to be made smaller,
    /// or the same link when the source can't send parts. Nil when another source is the better way.
    func watchable(_ id:String) async -> Stream? {
        if item(id)?.state == .paused, item(id)?.file == nil { resume(id) }
        // The source is asked first whether it can send parts
        for _ in 0..<100 {
            guard let item = item(id), !Task.isCancelled else { return nil }
            if case .failed = item.state { return nil }
            if let file = item.file { return stream(item,Transfers.folder.appending(path:file)) }
            if item.parts == false { return item.link.map { stream(item,$0) } }
            if item.parts == true, let part = await Transfers.shared.watch(id) { return stream(item,part.place) }
            try? await Task.sleep(for:.milliseconds(100))
        }
        return nil
    }
    private func stream(_ item:Download,_ url:URL) -> Stream {
        var out = Stream(url:url,label:url.isFileURL ? "On this \(Screen.here.name)" : "Same as the download",userAgent:item.agent)
        out.quality = item.quality; out.picture = item.picture; out.byteCount = item.bytes
        return out
    }
    func remove(_ id:String) { remove([id]) }
    private func remove(_ ids:[String]) {
        let gone = items.filter { ids.contains($0.id) }
        guard !gone.isEmpty else { return }
        items.removeAll { ids.contains($0.id) }
        defer { show() }
        for id in ids { steps[id] = nil }
        for item in gone where !item.ready { desk.stop(item.id); Transfers.shared.stop(item.id,keep:false) }
        Transfers.shared.delete(gone.compactMap(\.file) + gone.filter { !$0.ready && $0.goal != nil }.map { ShrinkDesk.part($0.id) })
        Transfers.shared.write(items)
    }
    func pin(_ id:String) { change(id) { $0.pinned.toggle() }; tidy() }
    func seen(_ id:String,_ done:Bool) { change(id) { $0.watched = done ? ($0.watched ?? Date()) : nil }; tidy() }

    // MARK: Shrinking
    /// What a source says about a file can be wrong, so the size an hour is read from the file itself
    private func measure(_ id:String) {
        guard let item = item(id), item.state == .shrinking, let name = item.file, let goal = item.goal else { shrink(); return }
        measuring.insert(id)
        Task {
            let over = await Task.detached(priority:.utility) { Shrinker.over(Transfers.folder.appending(path:name),goal) }.value
            measuring.remove(id)
            change(id) { if !over, $0.state == .shrinking { $0.state = .ready; $0.goal = nil } }
            shrink()
        }
    }
    /// The app came to the front or went away
    func front(_ active:Bool) {
        if active { tidy(); shrink() } else { desk.leave() }
    }
    /// Takes the next copy that is waiting to be made smaller
    private func shrink() {
        guard loaded, desk.current == nil, UIApplication.shared.applicationState != .background,
              let item = items.last(where:{ $0.state == .shrinking && !measuring.contains($0.id) && $0.id != playing }), let goal = item.goal else { return }
        resting = !ShrinkDesk.power
        guard !resting else { return }
        let id = item.id
        desk.start(item,goal) { [weak self] part in self?.change(id,save:false) { $0.shrunk = part }; self?.show() } end: { [weak self] in self?.shrunk(id,$0) }
        show(ask:true)
    }
    /// Keeps the system's live view in step with the work. `ask` starts one when there is none, which only an open app may do.
    private func show(ask:Bool = false) {
        guard loaded else { return }
        let running = items.filter { $0.state == .running }
        if let id = desk.current, let item = item(id) {
            let size = aim(item).map { " · will be about " + gigabytes($0) } ?? ""
            card.show("Making \(item.name) smaller","\(Int((item.shrunk ?? 0)*100))%" + size,item.shrunk ?? 0,ask) { [weak self] in
                // With the app open it can only be the person; otherwise it goes on the next time the app is opened
                if UIApplication.shared.applicationState == .active { self?.pause(id) } else { self?.desk.stop(id) }
            }
        } else if let item = running.last {
            let all = running.reduce(Int64(0)) { $0 + $1.bytes }, got = running.reduce(Int64(0)) { $0 + $1.received }
            let title = running.count == 1 ? item.name : "\(running.count) downloads"
            card.show(title,progress(got,all) + (running.count == 1 ? left(item).map { " · about \($0) min left" } ?? "" : ""),all > 0 ? Double(got)/Double(all) : 0,ask) {}
        } else { card.finish() }
    }
    private func shrunk(_ id:String,_ ending:ShrinkDesk.Ending) {
        defer { shrink(); show() }
        switch ending {
        case .done(let copy):
            guard let old = item(id) else { Transfers.shared.delete([copy.file]); return }
            let worth = copy.bytes < old.bytes
            Transfers.shared.delete([worth ? old.file : copy.file].compactMap { $0 })
            change(id) {
                $0.state = .ready
                $0.goal = nil
                guard worth else { return }
                $0.note = "Shrunk from " + gigabytes(old.bytes) + (copy.battery.map { ", used \($0)% battery" } ?? "")
                $0.file = copy.file; $0.bytes = copy.bytes; $0.received = copy.bytes
            }
        case .stopped: change(id) { $0.shrunk = nil }
        case .failed:
            // Leaving the app can end it; that is no fault of the file
            if desk.left { return }
            tries[id,default:0] += 1
            if tries[id]! > 1 { change(id) { $0.state = .ready; $0.goal = nil; $0.note = "Couldn’t be made smaller" } }
        }
    }

    /// When a copy goes by itself, nil when it stays
    func leaves(_ item:Download) -> Date? {
        guard item.ready, !item.pinned else { return nil }
        if let watched = item.watched { return rules.watchedDays < 0 ? nil : watched.addingTimeInterval(Double(rules.watchedDays)*86400) }
        return rules.unwatchedDays < 0 ? nil : item.added.addingTimeInterval(Double(rules.unwatchedDays)*86400)
    }
    func tidy() {
        guard loaded else { return }
        let now = Date()
        remove(items.filter { $0.id != playing && (leaves($0).map { $0 <= now } ?? false) }.map(\.id))
        if used + onTheWay > limit { makeRoom(0) }
    }
    /// Watched copies go first, then the oldest. A kept one, or the one playing, never does.
    @discardableResult private func makeRoom(_ bytes:Int64) -> Bool {
        var over = used + onTheWay + bytes - limit
        guard over > 0 else { return true }
        let able = ready.filter { !$0.pinned && $0.id != playing }.sorted {
            ($0.watched == nil ? 1 : 0,$0.watched ?? $0.added) < ($1.watched == nil ? 1 : 0,$1.watched ?? $1.added)
        }
        var going = [String]()
        for item in able where over > 0 { going.append(item.id); over -= item.bytes }
        guard over <= 0 || bytes == 0 else { return false }
        remove(going)
        return true
    }
}
/// "310 of 770 MB"
func progress(_ got:Int64,_ all:Int64) -> String {
    let now = gigabytes(got), whole = gigabytes(all)
    return (now.suffix(2) == whole.suffix(2) ? String(now.dropLast(3)) : now) + " of " + whole
}
