// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import zlib

enum LiveError:String,LocalizedError {
    case address = "Enter an HTTP or HTTPS address without embedded login details."
    case hls = "This is a single HLS stream. Add it as a direct channel instead."
    case empty = "No playable HTTP or HTTPS channels found. Check the M3U address."
    case size = "The guide or playlist exceeds the import limit."
    case response = "The server did not return a complete file."
    case guide = "Could not read the XMLTV guide."
    case storage = "Could not save Live TV on this device."
    var errorDescription:String? { rawValue }
}

struct TVChannel:Codable,Identifiable {
    var id = UUID()
    let name:String
    let url:URL
    let group:String
    var tvgID = ""
    var tvgName = ""
    /// The list's own tag (x-same-channel) for rows that are one channel under several ids or groups
    var sameChannel:String?
    var logo:URL?
    var favorite = false
    var manualIndex:Int?
}

/// One channel, however many times a list carries it, with each address as a source, best picture first. The TV's
/// rule: one group's copies with the same tvg-id (else the same name) are one channel. Rows the list tags as the same
/// channel are one too, whatever their group. Copies marked [DOWN] are left out.
struct LiveChannel:Identifiable {
    struct Copy { let channel:TVChannel; let lines:Int }
    let id:UUID
    let name:String
    let group:String
    /// Every group that lists the channel, the first one first
    private(set) var groups:[String]
    var copies:[Copy]
    var favorite:Bool { copies.contains { $0.channel.favorite } }
    var manualIndex:Int? { copies[0].channel.manualIndex }
    var logo:URL? { copies.lazy.compactMap { $0.channel.logo }.first }
    init(_ channel:TVChannel,name:String,lines:Int = 0) {
        id = channel.id
        self.name = name
        group = channel.group
        groups = [channel.group]
        copies = [Copy(channel:channel,lines:lines)]
    }

    private static let size = try! NSRegularExpression(pattern:#"\[(\d{3,4})p\]"#)
    static func name(_ title:String) -> String {
        let clean = title.replacingOccurrences(of:#"\[[^\]]*\]"#,with:"",options:.regularExpression).trimmingCharacters(in:.whitespaces)
        return clean.isEmpty ? title : clean
    }
    static func lines(_ title:String) -> Int {
        let ns = title as NSString
        guard let found = size.firstMatch(in:title,range:NSRange(location:0,length:ns.length)) else { return 0 }
        return Int(ns.substring(with:found.range(at:1))) ?? 0
    }
    static func merge(_ channels:[TVChannel]) -> [LiveChannel] {
        var out = [LiveChannel](), at = [String:Int]()
        for c in channels where !c.name.contains("[DOWN]") {
            let name = name(c.name)
            let key = c.sameChannel.map { "same|" + $0 } ?? c.group + "|" + (c.tvgID.isEmpty ? name.lowercased() : c.tvgID)
            guard let i = at[key] else {
                at[key] = out.count
                out.append(LiveChannel(c,name:name,lines:lines(c.name)))
                continue
            }
            if !out[i].groups.contains(c.group) { out[i].groups.append(c.group) }
            let copy = Copy(channel:c,lines:lines(c.name))
            // After every copy at least as sharp, so equals keep the list's order
            let spot = out[i].copies.firstIndex { $0.lines < copy.lines } ?? out[i].copies.endIndex
            out[i].copies.insert(copy,at:spot)
        }
        return out
    }
}

struct TVShow:Codable {
    let title:String
    let start:Date
    let end:Date
}

struct TVFeed:Codable,Identifiable {
    var id = UUID()
    var name:String
    var url:URL
    var guide:URL?
    var channels = [TVChannel]()
    var shows = [String:[TVShow]]()
    var refreshed:Date?
    var guideWarning = false
    var skipped = 0
}

enum M3U {
    static func address(_ raw:String,base:URL? = nil) -> URL? {
        let text = raw.trimmingCharacters(in:.whitespacesAndNewlines)
        guard !text.isEmpty, text.utf8.count <= 8192, !text.contains("|"),
              !text.unicodeScalars.contains(where:CharacterSet.controlCharacters.contains),
              let url = URL(string:text,relativeTo:base)?.absoluteURL,
              ["https","http"].contains(url.scheme?.lowercased() ?? ""),
              url.host?.isEmpty == false, url.user == nil, url.password == nil else { return nil }
        return url
    }
    static func label(_ text:String) -> String {
        let clean = text.trimmingCharacters(in:.whitespacesAndNewlines)
        guard clean.range(of:#"(?i)://|bearer\s|(?:token|key|password|signature|auth)\s*="#,options:.regularExpression) == nil else { return "" }
        return String(clean.prefix(256))
    }
    private static let attr = try! NSRegularExpression(pattern:#"(?i)(?:^|\s)(tvg-id|tvg-name|tvg-logo|group-title|x-same-channel)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s]+))"#)
    private static func info(_ line:String) -> [String:String] {
        var quoted = false
        var fields = [String:String]()
        var head = line
        for i in line.indices {
            if line[i] == "\"" { quoted.toggle() }
            if !quoted && line[i] == "," {
                head = String(line[..<i])
                fields["title"] = label(String(line[line.index(after:i)...]))
                break
            }
        }
        let ns = head as NSString
        for m in attr.matches(in:head,range:NSRange(location:0,length:ns.length)) {
            for i in 2...4 where m.range(at:i).location != NSNotFound {
                fields[ns.substring(with:m.range(at:1)).lowercased()] = ns.substring(with:m.range(at:i))
            }
        }
        return fields
    }
    static func parse(_ data:Data,base:URL,previous:[TVChannel]) throws -> ([TVChannel],Int) {
        guard data.count <= 16*1024*1024 else { throw LiveError.size }
        guard let text = String(data:data,encoding:.utf8) else { throw LiveError.empty }
        var rows = [TVChannel](), fields = [String:String](), skipped = 0
        var seen = Set<URL>()
        let old = Dictionary(grouping:previous,by:\.url)
        let ids = Dictionary(grouping:previous,by:\.tvgID)
        var assigned = Set<UUID>()
        for raw in text.drop(while:{$0 == "\u{feff}"}).split(whereSeparator:\.isNewline) {
            if raw.utf8.count > 16384 { fields = [:]; skipped += 1; continue }
            let line = raw.trimmingCharacters(in:.whitespaces)
            if line.isEmpty { continue }
            if line.hasPrefix("#") {
                let tag = line.prefix(16).uppercased()
                if tag.hasPrefix("#EXT-X-") { throw LiveError.hls }
                if tag.hasPrefix("#EXTINF:") { fields = info(line) }
                if tag.hasPrefix("#EXTGRP:") { fields["group-title"] = String(line.dropFirst(8)) }
                continue
            }
            defer { fields = [:] }
            guard let url = address(line,base:fields.isEmpty ? nil : base), seen.insert(url).inserted else { skipped += 1; continue }
            let tvg = fields["tvg-id"] ?? ""
            let alternate = label(fields["tvg-name"] ?? "")
            let title = [fields["title"] ?? "",alternate].first { !$0.isEmpty } ?? "Channel \(rows.count+1)"
            let group = label(fields["group-title"] ?? "")
            var row = TVChannel(name:title,url:url,group:group.isEmpty ? "Other" : group,tvgID:tvg,tvgName:alternate,
                                sameChannel:fields["x-same-channel"].flatMap { $0.isEmpty ? nil : $0 },
                                logo:fields["tvg-logo"].flatMap { address($0,base:base) })
            let match = old[url]?.first ?? (!tvg.isEmpty && ids[tvg]?.count == 1 ? ids[tvg]?.first : nil)
            if let match, assigned.insert(match.id).inserted { row.id = match.id; row.favorite = match.favorite }
            rows.append(row)
            if rows.count > 30000 { throw LiveError.size }
        }
        guard !rows.isEmpty else { throw LiveError.empty }
        return (rows,skipped)
    }
}

final class XMLGuide:NSObject,XMLParserDelegate {
    private let ids:Set<String>
    private let now:Date
    private var schedule = [String:[TVShow]]()
    private var channel = "", title = ""
    private var reading = false, root = false
    private var times:(Date,Date)?
    private var count = 0
    private let clock = DateFormatter()
    init(ids:Set<String>,now:Date) {
        self.ids = ids
        self.now = now
        super.init()
        clock.locale = Locale(identifier:"en_US_POSIX")
        clock.calendar = Calendar(identifier:.gregorian)
        clock.timeZone = TimeZone(secondsFromGMT:0)
        clock.dateFormat = "yyyyMMddHHmmss Z"
    }
    private func time(_ raw:String?) -> Date? {
        guard let raw else { return nil }
        return clock.date(from:raw.count == 14 ? raw + " +0000" : raw)
    }
    func parser(_ parser:XMLParser,didStartElement elementName:String,namespaceURI:String?,qualifiedName:String?,attributes a:[String:String]) {
        if elementName == "tv" { root = true }
        if elementName == "programme" {
            times = nil; title = ""; reading = false
            guard let id = a["channel"], ids.contains(id), let stop = time(a["stop"]), stop > now,
                  let start = time(a["start"]), start < stop, start < now.addingTimeInterval(86400) else { return }
            channel = id
            times = (start,stop)
        }
        if elementName == "title" && times != nil && title.isEmpty { reading = true }
    }
    func parser(_ parser:XMLParser,foundCharacters string:String) {
        if reading && title.count < 256 { title += string.prefix(256) }
    }
    func parser(_ parser:XMLParser,foundCDATA data:Data) {
        if reading { self.parser(parser,foundCharacters:String(decoding:data.prefix(1024),as:UTF8.self)) }
    }
    func parser(_ parser:XMLParser,didEndElement elementName:String,namespaceURI:String?,qualifiedName:String?) {
        if elementName == "title" { reading = false }
        if elementName == "programme", let (start,stop) = times {
            times = nil
            let text = M3U.label(title)
            guard !text.isEmpty else { return }
            count += 1
            guard count <= 100000 else { parser.abortParsing(); return }
            schedule[channel,default:[]].append(TVShow(title:text,start:start,end:stop))
        }
    }
    static func unpack(_ input:Data) throws -> Data {
        let limit = 96*1024*1024
        guard input.count <= limit else { throw LiveError.size }
        guard input.starts(with:[0x1f,0x8b]) else { return input }
        var stream = z_stream()
        guard inflateInit2_(&stream,31,ZLIB_VERSION,Int32(MemoryLayout<z_stream>.size)) == Z_OK else { throw LiveError.guide }
        defer { inflateEnd(&stream) }
        return try input.withUnsafeBytes { bytes in
            stream.next_in = UnsafeMutablePointer(mutating:bytes.bindMemory(to:UInt8.self).baseAddress)
            stream.avail_in = uInt(bytes.count)
            var output = Data(), buffer = [UInt8](repeating:0,count:65536)
            while true {
                let status = buffer.withUnsafeMutableBytes { block -> Int32 in
                    stream.next_out = block.bindMemory(to:UInt8.self).baseAddress
                    stream.avail_out = uInt(block.count)
                    return inflate(&stream,Z_NO_FLUSH)
                }
                guard status == Z_OK || status == Z_STREAM_END else { throw LiveError.guide }
                output.append(contentsOf:buffer.prefix(buffer.count-Int(stream.avail_out)))
                guard output.count <= limit else { throw LiveError.size }
                if status == Z_STREAM_END { return output }
            }
        }
    }
    func parse(_ data:Data) throws -> [String:[TVShow]] {
        let xml = try Self.unpack(data)
        guard xml.range(of:Data("<!ENTITY".utf8)) == nil, !xml.contains(0) else { throw LiveError.guide }
        let parser = XMLParser(data:xml)
        parser.delegate = self
        parser.shouldResolveExternalEntities = false
        guard parser.parse(), parser.parserError == nil, root, count <= 100000 else { throw LiveError.guide }
        return schedule.mapValues { $0.sorted { $0.start < $1.start } }
    }
}

// Delegate callbacks are serialized by this one-request session. Bound the
// decompressed bytes even when a server omits Content-Length.
private final class LiveTransfer:NSObject,URLSessionDataDelegate,@unchecked Sendable {
    private let limit:Int
    private var data = Data()
    private var failure:LiveError?
    private var completion:CheckedContinuation<(Data,URL),Error>?
    init(_ limit:Int) { self.limit = limit }

    func run(_ url:URL) async throws -> (Data,URL) {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.timeoutIntervalForResource = 90
        let session = URLSession(configuration:config,delegate:self,delegateQueue:nil)
        defer { session.invalidateAndCancel() }
        return try await withTaskCancellationHandler(operation:{
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { reply in
                completion = reply
                let job = session.dataTask(with:url)
                job.resume()
                if Task.isCancelled { job.cancel() }
            }
        },onCancel:{ session.getAllTasks { jobs in jobs.forEach { $0.cancel() } } })
    }
    func urlSession(_ session:URLSession,dataTask:URLSessionDataTask,didReceive response:URLResponse,
                    completionHandler:@escaping (URLSession.ResponseDisposition)->Void) {
        if (response as? HTTPURLResponse)?.statusCode != 200 { failure = .response }
        else if response.expectedContentLength > limit { failure = .size }
        completionHandler(failure == nil ? .allow : .cancel)
    }
    func urlSession(_ session:URLSession,dataTask:URLSessionDataTask,didReceive chunk:Data) {
        guard chunk.count <= limit-data.count else { failure = .size; dataTask.cancel(); return }
        data.append(chunk)
    }
    func urlSession(_ session:URLSession,task:URLSessionTask,didCompleteWithError error:Error?) {
        defer { completion = nil }
        if let failure { completion?.resume(throwing:failure) }
        else if let error { completion?.resume(throwing:error) }
        else if let final = task.response?.url { completion?.resume(returning:(data,final)) }
        else { completion?.resume(throwing:LiveError.response) }
    }
    func urlSession(_ session:URLSession,task:URLSessionTask,willPerformHTTPRedirection response:HTTPURLResponse,
                    newRequest request:URLRequest,completionHandler:@escaping (URLRequest?)->Void) {
        guard let target = request.url, M3U.address(target.absoluteString) != nil,
              target.scheme?.lowercased() == "https" || response.url?.scheme?.lowercased() == "http" else {
            completionHandler(nil); return
        }
        completionHandler(request)
    }
}

enum LiveTransport {
    static func get(_ url:URL,_ guide:Bool) async throws -> (Data,URL) {
        guard M3U.address(url.absoluteString) != nil else { throw LiveError.address }
        return try await LiveTransfer((guide ? 96 : 16)*1024*1024).run(url)
    }
}

struct LiveQuery:Equatable {
    var search = ""
    var group = ""
    var favorites = false
}
struct LiveRow:Identifiable {
    let channel:LiveChannel
    let feed:String
    let current:TVShow?
    let next:TVShow?
    var id:UUID { channel.id }
}
struct LivePage {
    var groups = [String]()
    var rows = [LiveRow]()
    static func make(_ feeds:[TVFeed],manual:[TVChannel],query:LiveQuery,now:Date) async -> Self {
        var result = LivePage()
        var groups = Set<String>()
        let text = query.search.trimmingCharacters(in:.whitespacesAndNewlines)
        func append(_ c:LiveChannel,_ name:String,_ shows:[TVShow]) {
            groups.formUnion(c.groups)
            guard (query.group.isEmpty || c.groups.contains(query.group)), !query.favorites || c.favorite else { return }
            let current = shows.first { $0.start <= now && now < $0.end }
            let next = shows.first { $0.start > now }
            let words = c.copies.flatMap { [$0.channel.name,$0.channel.tvgName] }
            guard text.isEmpty || (words + c.groups + [name,current?.title ?? "",next?.title ?? ""]).contains(where:{ $0.localizedCaseInsensitiveContains(text) }) else { return }
            result.rows.append(LiveRow(channel:c,feed:name,current:current,next:next))
        }
        for c in manual { append(LiveChannel(c,name:c.name),"Direct",[]) }
        for feed in feeds {
            for c in LiveChannel.merge(feed.channels) {
                if Task.isCancelled { return LivePage() }
                append(c,feed.name,c.copies.lazy.compactMap { feed.shows[$0.channel.tvgID] }.first ?? [])
            }
        }
        result.groups = groups.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
        return result
    }
}

actor LiveFiles {
    static let shared = LiveFiles()
    private var retired = Set<UUID>()
    private let directory:URL
    init(directory:URL = FileManager.default.urls(for:.applicationSupportDirectory,in:.userDomainMask)[0].appendingPathComponent("LiveTV",isDirectory:true)) {
        self.directory = directory
    }
    private func file(_ id:UUID) -> URL { directory.appendingPathComponent(id.uuidString+".json") }
    func removeProfile(_ id:UUID) throws {
        retired.insert(id)
        if FileManager.default.fileExists(atPath:file(id).path) { try FileManager.default.removeItem(at:file(id)) }
    }
    func read(_ id:UUID) throws -> [TVFeed] {
        guard !retired.contains(id) else { throw LiveError.storage }
        guard FileManager.default.fileExists(atPath:file(id).path) else { return [] }
        return try JSONDecoder().decode([TVFeed].self,from:Data(contentsOf:file(id)))
    }
    func write(_ feeds:[TVFeed],_ id:UUID) throws {
        try Task.checkCancellation()
        guard !retired.contains(id) else { throw LiveError.storage }
        try FileManager.default.createDirectory(at:directory,withIntermediateDirectories:true)
        #if os(iOS)
        var folder = directory
        var settings = URLResourceValues()
        settings.isExcludedFromBackup = true
        try folder.setResourceValues(settings)
        let options:Data.WritingOptions = [.atomic,.completeFileProtection]
        #else
        // Standalone host checks use a disposable directory without iOS data protection.
        let options:Data.WritingOptions = [.atomic]
        #endif
        try JSONEncoder().encode(feeds).write(to:file(id),options:options)
    }
    enum Change {
        case save(TVFeed), delete(UUID), favorite(Set<UUID>,Bool)
    }
    func apply(_ change:Change,to existing:[TVFeed],profile:UUID,
               get:(URL,Bool) async throws -> (Data,URL) = LiveTransport.get) async throws -> [TVFeed] {
        var feeds = existing
        switch change {
        case .save(var feed):
            let prior = feeds.first { $0.id == feed.id }
            let (data,base) = try await get(feed.url,false)
            try Task.checkCancellation()
            (feed.channels,feed.skipped) = try M3U.parse(data,base:base,previous:prior?.channels ?? [])
            feed.refreshed = Date()
            feed.shows = [:]
            feed.guideWarning = false
            if let guide = feed.guide {
                do {
                    let (xml,_) = try await get(guide,true)
                    let ids = Set(feed.channels.map(\.tvgID).filter { !$0.isEmpty })
                    feed.shows = try XMLGuide(ids:ids,now:Date()).parse(xml)
                    if feed.shows.isEmpty { throw LiveError.guide }
                } catch {
                    feed.guideWarning = true
                    if prior?.guide == guide && prior?.url == feed.url { feed.shows = prior?.shows ?? [:] }
                }
            }
            if let i = feeds.firstIndex(where:{ $0.id == feed.id }) { feeds[i] = feed }
            else { feeds.append(feed) }
        case .delete(let id): feeds.removeAll { $0.id == id }
        case .favorite(let ids,let on):
            for i in feeds.indices {
                for j in feeds[i].channels.indices where ids.contains(feeds[i].channels[j].id) { feeds[i].channels[j].favorite = on }
            }
        }
        try write(feeds,profile)
        return feeds
    }
}
