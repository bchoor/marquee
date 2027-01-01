// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Observation

/// A quiet check of a live source, as on the TV: its playlist (picture size, sound language), then the newest
/// segment, timed. Speed is seconds of video for each second of download.
enum LiveProbe {
    struct Result:Equatable,Sendable { var lines = 0; var language:String?; var speed:Double?; var failed = false }
    /// The host said no. It is not asked again, so an account with one connection keeps the playing stream.
    struct Refused:Error {}
    private struct Failed:Error {}

    private static let session:URLSession = {
        let settings = URLSessionConfiguration.ephemeral
        settings.timeoutIntervalForRequest = 8
        settings.timeoutIntervalForResource = 20
        return URLSession(configuration:settings)
    }()
    private static func accept(_ response:URLResponse) throws {
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        if [401,403,429].contains(code) { throw Refused() }
        guard (200...299).contains(code) else { throw Failed() }
    }
    /// A playlist, or nothing for an address that is some other, maybe endless, stream
    private static func playlist(_ url:URL) async throws -> (String,URL) {
        let (bytes,response) = try await session.bytes(from:url)
        defer { bytes.task.cancel() }
        try accept(response)
        var data = Data()
        for try await byte in bytes {
            data.append(byte)
            if data.count == 16 && !String(decoding:data,as:UTF8.self).contains("#EXTM3U") { throw Failed() }
            if data.count >= 512*1024 { break }
        }
        return (String(decoding:data,as:UTF8.self),response.url ?? url)
    }
    private static func attributes(_ line:String) -> [String:String] {
        var out = [String:String]()
        var rest = Substring(line.drop { $0 != ":" }.dropFirst())
        while let equals = rest.firstIndex(of:"=") {
            let key = String(rest[..<equals])
            rest = rest[rest.index(after:equals)...]
            let end:Substring.Index
            if rest.first == "\"" {
                rest = rest.dropFirst()
                end = rest.firstIndex(of:"\"") ?? rest.endIndex
            } else { end = rest.firstIndex(of:",") ?? rest.endIndex }
            out[key] = String(rest[..<end])
            rest = rest[end...].drop { $0 == "\"" || $0 == "," }
        }
        return out
    }
    private static func address(after i:Int,_ lines:[String],_ base:URL) -> URL? {
        lines.dropFirst(i+1).first { !$0.isEmpty && !$0.hasPrefix("#") }.flatMap { URL(string:$0,relativeTo:base)?.absoluteURL }
    }
    private static func split(_ text:String) -> [String] { text.split(whereSeparator:\.isNewline).map { $0.trimmingCharacters(in:.whitespaces) } }

    static func check(_ url:URL) async throws -> Result {
        var result = Result()
        var (text,base) = try await playlist(url)
        var lines = split(text)
        let variants = lines.indices.filter { lines[$0].hasPrefix("#EXT-X-STREAM-INF") }.map { (attributes(lines[$0]),$0) }
        // The best variant, which the player climbs to on a good line, and that variant's sound
        if let (best,at) = variants.max(by:{ (Int($0.0["BANDWIDTH"] ?? "") ?? 0) < (Int($1.0["BANDWIDTH"] ?? "") ?? 0) }) {
            result.lines = best["RESOLUTION"]?.split(separator:"x").last.flatMap { Int($0) } ?? 0
            let sounds = lines.filter { $0.hasPrefix("#EXT-X-MEDIA") }.map(attributes)
                .filter { $0["TYPE"] == "AUDIO" && (best["AUDIO"] == nil || $0["GROUP-ID"] == best["AUDIO"]) }
            let language = Track.normalized((sounds.first { $0["DEFAULT"] == "YES" } ?? sounds.first)?["LANGUAGE"] ?? "")
            result.language = language == "und" ? nil : language
            guard let next = address(after:at,lines,base) else { throw Failed() }
            (text,base) = try await playlist(next)
            lines = split(text)
        }
        // The newest segment, the one a player would fetch next
        guard let last = lines.lastIndex(where:{ $0.hasPrefix("#EXTINF") }),
              let seconds = Double(lines[last].dropFirst(8).prefix { $0 != "," }),
              let segment = address(after:last,lines,base) else { throw Failed() }
        let began = Date()
        let (data,response) = try await session.data(from:segment)
        try accept(response)
        guard !data.isEmpty else { throw Failed() }
        result.speed = seconds / max(0.001,Date().timeIntervalSince(began))
        return result
    }
    static func line(lines:Int,language:String?,speed:Double?) -> String {
        [lines > 0 ? "\(lines)p" : "",language.map(Tongue.name) ?? "",speed.map { String(format:"%.1f×",$0) } ?? ""]
            .filter { !$0.isEmpty }.joined(separator:" · ")
    }
}

/// What the checks found, kept 6 hours for each source; a source that didn't answer is tried again after 5 minutes
@MainActor @Observable final class LiveChecks {
    private static var kept = [URL:(at:Date,result:LiveProbe.Result)]()
    private static var refusing = Set<String>()
    var busy:URL?
    private var changed = 0

    func result(_ url:URL) -> LiveProbe.Result? {
        _ = changed
        guard let found = Self.kept[url], Date().timeIntervalSince(found.at) < (found.result.failed ? 300 : 21600) else { return nil }
        return found.result
    }
    func refused(_ url:URL) -> Bool { _ = changed; return Self.refusing.contains(url.host ?? "") }
    func due(_ url:URL) -> Bool { !refused(url) && result(url) == nil }
    func forget(_ url:URL) { Self.kept[url] = nil; Self.refusing.remove(url.host ?? ""); changed += 1 }
    func run(_ url:URL) async {
        defer { busy = nil; changed += 1 }
        do { Self.kept[url] = (Date(),try await LiveProbe.check(url)) }
        catch is LiveProbe.Refused { Self.refusing.insert(url.host ?? "") }
        catch { if !Task.isCancelled { Self.kept[url] = (Date(),LiveProbe.Result(failed:true)) } }
    }
}

/// Only a clearly better source is offered: a bigger picture that comes at 1.5× real time or more, or, at the same
/// picture, sound in your language when the playing one has another
struct LiveOffer:Equatable {
    let index:Int
    let line:String
    static func pick(_ others:[(Int,LiveProbe.Result)],lines:Int,spoken:String?,want:String) -> LiveOffer? {
        let good = others.filter { !$0.1.failed && ($0.1.speed ?? 0) >= 1.5 }
        let bigger = good.filter { $0.1.lines > lines && ($0.1.language == nil || $0.1.language == want) }
            .max { ($0.1.lines,$0.1.speed ?? 0) < ($1.1.lines,$1.1.speed ?? 0) }
        let speech = spoken == want ? nil : good.filter { $0.1.lines >= lines && $0.1.language == want }.max { ($0.1.speed ?? 0) < ($1.1.speed ?? 0) }
        return (bigger ?? speech).map { LiveOffer(index:$0.0,line:LiveProbe.line(lines:$0.1.lines,language:$0.1.language,speed:$0.1.speed)) }
    }
}
