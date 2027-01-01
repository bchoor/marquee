// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Libmpv

/// The languages to hear and to read: set in Settings, else the first one of this device
enum Tongue {
    enum Captions:String,CaseIterable { case auto = "", always, off }
    static let audioKey = "language.audio", captionKey = "language.captions", showKey = "captions.show"
    static var home:String { Locale.preferredLanguages.first.map(Track.normalized) ?? "en" }
    static var audio:String { saved(audioKey) ?? home }
    static var captions:String { saved(captionKey) ?? saved(audioKey) ?? home }
    static var show:Captions { Captions(rawValue:UserDefaults.standard.string(forKey:showKey) ?? "") ?? .auto }
    private static func saved(_ key:String) -> String? { UserDefaults.standard.string(forKey:key).flatMap { $0.isEmpty ? nil : $0 } }

    static func name(_ code:String) -> String { code == "und" ? "Unlabeled" : Locale.current.localizedString(forLanguageCode:code) ?? code }
    static let common = ["ar","bn","zh","cs","da","nl","en","fi","fr","de","el","he","hi","hu","id","it","ja","ko","no","pl","pt","ro","ru","es","sv","ta","te","th","tr","uk","vi"]

    /// English language names and ISO codes, as add-ons write them
    private static let words:[String:String] = {
        let english = Locale(identifier:"en")
        var out = [String:String]()
        for one in Locale.LanguageCode.isoLanguageCodes {
            let code = Track.normalized(one.identifier)
            if let name = english.localizedString(forLanguageCode:one.identifier)?.lowercased(), !name.contains(" ") { out[name] = code }
        }
        return out
    }()
    private static let filler:Set<String> = ["audio","audios","language","languages","lang","langs","multi","dual","dub","dubbed"]
    struct Said:Equatable { var audio = [String](); var captions = [String](); var several = false }

    /// What an add-on's own text says. Flags and lists of languages count; a word inside a title or a file name never does.
    static func read(_ text:String) -> Said {
        var out = Said()
        for line in text.components(separatedBy:.newlines) {
            var captions = false, labeled = false
            for part in line.components(separatedBy:CharacterSet(charactersIn:"|•·")) {
                let lower = part.lowercased()
                if lower.range(of:#"^\W*(subs?|subtitles?)\b"#,options:.regularExpression) != nil || part.contains("💬") || part.contains("📝") { captions = true }
                if lower.range(of:#"^\W*(audios?|lang(uage)?s?)\b"#,options:.regularExpression) != nil || ["🗣","🌐","🌎","🌍","🔊"].contains(where:part.contains) { labeled = true; captions = false }
                var codes = part.compactMap(flag)
                let parts = lower.components(separatedBy:CharacterSet.letters.inverted).filter { !$0.isEmpty && !filler.contains($0) && !(captions && $0.hasPrefix("sub")) }
                let named = parts.map { words[$0] ?? (labeled && (2...3).contains($0.count) ? code($0) : nil) }
                if !named.isEmpty, named.allSatisfy({ $0 != nil }) { codes += named.compactMap { $0 } }
                for code in codes {
                    if captions { if !out.captions.contains(code) { out.captions.append(code) } }
                    else if !out.audio.contains(code) { out.audio.append(code) }
                }
            }
        }
        out.several = text.range(of:#"(?i)\b(multi|dual)([ ._-]?audio)?\b"#,options:.regularExpression) != nil
        return out
    }
    private static func code(_ text:String) -> String? {
        let found = Track.normalized(text)
        return words.values.contains(found) ? found : nil
    }
    /// The language most spoken where a flag flies
    private static func flag(_ mark:Character) -> String? {
        let scalars = mark.unicodeScalars.map(\.value)
        guard scalars.count == 2, scalars.allSatisfy({ (127462...127487).contains($0) }) else { return nil }
        let land = String(String.UnicodeScalarView(scalars.compactMap { UnicodeScalar($0-127462+65) }))
        return Locale.Language(identifier:Locale.Language(identifier:"und-"+land).maximalIdentifier).languageCode.map { Track.normalized($0.identifier) }
    }
}

/// The tracks a file really has, once it has been opened
struct Heard:Codable,Equatable,Sendable {
    var audio = [String]()
    var captions = [String]()
    /// Seconds
    var length:Double?
    init(_ tracks:[Track],_ length:Double? = nil) {
        self.length = length
        audio = tracks.filter { $0.type == "audio" && $0.role == "main" }.map(\.language)
        captions = tracks.filter { $0.type == "sub" && !$0.forced }.map(\.language)
    }
}
extension Stream {
    enum Voice:Int,Sendable { case no, readable, unknown, yes }
    /// Whether the wanted language is spoken: the file's own tracks when known, else what the add-on said
    func voice(_ want:String,_ captions:String) -> Voice {
        let spoken = heard?.audio ?? said.audio, read = heard?.captions ?? said.captions
        if spoken.contains(want) { return .yes }
        if spoken.isEmpty || spoken.contains("und") || (heard == nil && said.several) { return .unknown }
        return read.contains(captions) ? .readable : .no
    }
    var voice:Voice { voice(Tongue.audio,Tongue.captions) }
    /// The same file tomorrow, whatever its link is then
    var print:String { file.isEmpty ? url.path : file + "|" + String(byteCount ?? 0) }
    var spoken:String {
        let codes = heard.map { $0.audio.filter { $0 != "und" } } ?? said.audio
        let names = NSOrderedSet(array:codes.map(Tongue.name)).array as? [String] ?? []
        if names.isEmpty { return heard == nil && said.several ? "Several languages" : "Language not stated" }
        return names.prefix(3).joined(separator:", ") + (names.count > 3 ? " +\(names.count-3)" : "")
    }
}

/// What opened files turned out to hold, so a wrong guess is made once
@MainActor enum Ears {
    private static let key = "heard"
    private(set) static var all:[String:Heard] = UserDefaults.standard.data(forKey:key).flatMap { try? JSONDecoder().decode([String:Heard].self,from:$0) } ?? [:]
    static func keep(_ tracks:[Track],_ length:Double? = nil,of stream:Stream) {
        let one = Heard(tracks,length ?? all[stream.print]?.length)
        guard !one.audio.isEmpty || one.length != nil, all[stream.print] != one else { return }
        if all.count >= 400 { all = [:] }
        all[stream.print] = one
        let now = all
        Task.detached(priority:.utility) { if let data = try? JSONEncoder().encode(now) { UserDefaults.standard.set(data,forKey:key) } }
    }
    nonisolated static func mark(_ rows:[Stream],_ known:[String:Heard]) -> [Stream] {
        known.isEmpty ? rows : rows.map { var one = $0; one.heard = known[one.print]; return one }
    }
}

/// Opens only the start of a file to read its track list and its length. Nothing is played or decoded.
enum Probe {
    private static let queue = DispatchQueue(label:"player.probe",qos:.userInitiated)
    static func look(_ stream:Stream) async -> (tracks:[Track],length:Double?)? {
        await withCheckedContinuation { done in queue.async { done.resume(returning:open(stream)) } }
    }
    private static func open(_ stream:Stream) -> (tracks:[Track],length:Double?)? {
        guard let shared = try? PlaybackSession.reading(stream), let mpv = mpv_create() else { return nil }
        defer { mpv_terminate_destroy(mpv) }
        let own = [("vo","null"),("ao","null"),("hwdec","no"),("aid","no"),("sid","no"),("pause","yes"),("demuxer-readahead-secs","0"),("demuxer-max-bytes","4MiB")]
        for (key,value) in shared.settings + own { mpv_set_option_string(mpv,key,value) }
        guard mpv_initialize(mpv) >= 0 else { return nil }
        "loadfile".withCString { word in shared.path.withCString { path in
            var args:[UnsafePointer<CChar>?] = [word,path,nil]
            _ = mpv_command(mpv,&args)
        } }
        let end = Date().addingTimeInterval(12)
        while Date() < end, let event = mpv_wait_event(mpv,0.2)?.pointee.event_id {
            if event == MPV_EVENT_END_FILE || event == MPV_EVENT_SHUTDOWN { return nil }
            guard event == MPV_EVENT_FILE_LOADED else { continue }
            let read = { (key:String) -> String? in
                guard let text = mpv_get_property_string(mpv,key) else { return nil }
                defer { mpv_free(text) }
                return String(cString:text)
            }
            return (Track.list(read),read("duration").flatMap(Double.init).flatMap { $0 > 60 ? $0 : nil })
        }
        return nil
    }
}
