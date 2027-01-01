// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import zlib

/// One thing the person did, on its way to one service
struct Change:Codable,Sendable,Identifiable {
    enum Target:String,Codable { case account, trakt }
    enum What:String,Codable { case seen, unseen, finished, listed, unlisted, started, spot, dropped }
    var id = UUID()
    let to:Target
    let provider:Provider
    let profile:Int
    let what:What
    let movie:Movie
    let video:String
    var season,number:Int?
    /// Milliseconds: the place, the length and when it happened
    var time = 0.0, length = 0.0
    var at = Date().timeIntervalSince1970*1000
    var seat:Seat { Seat(provider:provider,profile:profile) }
    var place:Bool { what == .started || what == .spot || what == .finished }
}

/// Changes wait here, on disk, until their service takes them or refuses them for good. No service waits for another.
actor Outbox {
    static let shared = Outbox()
    private let file = URL.applicationSupportDirectory.appending(path:"outbox.json")
    private lazy var waiting:[Change] = (try? Data(contentsOf:file)).flatMap { try? JSONDecoder().decode([Change].self,from:$0) } ?? []
    private var running:Task<Void,Never>?

    private static func slot(_ one:Change) -> String { one.to == .trakt ? Trakt.slot(one.seat) : one.provider.pass }
    func add(_ some:[Change]) async {
        for one in some {
            // Trakt is optional. The account's own changes wait for a new sign-in
            if one.to == .trakt { do { guard try await Vault.shared.pass(Self.slot(one)) != nil else { continue } } catch {} }
            // Only the newest place in a title matters
            if one.place { waiting.removeAll { $0.to == one.to && $0.seat == one.seat && $0.movie.id == one.movie.id && ($0.what == .spot || $0.what == .started) } }
            waiting.append(one)
        }
        store()
    }
    private func store() {
        try? FileManager.default.createDirectory(at:file.deletingLastPathComponent(),withIntermediateDirectories:true)
        try? JSONEncoder().encode(waiting).write(to:file,options:.atomic)
    }
    func forget(_ one:Provider) { waiting.removeAll { $0.provider == one }; store() }
    func forget(_ one:Seat,_ to:Change.Target) { waiting.removeAll { $0.seat == one && $0.to == to }; store() }
    func holds(_ one:Seat,_ to:Change.Target) -> Bool { waiting.contains { $0.seat == one && $0.to == to } }
    /// Sends what waits, oldest first. A service that fails for now keeps the rest of its changes
    func flush(_ sources:[Provider:[Source]]) async {
        let before = running
        let work = Task { await before?.value; await drain(sources) }
        running = work
        await work.value
    }
    private func drain(_ sources:[Provider:[Source]]) async {
        var stuck = Set<String>()
        while let one = waiting.first(where:{ !stuck.contains(Self.slot($0)) }) {
            do {
                switch (one.to,one.provider) {
                case (.trakt,_): try await Trakt.shared.send(one)
                case (_,.nuvio): try await Nuvio.shared.send(one)
                case (_,.stremio): try await Stremio.shared.send(one,sources[.stremio] ?? [])
                }
            } catch {
                if (error as? Refused)?.passing != false { stuck.insert(Self.slot(one)); continue }
            }
            waiting.removeAll { $0.id == one.id }
            store()
        }
    }
}

/// A show's watched episodes as Stremio keeps them: "<last watched video>:<its place + 1>:<base64 of the packed bits>",
/// one bit per episode in season, episode, release order, lowest bit first.
enum Marks {
    static func order(_ videos:[Episode]) -> [String] {
        videos.sorted { ($0.season ?? .min,$0.number ?? .min,$0.released ?? "") < ($1.season ?? .min,$1.number ?? .min,$1.released ?? "") }.map(\.id)
    }
    /// nil when the field can't be read against these episodes
    private static func bits(_ field:String,_ ids:[String]) -> [Bool]? {
        guard !ids.isEmpty else { return nil }
        var out = [Bool](repeating:false,count:ids.count)
        if field.isEmpty { return out }
        let parts = field.split(separator:":",omittingEmptySubsequences:false)
        guard parts.count >= 3, let length = Int(parts[parts.count-2]), let packed = Data(base64Encoded:String(parts.last!),options:.ignoreUnknownCharacters),
              let old = unpack(packed) else { return nil }
        guard let anchor = ids.firstIndex(of:parts.dropLast(2).joined(separator:":")) else { return old.allSatisfy { $0 == 0 } ? out : nil }
        // The last watched episode ties the bits to the list, so they hold when episodes are added in front
        for i in ids.indices {
            let bit = i+length-anchor-1
            if bit >= 0, bit/8 < old.count { out[i] = old[bit/8] >> UInt8(bit%8) & 1 == 1 }
        }
        return out
    }
    static func watched(_ field:String,_ ids:[String]) -> [String]? { bits(field,ids).map { all in ids.indices.filter { all[$0] }.map { ids[$0] } } }
    static func set(_ field:String,_ ids:[String],_ video:String,_ on:Bool) -> String? {
        guard var all = bits(field,ids), let i = ids.firstIndex(of:video) else { return nil }
        all[i] = on
        var bytes = [UInt8](repeating:0,count:(ids.count+7)/8)
        for (n,bit) in all.enumerated() where bit { bytes[n/8] |= 1 << UInt8(n%8) }
        var size = compressBound(uLong(bytes.count)), packed = [UInt8](repeating:0,count:Int(size))
        guard compress(&packed,&size,bytes,uLong(bytes.count)) == Z_OK else { return nil }
        let last = all.lastIndex(of:true) ?? 0
        return "\(ids[last]):\(last+1):\(Data(packed.prefix(Int(size))).base64EncodedString())"
    }
    private static func unpack(_ data:Data) -> [UInt8]? {
        // Room for 512,000 episodes
        var size = uLong(64_000), out = [UInt8](repeating:0,count:Int(size))
        guard uncompress(&out,&size,[UInt8](data),uLong(data.count)) == Z_OK else { return nil }
        return Array(out.prefix(Int(size)))
    }
}

extension Provider {
    var pass:String { self == .nuvio ? "nuvio" : "stremio" }
    /// Every place a sign-in to this service can be kept
    var slots:[String] { self == .nuvio ? ["nuvio","nuvio-new"] : ["stremio"] }
    /// Counts as signed in when the keychain can't be read right now
    func hasPass() async -> Bool { do { return try await Vault.shared.pass(pass) != nil } catch { return true } }
}
extension Account {
    mutating func unlist(_ id:String) { saved.removeAll { $0.id == id }; traktList?.removeAll { $0.id == id } }
    /// This account with its service's list, places and marks as they are now
    func taking(_ now:Reading?,_ trakt:Trakt.Held?) -> Account {
        var out = self
        // Titles only Trakt listed go when it drops them
        let lent = Set((traktList ?? []).map(\.id))
        if let trakt {
            out.traktSeen = trakt.whole ? trakt.seen : (traktSeen ?? []).union(trakt.seen)
            out.traktList = trakt.list
            out.traktStamp = trakt.stamp
        }
        let own = now?.saved ?? saved.filter { !lent.contains($0.id) }
        let held = Set(own.map(\.id))
        out.saved = own + (out.traktList ?? []).filter { !held.contains($0.id) }
        guard let now else { return out }
        // Marks the service can't hold stay. A show's stay until its packed field is read again
        out.watched = now.watched.union((watched ?? []).filter { mark in !mark.hasPrefix("tt") || now.fields[String(mark.prefix { $0 != ":" })] != nil })
        out.fields = now.fields
        out.unpacked = unpacked?.filter { now.fields[$0.key] != nil }
        out.progress = now.progress
        // "Up next" and places the service can't hold are known only here
        for (id,entry) in progress where !id.hasPrefix("tt") || entry.position == 0 && (now.progress[id]?.last_watched ?? 0) <= (entry.last_watched ?? 0) { out.progress[id] = entry }
        let known = Set(now.recent.map(\.id))
        out.recent = Array((now.recent + recent.filter { !known.contains($0.id) }).prefix(40))
        return out
    }
}
