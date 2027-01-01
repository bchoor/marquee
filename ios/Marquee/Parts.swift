// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Libmpv

/// A file that comes in pieces, in any order. It knows which bytes are here, so it can be read while the rest is on its way.
final class PartFile:@unchecked Sendable {
    struct Span:Codable,Equatable { var from,to:Int64 }
    /// Kept beside the file, so a restart goes on where it was
    struct Map:Codable {
        let id:String
        let total:Int64
        let ending:String
        /// Where the source sent us last; the add-on's own link stays as the way back when that one runs out
        var link:URL
        var direct:URL?
        var agent:String?
        var wifiOnly:Bool
        var have = [Span]()
    }
    let id:String
    let total:Int64
    let place:URL
    private let paper:URL
    private let file:Int32
    private let news = NSCondition()
    private var map:Map
    private var saved = Date.distantPast
    private var broken = false
    private var marks = [(Date,Int64)]()
    /// Called with the first byte a reader waits for
    private var asks:(@Sendable (Int64) -> Void)?

    static func name(_ id:String) -> String { Transfers.safe(id) + ".part" }
    static func paper(_ id:String) -> URL { Transfers.folder.appending(path:Transfers.safe(id) + ".map") }

    init?(_ map:Map) {
        place = Transfers.folder.appending(path:Self.name(map.id))
        paper = Self.paper(map.id)
        id = map.id; total = map.total
        self.map = map
        // The list of pieces means nothing without the file they are in
        if !map.have.isEmpty && !FileManager.default.fileExists(atPath:place.path) { self.map.have = [] }
        file = open(place.path,O_RDWR | O_CREAT,0o600)
        guard file >= 0 else { return nil }
        guard ftruncate(file,total) == 0 else { Darwin.close(file); return nil }
        save()
    }
    static func kept(_ id:String) -> PartFile? {
        (try? Data(contentsOf:paper(id))).flatMap { try? JSONDecoder().decode(Map.self,from:$0) }.flatMap(PartFile.init)
    }
    deinit { Darwin.close(file) }

    private func locked<T>(_ run:() -> T) -> T { news.lock(); defer { news.unlock() }; return run() }
    func save() {
        let now = locked { saved = Date(); return map }
        if let data = try? JSONEncoder().encode(now) { try? data.write(to:paper,options:[.atomic,.completeFileProtectionUntilFirstUserAuthentication]) }
    }

    // MARK: What is here
    var got:Int64 { locked { map.have.reduce(0) { $0 + $1.to - $1.from } } }
    var complete:Bool { locked { map.have == [Span(from:0,to:total)] } }
    var spans:[Span] { locked { map.have } }
    var ending:String { map.ending }
    /// The end of the unbroken stretch that holds this byte, or the byte itself when it isn't here
    func end(from at:Int64) -> Int64 { locked { stretch(at) } }
    private func stretch(_ at:Int64) -> Int64 { map.have.first { $0.from <= at && at < $0.to }?.to ?? at }
    /// The first stretch still missing at or after a byte, then from the start
    func gap(from at:Int64) -> Span? {
        locked {
            func next(_ at:Int64) -> Span? {
                let from = stretch(at)
                return from < total ? Span(from:from,to:map.have.first { $0.from > from }?.from ?? total) : nil
            }
            return next(at) ?? next(0)
        }
    }
    /// What is missing, in pieces of at most this size. The first and the last come first: a file's index is in one of them.
    func missing(_ step:Int64) -> [Span] {
        var out = [Span](), at:Int64 = 0
        for one in spans + [Span(from:total,to:total)] {
            while at < one.from { let to = min(one.from,at+step); out.append(Span(from:at,to:to)); at = to }
            at = one.to
        }
        if out.count > 2, let last = out.last, last.to == total { out.removeLast(); out.insert(last,at:1) }
        return out
    }
    private func add(_ from:Int64,_ to:Int64) {
        var new = Span(from:from,to:to), out = [Span]()
        for one in map.have {
            if one.to < new.from || one.from > new.to { out.append(one) } else { new = Span(from:min(one.from,new.from),to:max(one.to,new.to)) }
        }
        map.have = (out + [new]).sorted { $0.from < $1.from }
    }

    // MARK: Filling it
    /// False when there is no room
    func write(_ data:Data,at start:Int64) -> Bool {
        let fine = data.withUnsafeBytes { all in
            var done = 0
            while done < all.count {
                let n = pwrite(file,all.baseAddress! + done,all.count-done,start+Int64(done))
                if n <= 0 { return false }
                done += n
            }
            return true
        }
        guard fine else { return false }
        let due = locked {
            add(start,start+Int64(data.count))
            news.broadcast()
            return Date().timeIntervalSince(saved) > 2
        }
        if due { save() }
        return true
    }
    /// Takes over a piece the system downloaded into a file of its own
    func write(_ piece:URL,at start:Int64) -> Bool {
        guard let from = try? FileHandle(forReadingFrom:piece) else { return false }
        defer { try? from.close(); save() }
        var at = start
        while let data = try? from.read(upToCount:4_000_000), !data.isEmpty {
            guard write(data,at:at) else { return false }
            at += Int64(data.count)
        }
        return at > start
    }

    // MARK: Where it comes from
    func request() -> URLRequest {
        let now = locked { map }
        var request = URLRequest(url:now.direct ?? now.link)
        request.allowsCellularAccess = !now.wifiOnly
        if let agent = now.agent { request.setValue(agent,forHTTPHeaderField:"User-Agent") }
        return request
    }
    /// The short-lived address stopped working. True when the add-on's own link is still to be tried.
    func fallBack() -> Bool { locked { defer { map.direct = nil }; return map.direct != nil } }
    /// The same file from a fresh link
    func renew(_ link:URL,_ agent:String?) { locked { map.link = link; map.direct = nil; map.agent = agent; broken = false }; save() }

    // MARK: Reading while it fills
    func asking(_ call:(@Sendable (Int64) -> Void)?) { locked { asks = call; broken = false } }
    func fail() { locked { broken = true; news.broadcast() } }
    var failed:Bool { locked { broken } }
    /// Bytes read, waiting for them when they aren't here yet. Zero at the end, below zero when they will not come.
    func read(_ to:UnsafeMutableRawPointer,_ most:Int,at:Int64,stop:() -> Bool) -> Int {
        guard at < total else { return 0 }
        news.lock()
        var end = stretch(at)
        while end <= at {
            if broken || stop() { news.unlock(); return -1 }
            let call = asks
            news.unlock()
            call?(at)
            news.lock()
            end = stretch(at)
            if end <= at { news.wait(until:Date().addingTimeInterval(0.5)); end = stretch(at) }
        }
        news.unlock()
        return pread(file,to,min(most,Int(end-at)),at)
    }
    func wake() { locked { news.broadcast() } }

    /// Bytes a second over the last few seconds, once there is enough to tell
    var speed:Double? {
        locked {
            guard let first = marks.first, let last = marks.last, last.0.timeIntervalSince(first.0) > 1.5 else { return nil }
            return Double(last.1-first.1)/max(last.0.timeIntervalSince(first.0),Date().timeIntervalSince(first.0)-1)
        }
    }
    func mark(_ bytes:Int64) {
        locked {
            let now = Date()
            if let last = marks.last, now.timeIntervalSince(last.0) < 0.25 { marks[marks.count-1].1 += bytes; return }
            marks.append((now,(marks.last?.1 ?? 0) + bytes))
            marks.removeAll { now.timeIntervalSince($0.0) > 8 }
        }
    }
}

/// One place in a part file. Blocks until the bytes are here, so never on the screen thread.
final class PartReader:@unchecked Sendable {
    private let part:PartFile
    private var at:Int64 = 0
    private let lock = NSLock()
    private var over = false
    private let ended:() -> Bool
    init(_ part:PartFile,ended:@escaping () -> Bool = { false }) { self.part = part; self.ended = ended }
    var total:Int64 { part.total }
    func read(_ to:UnsafeMutableRawPointer,_ most:Int) -> Int {
        let n = part.read(to,most,at:at) { self.lock.withLock { self.over } || self.ended() }
        if n > 0 { at += Int64(n) }
        return n
    }
    func seek(_ to:Int64) -> Int64 {
        guard to >= 0, to <= part.total else { return -1 }
        at = to
        return to
    }
    func stop() { lock.withLock { over = true }; part.wake() }

    /// Teaches libmpv to open part://name
    static func teach(_ mpv:OpaquePointer) {
        mpv_stream_cb_add_ro(mpv,"part",nil) { _,address,info in
            guard let address, let info, let part = Transfers.shared.part(named:String(String(cString:address).dropFirst("part://".count))) else { return Int32(MPV_ERROR_LOADING_FAILED.rawValue) }
            info.pointee.cookie = Unmanaged.passRetained(PartReader(part)).toOpaque()
            info.pointee.read_fn = { me,to,most in
                guard let me, let to else { return -1 }
                return Int64(Unmanaged<PartReader>.fromOpaque(me).takeUnretainedValue().read(UnsafeMutableRawPointer(to),Int(min(most,1 << 24))))
            }
            info.pointee.seek_fn = { me,to in
                let at = Unmanaged<PartReader>.fromOpaque(me!).takeUnretainedValue().seek(to)
                return at < 0 ? Int64(MPV_ERROR_GENERIC.rawValue) : at
            }
            info.pointee.size_fn = { me in Unmanaged<PartReader>.fromOpaque(me!).takeUnretainedValue().total }
            info.pointee.cancel_fn = { me in Unmanaged<PartReader>.fromOpaque(me!).takeUnretainedValue().stop() }
            info.pointee.close_fn = { me in Unmanaged<PartReader>.fromOpaque(me!).release() }
            return 0
        }
    }
}

/// While a film is watched, its download runs here instead: from the spot being played onward, then whatever was skipped.
final class Pump:NSObject,URLSessionDataDelegate,@unchecked Sendable {
    private let part:PartFile
    private let moved:@Sendable () -> Void
    private let done:@Sendable (String?) -> Void
    private let queue = OperationQueue()
    private var session:URLSession!
    // All below is only touched on the queue
    private var task:URLSessionDataTask?
    private var at:Int64 = 0
    private var upTo:Int64 = 0
    private var tries = 0
    private var over = false

    /// `moved` after every piece, `done` once: nil when the file is whole, else what went wrong
    init(_ part:PartFile,moved:@escaping @Sendable () -> Void,done:@escaping @Sendable (String?) -> Void) {
        self.part = part; self.moved = moved; self.done = done
        super.init()
        queue.maxConcurrentOperationCount = 1
        queue.qualityOfService = .userInitiated
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 20
        c.urlCache = nil
        session = URLSession(configuration:c,delegate:self,delegateQueue:queue)
        part.asking { [weak self] at in self?.want(at) }
        queue.addOperation { self.go(from:0) }
    }
    private func want(_ byte:Int64) {
        queue.addOperation {
            // Already on the way there, or already here
            guard !self.over, self.part.end(from:byte) == byte, !(self.task != nil && self.at <= byte && byte-self.at < 2_000_000) else { return }
            // Between two tries: the next one starts there
            if self.task == nil && self.tries > 0 { self.at = byte; return }
            self.go(from:byte)
        }
    }
    func stop() {
        part.asking(nil)
        queue.addOperation { self.over = true; self.task = nil; self.session.invalidateAndCancel(); self.part.save() }
    }
    private func go(from byte:Int64) {
        guard !over else { return }
        task?.cancel()
        task = nil
        guard let gap = part.gap(from:byte) else { finish(nil); return }
        at = gap.from; upTo = gap.to
        var request = part.request()
        request.setValue("bytes=\(gap.from)-\(gap.to-1)",forHTTPHeaderField:"Range")
        let next = session.dataTask(with:request)
        task = next
        next.resume()
    }
    private func finish(_ why:String?) {
        guard !over else { return }
        over = true
        part.save()
        if why != nil { part.fail() }
        session.finishTasksAndInvalidate()
        done(why)
    }
    func urlSession(_ s:URLSession,dataTask one:URLSessionDataTask,didReceive response:URLResponse,completionHandler go:@escaping (URLSession.ResponseDisposition) -> Void) {
        guard one === task else { go(.cancel); return }
        if let http = response as? HTTPURLResponse, http.statusCode == 206, Transfers.range(http).map({ $0.from == at && $0.total == part.total }) == true { go(.allow); return }
        go(.cancel)
        task = nil
        if part.fallBack() { self.go(from:at); return }
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        if (code == 429 || code >= 500) && tries < 5 { again() } else { finish(code == 206 || code == 200 ? "The source changed this file" : "The source refused it (HTTP \(code))") }
    }
    func urlSession(_ s:URLSession,dataTask one:URLSessionDataTask,didReceive data:Data) {
        guard one === task else { return }
        guard part.write(data,at:at) else { task = nil; one.cancel(); finish("There was no room to save it"); return }
        at += Int64(data.count)
        tries = 0
        part.mark(Int64(data.count))
        moved()
    }
    func urlSession(_ s:URLSession,task one:URLSessionTask,didCompleteWithError error:Error?) {
        guard one === task else { return }
        task = nil
        if error == nil && at >= upTo { go(from:at) } else { again() }
    }
    /// The connection dropped: once more from the same byte, a little later each time
    private func again() {
        tries += 1
        let pause = min(8,pow(2,Double(tries-1)))
        DispatchQueue.global().asyncAfter(deadline:.now()+pause) { [weak self] in
            self?.queue.addOperation { if let self, self.task == nil { self.go(from:self.at) } }
        }
    }
}
