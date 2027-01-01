// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

struct Profile: Codable, Identifiable {
    let profile_index: Int
    let name: String
    let uses_primary_addons: Bool?
    var id: Int { profile_index }
}
struct Lock: Decodable { let profile_index: Int; let pin_enabled: Bool }
struct Ticket: Decodable {
    let device_code, user_code: String
    let verification_uri_complete: URL?
    let poll_interval_seconds: Int?
}
struct Source: Codable, Equatable {
    var liveFavorite:Bool? = nil
    let url: String
    let enabled: Bool?
    let name: String?
}
struct Catalog: Decodable {
    struct Extra: Decodable { let name: String?; let isRequired: Bool? }
    let id, type: String
    let name: String?
    let extra: [Extra]?
    /// Opens with nothing asked first
    var open: Bool { extra?.contains { $0.isRequired == true } != true }
    func takes(_ name: String) -> Bool {
        extra?.contains { $0.name == name } == true && extra?.contains { $0.isRequired == true && $0.name != name } != true
    }
}
struct Manifest: Decodable {
    struct Resource: Decodable {
        let shortForm:Bool
        let name:String
        let types,idPrefixes:[String]?
        private enum Field:String,CodingKey { case name,types,idPrefixes }
        init(from decoder:Decoder) throws {
            if let short = try? decoder.singleValueContainer().decode(String.self) {
                shortForm = true
                name = short
                types = nil
                idPrefixes = nil
            } else {
                shortForm = false
                let fields = try decoder.container(keyedBy:Field.self)
                name = try fields.decode(String.self,forKey:.name)
                types = try fields.decodeIfPresent([String].self,forKey:.types)
                idPrefixes = try fields.decodeIfPresent([String].self,forKey:.idPrefixes)
            }
        }
    }
    let name:String?
    let catalogs:[Catalog]?
    let resources:[Resource]
    let types,idPrefixes:[String]?

    var capabilities:String {
        let names = Set(resources.map { $0.name })
        var labels = [String]()
        if names.contains("catalog") || catalogs?.isEmpty == false { labels.append("Catalogs") }
        if names.contains("meta") { labels.append("Metadata") }
        if names.contains("subtitles") { labels.append("Subtitles") }
        if names.contains("stream") { labels.append("Streams") }
        return labels.isEmpty ? "No recognized resources" : labels.joined(separator:" · ")
    }

    func supports(_ resource:String,type:String,id:String) -> Bool {
        if resource == "catalog" {
            return catalogs?.contains { $0.type == type && $0.id == id } == true
        }
        // As in stremio-core, only a short resource uses manifest-wide constraints.
        guard let rule = resources.first(where:{ $0.name == resource }) else { return false }
        let allowed = rule.shortForm ? types : rule.types
        guard allowed?.contains(type) == true else { return false }
        let prefixes = rule.shortForm ? idPrefixes : rule.idPrefixes
        guard let prefixes, !prefixes.isEmpty else { return true }
        return prefixes.contains { id.hasPrefix($0) }
    }
}
/// Reads a field that add-ons send as text, a number or not at all
private extension KeyedDecodingContainer {
    func loose(_ key: Key) -> String? {
        if let text = try? decode(String.self,forKey:key) { return text.isEmpty ? nil : text }
        if let number = try? decode(Double.self,forKey:key) {
            return number == number.rounded() ? String(Int(number)) : String(number)
        }
        return nil
    }
    func whole(_ key: Key) -> Int? { loose(key).flatMap { Double($0) }.map { Int($0) } }
}

struct Episode: Codable, Identifiable, Hashable {
    let id: String
    var season, number: Int?
    var name, overview, thumbnail, released: String?
    var code: String { "S\(season ?? 0) E\(number ?? 0)" }
    var title: String { name ?? "Episode \(number ?? 0)" }
    var aired: Bool {
        guard let released, let day = try? Date(released.prefix(10) + "T00:00:00Z",strategy:.iso8601) else { return true }
        return day <= Date()
    }

    private enum Field: String, CodingKey { case id, season, episode, number, name, title, overview, description, thumbnail, released }
    init(from decoder: Decoder) throws {
        let f = try decoder.container(keyedBy:Field.self)
        id = try f.decode(String.self,forKey:.id)
        season = f.whole(.season)
        number = f.whole(.episode) ?? f.whole(.number)
        name = f.loose(.name) ?? f.loose(.title)
        overview = f.loose(.overview) ?? f.loose(.description)
        thumbnail = f.loose(.thumbnail)
        released = f.loose(.released)
    }
    func encode(to encoder: Encoder) throws {
        var f = encoder.container(keyedBy:Field.self)
        try f.encode(id,forKey:.id)
        try f.encodeIfPresent(season,forKey:.season)
        try f.encodeIfPresent(number,forKey:.episode)
        try f.encodeIfPresent(name,forKey:.name)
        try f.encodeIfPresent(overview,forKey:.overview)
        try f.encodeIfPresent(thumbnail,forKey:.thumbnail)
        try f.encodeIfPresent(released,forKey:.released)
    }
}

struct Movie: Codable, Identifiable, Hashable {
    let id, type, name: String
    var poster, background, description, releaseInfo: String?
    var rating, runtime: String?
    var genres, cast: [String]?
    var videos: [Episode]?

    var year: String? { releaseInfo.map { String($0.prefix(4)) } }
    /// "2h 21min", "141 min" and "141" all read as 141
    var minutes: Int? {
        guard let runtime else { return nil }
        let parts = runtime.lowercased().split { !$0.isNumber }.compactMap { Int($0) }
        guard let first = parts.first else { return nil }
        return runtime.lowercased().contains("h") ? first*60 + (parts.dropFirst().first ?? 0) : first
    }
    /// The same title with what is missing here taken from another answer
    func filled(from other: Movie) -> Movie {
        var out = self
        out.poster = poster ?? other.poster
        out.background = background ?? other.background
        out.description = description ?? other.description
        out.releaseInfo = releaseInfo ?? other.releaseInfo
        out.rating = rating ?? other.rating
        out.runtime = runtime ?? other.runtime
        out.genres = genres?.isEmpty == false ? genres : other.genres
        out.cast = cast?.isEmpty == false ? cast : other.cast
        out.videos = videos?.isEmpty == false ? videos : other.videos
        return out
    }
}
extension Movie {
    private enum Field: String, CodingKey {
        case id, type, name, poster, background, description, releaseInfo, year, imdbRating, runtime, genres, genre, cast, videos
    }
    init(from decoder: Decoder) throws {
        let f = try decoder.container(keyedBy:Field.self)
        id = try f.decode(String.self,forKey:.id)
        type = try f.decode(String.self,forKey:.type)
        name = f.loose(.name) ?? ""
        poster = f.loose(.poster)
        background = f.loose(.background)
        description = f.loose(.description)
        releaseInfo = f.loose(.releaseInfo) ?? f.loose(.year)
        rating = f.loose(.imdbRating)
        runtime = f.loose(.runtime)
        genres = (try? f.decode([String].self,forKey:.genres)) ?? (try? f.decode([String].self,forKey:.genre))
        cast = try? f.decode([String].self,forKey:.cast)
        videos = (try? f.decode([Loose<Episode>].self,forKey:.videos))?.compactMap(\.value)
    }
    func encode(to encoder: Encoder) throws {
        var f = encoder.container(keyedBy:Field.self)
        try f.encode(id,forKey:.id)
        try f.encode(type,forKey:.type)
        try f.encode(name,forKey:.name)
        try f.encodeIfPresent(poster,forKey:.poster)
        try f.encodeIfPresent(background,forKey:.background)
        try f.encodeIfPresent(description,forKey:.description)
        try f.encodeIfPresent(releaseInfo,forKey:.releaseInfo)
        try f.encodeIfPresent(rating,forKey:.imdbRating)
        try f.encodeIfPresent(runtime,forKey:.runtime)
        try f.encodeIfPresent(genres,forKey:.genres)
        try f.encodeIfPresent(cast,forKey:.cast)
        try f.encodeIfPresent(videos,forKey:.videos)
    }
}
/// One bad entry must not discard the others
struct Loose<T: Decodable>: Decodable {
    let value: T?
    init(from decoder: Decoder) throws { value = try? T(from:decoder) }
}
struct Shelf: Identifiable, Codable {
    let id, name, type: String
    var movies: [Movie]
}
struct Stream: Identifiable {
    var confirmedLiveHTTP = false
    let id = UUID()
    let url: URL
    let label: String
    var userAgent: String? = nil
    var extraHeaders = false
    var format = ""
    var quality: String?
    var picture: String?
    var size: String?
    var sound: String?
    var codec: String?
    var file = ""
    var byteCount: Int64?
    var badges = [String]()
    /// Where the picture was taken from, and which cut it is, when the source says
    var origin:String?
    var edition:String?
    var runtime: String?
    var rate: String?
    /// What the add-on says about languages, and what the file turned out to have
    var said = Tongue.Said()
    var heard:Heard?
    enum Wait:Int,Sendable { case download, unsaid, instant }
    /// Ready to play, or first fetched by the add-on's service
    var wait = Wait.unsaid
    /// Picture height in lines, when the source says it
    var lines: Int?
    var remux = false
    var seconds: Double?
    /// Megabits a second: declared, or worked out from the size and the length
    func mbps(_ minutes: Int?) -> Double? {
        if let byteCount, let time = heard?.length ?? seconds ?? minutes.map({ Double($0)*60 }), time > 60 { return Double(byteCount)*8/time/1e6 }
        return declaredRate
    }
    var declaredRate: Double?
    /// Gigabytes an hour
    func rate(_ minutes: Int?) -> Double? { mbps(minutes).map { $0*3600/8000 } }
    /// A download that is still filling up
    var filling: Bool { url.isFileURL && url.pathExtension == "part" }
    var summary: String {
        var terms = [label,file] + badges
        terms += [quality,picture,sound,size,codec,runtime,rate].compactMap { $0 }
        return (terms + [spoken,format,hint]).filter { !$0.isEmpty }.joined(separator:", ")
    }
    var more: String { hint }

    static func display(_ value:String?) -> String {
        guard let line = value?.components(separatedBy:.newlines).first?.trimmingCharacters(in:.whitespaces),
              !line.isEmpty, line.utf8.count <= 512,
              line.range(of:#"^[\p{L}\p{M}\p{N} ._+()\[\]',!&–-]+$"#,options:.regularExpression) != nil,
              line.range(of:#"(?i)(https?|bearer|password|secret|token|api[ _-]?key|auth|cookie|signature|session|[a-z0-9]{20,}|\.(com|net|org|io|invalid|dev)\b)"#,options:.regularExpression) == nil
        else { return "" }
        return line
    }

    mutating func describe(_ metadata:String, bytes:Int64?) {
        let text = String(metadata.prefix(4096)).uppercased().replacingOccurrences(of:"_",with:" ")
        func match(_ pattern:String) -> String? {
            guard let range = text.range(of:pattern,options:.regularExpression) else { return nil }
            return String(text[range])
        }
        func has(_ pattern:String) -> Bool { match(pattern) != nil }
        let resolution = match(#"\b(4320P|2160P|1440P|1080P|720P|576P|480P|4K|8K)\b"#)
        quality = resolution == "2160P" ? "4K" : resolution?.replacingOccurrences(of:"P",with:"p")
        lines = quality == "4K" ? 2160 : quality == "8K" ? 4320 : quality.flatMap { Int($0.dropLast()) }
        picture = has(#"\b(DV|DOVI|DOLBY[ .-]?VISION)\b"#) ? "DV" : match(#"\b(HDR10\+|HDR10|HDR|SDR)\b\+?"#)
        let audio = match(#"\b(TRUEHD|E-?AC-?3|DDP|DD\+|DD|AC-?3|AAC|DTS[ .-]?HD|DTS|FLAC|OPUS)(?=\d|\W|$)"#)
        switch audio {
        case "TRUEHD": sound = "TrueHD"
        case "AC3","AC-3","DD": sound = "DD"
        case "DDP","DD+","EAC3","E-AC3","EAC-3","E-AC-3": sound = "DD+"
        default: sound = audio
        }
        if has(#"\bATMOS\b"#) {
            sound = [sound,"Atmos"].compactMap { $0 }.joined(separator:" · ")
        }
        codec = match(#"\b(H\.?26[45]|HEVC|AVC|AV1|VP9|X26[45])\b"#)
        let editions = [(#"\bEXTENDED\b"#,"Extended"),(#"\bDIRECTOR['’]?S[ .-]CUT\b"#,"Director's Cut"),
                        (#"\bTHEATRICAL\b"#,"Theatrical"),(#"\bFINAL[ .-]CUT\b"#,"Final Cut"),(#"\bUNRATED\b"#,"Unrated")]
        if let edition = editions.first(where:{ has($0.0) })?.1 {
            badges.append(edition.uppercased())
            self.edition = ["Extended","Director's Cut","Theatrical"].contains(edition) ? edition : "Other"
        }
        if has(#"\bREMASTERED\b"#) { badges.append("REMASTERED") }
        if has(#"\bIMAX\b"#) { badges.append("IMAX"); edition = edition ?? "IMAX" }
        let origins = [(#"\bREMUX\b"#,"Remux"),(#"\b(BLU[ .-]?RAY|BDRIP)\b"#,"Blu-ray"),
                       (#"\bWEB[ .-]?RIP\b"#,"WEBRip"),(#"\bWEB([ .-]?DL)?\b"#,"WEB-DL"),(#"\bHDTV\b"#,"HDTV")]
        if let origin = origins.first(where:{ has($0.0) })?.1 {
            remux = origin == "Remux"
            self.origin = origin
            badges.append(origin.hasPrefix("WEB") ? "WEB" : origin.uppercased())
        }
        if let bytes, bytes > 0 {
            byteCount = bytes
            size = ByteCountFormatter.string(fromByteCount:bytes,countStyle:.file)
        } else if let value = match(#"(?<![\d.,-])\d{1,6}([.,]\d{1,3})? ?[KMGT]I?B\b"#) {
            let unit = value.filter { $0.isLetter }
            let units:[String:Double] = ["KB":1e3,"MB":1e6,"GB":1e9,"TB":1e12,"KIB":1024,"MIB":1048576,"GIB":1073741824,"TIB":1099511627776]
            if let factor = units[unit], let n = Double(value.prefix { $0.isNumber || $0 == "." || $0 == "," }.replacingOccurrences(of:",",with:".")), n > 0 {
                byteCount = Int64((n * factor).rounded())
                size = value
            }
        }
        runtime = match(#"\b(\d{1,2}H( ?\d{1,2}M(IN)?)?|\d{1,3} ?MIN|\d{1,3}M\b)\b"#)?.lowercased()
        if let runtime {
            let hours = runtime.contains("h") ? Int(runtime.prefix { $0.isNumber }) ?? 0 : 0
            let rest = runtime.contains("h") ? String(runtime.drop { $0 != "h" }) : runtime
            let minutes = hours*60 + (Int(rest.filter { $0.isNumber }) ?? 0)
            if minutes > 0 { seconds = Double(minutes)*60 }
        }
        rate = match(#"\b\d{1,4}([.,]\d{1,2})? ?MBPS\b"#)?.replacingOccurrences(of:"MBPS",with:"Mbps")
        declaredRate = rate.flatMap { Double($0.prefix { $0.isNumber || $0 == "." || $0 == "," }.replacingOccurrences(of:",",with:".")) }
    }
    /// An add-on's mark that the file is ready, or has to be fetched first. It stands in the first line of the source's name.
    mutating func ready(_ name:String) {
        let first = name.components(separatedBy:.newlines).first ?? ""
        func has(_ pattern:String) -> Bool { first.range(of:"(?i)"+pattern,options:.regularExpression) != nil }
        if has(#"^\s*\[[^\]]*(\+|⚡|instant|cached)[^\]]*\]"#) && !has(#"\buncached\b"#) || has(#"⚡|\binstant\b|\bcached\b"#) { wait = .instant }
        else if has(#"\bdownload\b|\buncached\b|⏳"#) { wait = .download }
    }
    var hint: String {
        var messages: [String] = []
        if extraHeaders { messages.append("Some requested headers aren’t supported") }
        if !format.isEmpty { messages.append(format) }
        return messages.joined(separator: " · ")
    }
}

struct LookupFailure: Error { let status: Int }

extension Source {
    var safeName: String? {
        guard let text = name?.trimmingCharacters(in:.whitespacesAndNewlines),
              !text.isEmpty, text.count <= 42,
              text.range(of:"^[\\p{L}\\p{N} +&()'-]+$",options:.regularExpression) != nil,
              text.range(of:"(?i)(token|password|bearer|secret|api ?key|auth|[a-z0-9]{18,})",options:.regularExpression) == nil
        else { return nil }
        return text
    }
}

func lookupMessage(_ error: Error) -> String {
    if let http = error as? LookupFailure {
        let advice: String
        switch http.status {
        case 404: advice = "No resource at this address. Check whether the add-on supports this title."
        case 401,403: advice = "Access denied. Check the add-on account."
        case 429: advice = "Request limit reached. Try again later."
        case 500...599: advice = "Service unavailable. Try again later."
        default: advice = "The add-on rejected the request."
        }
        return "\(advice) (HTTP \(http.status))"
    }
    if error is DecodingError { return "Unexpected response. The add-on didn’t return a stream list." }
    if let e = error as? URLError {
        let advice: String
        switch e.code {
        case .badURL: advice = "Invalid add-on address. Check the configuration."
        case .unsupportedURL: advice = "Unsupported address. Use an HTTPS add-on."
        case .notConnectedToInternet,.networkConnectionLost,.timedOut: advice = "Connection interrupted. Check your network and refresh."
        case .secureConnectionFailed,.serverCertificateUntrusted: advice = "Secure connection failed. Check with the add-on operator."
        default: advice = "Couldn’t reach the add-on. Try again later."
        }
        return "\(advice) (\(e.errorCode))"
    }
    return "Lookup failed. Try refreshing."
}

struct StreamResponse: Decodable {
    struct Row: Decodable {
        struct Hints: Decodable {
            struct Headers: Decodable { let request: [String:String]? }
            let filename: String?
            let proxyHeaders: Headers?
            let videoSize: Int64?
            private enum Field: String,CodingKey { case filename, proxyHeaders, videoSize }
            init(from decoder:Decoder) throws {
                let values = try decoder.container(keyedBy:Field.self)
                filename = try? values.decode(String.self,forKey:.filename)
                proxyHeaders = try? values.decode(Headers.self,forKey:.proxyHeaders)
                videoSize = try? values.decode(Int64.self,forKey:.videoSize)
            }
        }
        let url, name, title, description: String?
        let behaviorHints: Hints?
        private enum Field: String, CodingKey { case url, name, title, description, behaviorHints }
        init(from decoder: Decoder) throws {
            let fields = try decoder.container(keyedBy:Field.self)
            url = try fields.decodeIfPresent(String.self,forKey:.url)
            name = try? fields.decode(String.self,forKey:.name)
            title = try? fields.decode(String.self,forKey:.title)
            description = try? fields.decode(String.self,forKey:.description)
            behaviorHints = try? fields.decode(Hints.self,forKey:.behaviorHints)
        }
    }
    // An invalid row must not discard the other choices.
    struct Entry: Decodable {
        let row: Row?
        init(from decoder: Decoder) throws { row = try? Row(from: decoder) }
    }
    let streams: [Entry]

    func choices(from source: Source,index:Int) -> ([Stream], String) {
        var choices: [Stream] = []
        var invalid = 0
        var unsupported = 0
        var indirect = 0
        for entry in streams {
            guard let row = entry.row else { invalid += 1; continue }
            guard let address = row.url, !address.isEmpty else { indirect += 1; continue }
            guard let url = URL(string:address.trimmingCharacters(in:.whitespacesAndNewlines)),
                  let scheme = url.scheme else { invalid += 1; continue }
            guard scheme.lowercased() == "https" else { unsupported += 1; continue }
            guard let host = url.host, !host.isEmpty,
                  url.user == nil, url.password == nil else { invalid += 1; continue }
            let label = source.safeName ?? "Add-on \(index+1)"
            var choice = Stream(url:url,label:label)
            let metadata = [row.name,row.title,row.description,row.behaviorHints?.filename].compactMap { $0 }.joined(separator:" ")
            choice.file = Stream.display(row.behaviorHints?.filename ?? row.title ?? row.description ?? row.name)
            choice.describe(metadata,bytes:row.behaviorHints?.videoSize)
            choice.said = Tongue.read([row.name,row.title,row.description].compactMap { $0 }.joined(separator:"\n"))
            choice.ready(row.name ?? "")
            for (field,value) in row.behaviorHints?.proxyHeaders?.request ?? [:] {
                if field.lowercased() == "user-agent", !value.isEmpty, value.utf8.count <= 512,
                   value.unicodeScalars.allSatisfy({ (32...126).contains($0.value) }) {
                    choice.userAgent = value
                } else { choice.extraHeaders = true }
            }
            let suffix = ((row.behaviorHints?.filename ?? "") as NSString).pathExtension
            let format = (suffix.isEmpty ? url.pathExtension : suffix).uppercased()
            if ["MKV","AVI","WEBM","MPD","M2TS","MP4","M4V","MOV","M3U8"].contains(format) {
                choice.format = format == "M3U8" ? "HLS" : format
            }
            choices.append(choice)
        }
        var issues: [String] = []
        if invalid > 0 { issues.append("\(invalid) malformed entries") }
        if unsupported > 0 { issues.append("\(unsupported) skipped because only HTTPS is supported") }
        if indirect > 0 { issues.append("\(indirect) without a direct link") }
        if streams.isEmpty { issues.append("No matches for this title or episode.") }
        if !choices.isEmpty { issues.insert("Direct links returned · \(choices.count)",at:0) }
        return (choices, issues.joined(separator:" · "))
    }
}
struct ProgressEntry: Codable {
    let content_id: String
    let video_id: String?
    let position, duration: Double
    let last_watched: Double?
    let content_type: String?
    /// Past the point where the credits count as the end
    var done:Bool { duration > 0 && position >= duration*ProgressEntry.end }
    static let end = 0.9
    /// The place moved on to an episode that hasn't been started
    func next(_ video:String) -> ProgressEntry {
        ProgressEntry(content_id:content_id,video_id:video,position:0,duration:0,last_watched:last_watched,content_type:content_type)
    }
    /// "8 min left", said the same way everywhere
    var left:String { spell(max(1,Int(((duration-position)/60000).rounded()))) + " left" }
}
struct LibraryEntry: Decodable {
    let content_id, content_type, name: String
    let poster, background, description, release_info: String?
    let added_at: Double?
    var movie: Movie {
        Movie(id:content_id,type:content_type,name:name,poster:poster,
              background:background,description:description,releaseInfo:release_info)
    }
}
struct Account: Codable {
    let profile: Profile
    let sources: [Source]
    var saved: [Movie]
    var progress: [String:ProgressEntry]
    var recent: [Movie]
    /// Films and episodes seen to the end, by video id
    var watched: Set<String>? = nil
    /// Shows whose next episodes stay on the device
    var following: Set<String>? = nil
    /// A Stremio show's packed marks, and the ones already turned into episodes (`Marks`)
    var fields: [String:String]? = nil
    var unpacked: [String:String]? = nil
    /// What Trakt holds, kept apart so one service's answer never wipes the other's
    var traktSeen: Set<String>? = nil
    var traktList: [Movie]? = nil
    var traktStamp: String? = nil
    var channels: [Source] = []
    var liveID:UUID? = UUID()
}

