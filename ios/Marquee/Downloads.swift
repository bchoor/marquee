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
    var size:CopySize
    var wifiOnly:Bool
    var state = State.running
    var bytes:Int64
    var received:Int64 = 0
    var file:String?
    var link:URL?
    var agent:String?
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
    var name:String { episode.map { movie.name + " · " + $0.code } ?? movie.name }
}

struct KeepRules:Codable,Equatable {
    var limit:Int
    var watchedDays = 2
    var unwatchedDays = 30
    var ahead = 3
    var size = CopySize.balanced
    var wifiOnly = true
}

/// The files, their list on disk and the system's background transfers. Nothing here runs on the screen thread.
final class Transfers:NSObject,URLSessionDownloadDelegate,@unchecked Sendable {
    enum Event:Sendable { case progress(String,Int64,Int64), done(String,String,Int64), failed(String,String), stopped(String) }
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
    func running() async -> Set<String> { Set(await session.allTasks.compactMap(\.taskDescription)) }
    func attach(_ done:@escaping () -> Void) {
        lock.withLock { finished = done }
        _ = session
    }

    private func resumeFile(_ id:String) -> URL { Self.folder.appending(path:Self.safe(id) + ".resume") }
    static func safe(_ id:String) -> String { String(id.map { $0.isLetter || $0.isNumber ? $0 : "-" }) }

    func start(_ item:Download) {
        guard let link = item.link else { return }
        files.async {
            let kept = self.resumeFile(item.id)
            let task:URLSessionDownloadTask
            if let data = try? Data(contentsOf:kept) {
                try? FileManager.default.removeItem(at:kept)
                task = self.session.downloadTask(withResumeData:data)
            } else {
                var request = URLRequest(url:link)
                request.allowsCellularAccess = !item.wifiOnly
                if let agent = item.agent { request.setValue(agent,forHTTPHeaderField:"User-Agent") }
                task = self.session.downloadTask(with:request)
            }
            task.taskDescription = item.id
            if item.bytes > 0 { task.countOfBytesClientExpectsToReceive = item.bytes }
            task.resume()
        }
    }
    /// Stops a transfer; with keep, what has come so far is picked up again later
    func stop(_ id:String,keep:Bool) {
        Task {
            for task in await session.allTasks where task.taskDescription == id {
                guard keep, let download = task as? URLSessionDownloadTask else { task.cancel(); continue }
                if let data = await download.cancelByProducingResumeData() { files.async { try? data.write(to:self.resumeFile(id)) } }
            }
            if !keep { files.async { try? FileManager.default.removeItem(at:self.resumeFile(id)) } }
        }
    }

    func urlSession(_ s:URLSession,downloadTask task:URLSessionDownloadTask,didWriteData:Int64,totalBytesWritten got:Int64,totalBytesExpectedToWrite whole:Int64) {
        guard let id = task.taskDescription else { return }
        let due = lock.withLock { () -> Bool in
            guard Date().timeIntervalSince(told[id] ?? .distantPast) > 0.5 else { return false }
            told[id] = Date()
            return true
        }
        if due { send.yield(.progress(id,got,whole)) }
    }
    func urlSession(_ s:URLSession,downloadTask task:URLSessionDownloadTask,didFinishDownloadingTo place:URL) {
        guard let id = task.taskDescription else { return }
        let http = task.response as? HTTPURLResponse
        let size = ((try? place.resourceValues(forKeys:[.fileSizeKey]))?.fileSize).map(Int64.init) ?? 0
        guard let http, (200..<300).contains(http.statusCode) else {
            send.yield(.failed(id,"The source refused it (HTTP \(http?.statusCode ?? 0))")); return
        }
        // A page saying "sorry" arrives as a success too
        guard http.mimeType?.hasPrefix("text/") != true, size > 1_000_000 else {
            send.yield(.failed(id,"The source sent no video")); return
        }
        let ending = [(http.suggestedFilename ?? "") as NSString,(task.originalRequest?.url?.path ?? "") as NSString]
            .map { $0.pathExtension.lowercased() }.first { ["mkv","mp4","m4v","mov","webm","avi","ts","m2ts"].contains($0) } ?? "mkv"
        let name = Self.safe(id) + "." + ending
        let home = Self.folder.appending(path:name)
        do {
            try? FileManager.default.removeItem(at:home)
            try FileManager.default.moveItem(at:place,to:home)
            send.yield(.done(id,name,size))
        } catch { send.yield(.failed(id,"There was no room to save it")) }
    }
    func urlSession(_ s:URLSession,task:URLSessionTask,didCompleteWithError error:Error?) {
        guard let id = task.taskDescription, let error = error as? URLError else { return }
        if error.code == .cancelled { send.yield(.stopped(id)); return }
        if let data = error.downloadTaskResumeData { files.async { try? data.write(to:self.resumeFile(id)) } }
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
    var playing:String? { didSet { if playing != oldValue { tidy() } } }
    var problem:String?
    @ObservationIgnored private let desk = ShrinkDesk()
    @ObservationIgnored private var tries = [String:Int]()
    @ObservationIgnored private var measuring = Set<String>()
    /// Shrinking is held back until there is power for it
    private(set) var resting = false
    static let rulesKey = "downloads.rules"

    init() {
        let kept = UserDefaults.standard.data(forKey:Self.rulesKey).flatMap { try? JSONDecoder().decode(KeepRules.self,from:$0) }
        rules = kept ?? KeepRules(limit:Screen.here.pad ? 60 : 25)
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
    private func take(_ event:Transfers.Event) {
        switch event {
        case .progress(let id,let got,let whole):
            change(id,save:false) { $0.received = got; if whole > 0 { $0.bytes = whole } }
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
    @discardableResult func add(_ movie:Movie,_ episode:Episode?,_ stream:Stream,size:CopySize,wifiOnly:Bool,whole:Bool = false) -> Bool {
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
                            size:size,wifiOnly:wifiOnly,bytes:bytes,link:stream.url,agent:stream.userAgent)
        if !whole { item.goal = size.cap(Screen.here) }
        items.insert(item,at:0)
        Transfers.shared.write(items)
        Transfers.shared.start(item)
        return true
    }
    func pause(_ id:String) {
        guard let item = item(id) else { return }
        change(id) { $0.state = .paused }
        if item.state == .shrinking { desk.stop(id) } else { Transfers.shared.stop(id,keep:true) }
    }
    func resume(_ id:String) {
        if item(id)?.file != nil { change(id) { $0.state = .shrinking }; shrink(); return }
        change(id) { $0.state = .running }
        if let item = item(id) { Transfers.shared.start(item) }
    }
    func remove(_ id:String) { remove([id]) }
    private func remove(_ ids:[String]) {
        let gone = items.filter { ids.contains($0.id) }
        guard !gone.isEmpty else { return }
        items.removeAll { ids.contains($0.id) }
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
              let item = items.last(where:{ $0.state == .shrinking && !measuring.contains($0.id) }), let goal = item.goal else { return }
        resting = !ShrinkDesk.power
        guard !resting else { return }
        let id = item.id
        desk.start(item,goal) { [weak self] part in self?.change(id,save:false) { $0.shrunk = part } } end: { [weak self] in self?.shrunk(id,$0) }
    }
    private func shrunk(_ id:String,_ ending:ShrinkDesk.Ending) {
        defer { shrink() }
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
