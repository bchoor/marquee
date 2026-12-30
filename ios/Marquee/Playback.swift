// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import UIKit
import AVFAudio
import Libmpv
import CryptoKit

private final class Surface: UIView {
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

private struct CanvasView:UIViewRepresentable {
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
    let index:Int
    var english:Bool { language == "en" }
    var role:String { forced ? "forced" : (described ? "described" : "main") }
    var key:String { "\(language):\(role):\(index)" }
    var name:String {
        let local = Locale.current.localizedString(forLanguageCode:language) ?? language
        return [local,codec,forced ? "Forced" : "",described ? "Audio description" : "", "#"+id]
            .filter { !$0.isEmpty }.joined(separator:" · ")
    }
    static func normalized(_ value:String) -> String {
        let base = value.lowercased().split(whereSeparator:{ $0 == "-" || $0 == "_" }).first.map(String.init) ?? ""
        guard (2...3).contains(base.count), base.allSatisfy({ $0.isASCII && $0.isLetter }) else { return "und" }
        return Locale.Language(identifier:base).languageCode?.identifier(.alpha2) ?? base
    }
    static func preferred(_ key:String,in options:[Track]) -> Track? {
        let parts = key.components(separatedBy:":")
        guard parts.count == 3 else { return nil }
        let matches = options.filter { $0.language == normalized(parts[0]) && $0.role == parts[1] }
        return matches.first { $0.index == Int(parts[2]) } ?? matches.first
    }
}

@MainActor final class PlaybackSession:ObservableObject {
    @Published fileprivate var surface = Surface()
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
    // Keep only fixed classifications. Never log raw libmpv messages, addresses or headers.
    private var certificateRejected = false
    private var httpStatus:Int?
    private func observeFailure(_ message:mpv_event_log_message) {
        let line = String(cString:message.text)
        if line.hasPrefix("tls: Peer certificate failed verification") { certificateRejected = true }
        for prefix in ["http: HTTP error ","https: HTTP error ","HTTP error "] where line.hasPrefix(prefix) {
            let digits = line.dropFirst(prefix.count).prefix(while:{ $0.isNumber })
            if digits.count == 3, let code = Int(digits), (400...599).contains(code) { httpStatus = code }
        }
    }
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
    private static let verifiedRoots:URL? = {
        guard let url = Bundle.main.url(forResource:"MediaRoots",withExtension:"pem"),
              let data = try? Data(contentsOf:url),
              SHA256.hash(data:data).map({ String(format:"%02x",$0) }).joined() ==
                "e356a5219f234da64b8589947e3a6f1ed9fc0906358c8d354d804bf3c0ff2f12" else { return nil }
        return url
    }()
    private var handle:OpaquePointer?
    private var previous:String?
    var seeking:Bool { pendingSeek != nil }
    private var pendingSeek:Double?
    private var resumeAfterSeek = false
    private var seekStarted = Date.distantPast
    private var lastProgress = Date()
    private var trackCount = -1
    private let preferences = UserDefaults.standard
    private let keys = ["file-format","video-codec","width","height","video-params/aspect","container-fps","video-bitrate",
                        "hwdec-current","audio-codec","aid","sid","speed","frame-drop-count","demuxer-cache-duration"]
    enum Failure:Error { case trust,setup,unsupported,stalled,decode,seek }

    func value(_ key:String) -> String {
        guard let handle, let ptr = mpv_get_property_string(handle,key) else { return "unknown" }
        defer { mpv_free(ptr) }
        return String(cString:ptr)
    }
    func set(_ key:String,_ value:String) {
        if let handle { mpv_set_property_string(handle,key,value) }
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
    private func open(_ path:String) throws {
        guard send(["loadfile",path,"replace"]) else { throw Failure.decode }
    }
    @discardableResult private func send(_ words:[String]) -> Bool {
        guard let handle else { return false }
        var args:[UnsafePointer<CChar>?] = words.map { UnsafePointer<CChar>(strdup($0)) }
        args.append(nil)
        defer { for ptr in args { if let ptr { free(UnsafeMutablePointer(mutating:ptr)) } } }
        return mpv_command_async(handle,0,&args) >= 0
    }
    private func updateMetrics() {
        metrics = Dictionary(uniqueKeysWithValues:keys.map { ($0,value($0)) })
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
        var items = [Track]()
        for i in 0..<count {
            let prefix = "track-list/\(i)/"
            let kind = value(prefix+"type")
            guard ["audio","sub"].contains(kind) else { continue }
            let lang = Track.normalized(value(prefix+"lang"))
            let codec = value(prefix+"codec")
            let safe = codec.count <= 24 && codec.allSatisfy { $0.isLetter || $0.isNumber || "_-".contains($0) }
            items.append(Track(id:value(prefix+"id"),type:kind,language:lang,codec:safe ? codec : "unknown",
                               forced:value(prefix+"forced") == "yes",described:value(prefix+"visual-impaired") == "yes",
                               index:items.filter { $0.type == kind }.count))
        }
        tracks = items
        selectTracks()
    }
    func choose(_ type:String,_ choice:String) {
        preferences.set(choice,forKey:type == "audio" ? "player.audio" : "player.captions")
        selectTracks()
    }
    private func selectTracks() {
        let audio = tracks.filter { $0.type == "audio" }
        let subs = tracks.filter { $0.type == "sub" }
        let requested = preferences.string(forKey:"player.audio") ?? ""
        let captions = preferences.string(forKey:"player.captions") ?? ""
        let preferred = Track.preferred(requested,in:audio) ?? audio.first { $0.english && !$0.described }
        let chosen = preferred ?? audio.first { $0.english } ?? audio.first { $0.id == value("aid") } ?? audio.first
        if let chosen { set("aid",chosen.id) }
        let full = chosen?.english == false || UIAccessibility.isClosedCaptioningEnabled
        let automatic = subs.first { $0.english && $0.forced != full } ?? subs.first { $0.english && $0.forced }
        let subtitle = Track.preferred(captions,in:subs) ?? automatic
        set("sid",captions == "off" ? "no" : subtitle?.id ?? "no")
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
        guard send(["seek",String(time),"absolute+exact"]) else {
            pause(!resumeAfterSeek)
            return
        }
        pendingSeek = time
        seekStarted = Date()
        position = time
    }
    func toggle() {
        if value("eof-reached") == "yes" && seekable { seek(0,resume:true) }
        else { pause(playing) }
    }

    private func configure(_ stream:Stream) async throws {
        let url = stream.url
        let local = url.isFileURL && url.standardizedFileURL.path.hasPrefix(Bundle.main.bundleURL.path + "/")
        let plain = stream.confirmedLiveHTTP && url.scheme?.lowercased() == "http"
        guard local || ((plain || url.scheme?.lowercased() == "https") && url.host?.isEmpty == false &&
                        url.user == nil && url.password == nil) else { throw Failure.unsupported }
        for _ in 0..<50 {
            if surface.bounds.width > 1 && surface.bounds.height > 1 && surface.window != nil { break }
            try await Task.sleep(for:.milliseconds(100))
        }
        try Task.checkCancellation()
        guard surface.bounds.width > 1, surface.window != nil, let mpv = mpv_create() else { throw Failure.setup }
        handle = mpv
        surface.layoutIfNeeded()
        guard surface.metal.superlayer != nil else { throw Failure.setup }
        var wid = Int64(Int(bitPattern:Unmanaged.passUnretained(surface.metal).toOpaque()))
        guard mpv_set_option(mpv,"wid",MPV_FORMAT_INT64,&wid) >= 0 else { throw Failure.setup }
        let protocols = local ? "file,crypto" : (plain ? "http,https,tls,tcp,crypto" : "https,tls,tcp,crypto")
        let restrictions = "protocol_whitelist=[" + protocols + "]"
        var settings = [("config","no"),("vo","gpu-next"),("gpu-api","vulkan"),("gpu-context","moltenvk"),
                        ("hwdec","videotoolbox"),("keep-open","yes"),("pause","yes"),("msg-level","all=no"),
                        ("sub-auto","no"),("audio-file-auto","no"),("tls-verify","yes"),("network-timeout","20"),
                        ("stream-lavf-o",restrictions),("demuxer-lavf-o",restrictions)]
        if !local {
            guard let roots = Self.verifiedRoots else { throw Failure.trust }
            settings.append(("tls-ca-file",roots.path))
        }
        if !local, let agent = stream.userAgent { settings.append(("user-agent",agent)) }
        for (key,value) in settings {
            let status = mpv_set_option_string(mpv,key,value)
            guard status >= 0 else { errorCode = status; throw Failure.setup }
        }
        guard mpv_initialize(mpv) >= 0 else { throw Failure.setup }
        mpv_request_log_messages(mpv,"warn")
        try open(local ? url.path : url.absoluteString)
    }

    private func poll() throws {
        guard let handle else { throw CancellationError() }
        // libmpv delivers queued diagnostics after END_FILE. Drain before classifying.
        var failureCode:Int32?
        while let event = mpv_wait_event(handle,0), event.pointee.event_id != MPV_EVENT_NONE {
            if event.pointee.event_id == MPV_EVENT_LOG_MESSAGE, let data = event.pointee.data {
                observeFailure(data.assumingMemoryBound(to:mpv_event_log_message.self).pointee)
            }
            if event.pointee.event_id == MPV_EVENT_END_FILE, let data = event.pointee.data {
                let end = data.assumingMemoryBound(to:mpv_event_end_file.self).pointee
                if end.error < 0 { failureCode = end.error }
            }
            if event.pointee.error < 0 && failureCode == nil { failureCode = event.pointee.error }
        }
        if let failureCode { errorCode = failureCode; throw Failure.decode }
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
            } else if now.timeIntervalSince(seekStarted) > 20 { throw Failure.seek }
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
        if !playing { lastProgress = now }
        if ready && now.timeIntervalSince(lastProgress) > 45 { throw Failure.stalled }
    }

    func start(_ stream:Stream,at offset:Double,paused:Bool) async {
        failure = nil
        httpStatus = nil
        certificateRejected = false
        errorCode = nil
        let audio = AVAudioSession.sharedInstance()
        do {
            try audio.setCategory(.playback,mode:.moviePlayback)
            try audio.setActive(true)
            try await configure(stream)
            let deadline = Date().addingTimeInterval(45)
            while !Task.isCancelled {
                try await Task.sleep(for:.milliseconds(150))
                try poll()
                if value("vo-configured") == "yes" && value("width") != "unknown" { break }
                if Date() > deadline { throw Failure.stalled }
            }
            try Task.checkCancellation()
            loadTracks()
            if offset.isFinite && offset > 0 && offset < duration-1 && seekable {
                seek(offset,resume:!paused)
                while pendingSeek != nil { try await Task.sleep(for:.milliseconds(100)); try poll() }
            } else { pause(paused) }
            updateMetrics()
            lastProgress = Date()
            ready = true
            var ticks = 0
            while !Task.isCancelled {
                try await Task.sleep(for:.milliseconds(200))
                try poll()
                ticks += 1
                if ticks % 5 == 0 { loadTracks(); updateMetrics() }
            }
        } catch is CancellationError { return }
        catch {
            guard !Task.isCancelled else { return }
            if let reason = error as? Failure {
                switch reason {
                case .unsupported: failure = "Choose a direct HTTPS video or HLS stream."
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
        guard let mpv = handle else { return }
        set("pause","yes")
        hold(false)
        handle = nil
        pendingSeek = nil
        ready = false
        playing = false
        let address = Int(bitPattern:mpv)
        let keepAlive = surface
        DispatchQueue.global(qos:.userInitiated).async {
            mpv_terminate_destroy(OpaquePointer(bitPattern:address))
            DispatchQueue.main.async { _ = keepAlive }
        }
    }
}
private enum PlayerChrome {
    static let button: CGFloat = 48
    // With the status bar hidden, landscape can have zero top safe inset.
    // Keep the *entire* button below the system edge gesture strip.
    static func top(_ compact: Bool) -> CGFloat { compact ? 28 : 4 }
}

private struct VideoTouch: UIViewRepresentable {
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


private func timestamp(_ time:Double) -> String {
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

private struct TravelBar:View {
    @ObservedObject var engine:PlaybackSession
    @Binding var dragging:Bool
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
        if let destination { engine.seek(destination,resume:resume && allowPlay) }
        else { engine.pause(!resume || !allowPlay) }
    }

    var body:some View {
        GeometryReader { box in
            let width = max(1,box.size.width)
            let x = min(width,max(0,width * shown / max(1,engine.duration)))
            VStack(spacing:8) {
                ZStack(alignment:.leading) {
                    Capsule().fill(.white.opacity(0.35))
                    Capsule().fill(.white).frame(width:x)
                }.frame(height:dragging ? 11 : 7)
                HStack {
                    Text(timestamp(shown))
                    Spacer()
                    Text("−" + timestamp(engine.duration-shown))
                }.font(.caption.monospacedDigit())
            }
            .frame(maxWidth:.infinity,maxHeight:.infinity)
            .overlay(alignment:.topLeading) {
                if dragging {
                    Text(timestamp(shown)).font(.headline.monospacedDigit()).frame(width:96,height:40)
                        .background(.regularMaterial,in:Capsule())
                        .offset(x:min(max(0,x-48),max(0,width-96)),y:-35).allowsHitTesting(false)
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
        .onChange(of:touching) { down in if !down { finish(nil,allowPlay:phase == .active) } }
        .onChange(of:phase) { if $0 != .active { finish(nil,allowPlay:false) } }
        .onDisappear { finish(nil,allowPlay:false) }
    }
}

struct Player:View {
    let stream:Stream
    let title:String
    let start:Double
    let remember:(Double,Double)->Void
    var live = false
    @StateObject private var engine = PlaybackSession()
    var body:some View {
        PlaybackView(engine:engine,stream:stream,title:title,start:start,startPaused:false,remember:remember,live:live)
    }
}

private enum Panel:String,Identifiable {
    case tracks = "Audio & Subtitles", stats = "Stats for Nerds", speed = "Playback speed"
    var id:String { rawValue }
}

struct PlaybackView:View {
    @ObservedObject var engine:PlaybackSession
    let stream:Stream
    let title:String
    let start:Double
    let startPaused:Bool
    let remember:(Double,Double)->Void
    var live = false
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    private var toolbarInset: CGFloat { PlayerChrome.top(verticalSizeClass == .compact) }
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @State private var panel:Panel?
    @State private var visible = true
    @State private var dragging = false
    @State private var feedback = ""
    @State private var feedbackID = 0
    @State private var retry = 0
    @State private var fill = false
    @State private var hideAfter = Date.distantFuture
    @State private var checkpoint:Double?
    @State private var originalIdleSetting:Bool?
    private func updateIdleTimer() {
        if originalIdleSetting == nil { originalIdleSetting = UIApplication.shared.isIdleTimerDisabled }
        UIApplication.shared.isIdleTimerDisabled = engine.playing || originalIdleSetting == true
    }
    private func restart() {
        if engine.duration > 0 && engine.position > 0 { checkpoint = engine.position }
        engine.reset()
        fill = false
        retry += 1
    }
    private func reveal() {
        visible = true
        hideAfter = Date().addingTimeInterval(4)
    }
    private var showing:Bool { visible || voiceOver || dragging }
    private func skip(_ seconds:Double) {
        guard engine.seekable && !dragging && !live else { return }
        if showing { reveal() }
        engine.seek(engine.position + seconds)
        feedback = seconds > 0 ? "+10 s" : "−10 s"
        feedbackID += 1
    }
    private func control(_ label:String,_ icon:String,_ action:@escaping ()->Void) -> some View {
        Button { reveal(); action() } label: { Image(systemName:icon).font(.title2).frame(width:PlayerChrome.button,height:PlayerChrome.button).contentShape(.interaction,Rectangle()) }
            .accessibilityLabel(label)
    }
    private var touch:VideoTouch {
        let ratio = Double(engine.metrics["video-params/aspect"] ?? "") ?? 0
        return VideoTouch(top:toolbarInset,aspect:CGFloat(ratio),fill:fill,shieldCenter:showing,toggle:{
            if visible { visible = false } else { reveal() }
        },skip:skip,hold:{ state in
            if state == .began && !live { engine.hold(true) }
            if [.ended,.cancelled,.failed].contains(state) { engine.hold(false) }
        })
    }
    private var toolbar:some View {
        HStack(spacing:8) {
            control("Close","xmark") { engine.hold(false); dismiss() }
                .background(.regularMaterial,in:Circle())
                .accessibilityIdentifier("player-close")
            if showing && engine.ready && engine.failure == nil {
                Text(title).font(.subheadline.bold()).lineLimit(1).layoutPriority(-1)
                    .allowsHitTesting(false)
                Spacer(minLength:0)
                HStack(spacing:0) {
                    control("Audio and subtitles","waveform") { panel = .tracks }
                    control("Stats for Nerds","chart.bar.fill") { panel = .stats }
                    control(fill ? "Fit" : "Fill","arrow.up.left.and.arrow.down.right") {
                        fill.toggle()
                    }
                    if !live {
                        control("Playback speed","speedometer") { panel = .speed }
                    }
                }.background(.regularMaterial,in:Capsule())
            } else { Spacer() }
        }.buttonStyle(.plain).padding(.horizontal,16).padding(.top,toolbarInset)
    }
    private var controls:some View {
        ZStack {
            LinearGradient(colors:[.black.opacity(0.8),.clear,.black.opacity(0.8)],startPoint:.top,endPoint:.bottom)
                .ignoresSafeArea().allowsHitTesting(false)
            VStack {
                Spacer()
                if live {
                    Label("LIVE",systemImage:"circle.fill").font(.caption.bold()).foregroundStyle(.red)
                        .padding(10).background(.regularMaterial,in:Capsule()).frame(height:64)
                } else if engine.seekable { TravelBar(engine:engine,dragging:$dragging) }
                else { Text("Seeking unavailable").font(.caption).frame(height:50) }
            }.padding(.horizontal,16)
            HStack(spacing:32) {
                if !live { control("Back 10 seconds","gobackward.10") { skip(-10) }.disabled(!engine.seekable) }
                control(engine.playing ? "Pause" : "Play",engine.playing ? "pause.fill" : "play.fill") { engine.toggle() }
                if !live { control("Forward 10 seconds","goforward.10") { skip(10) }.disabled(!engine.seekable) }
            }.padding(6).background(.ultraThinMaterial,in:Capsule()).opacity(dragging ? 0 : 1)
        }.buttonStyle(.plain)
    }
    private static let fields = [("file-format","Container"),("video-codec","Video"),("width","Width"),("height","Height"),
                                 ("container-fps","Frames per second"),("video-bitrate","Video bitrate (bit/s)"),
                                 ("hwdec-current","Hardware decoder"),("audio-codec","Audio codec"),
                                 ("speed","Playback speed"),("frame-drop-count","Dropped frames"),
                                 ("demuxer-cache-duration","Buffered seconds")]
    private func inspector(_ page:Panel) -> some View {
        NavigationStack {
            List {
                if page == .speed {
                    ForEach(["0.5","1","1.25","1.5","2"],id: \.self) { speed in
                        Button(speed+"×") { engine.hold(false); engine.set("speed",speed); panel = nil }
                    }
                } else if page == .tracks {
                    ForEach(["audio","sub"],id:\.self) { kind in
                        Section(kind == "audio" ? "Audio" : "Subtitles") {
                            Text("Selected · " + engine.trackName(kind)).foregroundStyle(.secondary)
                            Button("Automatic") { engine.choose(kind,"") }
                            if kind == "sub" { Button("Off") { engine.choose(kind,"off") } }
                            ForEach(engine.tracks.filter { $0.type == kind }) { track in
                                Button(track.name) { engine.choose(kind,track.key) }
                            }
                        }
                    }
                } else {
                    LabeledContent("Audio",value:engine.trackName("audio"))
                    LabeledContent("Subtitles",value:engine.trackName("sub"))
                    LabeledContent("Buffer stalls observed",value:String(engine.stalls))
                    ForEach(Self.fields.indices,id:\.self) { i in
                        let field = Self.fields[i]
                        LabeledContent(field.1,value:engine.metrics[field.0] ?? "Unknown")
                    }
                    if let code = engine.errorCode { Text("libmpv error \(code)") }
                    if stream.extraHeaders { Text("The source requested unsupported headers.") }
                    if let failure = engine.failure { Text(failure) }
                }
            }.navigationTitle(page.rawValue)
                .toolbar { Button("Done") { panel = nil } }
        }
    }
    var body:some View {
        ZStack {
            Color.black.ignoresSafeArea()
            CanvasView(surface:engine.surface,aspect:CGFloat(Double(engine.metrics["video-params/aspect"] ?? "") ?? 0),fill:fill).id(retry).ignoresSafeArea().allowsHitTesting(false)
            if let failure = engine.failure {
                VStack(spacing:18) {
                    Text(failure)
                    if let code = engine.errorCode { Text("libmpv error \(code)").font(.caption) }
                    Button("Retry",action:restart).buttonStyle(.borderedProminent).tint(.red)
                    Button("Stats for Nerds") { panel = .stats }

                }
                .padding().multilineTextAlignment(.center)
            } else if engine.ready {
                touch.ignoresSafeArea().accessibilityHidden(true)
                if showing { controls }
                if engine.buffering { ProgressView().offset(y:60).allowsHitTesting(false) }
                if engine.boosted || !feedback.isEmpty {
                    Text(engine.boosted ? "2×" : feedback).font(.headline).padding()
                        .background(.regularMaterial,in:Capsule()).offset(y:-80).allowsHitTesting(false)
                }
            } else {
                ProgressView("Opening video…")

            }
        }.overlay(alignment:.top) { toolbar }
            .preferredColorScheme(.dark).statusBarHidden().tint(.white)
            .sheet(item:$panel) { inspector($0) }
            .task(id:retry) { await engine.start(stream,at:checkpoint ?? start,paused:startPaused) }
            .task {
                while !Task.isCancelled {
                    do { try await Task.sleep(for:.milliseconds(300)) } catch { return }
                    if visible && !dragging && !engine.boosted && panel == nil && engine.playing && Date() > hideAfter { visible = false }
                }
            }
            .onChange(of:engine.ready) { _ in reveal() }
            .onChange(of:engine.playing) { _ in reveal(); updateIdleTimer() }
            .onChange(of:dragging) { _ in reveal() }
            .task(id:feedbackID) {
                do { try await Task.sleep(for:.milliseconds(800)); feedback = "" } catch {}
            }
            .onChange(of:panel) { _ in engine.hold(false); reveal() }
            .onChange(of:phase) { if $0 != .active { engine.hold(false); engine.pause(true) } }
            .onDisappear {
                if (engine.ready || engine.failure != nil) && engine.duration > 1 && engine.position > 0 { remember(engine.position,engine.duration) }
                if let originalIdleSetting { UIApplication.shared.isIdleTimerDisabled = originalIdleSetting }
                engine.close()
                try? AVAudioSession.sharedInstance().setActive(false,options:.notifyOthersOnDeactivation)
            }
    }
}
