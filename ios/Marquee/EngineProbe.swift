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
    enum Failure: Error { case setup, open, stalled, tracks, seek, speed }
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
        guard let handle else { throw Failure.setup }
        var args:[UnsafePointer<CChar>?] = ["loadfile",path,"replace"].map { UnsafePointer<CChar>(strdup($0)) }
        args.append(nil)
        defer { for ptr in args { if let ptr { free(UnsafeMutablePointer(mutating:ptr)) } } }
        guard mpv_command_async(handle,0,&args) >= 0 else { throw Failure.open }
    }
    private func readStats() {
        position = Double(value("time-pos")) ?? 0
        duration = max(1,Double(value("duration")) ?? 1)
        playing = value("pause") == "no"
        stats = ["file-format","video-codec","width","height","container-fps","hwdec-current","audio-codec","aid","sid","speed","frame-drop-count"].map { $0 + " " + value($0) }.joined(separator:" · ")
    }
    private func tick() async throws {
        try await Task.sleep(for:.milliseconds(200))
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
            set("time-pos","30")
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
        record("STAGE " + ext)
        for _ in 0..<10 { try await tick() }
        guard position > start + 0.8 else { throw Failure.stalled }
        record("PASS \(ext) \(start) -> \(position) " + stats)
    }
    func run() async {
        guard handle == nil else { return }
        do {
            try await Task.sleep(for:.milliseconds(600))
            guard surface.bounds.width > 1, let mpv = mpv_create() else { throw Failure.setup }
            handle = mpv
            var wid = Int64(Int(bitPattern:Unmanaged.passUnretained(surface.layer).toOpaque()))
            guard mpv_set_option(mpv,"wid",MPV_FORMAT_INT64,&wid) >= 0 else { throw Failure.setup }
            for (key,value) in [("config","no"),("vo","gpu-next"),("gpu-api","vulkan"),("gpu-context","moltenvk"),("hwdec","videotoolbox"),("keep-open","yes")] {
                guard mpv_set_option_string(mpv,key,value) >= 0 else { throw Failure.setup }
            }
            guard mpv_initialize(mpv) >= 0 else { throw Failure.setup }
            for ext in ["mp4","m3u8","mkv"] { try await check(ext) }
            record("PASS engine")
            manual = true
            while !Task.isCancelled { try await tick() }
        } catch is CancellationError { hold(false) }
        catch { record("FAIL \(error) " + stats) }
    }
}

private struct Demo:View {
    @StateObject private var engine = Probe()
    @GestureState private var holding = false
    @Environment(\.scenePhase) private var phase
    @State private var seeking:Double?
    var body:some View {
        VStack {
            CanvasView(surface:engine.surface)
                .gesture(LongPressGesture(minimumDuration:0.35,maximumDistance:40)
                    .sequenced(before:DragGesture(minimumDistance:0))
                    .updating($holding) { value,state,_ in
                        if case .second(true,_) = value { state = true }
                    })
                .onChange(of:holding) { if engine.manual { engine.hold($0) } }
            VStack {
                Text(engine.report).font(.headline)
                Text(engine.stats).font(.caption.monospacedDigit())
                Slider(value:Binding(get:{ seeking ?? min(engine.position,engine.duration) },set:{ seeking = $0 }),in:0...engine.duration,onEditingChanged:{ editing in
                    if !editing, let target = seeking { engine.set("time-pos",String(target)); seeking = nil }
                })
                HStack {
                    Button(engine.playing ? "Pause" : "Play") { engine.set("pause",engine.playing ? "yes" : "no") }
                    Spacer()
                    Menu("Audio") {
                        Button("English") { engine.set("aid","2") }
                        Button("French") { engine.set("aid","1") }
                    }
                    Menu("Captions") {
                        Button("English") { engine.set("sid","1") }
                        Button("Off") { engine.set("sid","no") }
                    }
                }
            }.padding().disabled(!engine.manual)
        }.preferredColorScheme(.dark).task { await engine.run() }
            .onChange(of:phase) { if $0 != .active { engine.hold(false) } }
    }
}

@main struct EngineProbe:App {
    var body:some Scene { WindowGroup { Demo() } }
}
