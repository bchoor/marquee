// SPDX-License-Identifier: GPL-3.0-or-later
#if !targetEnvironment(simulator)
#error("Simulator fixture only")
#endif
import Foundation
import SwiftUI
import AVKit
import Security

// Exercise view tasks and the native player without host input permissions.
private enum Smoke {
    #if DEBUG && targetEnvironment(simulator)
    static let enabled = ProcessInfo.processInfo.arguments.contains("-run-smoke")
    #else
    static let enabled = false
    #endif
    static let importing = enabled && ProcessInfo.processInfo.arguments.contains("-check-provider")
    static let reopening = enabled && ProcessInfo.processInfo.arguments.contains("-reopen-provider")
    static let restore = enabled && ProcessInfo.processInfo.arguments.contains("-check-resume")
    private static let phase = importing ? "link" : reopening ? "reopen" : restore ? "restore" : "smoke"
    private static let writer = DispatchQueue(label: "fixture.events")
    static func log(_ event: String) {
        guard enabled else { return }
        writer.async {
            let name = phase + ".log"
            let file = URL.documentsDirectory.appendingPathComponent(name)
            let previous = (try? String(contentsOf: file, encoding: .utf8)) ?? ""
            do { try (previous + event + "\n").write(to: file, atomically: true, encoding: .utf8) }
            catch { NSLog("Fixture report unavailable") }
        }
    }
    private static let landscape = enabled && ProcessInfo.processInfo.environment["SMOKE_LANDSCAPE"] == "1"
    @MainActor static func checkLayout(_ name:String) async throws {
        guard landscape else { return }
        var previous = ""
        var consecutive = 0
        for _ in 0..<100 {
            try Task.checkCancellation()
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            if let scene = scenes.first(where:{ $0.activationState == .foregroundActive && $0.keyWindow != nil }),
               let window = scene.keyWindow {
                let size = window.bounds.size
                let orientation = scene.interfaceOrientation
                let observation = "orientation=\(orientation.rawValue) points=\(Int(size.width))x\(Int(size.height))"
                if observation != previous {
                    log("GEOMETRY " + name + " " + observation)
                    previous = observation
                    consecutive = 0
                }
                if orientation.isLandscape && size.width > size.height && size.height > 0 {
                    consecutive += 1
                    if consecutive >= 3 {
                        log("WIDE " + name + " " + observation)
                        return
                    }
                } else { consecutive = 0 }
            } else { consecutive = 0 }
            try await Task.sleep(for:.milliseconds(200))
        }
        log("FAIL landscape " + name + " " + (previous.isEmpty ? "no active key window" : previous))
        throw URLError(.timedOut)
    }

    @MainActor private static var milestones = Set<String>()
    @MainActor static func mark(_ name:String) { milestones.insert(name) }
    @MainActor static func wait(_ name:String,seconds:Int = 90) async throws {
        for _ in 0..<(seconds * 10) {
            if milestones.contains(name) { return }
            try await Task.sleep(for:.milliseconds(100))
        }
        log("FAIL waiting-for " + name)
        throw URLError(.timedOut)
    }

    @MainActor static func stage(_ name: String) async throws {
        try await checkLayout(name)
        try Task.checkCancellation()
        log("STAGE " + name)
        if ProcessInfo.processInfo.arguments.contains("-await-screenshot") {
            let receipt = URL.documentsDirectory.appendingPathComponent(phase + "-" + name + ".captured")
            for _ in 0..<300 {
                if FileManager.default.fileExists(atPath:receipt.path) {
                    log("CAPTURED " + name)
                    mark(name)
                    return
                }
                try await Task.sleep(for:.milliseconds(100))
            }
            log("FAIL screenshot-timeout " + name)
            throw URLError(.timedOut)
        }
        try await Task.sleep(for:.seconds(2))
        mark(name)
    }
}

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
struct Source: Codable {
    let url: String
    let enabled: Bool?
    let name: String?
}
struct Catalog: Decodable {
    struct Extra: Decodable { let isRequired: Bool? }
    let id, type: String
    let name: String?
    let extra: [Extra]?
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
struct Episode: Decodable, Identifiable {
    let id: String
    let season, episode: Int?
    let title: String?
    var label: String { "S\(season ?? 0) E\(episode ?? 0)  \(title ?? "")" }
}
struct Movie: Codable, Identifiable {
    let id, type, name: String
    let poster, background, description, releaseInfo: String?
}
struct Shelf: Identifiable {
    let id = UUID()
    let name: String
    let movies: [Movie]
}
struct Stream: Identifiable {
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
    var runtime: String?
    var rate: String?
    var languages = ""
    var instant = false
    var facets = [String:String]()
    var summary: String {
        var terms = [label,file] + badges
        terms += [quality,picture,sound,size,codec,runtime,rate].compactMap { $0 }
        return (terms + [languages,format,hint]).filter { !$0.isEmpty }.joined(separator:", ")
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
        facets["Resolution"] = ["4K","8K","4320p"].contains(quality ?? "") ? "4K" :
            (["1080p","1440p"].contains(quality ?? "") ? "1080p" : (quality == "720p" ? "720p" : "Other / Unknown"))
        facets["From"] = label
        picture = has(#"\b(DV|DOVI|DOLBY[ .-]?VISION)\b"#) ? "DV" : match(#"\b(HDR10\+|HDR10|HDR|SDR)\b\+?"#)
        if let picture { facets["Picture"] = picture == "DV" ? "Dolby Vision" : (picture == "SDR" ? "SDR" : "HDR") }
        let audio = match(#"\b(TRUEHD|E-?AC-?3|DDP|DD\+|DD|AC-?3|AAC|DTS[ .-]?HD|DTS|FLAC|OPUS)(?=\d|\W|$)"#)
        switch audio {
        case "TRUEHD": sound = "TrueHD"
        case "AC3","AC-3","DD": sound = "DD"
        case "DDP","DD+","EAC3","E-AC3","EAC-3","E-AC-3": sound = "DD+"
        default: sound = audio
        }
        if has(#"\bATMOS\b"#) {
            sound = [sound,"Atmos"].compactMap { $0 }.joined(separator:" · ")
            facets["Sound"] = "Atmos"
        } else if let sound {
            facets["Sound"] = sound.hasPrefix("DTS") ? "DTS" : (["TrueHD","DD+","DD"].contains(sound) ? sound : "Other")
        }
        codec = match(#"\b(H\.?26[45]|HEVC|AVC|AV1|VP9|X26[45])\b"#)
        let editions = [(#"\bEXTENDED\b"#,"Extended"),(#"\bDIRECTOR['’]?S[ .-]CUT\b"#,"Director's Cut"),
                        (#"\bTHEATRICAL\b"#,"Theatrical"),(#"\bFINAL[ .-]CUT\b"#,"Final Cut"),(#"\bUNRATED\b"#,"Unrated")]
        if let edition = editions.first(where:{ has($0.0) })?.1 {
            badges.append(edition.uppercased())
            facets["Edition"] = ["Final Cut","Unrated"].contains(edition) ? "Other" : edition
        }
        if has(#"\bREMASTERED\b"#) { badges.append("REMASTERED") }
        if has(#"\bIMAX\b"#) {
            badges.append("IMAX")
            if !["Extended","Director's Cut"].contains(facets["Edition"] ?? "") { facets["Edition"] = "IMAX" }
        }
        let origins = [(#"\bREMUX\b"#,"Remux"),(#"\b(BLU[ .-]?RAY|BDRIP)\b"#,"Blu-ray"),
                       (#"\bWEB[ .-]?RIP\b"#,"WEBRip"),(#"\bWEB([ .-]?DL)?\b"#,"WEB-DL"),(#"\bHDTV\b"#,"HDTV")]
        if let origin = origins.first(where:{ has($0.0) })?.1 {
            facets["Source"] = origin
            badges.append(origin.hasPrefix("WEB") ? "WEB" : origin.uppercased())
        }
        instant = text.contains("⚡")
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
        rate = match(#"\b\d{1,4}([.,]\d{1,2})? ?MBPS\b"#)?.replacingOccurrences(of:"MBPS",with:"Mbps")
        if rate == nil, let runtime, let byteCount {
            let parts = runtime.split(separator:"h",omittingEmptySubsequences:false)
            let hours = parts.count == 2 ? Int(parts[0]) ?? 0 : 0
            let minutes = hours * 60 + (Int(parts.last?.filter { $0.isNumber } ?? "") ?? 0)
            if minutes > 0 { rate = String(format:"≈ %.1f Mbps",Double(byteCount) / Double(minutes) / 7500000) }
        }
        let flags = text.filter { $0.unicodeScalars.count == 2 && $0.unicodeScalars.allSatisfy { (127462...127487).contains($0.value) } }
        languages = flags.prefix(12).map { String($0) }.joined(separator:" ")
        if languages.isEmpty { languages = match(#"\b(ENGLISH|FRENCH|SPANISH|GERMAN|HINDI|JAPANESE|MULTI)\b"#)?.capitalized ?? "" }
    }
    var hint: String {
        var messages: [String] = []
        if extraHeaders { messages.append("Some requested headers aren’t supported") }
        if ["MKV", "AVI", "WEBM", "MPD", "M2TS"].contains(format) {
            messages.append("\(format) may need conversion")
        } else if !format.isEmpty { messages.append(format) }
        return messages.joined(separator: " · ")
    }
}

struct LookupFailure: Error { let status: Int }

private extension Source {
    var safeName: String? {
        guard let text = name?.trimmingCharacters(in:.whitespacesAndNewlines),
              !text.isEmpty, text.count <= 42,
              text.range(of:"^[\\p{L}\\p{N} +&()'-]+$",options:.regularExpression) != nil,
              text.range(of:"(?i)(token|password|bearer|secret|api ?key|auth|[a-z0-9]{18,})",options:.regularExpression) == nil
        else { return nil }
        return text
    }
}

private func lookupMessage(_ error: Error) -> String {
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
struct Playback: Identifiable {
    let id = UUID()
    let stream: Stream
    let videoID: String
}
struct ProgressEntry: Codable {
    let content_id: String
    let video_id: String?
    let position, duration: Double
    let last_watched: Double?
    let content_type: String?
}
struct LibraryEntry: Decodable {
    let content_id, content_type, name: String
    let poster, background, description, release_info: String?
    var movie: Movie {
        Movie(id: content_id, type: content_type, name: name, poster: poster,
              background: background, description: description, releaseInfo: release_info)
    }
}
struct Account: Codable {
    let profile: Profile
    let sources: [Source]
    var saved: [Movie]
    var progress: [String:ProgressEntry]
    var recent: [Movie]
    fileprivate var titleFilters: [String:SourceFilter]? = nil
    var channels: [Source] = []
}

// The profile snapshot includes private add-on URLs. Keep it on this device.
actor Vault {
    static let shared = Vault()
    // Only this offline simulator branch can use the synthetic snapshot.
    private let fixtureKey = "simulator.synthetic.snapshot"
    private func useFixtureStore(_ status: OSStatus, operation: String) -> Bool {
        let fallback = status == errSecMissingEntitlement &&
            ProcessInfo.processInfo.arguments.contains("-synthetic-store")
        Smoke.log("KEYCHAIN \(operation) OSStatus=\(status) syntheticStore=\(fallback)")
        print("Smoke Keychain \(operation) OSStatus=\(status) syntheticStore=\(fallback)")
        return fallback
    }
    private func keychainQuery(_ source:Provider) -> [String:Any] {
        [kSecClass as String:kSecClassGenericPassword, kSecAttrService as String:"Marquee",
         kSecAttrAccount as String:source.slot]
    }
    func load(_ source:Provider) throws -> Account? {
        let query = keychainQuery(source)
        var request = query
        request[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if useFixtureStore(status, operation: "read") {
            guard let data = UserDefaults.standard.data(forKey: fixtureKey + source.slot) else { return nil }
            return try JSONDecoder().decode(Account.self, from: data)
        }
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw URLError(.cannotOpenFile) }
        return try JSONDecoder().decode(Account.self, from: data)
    }
    func save(_ account: Account?,_ source:Provider) throws {
        let query = keychainQuery(source)
        guard let account else {
            let status = SecItemDelete(query as CFDictionary)
            if useFixtureStore(status, operation: "delete") {
                UserDefaults.standard.removeObject(forKey: fixtureKey + source.slot)
                return
            }
            guard status == errSecSuccess || status == errSecItemNotFound else { throw URLError(.cannotRemoveFile) }
            return
        }
        let data = try JSONEncoder().encode(account)
        let fields: [String:Any] = [kSecValueData as String:data,
            kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        var status = SecItemUpdate(query as CFDictionary, fields as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(fields) { _, new in new } as CFDictionary, nil)
        }
        if useFixtureStore(status, operation: "save") {
            UserDefaults.standard.set(data, forKey: fixtureKey + source.slot)
            return
        }
        guard status == errSecSuccess else { throw URLError(.cannotWriteToFile) }
    }
}

actor API {
    static let shared = API()
    private let host = "https://fixture.invalid"
    private var key = ""
    private var access = ""
    private var nonce = ""
    private let rpc = "/rest/v1/rpc/"
    private var polls = 0
    private var streamCalls = [String:Int]()
    func requestCounts() -> [String:Int] { streamCalls }
    private struct Attempt: Decodable { let p_profile_id: Int; let p_pin: String }
    private func read<T: Decodable>(_ request: URLRequest) async throws -> T {
        guard let url = request.url, url.scheme == "https" else { throw URLError(.badURL) }
        // Stop at the transport boundary. Unknown requests never reach the network.
        let json: String
        if url.path.contains("/stream/") { streamCalls[url.path,default:0] += 1 }
        switch url.path {
        case "/.well-known/nuvio":
            json = #"{"backend_url":"https://fixture.invalid","publishable_key":"sample"}"#
        case rpc+"start_device_login_session":
            polls = 0
            json = #"[{"device_code":"sample","user_code":"TEST-1234","poll_interval_seconds":4}]"#
        case rpc+"poll_tv_login_session":
            polls += 1
            json = polls < 2 ? #"[{"status":"pending"}]"# : #"[{"status":"approved"}]"#
        case "/functions/v1/tv-logins-exchange":
            json = #"{"access_token":"sample"}"#
        case rpc+"sync_pull_profiles":
            json = #"[{"profile_index":1,"name":"Guest"},{"profile_index":2,"name":"Studio","uses_primary_addons":true}]"#
        case rpc+"sync_pull_profile_locks":
            json = #"[{"profile_index":2,"pin_enabled":true}]"#
        case rpc+"verify_profile_pin":
            let attempt = try JSONDecoder().decode(Attempt.self, from: request.httpBody ?? Data())
            let ok = attempt.p_profile_id == 2 && attempt.p_pin == "1234"
            json = ok ? #"[{"unlocked":true}]"# : #"[{"unlocked":false}]"#
        case rpc+"get_sync_owner":
            json = #""00000000-0000-4000-8000-000000000001""#
        case "/rest/v1/addons":
            guard url.query?.contains("profile_id=eq.1") == true else { throw URLError(.badURL) }
            json = #"[{"name":"Lab","url":"https://fixture.invalid/manifest.json","enabled":true},{"name":"Off","url":"https://off.invalid/manifest.json","enabled":false}]"#
        case rpc+"sync_pull_library":
            json = #"[{"content_id":"signal","content_type":"movie","name":"Signal"}]"#
        case rpc+"sync_pull_watch_progress":
            json = #"[{"content_id":"signal","position":60000,"duration":100000}]"#
        case "/manifest.json":
            json = #"{"name":"Lab","resources":["catalog",{"name":"stream","types":["movie"],"idPrefixes":["sig"]}],"types":["series"],"idPrefixes":["other"],"catalogs":[{"id":"demo","name":"Samples","type":"movie"}]}"#
        case "/catalog/movie/demo.json", "/catalog/movie/top.json", "/catalog/movie/top/search=Signal.json":
            json = #"{"metas":[{"id":"signal","type":"movie","name":"Signal"}]}"#
        case "/catalog/series/top.json", "/catalog/series/top/search=Signal.json":
            json = #"{"metas":[]}"#
        case "/missing/manifest.json","/broken/manifest.json","/empty/manifest.json","/timeout/manifest.json","/mixed/manifest.json":
            json = #"{"resources":["stream"],"types":["movie"],"idPrefixes":[]}"#
        case "/catalogonly/manifest.json": json = #"{"resources":["catalog"]}"#
        case "/metaonly/manifest.json": json = #"{"resources":["meta"]}"#
        case "/captiononly/manifest.json": json = #"{"resources":["subtitles"]}"#
        case "/wrongtype/manifest.json": json = #"{"resources":["stream"],"types":["series"]}"#
        case "/wrongid/manifest.json": json = #"{"resources":[{"name":"stream","types":["movie"],"idPrefixes":["xyz"]}],"types":["movie"],"idPrefixes":["sig"]}"#
        case "/inherited/manifest.json": json = #"{"resources":["stream"],"types":["movie"],"idPrefixes":["xyz"]}"#
        case "/missingtypes/manifest.json": json = #"{"resources":[{"name":"stream"}],"types":["movie"],"idPrefixes":["sig"]}"#
        case "/shortmissing/manifest.json": json = #"{"resources":["stream"]}"#
        case "/emptytypes/manifest.json": json = #"{"resources":[{"name":"stream","types":[]}],"types":["movie"]}"#
        case "/objecttype/manifest.json": json = #"{"resources":[{"name":"stream","types":["series"]}],"types":["movie"]}"#
        case "/firstonly/manifest.json": json = #"{"resources":[{"name":"stream","types":["series"]},"stream"],"types":["movie"]}"#
        case "/objectopen/manifest.json": json = #"{"resources":[{"name":"stream","types":["movie"]}],"types":["series"],"idPrefixes":["xyz"]}"#
        case "/objectempty/manifest.json": json = #"{"resources":[{"name":"stream","types":["movie"],"idPrefixes":[]}],"idPrefixes":["xyz"]}"#
        case "/shortmatch/manifest.json": json = #"{"resources":["stream"],"types":["movie"],"idPrefixes":["xyz","sig"]}"#
        case "/objectopen/stream/movie/signal.json","/objectempty/stream/movie/signal.json","/shortmatch/stream/movie/signal.json":
            json = #"{"streams":[]}"#
        case "/badmanifest/manifest.json": json = #"{"resources":1}"#
        case "/missing/stream/movie/signal.json": throw LookupFailure(status:404)
        case "/broken/stream/movie/signal.json": json = "{}"
        case "/empty/stream/movie/signal.json": json = #"{"streams":[]}"#
        case "/timeout/stream/movie/signal.json": throw URLError(.timedOut)
        case "/mixed/stream/movie/signal.json":
            json = #"{"streams":[{"url":"http://fixture.invalid/private"},{"url":"https://fixture.invalid/media?sig=private","title":"https://invalid.example/private","description":"private"}]}"#
        case "/stream/movie/signal.json":
            json = #"{"streams":[{"url":42},{"externalUrl":"https://fixture.invalid/"},{"url":"https://fixture.invalid/signal.mp4","name":"Pattern 1080p HDR AAC 1h 22min English ⚡","behaviorHints":{"filename":"Signal.Theatrical.1080p.WEB-DL.H264.mp4","videoSize":1800000000,"proxyHeaders":{"request":{"User-Agent":"Smoke/1"}}}},{"url":"https://fixture.invalid/opaque","name":"Container check 4K DV TrueHD Atmos 1h 30min 🇺🇸 🇫🇷","behaviorHints":{"videoSize":2400000000,"filename":"Signal.Extended.2160p.BluRay.HEVC.mkv","proxyHeaders":{"request":{"X-Example":"sample"}}}}]}"#
        default:
            throw URLError(.unsupportedURL)
        }
        return try JSONDecoder().decode(T.self, from: Data(json.utf8))
    }
    private func call<T: Decodable>(_ path: String, _ body: [String:Any]? = [:]) async throws -> T {
        guard let url = URL(string: host + path) else { throw URLError(.badURL) }
        var r = URLRequest(url: url, timeoutInterval: 20)
        r.setValue(key, forHTTPHeaderField:"apikey")
        r.setValue("Bearer " + (access.isEmpty ? key : access), forHTTPHeaderField:"Authorization")
        if let body {
            r.httpMethod = "POST"
            r.setValue("application/json", forHTTPHeaderField:"Content-Type")
            r.httpBody = try JSONSerialization.data(withJSONObject:body)
        }
        return try await read(r)
    }
    func begin() async throws -> Ticket {
        struct Discovery: Decodable { let backend_url, publishable_key: String }
        let d: Discovery = try await read(URLRequest(url: URL(string:host + "/.well-known/nuvio")!))
        guard d.backend_url.trimmingCharacters(in: CharacterSet(charactersIn:"/")) == host else { throw URLError(.badURL) }
        key = d.publishable_key
        access = ""
        nonce = UUID().uuidString
        let tickets: [Ticket] = try await call(rpc+"start_device_login_session",
            ["p_device_nonce":nonce, "p_redirect_base_url":"https://fixture.invalid/link",
             "p_device_type":"tv", "p_device_name":"Marquee iOS"])
        guard let ticket = tickets.first else { throw URLError(.badServerResponse) }
        return ticket
    }
    func waitForApproval(_ ticket: Ticket) async throws -> ([Profile],Set<Int>) {
        struct Poll: Decodable { let status: String }
        struct Session: Decodable { let access_token: String }
        let deadline = Date().addingTimeInterval(600)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(max(2,ticket.poll_interval_seconds ?? 3)))
            let states: [Poll] = try await call(rpc+"poll_tv_login_session",
                ["p_device_nonce":nonce,"p_code":ticket.device_code])
            if states.first?.status == "pending" { continue }
            guard states.first?.status == "approved" else { break }
            let session: Session = try await call("/functions/v1/tv-logins-exchange",
                ["device_nonce":nonce,"code":ticket.device_code])
            access = session.access_token
            let profiles: [Profile] = try await call(rpc+"sync_pull_profiles")
            let locks: [Lock] = try await call(rpc+"sync_pull_profile_locks")
            guard !profiles.isEmpty else { throw URLError(.zeroByteResource) }
            return (profiles.sorted { $0.id < $1.id },Set(locks.filter(\.pin_enabled).map(\.profile_index)))
        }
        throw URLError(.timedOut)
    }

    func load(_ profile: Profile, pin: String?) async throws -> Account {
        if let pin {
            struct Unlock: Decodable { let unlocked: Bool }
            let checks: [Unlock] = try await call(rpc+"verify_profile_pin",
                ["p_profile_id":profile.id,"p_pin":pin])
            guard checks.first?.unlocked == true else { throw URLError(.userAuthenticationRequired) }
        }
        let owner: UUID = try await call(rpc+"get_sync_owner")
        let index = profile.uses_primary_addons == true ? 1 : profile.id
        let path = "/rest/v1/addons?select=url,name,enabled,sort_order&user_id=eq.\(owner.uuidString)&profile_id=eq.\(index)&order=sort_order.asc"
        let rows: [Source] = try await call(path,nil)
        var library: [Movie] = []
        while true {
            let items: [LibraryEntry] = try await call(rpc+"sync_pull_library",
                ["p_profile_id":profile.id,"p_limit":200,"p_offset":library.count])
            library += items.map(\.movie)
            if items.count < 200 { break }
        }
        let entries: [ProgressEntry] = try await call(rpc+"sync_pull_watch_progress",["p_profile_id":profile.id])
        var latest: [String:ProgressEntry] = [:]
        for item in entries.sorted(by:{ ($0.last_watched ?? 0) < ($1.last_watched ?? 0) }) {
            latest[item.content_id] = item
        }
        latest = latest.filter { $0.value.position > 0 && $0.value.position < 0.9 * $0.value.duration }
        access = ""
        return Account(profile:profile, sources:rows.filter { $0.enabled != false }, saved:library,
                       progress:latest, recent:[])
    }
    private let metadata = Source(url:"https://metadata.invalid",enabled:true,name:"Cinemeta")
    private func fetch<T:Decodable>(_ source:Source, _ parts:[String]) async throws -> T {
        guard var u = URLComponents(string:source.url), let scheme = u.scheme else { throw URLError(.badURL) }
        guard scheme.lowercased() == "https" else { throw URLError(.unsupportedURL) }
        guard let host = u.host, !host.isEmpty,
              u.user == nil, u.password == nil else { throw URLError(.badURL) }
        let base = u.percentEncodedPath.hasSuffix("/manifest.json") ? String(u.percentEncodedPath.dropLast(14)) : u.percentEncodedPath
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn:"-_:="))
        var segments: [String] = base.split(separator:"/").map { String($0) }
        for part in parts {
            guard let segment = part.addingPercentEncoding(withAllowedCharacters:allowed) else {
                throw URLError(.badURL)
            }
            segments.append(segment)
        }
        u.percentEncodedPath = "/" + segments.joined(separator:"/") + ".json"
        guard let url = u.url else { throw URLError(.badURL) }
        var request = URLRequest(url:url,timeoutInterval:16)
        if parts.first == "stream" { request.cachePolicy = .reloadIgnoringLocalCacheData }
        return try await read(request)
    }
    func catalog(_ type:String, search:String = "") async throws -> [Movie] {
        struct Results: Decodable { let metas: [Movie] }
        var parts = ["catalog",type,"top"]
        if !search.isEmpty { parts.append("search="+search) }
        let result: Results = try await fetch(metadata,parts)
        return result.metas
    }
    func shelves(_ source:Source) async throws -> ([Shelf],String) {
        struct Results: Decodable { let metas: [Movie] }
        let manifest: Manifest = try await fetch(source,["manifest"])
        var rows: [Shelf] = []
        for c in (manifest.catalogs ?? []).prefix(8) where c.extra?.contains(where:{$0.isRequired == true}) != true {
            if let result: Results = try? await fetch(source,["catalog",c.type,c.id]), !result.metas.isEmpty {
                rows.append(Shelf(name:c.name ?? manifest.name ?? "Catalog",movies:result.metas))
            }
        }
        return (rows,manifest.capabilities)
    }
    func info(_ type:String,_ id:String) async throws -> Movie {
        struct Result: Decodable { let meta: Movie }
        let r: Result = try await fetch(metadata,["meta",type,id])
        return r.meta
    }
    func episodes(_ id:String) async throws -> [Episode] {
        struct Meta: Decodable { let videos: [Episode] }
        struct Result: Decodable { let meta: Meta }
        let result: Result = try await fetch(metadata,["meta","series",id])
        return result.meta.videos.sorted { ($0.season ?? 0,$0.episode ?? 0) < ($1.season ?? 0,$1.episode ?? 0) }
    }
    func streams(_ sources:[Source], type:String, id:String) async -> ([Stream],[String]) {
        await withTaskGroup(of:(Int,[Stream],String).self) { group in
            for (i,source) in sources.enumerated() {
                group.addTask {
                    do {
                        let manifest:Manifest
                        do { manifest = try await self.fetch(source,["manifest"]) }
                        catch {
                            let detail = error is DecodingError ? "Invalid resource declaration." : lookupMessage(error)
                            return (i,[],"Manifest unavailable. " + detail)
                        }
                        guard manifest.supports("stream",type:type,id:id) else {
                            let reason = manifest.resources.contains { $0.name == "stream" } ?
                                "This type or ID isn’t supported." : "No stream resource."
                            return (i,[],"Not applicable. " + reason + " " + manifest.capabilities)
                        }
                        try Task.checkCancellation()
                        let response: StreamResponse = try await self.fetch(source,["stream",type,id])
                        let (items,issue) = response.choices(from:source,index:i)
                        return (i,items,issue)
                    } catch { return (i,[],lookupMessage(error)) }
                }
            }
            var all: [(Int,[Stream],String)] = []
            for await row in group { all.append(row) }
            all.sort { $0.0 < $1.0 }
            return (all.flatMap { $0.1 },all.map { $0.2 })
        }
    }
}

enum Provider: String, CaseIterable {
    case nuvio = "Nuvio"
    case stremio = "Stremio"
    var slot: String { self == .nuvio ? "current-profile" : "linked-profile" }
}

// Service keys are confined to one import. Never send credentials on redirects.
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session:URLSession, task:URLSessionTask,
                    willPerformHTTPRedirection response:HTTPURLResponse,
                    newRequest request:URLRequest,
                    completionHandler:@escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private actor AccountLink {
    struct Challenge: Decodable {
        let code: String
        let link: String
        var approval: URL {
            if let url = URL(string:link), url.scheme == "https",
               let host = url.host?.lowercased(),
               ["link.stremio.com","stremio.com","www.stremio.com"].contains(host),
               url.port == nil, url.user == nil, url.password == nil { return url }
            return URL(string:"https://link.stremio.com")!
        }
    }
    private struct Reply<T:Decodable>: Decodable { let result: T? }
    private struct Approval: Decodable { let authKey: String? }
    private struct Collection: Decodable {
        struct Addon: Decodable {
            struct Manifest: Decodable { let name: String? }
            let transportUrl: String?
            let manifest: Manifest?
        }
        let addons: [Addon]
    }
    private struct Entry: Decodable {
        struct State: Decodable {
            let video_id: String?
            let timeOffset, duration: Double?
            let lastWatched: String?
        }
        let _id, type, name, poster: String?
        let removed, temp: Bool?
        let state: State?
    }
    enum Failure: Error { case invalid, expired, incomplete }
    private let base = "https://link.stremio.com/api/v2/"
    private let service = "https://api.strem.io/api/"
    private var checks = 0
    private var rejected = false
    func reject() { rejected = true }
    private func data(_ request:URLRequest) async throws -> Data {
        let json: String
        switch request.url?.path {
        case "/api/v2/create":
            json = #"{"result":{"code":"SAMPLE","link":"https://example.invalid/"}}"#
        case "/api/v2/read":
            if rejected { throw Failure.invalid }
            guard request.url?.query == "type=Read&code=SAMPLE" else { throw Failure.invalid }
            checks += 1
            json = checks == 1 ? #"{"result":null}"# : #"{"result":{"authKey":"sample-session-only"}}"#
        case "/api/addonCollectionGet", "/api/datastoreGet":
            guard let bytes = request.httpBody, request.httpMethod == "POST",
                  let body = try JSONSerialization.jsonObject(with:bytes) as? [String:Any],
                  body["authKey"] as? String == "sample-session-only" else { throw Failure.incomplete }
            if request.url?.path == "/api/addonCollectionGet" {
                json = #"{"result":{"addons":[{"transportUrl":"https://fixture.invalid/manifest.json","manifest":{"name":"Studio Sample"}},{"transportUrl":"http://invalid.invalid"}]}}"#
            } else {
                json = #"{"result":[{"_id":"signal","type":"movie","name":"Signal","state":{"timeOffset":15000,"duration":100000}},{"_id":"old","type":"movie","name":"Old","removed":true}]}"#
            }
        default: throw Failure.invalid
        }
        return Data(json.utf8)
    }

    private func result<T:Decodable>(_ endpoint:String, body:[String:Any]? = nil) async throws -> T? {
        try Task.checkCancellation()
        guard let url = URL(string:endpoint) else { throw Failure.invalid }
        var request = URLRequest(url:url,cachePolicy:.reloadIgnoringLocalCacheData)
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json",forHTTPHeaderField:"Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject:body)
        }
        let bytes = try await data(request)
        try Task.checkCancellation()
        return try JSONDecoder().decode(Reply<T>.self,from:bytes).result
    }

    func begin() async throws -> Challenge {
        guard let challenge: Challenge = try await result(base+"create?type=Create"),
              !challenge.code.isEmpty, challenge.code.count <= 64 else { throw Failure.invalid }
        return challenge
    }

    func finish(_ challenge:Challenge) async throws -> Account {
        guard let code = challenge.code.addingPercentEncoding(withAllowedCharacters:.alphanumerics) else {
            throw Failure.invalid
        }
        let deadline = Date().addingTimeInterval(300)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(3))
            let poll: Approval? = try await result(base+"read?type=Read&code="+code)
            guard let key = poll?.authKey, !key.isEmpty else { continue }
            guard let collection: Collection = try await result(service+"addonCollectionGet",
                body:["type":"AddonCollectionGet","authKey":key,"update":true]),
                  let entries: [Entry] = try await result(service+"datastoreGet",
                body:["authKey":key,"collection":"libraryItem","ids":[String](),"all":true])
            else { throw Failure.incomplete }
            return snapshot(collection,entries)
        }
        throw Failure.expired
    }

    private func snapshot(_ collection:Collection,_ entries:[Entry]) -> Account {
        let sources: [Source] = collection.addons.compactMap { addon in
            guard let address = addon.transportUrl, let url = URL(string:address),
                  url.scheme?.lowercased() == "https", let host = url.host, !host.isEmpty,
                  url.user == nil, url.password == nil else { return nil }
            return Source(url:address,enabled:true,name:addon.manifest?.name)
        }
        let date = ISO8601DateFormatter()
        date.formatOptions = [.withInternetDateTime,.withFractionalSeconds]
        let seconds = ISO8601DateFormatter()
        var saved: [Movie] = []
        var progress: [String:ProgressEntry] = [:]
        var recent: [Movie] = []
        for entry in entries {
            guard entry.removed != true, let id = entry._id, !id.isEmpty,
                  let type = entry.type, ["movie","series"].contains(type),
                  let name = entry.name else { continue }
            let movie = Movie(id:id,type:type,name:name,poster:entry.poster,background:nil,description:nil,releaseInfo:nil)
            if entry.temp != true { saved.append(movie) }
            if let state = entry.state, let offset = state.timeOffset, let duration = state.duration,
               offset > 0, offset < duration * 0.9 {
                let stamp = state.lastWatched.flatMap { date.date(from:$0) ?? seconds.date(from:$0) }
                progress[id] = ProgressEntry(content_id:id,video_id:state.video_id,position:offset,duration:duration,
                    last_watched:(stamp?.timeIntervalSince1970 ?? 0)*1000,content_type:type)
                recent.append(movie)
            }
        }
        return Account(profile:Profile(profile_index:1,name:"Stremio",uses_primary_addons:nil),
                       sources:sources,saved:saved,progress:progress,recent:recent)
    }
}

@main
struct MarqueeApp: App {
    @AppStorage("activeProvider") private var active = Provider.nuvio.rawValue
    @State private var accounts: [Provider:Account] = [:]
    @State private var choosing = false
    @State private var restoring = true
    @State private var storageError = false
    @State private var unavailable = false
    @State private var committing = false
    @State private var pending: Task<Void,Never>?
    private var provider: Provider { Provider(rawValue:active) ?? .nuvio }

    var body: some Scene {
        WindowGroup {
            Group {
                if ProcessInfo.processInfo.arguments.contains("-apple-scrub") {
                    AppleScrubSample()
                } else if restoring { ProgressView() }
                else if unavailable {
                    VStack(spacing:16) {
                        Text("Keychain unavailable. Unlock this device and try again.")
                        Button("Retry") { restoring = true }
                    }
                }
                else if !choosing, let current = accounts[provider] {
                    library(current,provider)
                } else {
                    Connect(accounts:accounts,connected:activate)
                }
            }
            .disabled(committing)
            .preferredColorScheme(.dark)
            .tint(.red)
            .task(id:restoring) {
                guard restoring, !ProcessInfo.processInfo.arguments.contains("-apple-scrub") else { return }
                do { try await Smoke.checkLayout("launch") } catch { return }
                do {
                    for source in Provider.allCases {
                        accounts[source] = try await Vault.shared.load(source)
                    }
                    unavailable = false
                } catch { unavailable = true; storageError = true }
                restoring = false
            }
            .alert("Could not access the saved profile",isPresented:$storageError) {
                Button("OK",role:.cancel) {}
            } message: { Text("Check that this device is unlocked and the app can use Keychain. No account was switched.") }
        }
    }

    @MainActor private func library(_ current:Account,_ source:Provider) -> some View {
        Library(account:Binding(get:{ accounts[source] ?? current },set:{ value in
            guard source == provider, !choosing, !committing else { return }
            accounts[source] = value
            persist(value,source,transition:false)
        }),provider:source,switchAccount:{ choosing = true },disconnect:{
            persist(nil,source,transition:true)
        }).id(source)
    }

    private func activate(_ source:Provider,_ value:Account) {
        guard !committing else { return }
        if accounts[source] != nil {
            active = source.rawValue
            choosing = false
        } else { persist(value,source,transition:true) }
    }

    private func persist(_ value:Account?,_ source:Provider,transition:Bool) {
        if transition { committing = true }
        let previous = pending
        pending = Task { @MainActor in
            await previous?.value
            defer { if transition { committing = false } }
            do {
                try await Vault.shared.save(value,source)
                if Smoke.enabled, let position = value?.progress["signal"]?.position, position >= 65000 {
                    Smoke.log("SAVED " + String(position))
                }
                if transition {
                    accounts[source] = value
                    active = source.rawValue
                    choosing = value == nil
                }
            } catch { storageError = true }
        }
    }
}

struct Connect: View {
    let accounts: [Provider:Account]
    var connected: (Provider,Account) -> Void
    @State private var ticket: Ticket?
    @State private var profiles: [Profile] = []
    @State private var locked = Set<Int>()
    @State private var selected: Profile?
    @State private var pin = ""
    @State private var busy = false
    @State private var message = ""
    @State private var attempt = 0
    @State private var challenge: AccountLink.Challenge?
    @State private var linking = false

    private func chooseProvider(_ source:Provider) {
        message = ""
        if let saved = accounts[source] { connected(source,saved) }
        else if source == .stremio { linking = true }
        else { attempt += 1 }
    }

    private var providers: some View {
        VStack(spacing:14) {
            Text("Choose an account").font(.title2.bold())
            ForEach(Provider.allCases,id:\.self) { source in
                Button { chooseProvider(source) } label: {
                    HStack {
                        Image(systemName:accounts[source] == nil ? "plus.circle" : "person.crop.circle.fill")
                        Text(accounts[source] == nil ? "Connect " + source.rawValue : "Open " + source.rawValue)
                        Spacer()
                        Image(systemName:"chevron.right")
                    }.frame(minHeight:42)
                }.buttonStyle(.bordered)
            }
            Text("Each service keeps a separate local copy of its add-ons, list and progress. Changes stay on this device. Saved profiles open without a PIN.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    @State private var didReject = false
    private func linkAccount() async {
        let client = AccountLink()
        if Smoke.importing && !didReject { await client.reject() }
        do {
            let code = try await client.begin()
            try Task.checkCancellation()
            guard linking else { return }
            challenge = code
            if Smoke.importing {
                guard code.approval.host == "link.stremio.com" else { Smoke.log("FAIL approval-origin"); return }
                try await Smoke.stage(didReject ? "provider-retry" : "provider-code")
            }
            let snapshot = try await client.finish(code)
            try Task.checkCancellation()
            guard linking else { return }
            challenge = nil
            linking = false
            connected(.stremio,snapshot)
        } catch {
            guard !Task.isCancelled else { return }
            challenge = nil
            linking = false
            if Smoke.importing {
                if didReject { Smoke.log("FAIL second-link") }
                didReject = true
            }
            message = "Couldn’t link Stremio. Start again with a new code. Your saved accounts are unchanged."
        }
    }


    var body: some View {
        ZStack {
            LinearGradient(colors:[.red.opacity(0.32),.black,.black],startPoint:.topLeading,endPoint:.bottomTrailing)
                .ignoresSafeArea()
            ScrollView {
                VStack(spacing:22) {
                    Image(systemName:"play.rectangle.fill").font(.system(size:54)).foregroundStyle(.red)
                    Text("Marquee").font(.largeTitle.bold())
                    if !profiles.isEmpty {
                        Text("Who’s watching?").font(.title2.bold())
                        ForEach(profiles) { profile in
                            Button {
                                if locked.contains(profile.id) { selected = profile }
                                else { choose(profile,nil) }
                            } label: {
                                Label(profile.name,systemImage:locked.contains(profile.id) ? "lock.fill" : "person.circle")
                                    .frame(maxWidth:.infinity)
                            }.buttonStyle(.bordered).disabled(busy)
                        }
                        Text("Your add-ons, list and progress will be copied to this device. Changes stay on this device.")
                            .foregroundStyle(.secondary)
                        if busy { ProgressView() }
                    } else if let ticket {
                        Text("Synthetic activation code").foregroundStyle(.secondary)
                        Text(ticket.user_code).font(.system(.largeTitle,design:.monospaced).bold()).textSelection(.enabled)
                        Text("Simulation • auto-approval")
                    } else if linking {
                        if let challenge {
                            Text("Synthetic provider code")
                            Text(challenge.code).font(.system(.largeTitle,design:.monospaced).bold()).privacySensitive()
                            Text("Simulation only • no external approval")
                            Text("Approve only your own code. Return here to import the main profile.").foregroundStyle(.secondary)
                        } else { ProgressView() }
                        Button("Cancel") { linking = false; challenge = nil }
                    } else if busy { ProgressView() }
                    else { providers }
                    if !message.isEmpty { Text(message) }
                    if ticket != nil || !profiles.isEmpty {
                        Button("Back to accounts") { profiles = []; ticket = nil; attempt = 0; message = "" }.disabled(busy)
                    }
                }.padding(.horizontal,28).padding(.top,70).frame(maxWidth:520).frame(maxWidth:.infinity)
            }
        }
        .multilineTextAlignment(.center)
        .task(id:linking) { if linking { await linkAccount() } }
        .task(id:didReject) {
            guard didReject && Smoke.importing else { return }
            do {
                guard try await Vault.shared.load(.stremio) == nil, accounts[.nuvio] != nil else {
                    Smoke.log("FAIL partial-import"); return
                }
                try await Smoke.stage("provider-rejected")
                Smoke.log("PASS rejected-link")
                chooseProvider(.stremio)
            } catch { Smoke.log("FAIL rejected-link") }
        }
        .task(id:attempt) {
            if Smoke.importing || Smoke.reopening {
                guard accounts[.nuvio] != nil else { Smoke.log("FAIL lost-original"); return }
                do { try await Smoke.stage("chooser") } catch { return }
                chooseProvider(Smoke.importing ? .stremio : .nuvio)
                return
            }
            if Smoke.enabled && attempt == 0 && !Smoke.restore {
                do {
                    try await Smoke.stage("onboarding")
                } catch { return }
                chooseProvider(.nuvio)
                return
            }
            guard attempt > 0 else { return }
            busy = true
            message = ""
            do {
                let code = try await API.shared.begin()
                try Task.checkCancellation()
                ticket = code
                if Smoke.enabled {
                    guard code.user_code == "TEST-1234" else { Smoke.log("FAIL ticket"); return }
                    try await Smoke.stage("activation")
                }
                busy = false
                let result = try await API.shared.waitForApproval(code)
                try Task.checkCancellation()
                profiles = result.0
                locked = result.1
                ticket = nil
                if Smoke.enabled {
                    guard profiles.map({ $0.name }) == ["Guest", "Studio"],
                          let studio = profiles.last, locked == Set([studio.id]) else {
                        Smoke.log("FAIL profiles"); return
                    }
                    try await Smoke.stage("profiles")
                    do {
                        _ = try await API.shared.load(studio, pin: "0000")
                        Smoke.log("FAIL wrong-pin-accepted")
                        return
                    } catch let error as URLError where error.code == .userAuthenticationRequired {
                        Smoke.log("PASS wrong-pin-rejected")
                    }
                    choose(studio, "1234")
                }
            } catch {
                Smoke.log("FAIL activation-or-pin")
                guard !Task.isCancelled else { return }
                ticket = nil
                busy = false
                message = "The code expired or Nuvio could not be reached. Please try again."
            }
        }
        .alert("Profile PIN",isPresented:Binding(get:{ selected != nil },set:{ if !$0 { selected = nil } })) {
            SecureField("PIN",text:$pin).keyboardType(.numberPad)
            Button("Unlock") { if let selected { choose(selected,pin) }; pin = "" }
            Button("Cancel",role:.cancel) { pin = "" }
        }
    }
    func choose(_ profile:Profile,_ pin:String?) {
        busy = true
        message = ""
        Task {
            defer { busy = false }
            do { connected(.nuvio,try await API.shared.load(profile,pin:pin)) }
            catch { Smoke.log("FAIL profile-load"); message = "Could not open this profile. Check your PIN and connection." }
        }
    }
}

struct Artwork: View {
    let address: String?
    let title: String
    var body: some View {
        GeometryReader { geo in
            AsyncImage(url:URL(string:address ?? "")) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                ZStack { Color.secondary.opacity(0.15); Text(title).font(.headline).padding() }
            }.frame(width:geo.size.width,height:geo.size.height).clipped()
        }
    }
}

private struct PlayerSettings: View {
    @AppStorage("player.useAVKit") private var native = true
    @AppStorage("player.audio") private var audio = ""
    @AppStorage("player.captions") private var captions = ""

    var body: some View {
        Form {
            Section("Player") {
                Picker("Controls",selection:$native) {
                    Text("Apple").tag(true)
                    Text("Marquee").tag(false)
                }.pickerStyle(.segmented)
                Text(native ? "Use the system timeline and Picture in Picture where available." :
                        "Double tap either side to skip ten seconds. Hold while playing for 2× speed.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            Section("Languages") {
                LabeledContent("Audio",value:audio.isEmpty ? "Prefer English" : "Manual choice")
                LabeledContent("Subtitles",value:captions.isEmpty ? "Automatic" : captions == "off" ? "Off" : "Manual choice")
                Button("Reset language choices") { audio = ""; captions = "" }
                    .disabled(audio.isEmpty && captions.isEmpty)
                Text("Use Audio in the player to choose a track. Automatic subtitles prefer English for other languages and forced captions for English audio.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }.navigationTitle("Playback")
    }
}

private struct LibrarySettings: View {
    let account: Account
    let capabilities: [Int:String]
    let health: [String]
    let provider: Provider
    let switchAccount: () -> Void
    let disconnect: () -> Void
    @State private var confirm = false
    @State private var navigated = false
    @State private var profileOpen = false
    @State private var addonsOpen = false

    var body: some View {
        NavigationStack {
            Form {
                NavigationLink(isActive:$profileOpen) {
                    Form {
                        Section(provider.rawValue) {
                            Text(account.profile.name)
                            Button("Switch or add account",action:switchAccount)
                            Text("Switching keeps the current profile on this device. To replace it with a different profile from this service, disconnect first.")
                                .font(.footnote).foregroundStyle(.secondary)
                            Button("Disconnect " + provider.rawValue,role:.destructive) { confirm = true }
                        }
                    }.navigationTitle("Profile")
                    .onAppear { Smoke.mark("profile-visible") }
                    .confirmationDialog("Remove only the saved \(provider.rawValue) profile, including its local list, channels and progress?",isPresented:$confirm,titleVisibility:.visible) {
                        Button("Disconnect",role:.destructive,action:disconnect)
                    }
                } label: {
                    LabeledContent { Text(account.profile.name) } label: { Label("Profile",systemImage:"person.crop.circle") }
                }
                NavigationLink(isActive:$addonsOpen) {
                    Form {
                        Section("Enabled add-ons") {
                            if account.sources.isEmpty { Text("No enabled add-ons") }
                            ForEach(account.sources.indices,id:\.self) { i in
                                VStack(alignment:.leading,spacing:5) {
                                    Text(account.sources[i].safeName ?? "Add-on \(i+1)")
                                    Text(capabilities[i] ?? "Reading capabilities…").font(.caption.weight(.medium))
                                    Text(health.indices.contains(i) ? health[i] : "No title checked yet")
                                        .font(.footnote).foregroundStyle(.secondary)
                                }
                            }
                        }
                        Text("Only the latest title or episode lookup is shown. A returned link may still fail during playback.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }.navigationTitle("Add-ons")
                    .onAppear { Smoke.mark("addons-visible") }
                } label: {
                    LabeledContent { Text("\(account.sources.count) enabled") } label: { Label("Add-ons",systemImage:"puzzlepiece.extension") }
                }
                NavigationLink { SourceDefaults() } label: { Label("Sources",systemImage:"line.3.horizontal.decrease.circle") }
                NavigationLink { PlayerSettings() } label: { Label("Playback",systemImage:"play.rectangle") }
            }.navigationTitle("Settings")
            .task {
                guard Smoke.enabled, !Smoke.restore, !Smoke.importing, !Smoke.reopening, !navigated else { return }
                navigated = true
                Task { @MainActor in
                    try await Smoke.wait("settings-selected")
                    try await Smoke.stage("settings")
                    profileOpen = true
                    try await Smoke.wait("profile-visible",seconds:10)
                    try await Smoke.stage("profile")
                    profileOpen = false
                    try await Task.sleep(for:.seconds(1))
                    addonsOpen = true
                    try await Smoke.wait("addons-visible",seconds:10)
                    try await Smoke.stage("addons")
                    addonsOpen = false
                }
            }
        }
    }
}

struct Library: View {
    @Environment(\.horizontalSizeClass) private var widthClass
    @Binding var account: Account
    let provider: Provider
    let switchAccount: () -> Void
    let disconnect: () -> Void
    @State private var shelves: [Shelf] = []
    @State private var recent: [Movie] = []
    @State private var detail: Movie?
    @State private var search = ""
    @State private var results: [Movie] = []
    @State private var notice = ""
    @State private var channel = ""
    @State private var address = ""
    @State private var live: Stream?
    @State private var selectedTab = 0
    @State private var capabilities = [Int:String]()
    @State private var health: [String] = []
    @State private var searching = false

    var body: some View {
        TabView(selection:$selectedTab) {
            NavigationStack {
                ScrollView {
                    if let hero = shelves.first?.movies.first {
                        Button { detail = hero } label: {
                            ZStack(alignment:.bottomLeading) {
                                Artwork(address:hero.background ?? hero.poster,title:hero.name)
                                LinearGradient(colors:[.clear,.black.opacity(0.9)],startPoint:.center,endPoint:.bottom)
                                VStack(alignment:.leading,spacing:10) {
                                    Text(hero.name).font(.largeTitle.bold())
                                    Label("Play",systemImage:"play.fill").padding(.horizontal,28)
                                        .padding(.vertical,10).background(.red,in:Capsule())
                                }.padding()
                            }.frame(height:widthClass == .regular ? 420 : 335).frame(maxWidth:1060)
                        }.buttonStyle(.plain)
                    }
                    if !notice.isEmpty { Text(notice).foregroundStyle(.secondary).padding() }
                    if !recent.isEmpty { rail("Continue Watching",recent) }
                    ForEach(shelves) { row in rail(row.name,row.movies) }
                }.navigationTitle("Marquee").refreshable { await load() }
            }.tabItem { Label("Home",systemImage:"house.fill") }.tag(0)
            NavigationStack {
                ScrollView {
                    if searching { ProgressView() }
                    else if !search.isEmpty && results.isEmpty { Text("No results. Check the title or connection.") }
                    grid(results)
                }.navigationTitle("Search").searchable(text:$search,prompt:"Movies and series")
                .task(id:search) {
                    results = []
                    searching = !search.isEmpty
                    guard !search.isEmpty else { return }
                    do {
                        try await Task.sleep(for:.milliseconds(350))
                        async let movies = API.shared.catalog("movie",search:search)
                        async let shows = API.shared.catalog("series",search:search)
                        let found = (try? await movies) ?? []
                        let more = (try? await shows) ?? []
                        guard !Task.isCancelled else { return }
                        results = found + more
                    } catch { return }
                    searching = false
                }
            }.tabItem { Label("Search",systemImage:"magnifyingglass") }.tag(1)
            Text("Disabled for synthetic data").tabItem { Label("Live TV",systemImage:"tv") }.tag(2)
            NavigationStack {
                ScrollView { grid(account.saved) }.navigationTitle("My List")
            }.tabItem { Label("My List",systemImage:"bookmark.fill") }.tag(3)
            LibrarySettings(account:account,capabilities:capabilities,health:health,provider:provider,switchAccount:switchAccount,disconnect:disconnect)
                .tabItem { Label("Settings",systemImage:"gearshape") }.tag(4)
        }
        .task {
            await load()
            guard Smoke.enabled else { return }
            if Smoke.importing || Smoke.reopening {
                await providerCheck()
                return
            }
            guard account.profile.name == "Studio", account.sources.compactMap({ $0.name }) == ["Lab"],
                  account.sources.count == 1, account.saved.first?.id == "signal",
                  recent.first?.id == "signal", let position = account.progress["signal"]?.position,
                  shelves.first?.name == "Popular Movies",
                  let movie = shelves.first(where: { $0.name == "Samples" })?.movies.first,
                  movie.id == "signal" else { Smoke.log("FAIL profile-or-catalog"); return }
            if Smoke.restore {
                Smoke.log("RESTORED " + String(position))
                guard position >= 65000 else { Smoke.log("FAIL stale-progress"); return }
            } else if position != 60000 { Smoke.log("FAIL initial-progress"); return }
            Smoke.log("PASS profile-library-catalog")
            do {
                try await Smoke.stage("home")
                if !Smoke.restore {
                    selectedTab = 4
                    Smoke.mark("settings-selected")
                    try await Smoke.wait("addons",seconds:125)
                    selectedTab = 0
                    try await Task.sleep(for:.seconds(1))
                }
                if !Smoke.restore {
                    selectedTab = 1
                    search = "Signal"
                    for _ in 0..<100 {
                        if !searching && results.first?.id == movie.id { break }
                        try await Task.sleep(for:.milliseconds(100))
                    }
                    guard !searching, results.first?.id == movie.id else { Smoke.log("FAIL search-ui"); return }
                    try await Smoke.stage("search")
                    selectedTab = 0
                    try await Task.sleep(for:.milliseconds(500))
                }
                let matches = try await API.shared.catalog("movie", search: "Signal")
                guard matches.first?.id == movie.id else { Smoke.log("FAIL search"); return }
                Smoke.log("PASS search-response")
                detail = movie
            } catch { Smoke.log("FAIL catalog-navigation") }
        }
        .sheet(item:$detail,onDismiss:{ recent = account.recent }) { movie in
            Details(movie:movie,account:$account,health:$health).presentationDragIndicator(.visible)
        }
        .fullScreenCover(item:$live) { stream in
            Player(stream:stream,title:stream.label,start:0) { _,_ in }
        }
    }
    private func providerCheck() async {
        do {
            guard let original = try await Vault.shared.load(.nuvio),
                  original.profile.name == "Studio", (original.progress["signal"]?.position ?? 0) >= 65000 else {
                Smoke.log("FAIL original-profile"); return
            }
            if provider == .nuvio {
                if Smoke.importing { switchAccount(); return }
                guard try await Vault.shared.load(.stremio) == nil else { Smoke.log("FAIL disconnect"); return }
                Smoke.log("PASS isolated-disconnect")
                return
            }
            guard let second = try await Vault.shared.load(.stremio),
                  second.sources.count == 1, second.sources.first?.name == "Studio Sample",
                  account.saved.map({ $0.id }) == ["signal"], account.progress["signal"]?.position == 15000,
                  !String(decoding:try JSONEncoder().encode(second),as:UTF8.self).contains("sample-session-only")
            else { Smoke.log("FAIL provider-snapshot"); return }
            try await Smoke.stage("linked-home")
            if Smoke.reopening {
                Smoke.log("PASS provider-restored")
                disconnect()
            } else { Smoke.log("PASS provider-import") }
        } catch { Smoke.log("FAIL provider-storage") }
    }

    func rail(_ name:String,_ items:[Movie]) -> some View {
        VStack(alignment:.leading) {
            Text(name).font(.title2.bold()).padding(.horizontal)
            ScrollView(.horizontal,showsIndicators:false) {
                LazyHStack(spacing:12) {
                    ForEach(items) { movie in card(movie).frame(width:widthClass == .regular ? 156 : 122) }
                }.padding(.horizontal)
            }
        }.padding(.vertical,8)
    }
    func grid(_ items:[Movie]) -> some View {
        LazyVGrid(columns:[GridItem(.adaptive(minimum:widthClass == .regular ? 145 : 100,maximum:210))]) {
            ForEach(items) { movie in card(movie) }
        }.padding()
    }
    func card(_ movie:Movie) -> some View {
        Button { detail = movie } label: {
            Artwork(address:movie.poster,title:movie.name).aspectRatio(2.0/3,contentMode:.fit)
                .clipShape(RoundedRectangle(cornerRadius:10))
        }.buttonStyle(.plain).accessibilityLabel(movie.name)
    }
    func load() async {
        notice = "Loading catalogs…"
        var rows: [Shelf] = []
        for type in ["movie","series"] {
            if let movies = try? await API.shared.catalog(type), !movies.isEmpty {
                rows.append(Shelf(name:type == "movie" ? "Popular Movies" : "Popular Series",movies:movies))
                shelves = rows
            }
        }
        notice = account.sources.isEmpty ? "No enabled add-ons on this profile." : ""
        let sources = account.sources
        await withTaskGroup(of:(Int,[Shelf],String).self) { group in
            for (i,source) in sources.enumerated() {
                group.addTask {
                    do {
                        let (extra,labels) = try await API.shared.shelves(source)
                        return (i,extra,labels)
                    } catch { return (i,[],"Couldn’t read capabilities") }
                }
            }
            for await (i,extra,labels) in group {
                capabilities[i] = labels
                rows += extra
                shelves = rows
            }
        }
        if rows.isEmpty { notice = "No catalogs available. Pull down to retry." }
        let entries = account.progress.values.sorted { ($0.last_watched ?? 0) > ($1.last_watched ?? 0) }
        var watched: [Movie] = []
        for entry in entries.prefix(20) {
            if let movie = (account.recent + account.saved).first(where:{ $0.id == entry.content_id }) {
                watched.append(movie)
            } else if let movie = try? await API.shared.info(entry.content_type ?? "movie",entry.content_id) {
                watched.append(movie)
            }
            if Task.isCancelled { return }
            recent = watched
        }
        if !watched.isEmpty { account.recent = watched }
    }
}

private enum SourceOrder:String,CaseIterable {
    case smallest = "Smallest first", largest = "Largest first", original = "Original order"
}

fileprivate struct SourceFilter: Codable, Equatable {
    static let groups = ["From","Edition","Source","Resolution","Picture","Sound"]
    var tokens = [String:Set<String>]()
    var active: [String] { Self.groups.filter { tokens[$0]?.isEmpty == false } }
    mutating func toggle(_ group:String,_ value:String) {
        if tokens[group,default:[]].remove(value) == nil { tokens[group,default:[]].insert(value) }
    }
    func apply(_ rows:[Stream],_ order:SourceOrder) -> [Stream] {
        let groups = active
        let filtered = rows.filter { row in
            groups.allSatisfy { group in
                guard let value = row.facets[group] else { return false }
                return tokens[group]?.contains(value) == true
            }
        }
        if order == .original { return filtered }
        return filtered.sorted { a,b in
            guard let x = a.byteCount else { return false }
            guard let y = b.byteCount else { return true }
            return order == .smallest ? x < y : x > y
        }
    }
}

private struct SourceDefaults:View {
    @AppStorage("sourceResolution") var resolution = "All"
    @AppStorage("sourceDV") var dv = false
    @AppStorage("sourceAtmos") var atmos = false
    @AppStorage("sourceOrder") var order = SourceOrder.smallest
    var body: some View {
        Form {
            Picker("Order",selection:$order) {
                ForEach(SourceOrder.allCases,id:\.self) { Text($0.rawValue) }
            }
            Section("Starting filters for new titles") {
                Picker("Resolution",selection:$resolution) {
                    ForEach(["All","4K","1080p","720p"],id:\.self) { Text($0) }
                }
                Toggle("Dolby Vision",isOn:$dv)
                Toggle("Atmos",isOn:$atmos)
                Text("Each film or series remembers its own changes. If the starting filters match nothing, all sources appear.").font(.footnote)
            }
        }.navigationTitle("Sources")
    }
}

private struct SourceCard: View {
    let stream: Stream
    let play: () -> Void
    @Environment(\.dynamicTypeSize) private var textSize

    private var tile:some View {
        VStack(spacing:4) {
            Text(stream.quality ?? "Unknown").font(.subheadline.bold().monospacedDigit())
            if let picture = stream.picture {
                Text(picture).font(.caption2.bold()).foregroundStyle(.black)
                    .padding(.horizontal,6).padding(.vertical,2)
                    .background(picture == "DV" ? Color.yellow : (picture == "SDR" ? Color.gray : Color.mint),in:Capsule())
            }
            if let audio = stream.sound { Text(audio).font(.caption2).foregroundStyle(.secondary) }
        }.multilineTextAlignment(.center).padding(6).frame(width:textSize.isAccessibilitySize ? nil : 88)
            .background(.black.opacity(0.48),in:RoundedRectangle(cornerRadius:6))
    }

    private var header:some View {
        HStack(alignment:.top,spacing:5) {
            if stream.instant { Image(systemName:"bolt.fill").foregroundStyle(.yellow) }
            let tags = stream.badges + [stream.codec,stream.format.isEmpty ? nil : stream.format].compactMap { $0 }
            ViewThatFits(in:.horizontal) {
                HStack(spacing:4) {
                    ForEach(tags,id:\.self) { tag in
                        Text(tag).padding(.horizontal,4).padding(.vertical,2)
                            .background(.white.opacity(0.12),in:RoundedRectangle(cornerRadius:4))
                    }
                }.fixedSize()
                Text(tags.joined(separator:" · "))
            }.font(.caption2.bold())
            Spacer(minLength:0)
            Text(stream.size ?? "Size unknown").font(.caption.weight(.medium)).layoutPriority(1)
        }
    }

    private var footer: some View {
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment:.leading)) : AnyLayout(HStackLayout(spacing:5))
        return layout {
            if let time = stream.runtime {
                Label(time,systemImage:"timer").foregroundStyle(Color(red:1,green:0.78,blue:0.62))
            }
            Text([stream.languages,stream.rate ?? ""].filter { !$0.isEmpty }.joined(separator:" · "))
                .foregroundStyle(.secondary).frame(maxWidth:.infinity,alignment:.leading)
            Text(stream.label.uppercased()).font(.caption2.bold()).padding(.horizontal,6).padding(.vertical,3)
                .background(Color.indigo.opacity(0.65),in:RoundedRectangle(cornerRadius:4))
        }.font(.caption)
    }

    var body: some View {
        Button(action:play) {
            let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment:.leading)) : AnyLayout(HStackLayout(spacing:10))
            layout {
                tile
                VStack(alignment:.leading,spacing:5) {
                    header
                    Text(verbatim:stream.file.isEmpty ? "Unnamed media" : stream.file).font(.subheadline)
                        .fixedSize(horizontal:false,vertical:true)
                    footer
                    if stream.extraHeaders { Text("Some requested headers aren’t supported").font(.caption).foregroundStyle(.orange) }
                }
            }.frame(maxWidth:.infinity,minHeight:48,alignment:.leading).padding(8)
                .background(Color(red:0.07,green:0.10,blue:0.17),in:RoundedRectangle(cornerRadius:10))
                .contentShape(Rectangle())
        }.buttonStyle(.plain).multilineTextAlignment(.leading).accessibilityLabel("Play " + stream.summary)
    }
}

private struct SourceList:View {
    let rows:[Stream]
    @Binding var saved:SourceFilter?
    let play:(Stream)->Void
    @AppStorage("sourceResolution") private var resolution = "All"
    @AppStorage("sourceDV") private var dv = false
    @AppStorage("sourceAtmos") private var atmos = false
    @AppStorage("sourceOrder") private var order = SourceOrder.smallest
    @State private var selection = SourceFilter()
    @State private var options = [String:[String]]()
    @State private var results = [Stream]()
    @State private var editing = false
    @State private var ready = false

    private struct Query:Equatable {
        let filter:SourceFilter
        let order:SourceOrder
        let ready:Bool
    }
    private func chip(_ group:String,_ value:String,removable:Bool = false) -> some View {
        let checked = selection.tokens[group]?.contains(value) == true
        return Button {
            selection.toggle(group,value)
            saved = selection
        } label: {
            HStack(spacing:4) {
                if checked { Image(systemName:removable ? "xmark" : "checkmark") }
                Text(verbatim:value)
            }.font(.subheadline.weight(.medium)).padding(.horizontal,12).padding(.vertical,7)
                .background(checked ? Color.indigo : Color.secondary.opacity(0.18),in:Capsule())
                .frame(minHeight:44)
        }.buttonStyle(.plain).accessibilityAddTraits(checked ? .isSelected : [])
            .accessibilityHint(removable ? "Remove filter" : "Toggle filter")
    }

    private func clear() { selection = SourceFilter(); saved = selection }

    private func checkFilters() async {
        guard Smoke.enabled, rows.count == 2 else { return }
        do {
            if Smoke.restore {
                guard selection.tokens["Resolution"] == Set(["1080p"]), order == .largest else {
                    Smoke.log("FAIL filter-restore"); return
                }
                Smoke.log("PASS filter-restore")
                return
            }
            var tiny = Stream(url:rows[0].url,label:"Lab B")
            tiny.describe("720p WEBRip 256 MiB SDR DTS-HD",bytes:nil)
            var bigger = Stream(url:rows[0].url,label:"Lab B")
            bigger.describe("1.5 GB",bytes:nil)
            let unknown = Stream(url:rows[0].url,label:"Lab C")
            let sample = [unknown,bigger,tiny,rows[1],rows[0],tiny]
            let blank = SourceFilter()
            guard tiny.byteCount == 268435456, bigger.byteCount == 1500000000,
                  blank.apply(sample,.smallest).map({$0.id}) == [tiny.id,tiny.id,bigger.id,rows[0].id,rows[1].id,unknown.id],
                  blank.apply(sample,.largest).last?.id == unknown.id,
                  blank.apply(sample,.original).map({$0.id}) == sample.map({$0.id}),
                  rows[0].file.hasPrefix("Signal.Theatrical"), rows[0].rate != nil,
                  Stream.display("x%3Ftoken%3Dprivate").isEmpty, Stream.display("Bearer private").isEmpty,
                  Stream.display("https://fixture.invalid/private").isEmpty else { Smoke.log("FAIL sizes-or-card"); return }
            var test = SourceFilter()
            for (group,value) in [("From","Lab"),("Edition","Extended"),("Source","Blu-ray"),("Resolution","4K"),("Picture","Dolby Vision"),("Sound","Atmos")] {
                test.toggle(group,value)
            }
            guard test.apply(sample,.original).map({$0.id}) == [rows[1].id] else { Smoke.log("FAIL tokens"); return }
            test.toggle("From","Lab")
            test.toggle("From","Lab B")
            guard test.apply(sample,.original).isEmpty else { Smoke.log("FAIL empty"); return }
            test = SourceFilter()
            test.toggle("Resolution","4K")
            test.toggle("Resolution","1080p")
            guard test.apply(sample,.original).count == 2 else { Smoke.log("FAIL multiple"); return }
            try await Smoke.wait("diagnostics-closed")
            editing = true
            try await Smoke.wait("filters-visible",seconds:10)
            try await Smoke.stage("filters")
            editing = false
            order = .largest
            test.toggle("Resolution","4K")
            selection = test
            saved = test
            try await Task.sleep(for:.milliseconds(500))
            guard results.map({$0.id}) == [rows[0].id] else { Smoke.log("FAIL visible-filter"); return }
            try await Smoke.wait("filters-closed",seconds:10)
            Smoke.log("PASS source-filters")
            Smoke.mark("filters-done")
        } catch { Smoke.log("FAIL filter-cancelled") }
    }

    private var sheet:some View {
        NavigationStack {
            List {
                ForEach(SourceFilter.groups,id:\.self) { group in
                    let values = options[group,default:[]]
                    if !values.isEmpty {
                        Section(group) {
                            LazyVGrid(columns:[GridItem(.adaptive(minimum:128),alignment:.leading)],alignment:.leading,spacing:3) {
                                ForEach(values,id:\.self) { value in chip(group,value) }
                            }
                        }
                    }
                }
            }.navigationTitle("Filter sources").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement:.cancellationAction) { Button("Clear",action:clear) }
                    ToolbarItem(placement:.confirmationAction) { Button("Show \(results.count)") { editing = false } }
                }
        }
    }

    var body:some View {
        VStack(alignment:.leading,spacing:6) {
            HStack {
                Button { editing = true } label: { Label("Filters",systemImage:"line.3.horizontal.decrease.circle") }
                Spacer()
                Menu {
                    Picker("Sort by",selection:$order) {
                        ForEach(SourceOrder.allCases,id:\.self) { Text($0.rawValue).tag($0) }
                    }
                } label: { Label(order.rawValue,systemImage:"arrow.up.arrow.down") }
            }.frame(minHeight:44)
            ScrollView(.horizontal,showsIndicators:false) {
                HStack {
                    Button("All",action:clear).frame(minWidth:44,minHeight:44)
                    ForEach(options["Resolution",default:[]],id:\.self) { value in chip("Resolution",value) }
                    ForEach(selection.active.filter { $0 != "Resolution" },id:\.self) { group in
                        ForEach(selection.tokens[group,default:[]].sorted(),id:\.self) { value in
                            chip(group,value,removable:true)
                        }
                    }
                }
            }
            if ready && results.isEmpty {
                Button("No matches · Clear filters",action:clear).frame(minHeight:44)
            }
            LazyVStack(spacing:8) {
                ForEach(results) { source in SourceCard(stream:source) { play(source) } }
            }
        }
        .sheet(isPresented:$editing,onDismiss:{ Smoke.mark("filters-closed") }) {
            sheet.onAppear { Smoke.mark("filters-visible") }
        }
        .task {
            var start = saved ?? SourceFilter()
            if saved == nil {
                if resolution != "All" { start.toggle("Resolution",resolution) }
                if dv { start.toggle("Picture","Dolby Vision") }
                if atmos { start.toggle("Sound","Atmos") }
            }
            let initial = start
            let input = rows
            let setup = await Task.detached { () -> (SourceFilter,[String:[String]]) in
                var available = [String:[String]]()
                let filter = initial.apply(input,.original).isEmpty ? SourceFilter() : initial
                for group in SourceFilter.groups {
                    var values = Set(input.compactMap { $0.facets[group] })
                    values.formUnion(filter.tokens[group,default:[]])
                    available[group] = group == "Resolution" ? ["4K","1080p","720p","Other / Unknown"].filter { values.contains($0) } : values.sorted()
                }
                return (filter,available)
            }.value
            guard !Task.isCancelled else { return }
            selection = setup.0
            options = setup.1
            ready = true
            await checkFilters()
        }
        .task(id:Query(filter:selection,order:order,ready:ready)) {
            guard ready else { return }
            let input = rows, filter = selection, sort = order
            let output = await Task.detached { filter.apply(input,sort) }.value
            if !Task.isCancelled {
                results = output
                if Smoke.enabled && !output.isEmpty { Smoke.mark("rows-ready") }
            }
        }
    }
}

// Compare the entire process lifetime. Never reset counts between task launches.
private func verifyDispatch(_ counts:[String:Int],_ excluded:[String],_ reasons:[String],_ rows:Int,
                            _ controls:[String],_ outcomes:[String],_ controlRows:Int) -> Bool {
    let expected = ["","missing","broken","empty","timeout","mixed"] + controls
    var valid = rows == 0 && reasons.count == 12 && excluded.count == 12 &&
        controls.count == 3 && outcomes.count == 3 && controlRows == 0
    Smoke.log("DISPATCH excluded rows=\(rows)/0 outcomes=\(reasons.count)/12")
    Smoke.log("DISPATCH control rows=\(controlRows)/0 outcomes=\(outcomes.count)/3")
    for (index,name) in controls.enumerated() {
        let empty = outcomes.indices.contains(index) && outcomes[index].hasPrefix("No matches")
        Smoke.log("DISPATCH \(name) empty=\(empty)/true")
        if !empty { valid = false }
    }
    for (index,name) in excluded.enumerated() {
        let reason = reasons.indices.contains(index) ? reasons[index] : ""
        let actual = reason.hasPrefix("Not applicable.") ? "skip" :
            (reason.hasPrefix("Manifest unavailable.") ? "manifest-error" : "unexpected")
        let wanted = name == "badmanifest" ? "manifest-error" : "skip"
        let calls = counts["/"+name+"/stream/movie/signal.json",default:0]
        Smoke.log("DISPATCH \(name) outcome=\(actual)/\(wanted) delta=\(calls)/0")
        if actual != wanted || calls != 0 { valid = false }
    }
    for name in expected {
        let path = (name.isEmpty ? "" : "/"+name) + "/stream/movie/signal.json"
        let calls = counts[path,default:0]
        let label = name.isEmpty ? "selected" : name
        Smoke.log("DISPATCH \(label) delta=\(calls)/1")
        if calls != 1 { valid = false }
    }
    let total = counts.values.reduce(0,+)
    Smoke.log("DISPATCH total=\(total)/\(expected.count)")
    return valid && total == expected.count
}

struct Details: View {
    let movie: Movie
    @Binding var account: Account
    @Binding var health: [String]
    @State private var showReport = false
    @State private var report: [String] = []
    @State private var videoID = ""
    @State private var episodes: [Episode] = []
    @State private var sources: [Stream] = []
    @State private var refresh = 0
    @State private var notice = "Loading…"
    @State private var playback: Playback?
    @Environment(\.dismiss) var dismiss

    var body: some View {
        ScrollView {
            Artwork(address:movie.background ?? movie.poster,title:movie.name).frame(height:240)
            VStack(alignment:.leading,spacing:16) {
                Text(movie.name).font(.largeTitle.bold())
                if let year = movie.releaseInfo { Text(year).foregroundStyle(.secondary) }
                if let description = movie.description { Text(description) }
                let saved = account.saved.contains { $0.id == movie.id }
                Button(saved ? "Remove from My List" : "Add to My List") {
                    if saved { account.saved.removeAll { $0.id == movie.id } }
                    else { account.saved.insert(movie,at:0) }
                }.buttonStyle(.bordered)
                if !episodes.isEmpty {
                    Picker("Episode",selection:$videoID) {
                        ForEach(episodes) { ep in Text(ep.label).tag(ep.id) }
                    }
                }
                if let progress = account.progress[movie.id], (progress.video_id ?? movie.id) == videoID {
                    ProgressView(value:progress.position,total:progress.duration)
                    Text("Resume at \(Int(progress.position/60000)) min")
                }
                HStack {
                    Text("Sources").font(.title2.bold())
                    Spacer()
                    Button { refresh += 1 } label: { Label("Refresh",systemImage:"arrow.clockwise") }
                        .disabled(videoID.isEmpty)
                }
                if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
                if !report.isEmpty {
                    let skipped = report.filter { $0.hasPrefix("Not applicable.") }.count
                    DisclosureGroup("\(sources.count) links · \(report.count) add-ons · \(skipped) skipped",isExpanded:$showReport) {
                        ForEach(report.indices,id:\.self) { i in
                            VStack(alignment:.leading,spacing:4) {
                                Text(account.sources[i].safeName ?? "Add-on \(i+1)").font(.subheadline.bold())
                                Text(report[i]).font(.footnote).foregroundStyle(.secondary)
                            }.frame(maxWidth:.infinity,alignment:.leading).padding(.vertical,5)
                        }
                    }
                }
                if let first = sources.first {
                    SourceList(rows:sources,saved:Binding(get:{ account.titleFilters?[movie.id] },set:{ value in
                        var filters = account.titleFilters ?? [:]
                        filters[movie.id] = value
                        account.titleFilters = filters
                    })) { source in
                        playback = Playback(stream:source,videoID:videoID)
                    }.id(first.id)
                }
            }.padding().frame(maxWidth:680).frame(maxWidth:.infinity)
        }
        .overlay(alignment:.topTrailing) {
            Button { dismiss() } label: { Image(systemName:"xmark.circle.fill").font(.title) }
                .foregroundStyle(.white).padding()
        }
        .task {
            if movie.type == "series" {
                episodes = (try? await API.shared.episodes(movie.id)) ?? []
                let last = account.progress[movie.id]?.video_id
                videoID = episodes.first { $0.id == last }?.id ?? episodes.first?.id ?? ""
                if videoID.isEmpty { notice = "Episodes unavailable." }
            } else { videoID = movie.id }
        }
        // The initial empty-ID task may start after the selection task assigns a movie.
        // Bind the lookup to the same value SwiftUI used to schedule this task.
        .task(id:"\(refresh)/\(videoID)") { [videoID] in
            guard !videoID.isEmpty, !Task.isCancelled else { return }
            sources = []
            report = []
            notice = "Checking add-ons…"
            let (found,issues) = await API.shared.streams(account.sources,type:movie.type,id:videoID)
            guard !Task.isCancelled else { return }
            sources = found
            report = issues
            health = issues
            showReport = false
            if Smoke.enabled {
                guard found.count == 2, let stream = found.first,
                      stream.userAgent == "Smoke/1", !stream.extraHeaders,
                      found.last?.extraHeaders == true, found.last?.format == "MKV",
                      issues.first?.contains("1 malformed") == true, issues.first?.contains("1 without") == true,
                      playbackIssue(nil,status:403).contains("HTTP 403"),
                      playbackIssue(NSError(domain:AVFoundationErrorDomain,code:-11828),status:nil).contains("codec"),
                      stream.url.absoluteString == "https://fixture.invalid/signal.mp4" else {
                    Smoke.log("FAIL streams"); return
                }
                let probes = ["missing","broken","empty","timeout","mixed"].map {
                    Source(url:"https://fixture.invalid/" + $0,enabled:true,name:"https://invalid.example/?token=private")
                } + [Source(url:"invalid",enabled:true,name:nil)]
                let (allowed,results) = await API.shared.streams(probes,type:"movie",id:"signal")
                let details = results.joined() + allowed.map { $0.summary + $0.more }.joined()
                guard results.count == 6, results[0].contains("404"), results[1].contains("Unexpected"),
                      results[2].contains("No matches"), results[3].contains("interrupted"),
                      results[4].contains("only HTTPS"), results[5].contains("-1000"),
                      allowed.count == 1, !details.contains("private"), !details.contains("://"),
                      allowed.first?.label == "Add-on 5", stream.quality == "1080p", stream.sound == "AAC" else {
                    Smoke.log("FAIL lookup-redaction"); return
                }
                let skipPaths = ["catalogonly","metaonly","captiononly","wrongtype","wrongid","inherited","badmanifest",
                                 "missingtypes","shortmissing","emptytypes","objecttype","firstonly"]
                let excluded = skipPaths.map { Source(url:"https://fixture.invalid/"+$0,enabled:true,name:"Fixture") }
                let (none,reasons) = await API.shared.streams(excluded,type:"movie",id:"signal")
                let positive = ["objectopen","objectempty","shortmatch"]
                let eligible = positive.map { Source(url:"https://fixture.invalid/"+$0,enabled:true,name:"Control") }
                let (emptyRows,positiveReasons) = await API.shared.streams(eligible,type:"movie",id:"signal")
                let counts = await API.shared.requestCounts()
                guard verifyDispatch(counts,skipPaths,reasons,none.count,positive,positiveReasons,emptyRows.count) else {
                    Smoke.log("FAIL dispatch"); return
                }
                Smoke.log("PASS dispatch 0 excluded requests")
                Smoke.log("PASS lookup-redaction")
                Smoke.log("PASS mixed-sources-and-errors")
                do {
                    notice = ""
                    try await Smoke.wait("rows-ready",seconds:10)
                    try await Smoke.stage("details")
                    showReport = true
                    try await Smoke.stage("diagnostics")
                    showReport = false
                    Smoke.mark("diagnostics-closed")
                    if !Smoke.restore { try await Smoke.wait("filters-done") }
                } catch { return }
                playback = Playback(stream: stream, videoID: videoID)
            }
            notice = found.isEmpty ? (issues.isEmpty ? "No enabled add-ons. Check Settings." :
                issues.allSatisfy { $0.hasPrefix("Not applicable.") } ? "None of these add-ons provides streams for this title." :
                "No eligible HTTPS links. Refresh or expand the results below.") : ""
        }
        .fullScreenCover(item:$playback) { item in
            let entry = account.progress[movie.id]
            let start = (entry?.video_id ?? movie.id) == item.videoID ? (entry?.position ?? 0)/1000 : 0
            Player(stream:item.stream,title:movie.name,start:start) { time,duration in
                var updated = account
                updated.recent.removeAll { $0.id == movie.id }
                if time >= duration * 0.98 { updated.progress[movie.id] = nil }
                else {
                    updated.recent.insert(movie,at:0)
                    updated.progress[movie.id] = ProgressEntry(content_id:movie.id,video_id:item.videoID,
                        position:time*1000,duration:duration*1000,last_watched:Date().timeIntervalSince1970*1000,
                        content_type:movie.type)
                }
                account = updated
            }
        }
    }
}

private struct VideoTouch: UIViewRepresentable {
    let toggle: () -> Void
    let skip: (Double) -> Void
    let hold: (UIGestureRecognizer.State) -> Void

    final class Coordinator: NSObject {
        var input: VideoTouch
        init(_ input: VideoTouch) { self.input = input }
        @objc func tap() { input.toggle() }
        @objc func jump(_ tap: UITapGestureRecognizer) {
            guard let view = tap.view else { return }
            input.doubleTap(tap.location(in:view).x, width:view.bounds.width)
        }
        @objc func press(_ press: UILongPressGestureRecognizer) { input.hold(press.state) }
    }

    func doubleTap(_ x: CGFloat, width: CGFloat) { skip(x < width / 2 ? -10 : 10) }
    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        let single = UITapGestureRecognizer(target:context.coordinator,action:#selector(Coordinator.tap))
        let double = UITapGestureRecognizer(target:context.coordinator,action:#selector(Coordinator.jump(_:)))
        let press = UILongPressGestureRecognizer(target:context.coordinator,action:#selector(Coordinator.press(_:)))
        press.minimumPressDuration = 0.4
        single.require(toFail:double)
        single.require(toFail:press)
        double.require(toFail:press)
        for gesture in [single,double,press] { view.addGestureRecognizer(gesture) }
        return view
    }
    func updateUIView(_ view:UIView,context:Context) { context.coordinator.input = self }
}

private struct PictureInfo {
    var codec = "Unknown"
    var fps = "Unknown"
    var bitrate = "Unknown"

    static func fourCC(_ value:UInt32) -> String {
        let bytes = [24,16,8,0].map { UInt8(truncatingIfNeeded:value >> $0) }
        guard bytes.allSatisfy({ (32...126).contains($0) }) else { return "Unknown" }
        return String(bytes:bytes,encoding:.ascii) ?? "Unknown"
    }

    static func read(_ track:AVAssetTrack) async -> PictureInfo {
        var result = PictureInfo()
        if let descriptions = try? await track.load(.formatDescriptions), descriptions.count == 1 {
            result.codec = fourCC(CMFormatDescriptionGetMediaSubType(descriptions[0]))
        }
        if let fps = try? await track.load(.nominalFrameRate), fps.isFinite, fps > 0 {
            result.fps = String(format:"%.2f fps",fps)
        }
        if let rate = try? await track.load(.estimatedDataRate), rate.isFinite, rate > 0 {
            result.bitrate = String(format:"%.2f Mb/s",rate / 1_000_000)
        }
        return result
    }
}

private enum PlayerPanel: String, Identifiable {
    case stats = "Stats for Nerds"
    case tracks = "Audio & Subtitles"
    var id: String { rawValue }
}

private extension AVMediaSelectionOption {
    var languageKey: String {
        let tag = extendedLanguageTag ?? locale?.identifier ?? ""
        return tag.lowercased().split(whereSeparator:{ $0 == "-" || $0 == "_" }).first.map(String.init) ?? ""
    }
    var english: Bool { languageKey == "en" || languageKey == "eng" }
    var forced: Bool { hasMediaCharacteristic(.containsOnlyForcedSubtitles) }
    var trackLabel: String {
        let suffix = forced ? " · Forced" : (hasMediaCharacteristic(.describesVideoForAccessibility) ? " · Audio description" : "")
        return displayName + suffix
    }
    var codecLabel: String {
        let codes = mediaSubTypes.map { PictureInfo.fourCC($0.uint32Value) }
        return codes.isEmpty ? "Unknown" : codes.joined(separator:", ")
    }
}

private struct CinemaSurface: UIViewControllerRepresentable {
    let player: AVPlayer
    let fill: Bool
    let native: Bool

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.showsPlaybackControls = native
        controller.allowsPictureInPicturePlayback = native
        controller.player = player
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if !native { controller.videoGravity = fill ? .resizeAspectFill : .resizeAspect }
    }
}

// Only fixed messages and numeric codes leave the player. An NSError can contain a signed URL.
private func playbackIssue(_ error: Error?, status: Int?) -> String {
    var current = error as NSError?
    var codes: [String] = []
    var reason = "Try another source or refresh the links."
    for _ in 0..<5 {
        guard let cause = current else { break }
        if cause.domain == NSURLErrorDomain {
            codes.append("Network \(cause.code)")
            reason = "Check the connection and retry."
        } else if cause.domain == AVFoundationErrorDomain {
            codes.append("AVFoundation \(cause.code)")
            switch cause.code {
            case AVError.Code.fileFormatNotRecognized.rawValue, AVError.Code.fileFailedToParse.rawValue, AVError.Code.decoderNotFound.rawValue:
                reason = "The format or codec may be unsupported. Try HLS or an H.264/AAC MP4."
            default: break
            }
        } else if cause.domain == NSOSStatusErrorDomain || cause.domain == "CoreMediaErrorDomain" {
            codes.append("Media \(cause.code)")
        }
        current = cause.userInfo[NSUnderlyingErrorKey] as? NSError
    }
    if let status, (400...599).contains(status) {
        codes.insert("HTTP \(status)",at:0)
        switch status {
        case 401,403: reason = "Access denied. Refresh links or check the add-on account."
        case 404,410: reason = "This link is unavailable. Refresh sources."
        case 429: reason = "Too many requests. Try again later."
        default: reason = "The server rejected playback. Retry later or choose another source."
        }
    }
    return ([reason] + codes).joined(separator:" · ")
}

struct Player: View {
    let stream: Stream
    let title: String
    let start: Double
    let remember: (Double,Double) -> Void
    @Environment(\.dismiss) var dismiss
    @Environment(\.accessibilityVoiceOverEnabled) var voiceOver
    @State private var player = AVPlayer()
    @State private var failure: String?
    @State private var retry = 0
    @State private var fill = false
    @State private var visible = true
    @State private var playing = false
    @State private var waiting = true
    @State private var position = 0.0
    @State private var duration = 0.0
    @State private var dragging = false
    @State private var hideAt = Date.distantFuture
    @State private var trackItem: AVPlayerItem?
    @State private var audioGroup: AVMediaSelectionGroup?
    @State private var subtitleGroup: AVMediaSelectionGroup?
    @State private var audioChoice: AVMediaSelectionOption?
    @State private var subtitleChoice: AVMediaSelectionOption?

    @AppStorage("player.useAVKit") private var native = true
    @AppStorage("player.audio") private var audioPreference = ""
    @AppStorage("player.captions") private var subtitlePreference = ""
    @Environment(\.scenePhase) private var scene
    @State private var previousRate: Float?
    @State private var feedback = ""
    @State private var feedbackID = 0
    @State private var panel: PlayerPanel?
    @State private var picture = PictureInfo()
    @State private var applied = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if native {
                VStack(spacing:0) {
                    if failure == nil { toolbar }
                    CinemaSurface(player:player,fill:false,native:true)
                }
            } else {
                CinemaSurface(player:player,fill:fill,native:false).ignoresSafeArea().allowsHitTesting(false)
                touch.ignoresSafeArea().accessibilityHidden(true)
                if failure == nil {
                    if visible || voiceOver { controls }
                    else if waiting { ProgressView().tint(.white).allowsHitTesting(false) }
                    if previousRate != nil || !feedback.isEmpty {
                        Text(previousRate == nil ? feedback : "▶▶  2×").font(.headline.monospacedDigit())
                            .padding(.horizontal,18).padding(.vertical,9).background(.regularMaterial,in:Capsule())
                            .offset(y:-76).allowsHitTesting(false)
                    }
                }
            }
            if let failure { errorPanel(failure) }
        }
        .sheet(item:$panel,onDismiss:reveal) { panelView($0) }
        .onChange(of:panel) { _ in hold(.cancelled) }
        .onChange(of:scene) { phase in if phase != .active { hold(.cancelled) } }
        .task(id:feedbackID) {
            do { try await Task.sleep(for:.milliseconds(800)) } catch { return }
            feedback = ""
        }
        .foregroundStyle(.white)
        .tint(.red)
        .statusBarHidden()
        .animation(.easeInOut(duration:0.2),value:visible)
        .task(id:retry) { await play() }
        .task(id:"\(retry)-\(waiting)") {
            guard waiting else { return }
            do { try await Task.sleep(for:.seconds(45)) } catch { return }
            if waiting && failure == nil {
                failure = "Playback stalled. Retry or refresh the link in Sources."
                player.pause()
            }
        }
        .task(id:trackItem) { await loadTracks() }
        .onReceive(NotificationCenter.default.publisher(for:.AVPlayerItemFailedToPlayToEndTime)) { note in
            guard let item = note.object as? AVPlayerItem, item === player.currentItem else { return }
            fail(item,note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)
        }
        .onDisappear {
            hold(.cancelled)
            player.pause()
            let time = player.currentTime().seconds
            if failure == nil, let duration = player.currentItem?.duration.seconds, time.isFinite, duration.isFinite, time > 0, duration > 0 {
                remember(time,duration)
            }
            player.replaceCurrentItem(with:nil)
            try? AVAudioSession.sharedInstance().setActive(false,options:.notifyOthersOnDeactivation)
        }
    }

    private func changeMode() {
        hold(.cancelled)
        native.toggle()
        reveal()
    }

    private var toolbar: some View {
        HStack(spacing:2) {
            control("Close","chevron.down") { dismiss() }
            Text(title).font(.subheadline.weight(.semibold)).lineLimit(1)
                .frame(maxWidth:.infinity,alignment:.leading).layoutPriority(-1)
            Button { panel = .tracks } label: {
                Label("Audio",systemImage:"waveform").font(.subheadline.bold())
                    .frame(minHeight:46).padding(.horizontal,8)
            }.accessibilityLabel("Audio and subtitles")
            control("Stats for Nerds","chart.bar.fill") { panel = .stats }
            if !native {
                control(fill ? "Fit" : "Fill",fill ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right") {
                    fill.toggle()
                }
            }
            Menu {
                Section("Player") {
                    Button { if !native { changeMode() } } label: { option("Apple",checked:native) }
                    Button { if native { changeMode() } } label: { option("Marquee",checked:!native) }
                }
                if !native {
                    Section("Playback speed") {
                        ForEach([Float(0.5),1,1.25,1.5,2],id:\.self) { speed in
                            Button {
                                hold(.cancelled)
                                player.defaultRate = speed
                                if player.rate > 0 { player.rate = speed }
                            } label: {
                                option(String(format:"%g×",speed),checked:player.defaultRate == speed)
                            }
                        }
                    }
                }
            } label: { icon("ellipsis.circle") }.accessibilityLabel("Player and speed")
        }.buttonStyle(.plain)
    }

    private var controls: some View {
        ZStack {
            LinearGradient(colors:[.black.opacity(0.8),.clear,.black.opacity(0.85)],
                           startPoint:.top,endPoint:.bottom).ignoresSafeArea().allowsHitTesting(false)
            VStack(spacing:0) {
                toolbar
                Spacer()
                if duration > 0 {
                    HStack(spacing:12) {
                        Text(clock(position))
                        Slider(value:$position,in:0...duration,onEditingChanged:{ editing in
                            dragging = editing
                            if !editing { seek(position) }
                        }).accessibilityLabel("Playback position").accessibilityValue(clock(position))
                        Text("−" + clock(max(0,duration-position)))
                    }.font(.caption.monospacedDigit()).shadow(radius:3)
                }
            }.padding(.horizontal,16).padding(.vertical,8)
            HStack(spacing:28) {
                if duration > 0 { control("Back 10 seconds","gobackward.10") { jump(-10) } }
                if waiting {
                    ProgressView().tint(.white).frame(width:64,height:64)
                } else {
                    Button {
                        reveal()
                        if playing { player.pause() }
                        else {
                            if duration > 0 && position >= duration-0.25 { seek(0) }
                            player.play()
                        }
                    } label: {
                        Image(systemName:playing ? "pause.fill" : "play.fill")
                            .font(.title).frame(width:64,height:64).background(.black.opacity(0.58),in:Circle())
                    }.accessibilityLabel(playing ? "Pause" : "Play")
                }
                if duration > 0 { control("Forward 10 seconds","goforward.10") { jump(10) } }
            }
        }.buttonStyle(.plain)
    }

    private func icon(_ name:String) -> some View {
        Image(systemName:name).font(.title3.weight(.semibold)).frame(width:46,height:46)
            .background(.black.opacity(0.48),in:Circle())
    }

    private func control(_ label:String,_ image:String,action:@escaping () -> Void) -> some View {
        Button { reveal(); action() } label: { icon(image) }.accessibilityLabel(label)
    }

    private var touch: VideoTouch {
        VideoTouch(toggle:{
            if visible && playing { visible = false } else { reveal() }
        },skip:jump,hold:hold)
    }

    private func jump(_ delta:Double) {
        guard duration > 0, !dragging, failure == nil else { return }
        seek(position + delta)
        feedback = delta < 0 ? "−10 s" : "+10 s"
        feedbackID += 1
    }

    private func hold(_ state:UIGestureRecognizer.State) {
        switch state {
        case .began:
            guard previousRate == nil, player.rate > 0, !dragging, failure == nil else { return }
            previousRate = player.rate
            player.rate = 2
        case .ended,.cancelled,.failed:
            guard let rate = previousRate else { return }
            previousRate = nil
            if player.rate == 2 { player.rate = rate }
        default: break
        }
    }

    private func panelView(_ panel:PlayerPanel) -> some View {
        NavigationStack {
            List {
                if panel == .stats {
                    TimelineView(.periodic(from:.now,by:1)) { _ in
                        statsRows
                    }.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
                } else {
                    Section("Audio") {
                        if let group = audioGroup {
                            Button { audioPreference = ""; applyPreferences() } label: {
                                option("Prefer English",checked:audioPreference.isEmpty)
                            }
                            tracks(group,audio:true)
                        } else { Text("No alternate audio available").foregroundStyle(.secondary) }
                    }
                    Section("Subtitles") {
                        if let group = subtitleGroup {
                            Button { subtitlePreference = ""; applyPreferences() } label: {
                                option("Automatic",checked:subtitlePreference.isEmpty)
                            }
                            if group.allowsEmptySelection {
                                Button { select(nil,in:group,audio:false) } label: {
                                    option("Off",checked:subtitleChoice == nil)
                                }
                            }
                            tracks(group,audio:false)
                        } else { Text("No embedded subtitles available").foregroundStyle(.secondary) }
                    }
                }
            }
            .navigationTitle(panel.rawValue).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement:.confirmationAction) { Button("Done") { self.panel = nil } } }
        }.presentationDetents([.medium,.large]).presentationDragIndicator(.visible)
    }

    private var statsRows: some View {
        let item = player.currentItem
        let size = item?.presentationSize ?? .zero
        let event = item?.accessLog()?.events.last
        let now = item?.currentTime() ?? .invalid
        let range = item?.loadedTimeRanges.map { $0.timeRangeValue }.first { CMTimeRangeContainsTime($0,time:now) }
        let ahead = range.map { CMTimeRangeGetEnd($0).seconds - now.seconds }
        return VStack(alignment:.leading,spacing:12) {
            if let failure {
                Label(failure,systemImage:"exclamationmark.triangle").foregroundStyle(.orange)
            }
            GroupBox {
                metric("Presentation",size.width > 0 && size.height > 0 ? "\(Int(size.width)) × \(Int(size.height))" : "Unknown")
                metric("Video codec",picture.codec)
                metric("Frame rate",picture.fps)
                metric("Video estimate",picture.bitrate)
                metric("Format hint",stream.format.isEmpty ? "Unknown" : stream.format)
            } label: { Label("Picture",systemImage:"film") }
            GroupBox {
                metric("Audio",audioChoice?.trackLabel ?? "Unknown")
                metric("Audio codec",audioChoice?.codecLabel ?? "Unknown")
                metric("Subtitles",subtitleChoice?.trackLabel ?? (subtitleGroup == nil ? "Unavailable" : "Off"))
                metric("Speed",String(format:"%.2f×",player.rate))
            } label: { Label("Tracks",systemImage:"waveform") }
            GroupBox {
                metric("Buffered ahead",ahead.flatMap { $0.isFinite ? String(format:"%.1f s",max(0,$0)) : nil } ?? "Unknown")
                metric("Stalls",countText(event?.numberOfStalls))
                metric("Dropped frames",countText(event?.numberOfDroppedVideoFrames))
                if stream.extraHeaders { Text("Some requested headers aren’t supported.") }
            } label: { Label("Delivery",systemImage:"chart.bar") }
            Text("Format is a filename hint. Counts cover the latest player log event.")
                .font(.footnote).foregroundStyle(.secondary)
        }.padding(.vertical,12)
    }

    private func countText(_ count:Int?) -> String {
        guard let count, count >= 0 else { return "Unknown" }
        return String(count)
    }

    private func metric(_ name:String,_ value:String) -> some View {
        LabeledContent(name) { Text(value).font(.subheadline.monospacedDigit()).multilineTextAlignment(.trailing) }
            .padding(.vertical,3).accessibilityElement(children:.combine)
    }

    @ViewBuilder private func option(_ text:String,checked:Bool) -> some View {
        HStack {
            Text(text).foregroundStyle(.primary)
            Spacer()
            if checked { Image(systemName:"checkmark").accessibilityHidden(true) }
        }.accessibilityAddTraits(checked ? .isSelected : [])
    }

    private func tracks(_ group:AVMediaSelectionGroup,audio:Bool) -> some View {
        ForEach(group.options.indices,id:\.self) { i in
            let track = group.options[i]
            Button { select(track,in:group,audio:audio) } label: {
                option("\(i+1) · \(track.trackLabel)",checked:track == (audio ? audioChoice : subtitleChoice))
            }.disabled(!track.isPlayable)
        }
    }

    private func select(_ track:AVMediaSelectionOption?,in group:AVMediaSelectionGroup,audio:Bool) {
        guard let item = player.currentItem else { return }
        let key = track.map { preferenceKey($0,group) } ?? "off"
        if audio { audioPreference = key } else { subtitlePreference = key }
        item.select(track,in:group)
        if audio {
            audioChoice = track
            if subtitlePreference.isEmpty { applyCaptions(item) }
        } else { subtitleChoice = track }
        reveal()
    }

    // Store language, role and ordinal only. Never persist a source URL or track title.
    private func preferenceKey(_ track:AVMediaSelectionOption,_ group:AVMediaSelectionGroup) -> String {
        let role = track.forced ? "forced" : (track.hasMediaCharacteristic(.describesVideoForAccessibility) ? "described" : "main")
        let index = group.options.firstIndex(of:track) ?? 0
        return "\(track.languageKey):\(role):\(index)"
    }

    private func preferred(_ key:String,_ group:AVMediaSelectionGroup) -> AVMediaSelectionOption? {
        let tracks = group.options.filter { $0.isPlayable }
        if let exact = tracks.first(where:{ preferenceKey($0,group) == key }) { return exact }
        let fields = key.components(separatedBy:":")
        guard fields.count == 3, !fields[0].isEmpty else { return nil }
        return tracks.first { preferenceKey($0,group).hasPrefix(fields[0]+":"+fields[1]+":") }
    }

    private func applyPreferences() {
        guard let item = player.currentItem else { return }
        if let group = audioGroup {
            let english = group.options.filter { $0.isPlayable && $0.english }
            let choice = preferred(audioPreference,group)
                ?? english.first(where:{ !$0.hasMediaCharacteristic(.describesVideoForAccessibility) })
                ?? english.first ?? item.currentMediaSelection.selectedMediaOption(in:group) ?? group.defaultOption
            if let choice { item.select(choice,in:group) }
            audioChoice = choice
        }
        applyCaptions(item)
    }

    private func applyCaptions(_ item:AVPlayerItem) {
        guard let group = subtitleGroup else { return }
        let english = group.options.filter { $0.isPlayable && $0.english }
        var choice = preferred(subtitlePreference,group)
        if choice == nil && subtitlePreference != "off" {
            let full = UIAccessibility.isClosedCaptioningEnabled || audioChoice?.english == false
            choice = english.first(where:{ $0.forced != full }) ?? english.first(where:{ $0.forced })
        }
        if choice == nil && !group.allowsEmptySelection { choice = group.defaultOption ?? group.options.first }
        item.select(choice,in:group)
        subtitleChoice = choice
    }

    private func errorPanel(_ message:String) -> some View {
        ScrollView {
            VStack(spacing:14) {
                Image(systemName:"exclamationmark.triangle").font(.largeTitle)
                Text("Can’t play this source").font(.title2.bold())
                Text(message)
                if stream.format == "MKV" {
                    Text("Try another container. For a file you own, remux compatible tracks to MP4.")
                }
                Button("Stats for Nerds") { panel = .stats }
                if !stream.hint.isEmpty { Text(stream.hint).foregroundStyle(.secondary) }
                HStack {
                    Button("Retry") { retry += 1 }.buttonStyle(.borderedProminent)
                    Button("Go back") { dismiss() }.buttonStyle(.bordered)
                }
            }.padding(24).frame(maxWidth:480)
        }.multilineTextAlignment(.center).background(.black.opacity(0.88))
    }

    private func clock(_ seconds:Double) -> String {
        let t = Int(seconds)
        return t >= 3600 ? String(format:"%d:%02d:%02d",t/3600,t/60%60,t%60)
                         : String(format:"%d:%02d",t/60,t%60)
    }

    private func reveal() {
        visible = true
        hideAt = Date().addingTimeInterval(4)
    }

    private func seek(_ seconds:Double) {
        reveal()
        position = min(max(0,seconds),duration)
        player.seek(to:CMTime(seconds:position,preferredTimescale:600))
    }

    private func fail(_ item:AVPlayerItem,_ error:Error?) {
        let status = item.errorLog()?.events.last?.errorStatusCode
        failure = playbackIssue(error ?? item.error,status:status)
        if retry > 0 || Smoke.restore { Smoke.log("FAIL " + (failure ?? "playback")) }
        hold(.cancelled)
        player.pause()
    }

    private func loadTracks() async {
        guard let item = trackItem else { return }
        while item.status == .unknown {
            do { try await Task.sleep(for:.milliseconds(100)) } catch { return }
        }
        guard item.status == .readyToPlay else { return }
        let audio = try? await item.asset.loadMediaSelectionGroup(for:.audible)
        let captions = try? await item.asset.loadMediaSelectionGroup(for:.legible)
        guard !Task.isCancelled, item === player.currentItem else { return }
        audioGroup = audio
        subtitleGroup = captions
        applyPreferences()
        applied = true
    }

    private func observeTracks(_ item:AVPlayerItem) {
        guard applied, item.status == .readyToPlay else { return }
        if let group = audioGroup, let selected = item.currentMediaSelection.selectedMediaOption(in:group),
           selected != audioChoice {
            audioChoice = selected
            if native {
                audioPreference = preferenceKey(selected,group)
                if subtitlePreference.isEmpty && subtitleGroup?.options.isEmpty == false,
                   let subtitles = subtitleGroup, item.currentMediaSelection.selectedMediaOption(in:subtitles) == subtitleChoice {
                    applyCaptions(item)
                }
            }
        }
        if let group = subtitleGroup {
            let selected = item.currentMediaSelection.selectedMediaOption(in:group)
            if selected != subtitleChoice {
                subtitleChoice = selected
                if native { subtitlePreference = selected.map { preferenceKey($0,group) } ?? "off" }
            }
        }
    }

    private func testControls(_ item: AVPlayerItem) async throws -> Bool {
        guard let sounds = audioGroup, let captions = subtitleGroup,
              let french = sounds.options.first(where:{ ["fr","fra","fre"].contains($0.languageKey) }),
              let english = captions.options.first(where:{ $0.english && !$0.forced }) else { return false }
        if Smoke.restore {
            guard !native, audioChoice == french, subtitleChoice == english else { return false }
            Smoke.log("PASS preference-restore")
            changeMode()
            player.pause()
            try await Smoke.stage("apple-resumed")
            player.play()
            return native && player.currentItem === item
        }
        guard native, audioChoice?.english == true, sounds.options.count >= 2 else { return false }
        player.pause()
        Smoke.log("PASS english-default")
        panel = .tracks
        try await Smoke.stage("languages")
        select(french,in:sounds,audio:true)
        select(nil,in:captions,audio:false)
        try await Task.sleep(for:.milliseconds(500))
        guard item.currentMediaSelection.selectedMediaOption(in:captions) == nil else { return false }
        select(english,in:captions,audio:false)
        panel = nil
        try await Task.sleep(for:.seconds(1))
        panel = .stats
        try await Smoke.stage("stats")
        panel = nil
        try await Task.sleep(for:.seconds(1))
        guard item.presentationSize.width == 480, picture.codec == "avc1", picture.fps.hasPrefix("15."), countText(nil) == "Unknown" else { return false }
        Smoke.log("PASS stats " + picture.codec + " " + picture.fps)
        changeMode()
        try await Smoke.stage("marquee")
        player.play()
        guard !native, player.currentItem === item else { return false }
        let base = player.currentTime().seconds
        position = base
        touch.doubleTap(10,width:100)
        try await Task.sleep(for:.milliseconds(600))
        guard abs(player.currentTime().seconds - (base-10)) < 3 else { return false }
        touch.doubleTap(90,width:100)
        try await Task.sleep(for:.milliseconds(600))
        guard abs(player.currentTime().seconds - base) < 3 else { return false }
        player.rate = 1.25
        for end in [UIGestureRecognizer.State.ended,.cancelled] {
            touch.hold(.began)
            try await Task.sleep(for:.milliseconds(300))
            guard player.rate == 2 else { return false }
            touch.hold(end)
            guard player.rate == 1.25 else { return false }
        }
        player.rate = 1
        Smoke.log("PASS gesture-handlers")
        return true
    }

    private func probeContainer() async {
        guard let url = Bundle.main.url(forResource:"signal",withExtension:"mkv") else {
            Smoke.log("FAIL missing-mkv"); return
        }
        let probe = AVPlayerItem(url:url)
        let local = AVPlayer(playerItem:probe)
        local.isMuted = true
        local.play()
        defer { local.pause(); local.replaceCurrentItem(with:nil) }
        for _ in 0..<50 {
            if probe.status == .failed {
                Smoke.log("MKV " + playbackIssue(probe.error,status:nil))
                return
            }
            if local.currentTime().seconds > 0.5 && probe.presentationSize.width > 0 {
                Smoke.log("MKV local video clock advanced")
                return
            }
            do { try await Task.sleep(for:.milliseconds(100)) } catch { return }
        }
        Smoke.log("MKV inconclusive")
    }

    private func play() async {
        if Smoke.enabled && !Smoke.restore && retry == 0 {
            let underlying = NSError(domain:"CoreMediaErrorDomain",code:-12847)
            let error = NSError(domain:AVFoundationErrorDomain,code:-11828,userInfo:[NSUnderlyingErrorKey:underlying])
            let report = playbackIssue(error,status:nil)
            guard report.contains("-11828"), report.contains("-12847") else {
                Smoke.log("FAIL error-codes"); return
            }
            Smoke.log("PASS error-codes")
            guard playbackIssue(NSError(domain:"CoreMediaErrorDomain",code:-12646),status:nil).contains("Media -12646") else {
                Smoke.log("FAIL media-code"); return
            }
            await probeContainer()
            guard let port = ProcessInfo.processInfo.environment["SMOKE_PORT"].flatMap(UInt16.init),
                  let address = URL(string:"http://127.0.0.1:\(port)/index.m3u8") else {
                Smoke.log("FAIL fixture-port"); return
            }
            let hls = AVPlayerItem(url:address)
            player.replaceCurrentItem(with:hls)
            player.play()
            for _ in 0..<80 {
                if hls.status == .failed || (player.currentTime().seconds > 1 && hls.presentationSize.width > 0) { break }
                do { try await Task.sleep(for:.milliseconds(200)) } catch { return }
            }
            guard player.currentTime().seconds > 1, hls.presentationSize.width > 0 else {
                Smoke.log("FAIL hls " + playbackIssue(hls.error,status:nil)); return
            }
            player.pause()
            Smoke.log("PASS hls")
            do { try await Smoke.stage("hls") } catch { return }
            let missing = AVPlayerItem(url:address.deletingLastPathComponent().appendingPathComponent("missing.mp4"))
            player.replaceCurrentItem(with:missing)
            player.play()
            for _ in 0..<50 {
                if missing.status == .failed { break }
                do { try await Task.sleep(for:.milliseconds(200)) } catch { return }
            }
            guard missing.status == .failed else { Smoke.log("FAIL missing-http-error"); return }
            fail(missing,missing.error)
            do { try await Smoke.stage("retry") } catch { return }
            Smoke.log("PASS retry-error")
            retry += 1
            return
        }
        failure = nil
        waiting = true
        playing = false
        applied = false
        picture = PictureInfo()
        audioChoice = nil
        subtitleChoice = nil
        audioGroup = nil
        subtitleGroup = nil
        let audio = AVAudioSession.sharedInstance()
        try? audio.setCategory(.playback,mode:.moviePlayback)
        try? audio.setActive(true)
        var options: [String:Any] = [:]
        if let agent = stream.userAgent { options[AVURLAssetHTTPUserAgentKey] = agent }
        guard let media = Bundle.main.url(forResource:"signal",withExtension:"mp4") else {
            Smoke.log("FAIL missing-media")
            return
        }
        let item = AVPlayerItem(asset:AVURLAsset(url:media,options:options))
        player.replaceCurrentItem(with:item)
        trackItem = item
        let offset = position > 0 ? position : start
        if offset > 0 { await player.seek(to:CMTime(seconds:offset,preferredTimescale:600)) }
        guard !Task.isCancelled, failure == nil else { return }
        player.play()
        reveal()
        var first: Double?
        var selectedTracks = false
        var jumped = false
        var measured: AVAssetTrack?
        while !Task.isCancelled && failure == nil {
            if item.status == .failed { fail(item,item.error); return }
            observeTracks(item)
            if item.status == .readyToPlay, let video = item.tracks.first(where: {
                $0.isEnabled && $0.assetTrack?.mediaType == .video
            })?.assetTrack, measured !== video {
                measured = video
                let info = await PictureInfo.read(video)
                guard !Task.isCancelled, player.currentItem === item else { return }
                picture = info
            }
            let time = player.currentTime().seconds
            let length = item.duration.seconds
            if !dragging {
                duration = length.isFinite && length > 0 ? length : 0
                if time.isFinite { position = max(0,time) }
            }
            let active = player.timeControlStatus == .playing
            waiting = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
            if playing != active { playing = active; reveal() }
            if Smoke.enabled && active && time.isFinite {
                if first == nil {
                    guard abs(time-offset) < 4, abs(length-100) < 1 else {
                        Smoke.log("FAIL resume-or-duration"); return
                    }
                    first = time
                    player.pause()
                    do { try await Smoke.stage("playing") } catch { return }
                    player.play()
                    continue
                }
                if !selectedTracks && applied && time - (first ?? time) >= 1 {
                    do { selectedTracks = try await testControls(item) }
                    catch { Smoke.log("FAIL controls-cancelled"); return }
                    if !selectedTracks { Smoke.log("FAIL controls"); return }
                    continue
                }
                Smoke.log("TIME " + String(time))
                if let first, time-first >= 5 {
                    guard selectedTracks, let sounds = audioGroup, let captions = subtitleGroup,
                          item.currentMediaSelection.selectedMediaOption(in:sounds)?.english == false,
                          item.currentMediaSelection.selectedMediaOption(in:captions) == captions.options.first else {
                        Smoke.log("FAIL media-selection"); return
                    }
                    if !jumped {
                        Smoke.log("PASS media-selection")
                        Smoke.log("PASS playback")
                        if Smoke.restore { return }
                        jumped = true
                        seek(83)
                    } else if time >= 83 && time < 88 {
                        player.pause()
                        do { try await Smoke.stage("seek") } catch { return }
                        Smoke.log("PASS seek")
                        dismiss()
                        return
                    }
                }
            }
            if visible && playing && !dragging && Date() >= hideAt { visible = false }
            do { try await Task.sleep(for:.milliseconds(250)) } catch { return }
        }
    }
}

// Only the bundled sample enters this path. All timeline touches go to AVKit.
private struct AppleScrubSample: View {
    @State private var player = AVPlayer()
    @State private var reading = "loading"

    var body:some View {
        VStack(spacing:0) {
            HStack {
                Text(verbatim:reading).font(.caption.monospacedDigit())
                    .accessibilityIdentifier("sample-clock")
                Spacer()
                Button("Resume sample") { player.play() }
                    .accessibilityIdentifier("sample-resume")
                    .frame(minHeight:48)
            }.padding(.horizontal)
            CinemaSurface(player:player,fill:false,native:true)
        }
        .task {
            guard let file = Bundle.main.url(forResource:"signal",withExtension:"mp4") else {
                reading = "missing clip"; return
            }
            let item = AVPlayerItem(url:file)
            player.replaceCurrentItem(with:item)
            player.pause()
            do {
                for _ in 0..<100 {
                    if item.status != .unknown { break }
                    try await Task.sleep(for:.milliseconds(100))
                }
                let duration = item.duration.seconds
                guard item.status == .readyToPlay, duration.isFinite, abs(duration-100) < 1 else {
                    reading = "invalid sample"; return
                }
                // This is the only programmatic seek in a trial.
                let start = CMTime(seconds:duration*0.20,preferredTimescale:600)
                guard await player.seek(to:start,toleranceBefore:.zero,toleranceAfter:.zero) else {
                    reading = "setup seek failed"; return
                }
                while !Task.isCancelled {
                    let time = player.currentTime().seconds
                    if time.isFinite {
                        let state = player.timeControlStatus == .playing ? "playing" :
                            (player.timeControlStatus == .paused ? "paused" : "waiting")
                        reading = "\(state) \(Int((time*1000).rounded())) \(Int((duration*1000).rounded()))"
                    }
                    try await Task.sleep(for:.milliseconds(150))
                }
            } catch { return }
        }
        .onDisappear { player.pause(); player.replaceCurrentItem(with:nil) }
    }
}
