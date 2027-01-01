// SPDX-License-Identifier: GPL-3.0-or-later
import AVFoundation
import UIKit
import VideoToolbox

/// What this iPhone or iPad can show and decode, read from the device itself
struct Screen:Sendable {
    let name:String
    let pad:Bool
    /// Lines of picture a 16:9 video can use here
    let lines:Double
    // Asking the system takes a while, so it happens at the first ranking, off the screen thread
    static let hdr = AVPlayer.eligibleForHDRPlayback
    static let av1 = VTIsHardwareDecodeSupported(kCMVideoCodecType_AV1)

    @MainActor static let here:Screen = {
        let size = UIScreen.main.nativeBounds.size
        let long = max(size.width,size.height), short = min(size.width,size.height)
        let pad = UIDevice.current.userInterfaceIdiom == .pad
        return Screen(name:pad ? "iPad" : "iPhone",pad:pad,lines:min(short,long*9/16))
    }()
}

enum CopySize:String,CaseIterable,Codable,Sendable {
    case smaller = "Smaller", balanced = "Balanced", sharper = "Sharper"
    /// Gigabytes an hour a copy may take
    func cap(_ screen:Screen) -> Double {
        switch self {
        case .smaller: return screen.pad ? 0.8 : 0.7
        case .balanced: return screen.pad ? 1.6 : 1.2
        case .sharper: return screen.pad ? 2.8 : 2.0
        }
    }
}
enum Purpose:Equatable,Sendable {
    case watch(cellular:Bool)
    /// Gigabytes an hour a copy may take
    case keep(Double)
    func cap(_ screen:Screen) -> Double {
        switch self {
        case .watch(let cellular): return cellular ? 5 : 12
        case .keep(let rate): return rate*8000/3600
        }
    }
}

struct Ranked:Sendable {
    enum Group:String,CaseIterable,Sendable {
        case more = "Also a good fit", tongue = "Another language", big = "Bigger than you need", low = "Lower quality", hard = "Harder to play here"
        var note:String {
            switch self {
            case .more: return "Close to the ones above"
            case .tongue: return "No \(Tongue.name(Tongue.audio)) audio"
            case .big: return "Made for a TV"
            case .low: return "Would look soft on this screen, or doesn’t say what it is"
            case .hard: return "Heavy to decode, or a missing format"
            }
        }
    }
    var best = [Stream]()
    var others = [Group:[Stream]]()
    var all = [Stream]()
    /// What to play when nothing fits: the lightest file that still decodes here
    var closest:Stream?
    /// False when another source is known to speak the wanted language and the first one is not
    var sure = true
    /// What the player goes through, in order
    var line = [Stream]()
    let stamp = UUID()
    var pick:Stream? { best.first ?? closest }
    var count:Int { all.count }
}

/// Bang for the buck: how good it looks on this screen, less what it costs in data.
/// The wanted language comes first, then a file that is ready now. Only stated or measured facts count, never a title or a file name.
enum Ranking {
    static func make(_ rows:[Stream],_ purpose:Purpose,_ screen:Screen,minutes:Int?) -> Ranked {
        var out = Ranked()
        let cap = purpose.cap(screen)
        var good = [(Double,Stream)]()
        let want = Tongue.audio, captions = Tongue.captions
        let voices = rows.map { $0.voice(want,captions) }
        // When every source speaks something else, that is the film's language
        let choice = voices.contains { $0.rawValue >= Stream.Voice.unknown.rawValue }
        for (row,voice) in zip(rows,voices) {
            if choice && voice.rawValue < Stream.Voice.unknown.rawValue { out.others[.tongue,default:[]].append(row); continue }
            switch place(row,purpose,cap,screen,minutes) {
            case .fits(let score): good.append((Double(voice.rawValue*10000 + row.wait.rawValue*1000) + score,row))
            case .other(let group): out.others[group,default:[]].append(row)
            }
        }
        let sorted = good.enumerated().sorted { $0.element.0 == $1.element.0 ? $0.offset < $1.offset : $0.element.0 > $1.element.0 }.map(\.element.1)
        // Two files of the same size and picture are the same choice twice
        var seen = Set<String>(), spare = [Stream]()
        for row in sorted {
            let same = [row.quality ?? "",row.picture ?? "",row.size ?? row.id.uuidString].joined(separator:"|")
            if out.best.count < 5 && seen.insert(same).inserted { out.best.append(row) } else { spare.append(row) }
        }
        if !spare.isEmpty { out.others[.more] = spare }
        for group in Ranked.Group.allCases where group != .more {
            out.others[group]?.sort { ($0.byteCount ?? .max) < ($1.byteCount ?? .max) }
        }
        // Nothing fits: the smallest that is only too big, then the largest that is only too soft
        func near(_ spoken:Bool) -> Stream? {
            func of(_ group:Ranked.Group) -> [Stream] { (out.others[group] ?? []).filter { !spoken || $0.voice(want,captions) == .yes } }
            return of(.big).first ?? of(.low).last { $0.byteCount != nil } ?? of(.low).last ?? of(.hard).first
        }
        out.closest = near(true) ?? near(false)
        out.sure = !voices.contains(.yes) || out.pick?.voice(want,captions) == .yes
        out.line = out.best.isEmpty ? [out.closest].compactMap { $0 } : out.best
        if out.line.count < 4, choice {
            var wide = true
            if case .watch(let cellular) = purpose { wide = !cellular }
            let rest = (out.others[.more] ?? []) + (out.others[.low] ?? []).reversed() + (wide ? out.others[.big] ?? [] : [])
            out.line += rest.filter { one in !out.line.contains { $0.id == one.id } }.prefix(4-out.line.count)
        }
        out.all = out.best + Ranked.Group.allCases.flatMap { out.others[$0] ?? [] }
        return out
    }

    private enum Place { case fits(Double), other(Ranked.Group) }
    private static func place(_ row:Stream,_ purpose:Purpose,_ cap:Double,_ screen:Screen,_ minutes:Int?) -> Place {
        let codec = row.codec?.replacingOccurrences(of:".",with:"") ?? ""
        let av1 = codec == "AV1", hevc = ["HEVC","H265","X265"].contains(codec)
        // Every device that runs this app decodes HEVC and H.264 in hardware; AV1 depends on the chip
        if row.extraHeaders || (av1 && !Screen.av1) { return .other(.hard) }
        var keeping = false
        if case .keep = purpose { keeping = true }
        // A live-style playlist can't be stored as one file
        if keeping && row.format == "HLS" { return .other(.hard) }
        guard let lines = row.lines.map(Double.init) else { return .other(row.remux ? .big : .low) }
        // A phone or tablet decodes up to 4K
        if lines > 2160 { return .other(.big) }
        let sharp = min(1,lines/screen.lines)
        guard let rate = row.mbps(minutes) else {
            // A copy is only small when its size an hour is known to be
            if keeping && row.byteCount != nil { return .other(sharp >= 0.5 ? .big : .low) }
            if row.remux || (keeping && row.byteCount == nil) { return .other(row.remux ? .big : .low) }
            // Size unknown: usable, but behind every file that says what it costs
            return sharp >= 0.6 && lines <= 1080 ? .fits(sharp*10) : .other(sharp >= 0.6 ? .big : .low)
        }
        if rate > cap { return .other(.big) }
        // Newer formats carry the same picture in fewer bits
        let worth = rate*(av1 ? 2 : hevc ? 1.6 : 1)
        var floor = 0.6
        if case .keep(let most) = purpose { floor = most <= 0.8 ? 0.4 : 0.5 }
        if sharp < floor || worth < 1.6*pow(min(lines,1080)/1080,1.5) { return .other(.low) }
        let needed = 8*pow(min(lines,screen.lines)/1080,1.5)
        let look = sharp*(1-exp(-2*worth/needed))
        var score = 100*look - (keeping ? 15 : 90)*rate/cap
        if Screen.hdr, let picture = row.picture, picture != "SDR" { score += picture == "DV" ? 3.5 : 3 }
        return .fits(score)
    }
}
