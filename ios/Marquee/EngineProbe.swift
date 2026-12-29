// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import UIKit
import Libmpv

// Isolated renderer experiment. Only the three bundled fixtures can be opened.
private final class Surface: UIView {
    override class var layerClass: AnyClass { CAMetalLayer.self }
    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 1, bounds.height > 1, let metal = layer as? CAMetalLayer else { return }
        metal.drawableSize = CGSize(width:bounds.width * contentScaleFactor,height:bounds.height * contentScaleFactor)
    }
}

private struct CanvasView:UIViewRepresentable {
    let surface:Surface
    func makeUIView(context:Context) -> Surface { surface }
    func updateUIView(_ view:Surface,context:Context) {}
}

@MainActor private final class Probe:ObservableObject {
    let surface = Surface()
    private var handle:OpaquePointer?
    @Published var report = "Preparing renderer"
    @Published var stats = ""
    @Published var position = 0.0
    @Published var duration = 1.0
    @Published var playing = true
    @Published var manual = false
    private var previous: String?
    private var log = ""
    enum Failure: Error { case setup, open, stalled, tracks, seek, speed, screenshot }
    func record(_ message:String) {
        report = message
        log += message + "\n"
        try? log.write(to:URL.documentsDirectory.appendingPathComponent("engine.log"),atomically:true,encoding:.utf8)
    }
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
            set("speed","2")
        } else if !down, let previous {
            set("speed",previous)
            self.previous = nil
        }
    }
    private func open(_ path:String) throws {
        guard send(["loadfile",path,"replace"]) else { throw Failure.open }
    }
    @discardableResult private func send(_ words:[String]) -> Bool {
        guard let handle else { return false }
        var args:[UnsafePointer<CChar>?] = words.map { UnsafePointer<CChar>(strdup($0)) }
        args.append(nil)
        defer { for ptr in args { if let ptr { free(UnsafeMutablePointer(mutating:ptr)) } } }
        return mpv_command_async(handle,0,&args) >= 0
    }
    private func readStats() {
        position = Double(value("time-pos")) ?? 0
        duration = max(1,Double(value("duration")) ?? 1)
        playing = value("pause") == "no"
        stats = ["file-format","video-codec","width","height","container-fps","hwdec-current","audio-codec","aid","sid","speed","frame-drop-count"].map { $0 + " " + value($0) }.joined(separator:" · ")
    }
    private func tick() async throws {
        try await Task.sleep(for:.milliseconds(200))
        if let handle {
            while let event = mpv_wait_event(handle,0), event.pointee.event_id != MPV_EVENT_NONE {
                if event.pointee.error < 0 {
                    record("ERROR " + String(event.pointee.error))
                    throw Failure.open
                }
            }
        }
        readStats()
    }
    private func check(_ ext:String) async throws {
        let file = ext == "m3u8" ? Bundle.main.url(forResource:"index",withExtension:ext,subdirectory:"SampleHLS") : Bundle.main.url(forResource:"signal",withExtension:ext)
        guard let file else { throw Failure.open }
        record("OPEN " + ext)
        try open(file.path)
        for _ in 0..<90 {
            try await tick()
            if value("filename") == file.lastPathComponent && position > 0.3 && value("vo-configured") == "yes" { break }
        }
        guard value("filename") == file.lastPathComponent, position > 0.3, value("vo-configured") == "yes",
              value("width") != "unknown", value("audio-codec") != "unknown" else { throw Failure.stalled }
        if ext != "m3u8" {
            set("aid","1")
            set("sid","no")
            try await tick()
            guard value("aid") == "1", value("sid") == "no" else { throw Failure.tracks }
            set("aid","2")
            set("sid","1")
            try await tick()
            guard value("aid") == "2", value("sid") == "1" else { throw Failure.tracks }
            seek(30)
            for _ in 0..<30 { try await tick(); if position >= 29 { break } }
            guard (29...36).contains(position) else { throw Failure.seek }
            set("speed","1.25")
            hold(true)
            try await tick()
            guard Double(value("speed")) == 2 else { throw Failure.speed }
            hold(false)
            guard Double(value("speed")) == 1.25 else { throw Failure.speed }
            set("speed","1")
        }
        let start = position
        for _ in 0..<10 { try await tick() }
        guard position > start + 0.8 else { throw Failure.stalled }
        #if targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("-await-screenshot") {
            // Let the shell finish capturing this frame before loading the next file.
            let ack = URL.documentsDirectory.appendingPathComponent(ext + ".captured")
            set("pause","yes")
            defer { set("pause","no") }
            guard value("pause") == "yes" else { throw Failure.screenshot }
            record("STAGE " + ext)
            for _ in 0..<150 {
                if FileManager.default.fileExists(atPath:ack.path) { break }
                try await Task.sleep(for:.milliseconds(200))
            }
            guard FileManager.default.fileExists(atPath:ack.path) else { throw Failure.screenshot }
            record("CAPTURED " + ext)
        }
        #endif
        record("PASS \(ext) \(start) -> \(position) " + stats)
    }
    @Published var tracks = [Track]()
    @Published var metrics = [String:String]()
    @Published var failure:String?
    @Published var boosted = false
    @Published var stalls = 0
    private var wasWaiting = false
    private var configured = false
    private var entered = false
    private let preferences = UserDefaults.standard
    private let keys = ["file-format","video-codec","width","height","container-fps","video-bitrate","hwdec-current","audio-codec","aid","sid","speed","frame-drop-count","demuxer-cache-duration","paused-for-cache"]
    private func updateMetrics() {
        let next = Dictionary(uniqueKeysWithValues:keys.map { ($0,value($0)) })
        let waiting = next["paused-for-cache"] == "yes"
        if waiting && !wasWaiting { stalls += 1 }
        wasWaiting = waiting
        metrics = next
        boosted = previous != nil
    }
    func trackName(_ type:String) -> String {
        let selected = metrics[type == "audio" ? "aid" : "sid"]
        if selected == "no" { return "Off" }
        return tracks.first { $0.type == type && $0.id == selected }?.name ?? "Unknown"
    }
    private func loadTracks() {
        let count = min(100,max(0,Int(value("track-list/count")) ?? 0))
        tracks = (0..<count).compactMap { index in
            let prefix = "track-list/\(index)/"
            let kind = value(prefix+"type")
            guard ["audio","sub"].contains(kind) else { return nil }
            return Track(id:value(prefix+"id"),type:kind,language:value(prefix+"lang"),
                         codec:value(prefix+"codec"),forced:value(prefix+"forced") == "yes")
        }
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
        let chosen = audio.first { $0.key == requested } ?? audio.first { $0.english } ?? audio.first
        if let chosen { set("aid",chosen.id) }
        let forced = chosen?.english == true && !UIAccessibility.isClosedCaptioningEnabled
        let automatic = subs.first { $0.english && $0.forced == forced }
        let subtitle = subs.first { $0.key == captions } ?? automatic
        set("sid",captions == "off" ? "no" : subtitle?.id ?? "no")
        updateMetrics()
    }
    func seek(_ target:Double) {
        guard target.isFinite, duration > 0 else { return }
        let time = min(duration,max(0,target))
        send(["seek",String(time),"absolute+exact"])
    }
    func toggle() {
        hold(false)
        if position >= duration-0.3 { seek(0) }
        set("pause",playing ? "yes" : "no")
    }
    private func configure() async throws {
        if configured { return }
        try await Task.sleep(for:.milliseconds(600))
        guard surface.bounds.width > 1, let mpv = mpv_create() else { throw Failure.setup }
        handle = mpv
        var wid = Int64(Int(bitPattern:Unmanaged.passUnretained(surface.layer).toOpaque()))
        guard mpv_set_option(mpv,"wid",MPV_FORMAT_INT64,&wid) >= 0 else { throw Failure.setup }
        for (key,value) in [("config","no"),("vo","gpu-next"),("gpu-api","vulkan"),("gpu-context","moltenvk"),("hwdec","videotoolbox"),("keep-open","yes")] {
            guard mpv_set_option_string(mpv,key,value) >= 0 else { throw Failure.setup }
        }
        guard mpv_initialize(mpv) >= 0 else { throw Failure.setup }
        configured = true
    }
    func start(_ ext:String,at offset:Double,automated:Bool) async {
        guard !entered else { return }
        entered = true
        defer { entered = false }
        failure = nil
        do {
            try await configure()
            if automated {
                for format in ["mp4","m3u8","mkv"] { try await check(format) }
                record("PASS engine")
            } else {
                guard let file = Bundle.main.url(forResource:"signal",withExtension:ext) else { throw Failure.open }
                try open(file.path)
                for _ in 0..<100 {
                    try await tick()
                    if value("filename") == file.lastPathComponent && value("vo-configured") == "yes" && duration > 1 { break }
                }
                guard duration > 1 && value("vo-configured") == "yes" else { throw Failure.stalled }
                if offset > 0 && offset < duration-1 { seek(offset) }
            }
            loadTracks()
            selectTracks()
            manual = true
            while !Task.isCancelled { try await tick(); updateMetrics() }
        } catch is CancellationError { hold(false) }
        catch {
            let detail = "Could not play this sample (\(error))."
            failure = detail
            record("FAIL " + detail + " " + stats)
        }
    }
    func close() {
        guard let mpv = handle else { return }
        hold(false)
        handle = nil
        configured = false
        manual = false
        let address = Int(bitPattern:mpv)
        let keepAlive = surface
        DispatchQueue.global(qos:.userInitiated).async {
            mpv_terminate_destroy(OpaquePointer(bitPattern:address))
            DispatchQueue.main.async { _ = keepAlive }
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


private func timestamp(_ time:Double) -> String {
    let n = Int(max(0,min(time,864000)))
    return n >= 3600 ? String(format:"%d:%02d:%02d",n/3600,n/60%60,n%60) : String(format:"%d:%02d",n/60,n%60)
}

private struct Track:Identifiable {
    let id:String
    let type:String
    let language:String
    let codec:String
    let forced:Bool
    var english:Bool { ["eng","en","english"].contains(language.lowercased()) }
    var name:String {
        let local = Locale.current.localizedString(forLanguageCode:language) ?? language
        return [local,codec,forced ? "Forced" : "", "#"+id].filter { !$0.isEmpty }.joined(separator:" · ")
    }
    var key:String { [language,codec,forced ? "forced" : "normal",id].joined(separator:"|") }
}

private enum Panel:String,Identifiable {
    case tracks = "Audio & Subtitles", stats = "Stats for Nerds"
    var id:String { rawValue }
}

struct SamplePlayer:View {
    let ext:String
    let start:Double
    let automated:Bool
    let remember:(Double,Double) -> Void
    @StateObject private var engine = Probe()
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @State private var panel:Panel?
    @State private var visible = true
    @State private var feedback = ""
    @State private var feedbackID = 0
    @State private var target:Double?
    @State private var retry = 0
    @State private var fill = false
    private var timeline:some View {
        // Standard system Slider for engine testing only. No custom tracking or hit testing.
        VStack {
            Slider(value:Binding(get:{ target ?? min(engine.position,engine.duration) },set:{ target = $0 }),
                   in:0...engine.duration,onEditingChanged:{ editing in
                if !editing, let time = target { engine.seek(time); target = nil }
            }).accessibilityLabel("Playback position")
            HStack {
                Text(timestamp(target ?? engine.position))
                Spacer()
                Text(timestamp(engine.duration))
            }.font(.caption.monospacedDigit())
        }
    }
    private func skip(_ seconds:Double) {
        engine.seek(engine.position + seconds)
        feedback = seconds > 0 ? "+10 s" : "−10 s"
        feedbackID += 1
    }
    private func control(_ label:String,_ icon:String,_ action:@escaping ()->Void) -> some View {
        Button(action:action) { Image(systemName:icon).font(.title2).frame(width:48,height:48) }
            .accessibilityLabel(label)
    }
    private var toolbar:some View {
        HStack(spacing:4) {
            if !automated { control("Close","chevron.down") { dismiss() } }
            Spacer()
            Button { panel = .tracks } label: { Label("Audio",systemImage:"waveform").frame(minHeight:48) }
                .accessibilityLabel("Audio and subtitles")
            control("Stats for Nerds","chart.bar.fill") { panel = .stats }
            control(fill ? "Fit" : "Fill","arrow.up.left.and.arrow.down.right") {
                fill.toggle()
                engine.set("panscan",fill ? "1" : "0")
            }
            Menu {
                ForEach(["0.5","1","1.25","1.5","2"],id:\.self) { speed in
                    Button(speed+"×") { engine.hold(false); engine.set("speed",speed) }
                }
            } label: { Image(systemName:"speedometer").frame(width:46,height:48) }
                .accessibilityLabel("Playback speed")
        }
    }
    private var controls:some View {
        ZStack {
            LinearGradient(colors:[.black.opacity(0.8),.clear,.black.opacity(0.8)],startPoint:.top,endPoint:.bottom)
                .ignoresSafeArea().allowsHitTesting(false)
            VStack {
                toolbar
                Spacer()
                timeline
            }.padding(.horizontal,16)
            HStack(spacing:32) {
                control("Back 10 seconds","gobackward.10") { skip(-10) }
                control(engine.playing ? "Pause" : "Play",engine.playing ? "pause.fill" : "play.fill") { engine.toggle() }
                control("Forward 10 seconds","goforward.10") { skip(10) }
            }.padding(6).background(.ultraThinMaterial,in:Capsule())
        }.buttonStyle(.plain)
    }
    private func inspector(_ page:Panel) -> some View {
        NavigationStack {
            List {
                if page == .tracks {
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
                    ForEach(engine.metrics.keys.sorted(),id:\.self) { key in
                        LabeledContent(key,value:engine.metrics[key] ?? "Unknown")
                    }
                    if let failure = engine.failure { Text(failure) }
                }
            }.navigationTitle(page.rawValue)
                .toolbar { Button("Done") { panel = nil } }
        }
    }
    var body:some View {
        ZStack {
            Color.black.ignoresSafeArea()
            CanvasView(surface:engine.surface).ignoresSafeArea().allowsHitTesting(false)
            if let failure = engine.failure {
                VStack(spacing:18) {
                    Text(failure)
                    Button("Retry") { engine.close(); retry += 1 }
                    Button("Stats for Nerds") { panel = .stats }
                    if !automated { Button("Close") { dismiss() } }
                }
            } else if engine.manual {
                VideoTouch(toggle:{ visible.toggle() },skip:skip,hold:{ state in
                    if state == .began { engine.hold(true) }
                    if [.ended,.cancelled,.failed].contains(state) { engine.hold(false) }
                }).ignoresSafeArea().accessibilityHidden(true)
                if visible || voiceOver { controls }
                if engine.boosted || !feedback.isEmpty {
                    Text(engine.boosted ? "2×" : feedback).font(.headline).padding()
                        .background(.regularMaterial,in:Capsule()).offset(y:-80).allowsHitTesting(false)
                }
            } else {
                VStack { Spacer(); Text(engine.report).font(.caption).padding().background(.regularMaterial,in:Capsule()) }
            }
        }.preferredColorScheme(.dark).statusBarHidden().tint(.white)
            .sheet(item:$panel) { inspector($0) }
            .task(id:retry) { await engine.start(ext,at:start,automated:automated) }
            .task(id:feedbackID) {
                do { try await Task.sleep(for:.milliseconds(800)); feedback = "" } catch {}
            }
            .onChange(of:panel) { _ in engine.hold(false) }
            .onChange(of:phase) { if $0 != .active { target = nil; engine.hold(false) } }
            .onDisappear {
                if engine.manual && engine.duration > 1 { remember(engine.position,engine.duration) }
                engine.close()
            }
    }
}

@main struct EngineProbe:App {
    var body:some Scene {
        WindowGroup {
            #if targetEnvironment(simulator)
            if ProcessInfo.processInfo.arguments.contains("-engine-smoke") {
                SamplePlayer(ext:"mkv",start:0,automated:true,remember:{ _,_ in })
            } else { SampleLibrary() }
            #else
            SamplePlayer(ext:"mkv",start:0,automated:true,remember:{ _,_ in })
            #endif
        }
    }
}
