// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import UIKit
import AVFAudio
import Libmpv
import CryptoKit

final class Surface: UIView {
    // libmpv owns the Vulkan swapchain and can retain the initial drawable
    // dimensions across rotation. Keep that drawable stable and scale its
    // presentation layer around the center, including while playback is paused.
    let metal = CAMetalLayer()
    var aspect:CGFloat = 0
    var fill = false
    override func layoutSubviews() {
        super.layoutSubviews()
        guard let window, bounds.width > 1, bounds.height > 1 else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        if metal.superlayer == nil {
            clipsToBounds = true
            guard let screen = window.windowScene?.screen else { return }
            let pixels = screen.nativeBounds.size
            let width = min(3840,max(pixels.width,pixels.height)).rounded(.up)
            let height = (width * 9/16).rounded(.up)
            metal.contentsScale = screen.scale
            metal.bounds = CGRect(x:0,y:0,width:width/screen.scale,height:height/screen.scale)
            metal.drawableSize = CGSize(width:width,height:height)
            layer.addSublayer(metal)
        }
        let ratio = aspect.isFinite && aspect > 0 ? aspect : 16.0/9.0
        let pictureWidth = min(metal.bounds.width,metal.bounds.height*ratio)
        let x = bounds.width / pictureWidth
        let y = bounds.height * ratio / pictureWidth
        let scale = fill ? max(x,y) : min(x,y)
        metal.position = CGPoint(x:bounds.midX,y:bounds.midY)
        metal.transform = CATransform3DMakeScale(scale,scale,1)
    }
}

struct CanvasView:UIViewRepresentable {
    let surface:Surface
    let aspect:CGFloat
    let fill:Bool
    func makeUIView(context:Context) -> Surface { surface }
    func updateUIView(_ view:Surface,context:Context) {
        if view.aspect != aspect || view.fill != fill {
            view.aspect = aspect
            view.fill = fill
            view.setNeedsLayout()
        }
    }
}

struct Track:Identifiable,Equatable {
    let id:String
    let type:String
    let language:String
    let codec:String
    let forced:Bool
    let described:Bool
    var commentary = false
    let index:Int
    var role:String { forced ? "forced" : (described || commentary ? "described" : "main") }
    var key:String { "\(language):\(role):\(index)" }
    var name:String {
        return [Tongue.name(language),codec,forced ? "Forced" : "",described ? "Audio description" : "",commentary ? "Commentary" : "","#"+id]
            .filter { !$0.isEmpty }.joined(separator:" · ")
    }
    static func normalized(_ value:String) -> String {
        let base = value.lowercased().split(whereSeparator:{ $0 == "-" || $0 == "_" }).first.map(String.init) ?? ""
        guard (2...3).contains(base.count), base.allSatisfy({ $0.isASCII && $0.isLetter }) else { return "und" }
        return Locale.Language(identifier:base).languageCode?.identifier(.alpha2) ?? base
    }
    static let fields = ["type","lang","codec","id","forced","visual-impaired","commentary"]
    /// The sound and subtitle tracks, from libmpv's own list
    static func list(_ read:(String) -> String?) -> [Track] {
        var out = [Track]()
        for i in 0..<min(256,max(0,Int(read("track-list/count") ?? "") ?? 0)) {
            func part(_ name:String) -> String { read("track-list/\(i)/"+name) ?? "unknown" }
            let kind = part("type")
            guard ["audio","sub"].contains(kind) else { continue }
            let codec = part("codec"), safe = codec.count <= 24 && codec.allSatisfy { $0.isLetter || $0.isNumber || "_-".contains($0) }
            out.append(Track(id:part("id"),type:kind,language:normalized(part("lang")),codec:safe ? codec : "unknown",
                             forced:part("forced") == "yes",described:part("visual-impaired") == "yes",commentary:part("commentary") == "yes",
                             index:out.filter { $0.type == kind }.count))
        }
        return out
    }
    static func preferred(_ key:String,in options:[Track]) -> Track? {
        let parts = key.components(separatedBy:":")
        guard parts.count == 3 else { return nil }
        let matches = options.filter { $0.language == normalized(parts[0]) && $0.role == parts[1] }
        return matches.first { $0.index == Int(parts[2]) } ?? matches.first
    }
}

/// Every word to and from libmpv goes through here, on its own queue. A busy decoder keeps callers waiting, and that must never be the screen.
final class Wire:@unchecked Sendable {
    struct Report:Sendable { var values = [String:String](); var failure:Int32?; var certificate = false; var http:Int? }
    private let queue = DispatchQueue(label:"player.wire",qos:.userInitiated)
    private var mpv:OpaquePointer?

    /// Zero, or what libmpv said
    func open(_ settings:[(String,String)],on layer:Int64,_ path:String) async -> Int32 {
        await withCheckedContinuation { done in
            queue.async {
                guard let mpv = mpv_create() else { done.resume(returning:-1); return }
                self.mpv = mpv
                var wid = layer
                var status = mpv_set_option(mpv,"wid",MPV_FORMAT_INT64,&wid)
                for (key,value) in settings where status >= 0 { status = mpv_set_option_string(mpv,key,value) }
                if status >= 0 { status = mpv_initialize(mpv) }
                if status >= 0 { PartReader.teach(mpv); mpv_request_log_messages(mpv,"warn"); self.command(["loadfile",path,"replace"]) }
                done.resume(returning:min(0,status))
            }
        }
    }
    func set(_ key:String,_ value:String) { queue.async { if let mpv = self.mpv { mpv_set_property_string(mpv,key,value) } } }
    func send(_ words:[String]) { queue.async { self.command(words) } }
    private func command(_ words:[String]) {
        guard let mpv else { return }
        var args:[UnsafePointer<CChar>?] = words.map { UnsafePointer<CChar>(strdup($0)) }
        args.append(nil)
        defer { for ptr in args { if let ptr { free(UnsafeMutablePointer(mutating:ptr)) } } }
        mpv_command_async(mpv,0,&args)
    }
    /// What happened since the last one, and how things stand. The track list comes along when its length has changed.
    func report(_ keys:[String],tracks known:Int) async -> Report {
        await withCheckedContinuation { done in queue.async { done.resume(returning:self.look(keys,known)) } }
    }
    private func look(_ keys:[String],_ known:Int) -> Report {
        var report = Report()
        guard let mpv else { return report }
        // libmpv delivers queued diagnostics after END_FILE. Drain before classifying.
        while let event = mpv_wait_event(mpv,0), event.pointee.event_id != MPV_EVENT_NONE {
            if event.pointee.event_id == MPV_EVENT_LOG_MESSAGE, let data = event.pointee.data {
                Self.classify(String(cString:data.assumingMemoryBound(to:mpv_event_log_message.self).pointee.text),&report)
            }
            if event.pointee.event_id == MPV_EVENT_END_FILE, let data = event.pointee.data {
                let end = data.assumingMemoryBound(to:mpv_event_end_file.self).pointee
                if end.error < 0 { report.failure = end.error }
            }
            if event.pointee.error < 0 && report.failure == nil { report.failure = event.pointee.error }
        }
        func read(_ key:String) {
            guard let text = mpv_get_property_string(mpv,key) else { return }
            report.values[key] = String(cString:text)
            mpv_free(text)
        }
        keys.forEach(read)
        read("track-list/count")
        let count = min(256,Int(report.values["track-list/count"] ?? "") ?? 0)
        if count != known { for i in 0..<count { for part in Track.fields { read("track-list/\(i)/"+part) } } }
        return report
    }
    // Keep only fixed classifications. Never log raw libmpv messages, addresses or headers.
    private static func classify(_ line:String,_ report:inout Report) {
        if line.hasPrefix("tls: Peer certificate failed verification") { report.certificate = true }
        for prefix in ["http: HTTP error ","https: HTTP error ","HTTP error "] where line.hasPrefix(prefix) {
            let digits = line.dropFirst(prefix.count).prefix(while:{ $0.isNumber })
            if digits.count == 3, let code = Int(digits), (400...599).contains(code) { report.http = code }
        }
    }
    /// The surface has to outlive libmpv
    func close(keeping surface:UIView) {
        queue.async {
            if let mpv = self.mpv { mpv_terminate_destroy(mpv) }
            self.mpv = nil
            DispatchQueue.main.async { _ = surface }
        }
    }
}

@MainActor final class PlaybackSession:ObservableObject {
    @Published var surface = Surface()
    @Published var position = 0.0
    @Published var duration = 0.0
    @Published var playing = false
    @Published var ready = false
    @Published var tracks = [Track]()
    @Published var metrics = [String:String]()
    @Published var failure:String?
    @Published var boosted = false
    @Published var stalls = 0
    @Published var seekable = false
    @Published var buffering = false
    @Published var errorCode:Int32?
    /// Whose picks count: a film or a show
    var title = ""
    private var certificateRejected = false
    private var httpStatus:Int?
    private var openFailure:String {
        if certificateRejected { return "The server certificate could not be verified. Check the device clock and the server certificate." }
        if let code = httpStatus {
            let reason = code == 403 || code == 401 ? "The server denied access." :
                (code >= 500 || code == 429 ? "Server unavailable. Try again later." : "Request failed. Check the stream link.")
            return reason + " (HTTP \(code))"
        }
        return errorCode == -13 ? "Couldn’t open the stream. Check the network and refresh the link." :
            "The media could not be opened or decoded. Check access and try again."
    }
    private nonisolated static let verifiedRoots:URL? = {
        guard let url = Bundle.main.url(forResource:"MediaRoots",withExtension:"pem"),
              let data = try? Data(contentsOf:url),
              SHA256.hash(data:data).map({ String(format:"%02x",$0) }).joined() ==
                "e356a5219f234da64b8589947e3a6f1ed9fc0906358c8d354d804bf3c0ff2f12" else { return nil }
        return url
    }()
    private var wire:Wire?
    /// How things stood at the last report, with what was asked for since
    private var seen = [String:String]()
    private var asked = 0
    private var previous:String?
    var seeking:Bool { pendingSeek != nil }
    private var pendingSeek:Double?
    private var resumeAfterSeek = false
    private var seekStarted = Date.distantPast
    private var lastProgress = Date()
    /// A download that is still coming answers slower than a source, and that is no fault
    private var patience = 1.0
    private var trackCount = -1
    private let preferences = UserDefaults.standard
    /// Pictures the player had to skip, for work that should give way to it
    static private(set) var dropped = 0
    private let keys = ["file-format","video-codec","width","height","video-params/aspect","container-fps","video-bitrate",
                        "hwdec-current","audio-codec","aid","sid","speed","frame-drop-count","demuxer-cache-duration"]
    private let vitals = ["playlist-count","duration","seekable","time-pos","seeking","paused-for-cache","pause","eof-reached","vo-configured"]
    enum Failure:Error { case trust,setup,unsupported,stalled,decode,seek }

    private var live = false
    func value(_ key:String) -> String { seen[key] ?? "unknown" }
    func set(_ key:String,_ value:String) {
        guard let wire else { return }
        asked += 1
        seen[key] = value
        wire.set(key,value)
    }
    func hold(_ down:Bool) {
        if down && previous == nil && value("pause") == "no" {
            previous = value("speed")
            boosted = true
            set("speed","2")
        } else if !down, let previous {
            set("speed",previous)
            self.previous = nil
            boosted = false
        }
    }
    private func updateMetrics() {
        metrics = Dictionary(uniqueKeysWithValues:keys.map { ($0,value($0)) })
        Self.dropped = Int(value("frame-drop-count")) ?? 0
    }
    func trackName(_ type:String) -> String {
        let selected = metrics[type == "audio" ? "aid" : "sid"]
        if selected == "no" { return "Off" }
        return tracks.first { $0.type == type && $0.id == selected }?.name ?? "Unknown"
    }
    private func loadTracks() {
        let count = min(256,max(0,Int(value("track-list/count")) ?? 0))
        guard trackCount != count else { return }
        trackCount = count
        tracks = Track.list { self.seen[$0] }
        selectTracks()
    }
    /// A pick in the player holds for that film or show
    func choose(_ type:String,_ choice:String) {
        var all = preferences.dictionary(forKey:"picks") as? [String:[String:String]] ?? [:]
        if all.count > 300 { all = [:] }
        all[title,default:[:]][type] = choice.isEmpty ? nil : choice
        preferences.set(all,forKey:"picks")
        selectTracks()
    }
    private func selectTracks() {
        let audio = tracks.filter { $0.type == "audio" }, subs = tracks.filter { $0.type == "sub" }
        let picks = (preferences.dictionary(forKey:"picks") as? [String:[String:String]])?[title] ?? [:]
        let want = Tongue.audio, read = Tongue.captions
        let chosen = Track.preferred(picks["audio"] ?? "",in:audio) ?? audio.first { $0.language == want && $0.role == "main" }
            ?? audio.first { $0.language == want && !$0.commentary } ?? audio.first { $0.id == value("aid") } ?? audio.first
        if let chosen { set("aid",chosen.id) }
        let full = Tongue.show == .always || chosen?.language != want || UIAccessibility.isClosedCaptioningEnabled
        let automatic = Tongue.show == .off ? nil : subs.first { $0.language == read && $0.forced != full } ?? subs.first { $0.language == read && $0.forced }
        let subtitle = Track.preferred(picks["sub"] ?? "",in:subs) ?? automatic
        set("sid",picks["sub"] == "off" ? "no" : subtitle?.id ?? "no")
        updateMetrics()
    }

    func pause(_ paused:Bool) {
        hold(false)
        if pendingSeek != nil { resumeAfterSeek = !paused; return }
        set("pause",paused ? "yes" : "no")
        playing = !paused
        lastProgress = Date()
    }
    func seek(_ target:Double,resume:Bool? = nil) {
        guard target.isFinite, seekable, duration > 0 else { return }
        hold(false)
        let time = min(max(0,duration-0.10),max(0,target))
        resumeAfterSeek = resume ?? (pendingSeek == nil ? playing : resumeAfterSeek)
        set("pause","yes")
        asked += 1
        wire?.send(["seek",String(time),"absolute+exact"])
        pendingSeek = time
        seekStarted = Date()
        position = time
    }
    func toggle() {
        if value("eof-reached") == "yes" && seekable { seek(0,resume:true) }
        else { pause(playing) }
    }

    /// What may be opened, and how: the same rules for the player and the timeline pictures
    nonisolated static func reading(_ stream:Stream) throws -> (path:String,settings:[(String,String)]) {
        let url = stream.url
        let local = url.isFileURL && url.standardizedFileURL.path.hasPrefix(Transfers.folder.standardizedFileURL.path + "/")
        let plain = url.scheme?.lowercased() == "http"
        guard local || ((plain || url.scheme?.lowercased() == "https") && url.host?.isEmpty == false &&
                        url.user == nil && url.password == nil) else { throw Failure.unsupported }
        let protocols = local ? "file,crypto" : (plain ? "http,https,tls,tcp,crypto" : "https,tls,tcp,crypto")
        let restrictions = "protocol_whitelist=[" + protocols + "]"
        var settings = [("config","no"),("msg-level","all=no"),("sub-auto","no"),("audio-file-auto","no"),("tls-verify","yes"),
                        ("network-timeout","20"),("stream-lavf-o",restrictions),("demuxer-lavf-o",restrictions)]
        if !local {
            guard let roots = verifiedRoots else { throw Failure.trust }
            settings.append(("tls-ca-file",roots.path))
        }
        if stream.filling { return ("part://" + url.lastPathComponent,settings + [("cache","yes"),("demuxer-max-bytes","48MiB"),("demuxer-max-back-bytes","24MiB")]) }
        if !local, let agent = stream.userAgent { settings.append(("user-agent",agent)) }
        return (local ? url.path : url.absoluteString,settings)
    }
    private func configure(_ stream:Stream) async throws {
        let shared = try Self.reading(stream)
        for _ in 0..<50 {
            if surface.bounds.width > 1 && surface.bounds.height > 1 && surface.window != nil { break }
            try await Task.sleep(for:.milliseconds(100))
        }
        try Task.checkCancellation()
        guard surface.bounds.width > 1, surface.window != nil else { throw Failure.setup }
        surface.layoutIfNeeded()
        guard surface.metal.superlayer != nil else { throw Failure.setup }
        let wid = Int64(Int(bitPattern:Unmanaged.passUnretained(surface.metal).toOpaque()))
        let own = [("vo","gpu-next"),("gpu-api","vulkan"),("gpu-context","moltenvk"),("hwdec","videotoolbox"),("keep-open","yes"),("pause","yes")]
        let wire = Wire()
        self.wire = wire
        let status = await wire.open(shared.settings + own,on:wid,shared.path)
        guard status == 0 else { errorCode = status; throw Failure.setup }
        try Task.checkCancellation()
    }

    private func poll() async throws {
        guard let wire else { throw CancellationError() }
        let before = asked
        let report = await wire.report(vitals + keys,tracks:trackCount)
        guard self.wire === wire else { throw CancellationError() }
        if report.certificate { certificateRejected = true }
        if let code = report.http { httpStatus = code }
        if let failureCode = report.failure { errorCode = failureCode; throw Failure.decode }
        // Something was asked for meanwhile, so this is already old
        guard before == asked else { return }
        seen = report.values
        guard (Int(value("playlist-count")) ?? 1) <= 1 else { throw Failure.unsupported }
        if let length = Double(value("duration")), length.isFinite && length > 0 { duration = length }
        seekable = duration > 0 && value("seekable") == "yes"
        let now = Date()
        let current = Double(value("time-pos"))
        if let target = pendingSeek {
            if let current, current.isFinite, abs(current-target) < 1.5 && value("seeking") != "yes" {
                pendingSeek = nil
                position = current
                pause(!resumeAfterSeek)
            } else if now.timeIntervalSince(seekStarted) > 20*patience { throw Failure.seek }
            return
        }
        let waiting = value("paused-for-cache") == "yes"
        if waiting && !buffering && ready { stalls += 1 }
        buffering = waiting
        playing = value("pause") == "no"
        if let current, current.isFinite && current >= 0 {
            if abs(position-current) > 0.01 { lastProgress = now }
            position = current
        }
        // A live channel never ends, so reaching the end means the source died
        if live && ready && value("eof-reached") == "yes" { throw Failure.stalled }
        if !playing { lastProgress = now }
        if ready && now.timeIntervalSince(lastProgress) > 45*patience { throw Failure.stalled }
    }

    /// `accept` sees the tracks before anything is heard. When it says no, nothing plays.
    func start(_ stream:Stream,at offset:Double,paused:Bool,live:Bool = false,accept:([Track]) -> Bool = { _ in true }) async {
        failure = nil
        httpStatus = nil
        certificateRejected = false
        errorCode = nil
        patience = stream.filling ? 4 : 1
        self.live = live
        let audio = AVAudioSession.sharedInstance()
        do {
            try audio.setCategory(.playback,mode:.moviePlayback)
            try audio.setActive(true)
            try await configure(stream)
            let deadline = Date().addingTimeInterval(45*patience)
            while !Task.isCancelled {
                try await Task.sleep(for:.milliseconds(150))
                try await poll()
                if value("vo-configured") == "yes" && value("width") != "unknown" { break }
                if Date() > deadline { throw Failure.stalled }
            }
            try Task.checkCancellation()
            loadTracks()
            guard accept(tracks) else { close(); return }
            if offset.isFinite && offset > 0 && offset < duration-1 && seekable {
                seek(offset,resume:!paused)
                while pendingSeek != nil { try await Task.sleep(for:.milliseconds(100)); try await poll() }
            } else { pause(paused) }
            updateMetrics()
            lastProgress = Date()
            ready = true
            var ticks = 0
            while !Task.isCancelled {
                try await Task.sleep(for:.milliseconds(200))
                try await poll()
                ticks += 1
                if ticks % 5 == 0 { loadTracks(); updateMetrics() }
            }
        } catch is CancellationError { return }
        catch {
            guard !Task.isCancelled else { return }
            if let reason = error as? Failure {
                switch reason {
                case .unsupported: failure = "This kind of link can’t be played here."
                case .setup: failure = "The video renderer could not start."
                case .decode: failure = openFailure
                case .trust: failure = "The app’s trusted certificates are missing or damaged. Reinstall a verified build."
                case .stalled: failure = "Playback stalled. Check the connection and retry."
                case .seek: failure = "The source did not respond to seeking."
                }
            } else { failure = "The audio session could not start." }
            close()
        }
    }
    func reset() {
        close()
        surface = Surface()
        tracks = []
        trackCount = -1
        duration = 0
        position = 0
        stalls = 0
        buffering = false
        metrics = [:]
        failure = nil
    }
    func close() {
        guard let wire else { return }
        set("pause","yes")
        hold(false)
        self.wire = nil
        seen = [:]
        pendingSeek = nil
        ready = false
        playing = false
        wire.close(keeping:surface)
    }
}
enum PlayerChrome {
    static let button: CGFloat = 48
    // With the status bar hidden, landscape can have zero top safe inset.
    // Keep the *entire* button below the system edge gesture strip.
    static func top(_ compact: Bool) -> CGFloat { compact ? 28 : 4 }
}

struct VideoTouch: UIViewRepresentable {
    let top: CGFloat
    // Bound hit testing to the picture, leaving the toolbar and timeline reserved
    // even when they fade out. Missing aspect data permits only a single tap.
    let aspect: CGFloat
    let fill: Bool
    let shieldCenter: Bool
    final class PictureView: UIView {
        var top: CGFloat = 0
        var aspect: CGFloat = 0
        var fill = false
        var shieldCenter = false
        var picture: CGRect {
            guard aspect > 0 else { return .zero }
            if fill { return bounds }
            let w = min(bounds.width,bounds.height * aspect)
            let h = w / aspect
            return CGRect(x:bounds.midX-w/2,y:bounds.midY-h/2,width:w,height:h)
        }
        override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
            let safe = bounds.inset(by:safeAreaInsets)
            guard point.y >= safe.minY + top + PlayerChrome.button + 4, point.y <= safe.maxY-70,
                  point.x >= safe.minX+8, point.x <= safe.maxX-8 else { return false }
            if shieldCenter && abs(point.x-safe.midX) < 118 && abs(point.y-safe.midY) < 36 { return false }
            return bounds.contains(point)
        }
    }
    let toggle: () -> Void
    let skip: (Double) -> Void
    let hold: (UIGestureRecognizer.State) -> Void

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var input: VideoTouch
        init(_ input: VideoTouch) { self.input = input }
        func gestureRecognizer(_ gesture: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            guard let view = gesture.view as? PictureView else { return false }
            let point = touch.location(in:view)
            if let tap = gesture as? UITapGestureRecognizer, tap.numberOfTapsRequired == 1 { return true }
            guard view.picture.contains(point) else { return false }
            if gesture is UITapGestureRecognizer {
                return abs(point.x-view.picture.midX) > view.picture.width*0.12
            }
            return true
        }
        @objc func tap() { input.toggle() }
        @objc func jump(_ tap: UITapGestureRecognizer) {
            guard let view = tap.view else { return }
            input.doubleTap(tap.location(in:view).x, width:view.bounds.width)
        }
        @objc func press(_ press: UILongPressGestureRecognizer) { input.hold(press.state) }
    }

    func doubleTap(_ x: CGFloat, width: CGFloat) { skip(x < width / 2 ? -10 : 10) }
    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> PictureView {
        let view = PictureView()
        let single = UITapGestureRecognizer(target:context.coordinator,action:#selector(Coordinator.tap))
        let double = UITapGestureRecognizer(target:context.coordinator,action:#selector(Coordinator.jump(_:)))
        let press = UILongPressGestureRecognizer(target:context.coordinator,action:#selector(Coordinator.press(_:)))
        double.numberOfTapsRequired = 2
        press.minimumPressDuration = 0.4
        single.require(toFail:double)
        single.require(toFail:press)
        double.require(toFail:press)
        for gesture in [single,double,press] { gesture.delegate = context.coordinator; view.addGestureRecognizer(gesture) }
        return view
    }
    func updateUIView(_ view:PictureView,context:Context) {
        view.top = top
        view.aspect = aspect
        view.fill = fill
        view.shieldCenter = shieldCenter
        context.coordinator.input = self
    }
}


func timestamp(_ time:Double) -> String {
    let n = Int(max(0,min(time,864000)))
    return n >= 3600 ? String(format:"%d:%02d:%02d",n/3600,n/60%60,n%60) : String(format:"%d:%02d",n/60,n%60)
}


// Measured release travel on the system timeline. Vertical drift never changes gain.
enum TimelineTravel {
    static func destination(start:Double,dx:Double,width:Double,duration:Double) -> Double {
        guard width > 0, duration > 0 else { return start }
        let distance = min(1,abs(dx)/width)
        let delta = pow(distance,1.23) * 1.03 * duration
        return min(duration,max(0,start + (dx < 0 ? -delta : delta)))
    }
}

struct TravelBar:View {
    @ObservedObject var engine:PlaybackSession
    @Binding var dragging:Bool
    let peek:Peek
    let ahead:Ahead
    @State private var anchor:Double?
    @State private var preview = 0.0
    @State private var resume = false
    @GestureState private var touching = false
    @Environment(\.scenePhase) private var phase
    private var shown:Double { anchor == nil ? engine.position : preview }

    private func finish(_ destination:Double?,allowPlay:Bool = true) {
        guard anchor != nil else { return }
        anchor = nil
        dragging = false
        peek.rest()
        if let destination { engine.seek(destination,resume:resume && allowPlay) }
        else { engine.pause(!resume || !allowPlay) }
    }

    var body:some View {
        GeometryReader { box in
            let width = max(1,box.size.width)
            let x = min(width,max(0,width * shown / max(1,engine.duration)))
            VStack(spacing:8) {
                ZStack(alignment:.leading) {
                    Capsule().fill(.white.opacity(0.35)).frame(height:dragging ? 8 : 5)
                    ForEach(ahead.spans,id:\.lowerBound) { one in
                        Capsule().fill(Look.peach.opacity(0.6)).frame(width:max(2,width*(one.upperBound-one.lowerBound)),height:dragging ? 8 : 5).offset(x:width*one.lowerBound)
                    }
                    Capsule().fill(Look.accent).frame(width:x,height:dragging ? 8 : 5)
                    Circle().fill(.white).frame(width:dragging ? 24 : 16,height:dragging ? 24 : 16).offset(x:min(width-16,max(0,x-8)))
                }.frame(height:24)
                HStack {
                    Text(timestamp(shown))
                    Spacer()
                    if ahead.active, let end = ahead.end(from:shown/max(1,engine.duration)) { Text("On this \(Screen.here.name) up to " + timestamp(end*engine.duration)); Spacer() }
                    Text("-" + timestamp(engine.duration-shown))
                }.font(.caption.monospacedDigit())
            }
            .frame(maxWidth:.infinity,maxHeight:.infinity)
            .overlay(alignment:.topLeading) {
                if dragging {
                    let card = peek.picture == nil ? 96.0 : 200.0
                    VStack(spacing:6) {
                        if let picture = peek.picture {
                            Image(decorative:picture,scale:1).resizable().scaledToFit().frame(width:card)
                                .clipShape(RoundedRectangle(cornerRadius:12))
                                .overlay { RoundedRectangle(cornerRadius:12).stroke(.white.opacity(0.3)) }
                        }
                        Text(timestamp(shown)).font(.headline.monospacedDigit()).frame(width:96,height:40).background(.regularMaterial,in:Capsule())
                    }
                    .fixedSize().frame(width:card,height:0,alignment:.bottom)
                    .offset(x:min(max(0,x-card/2),max(0,width-card)),y:4).allowsHitTesting(false)
                }
            }
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance:0,coordinateSpace:.local)
                .updating($touching) { _,state,_ in state = true }
                .onChanged { motion in
                    if anchor == nil {
                        resume = engine.playing
                        engine.pause(true)
                        anchor = engine.position
                        dragging = true
                    }
                    preview = TimelineTravel.destination(start:anchor ?? engine.position,dx:motion.translation.width,
                                                         width:width,duration:engine.duration)
                    peek.show(preview)
                }
                .onEnded { motion in
                    guard let anchor else { return }
                    let value = TimelineTravel.destination(start:anchor,dx:motion.translation.width,
                                                           width:width,duration:engine.duration)
                    finish(value,allowPlay:phase == .active)
                })
        }.frame(height:64)
        .accessibilityElement(children:.ignore)
        .accessibilityIdentifier("marquee-timeline")
        .accessibilityLabel("Playback position")
        .accessibilityValue(timestamp(shown) + " of " + timestamp(engine.duration))
        .accessibilityAdjustableAction { direction in
            engine.seek(engine.position + (direction == .increment ? 10 : -10))
        }
        .onChange(of:touching) { if !touching { finish(nil,allowPlay:phase == .active) } }
        .onChange(of:phase) { if phase != .active { finish(nil,allowPlay:false) } }
        .onDisappear { finish(nil,allowPlay:false) }
    }
}
