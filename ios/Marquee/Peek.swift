// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import Libmpv

/// The picture over the timeline while a finger moves along it
@MainActor @Observable final class Peek {
    private(set) var picture:CGImage?
    private var kept = [Int:CGImage]()
    private var reel:Reel?
    private var stream:Stream?
    private var step = 10.0
    private var wanted:Int?

    /// Nothing is opened, and no data used, until the first drag
    func ready(_ stream:Stream?,_ length:Double) {
        close()
        self.stream = stream
        step = max(5,length/200)
    }
    func show(_ time:Double) {
        guard let stream else { return }
        let slot = Int(time/step)
        guard slot != wanted else { return }
        wanted = slot
        if let have = kept[slot] { picture = have; return }
        if reel == nil {
            reel = Reel(stream) { [weak self] slot,image in Task { @MainActor in self?.take(slot,image) } }
        }
        reel?.want(slot,Double(slot)*step)
    }
    private func take(_ slot:Int,_ image:CGImage) {
        guard reel != nil else { return }
        kept[slot] = image
        // While the finger keeps moving, a near picture beats an old one
        if let wanted, abs(wanted-slot) <= 6 { picture = image }
    }
    func rest() { wanted = nil; picture = nil }
    func close() {
        reel?.close()
        reel = nil; stream = nil; wanted = nil; picture = nil; kept = [:]
    }
}

/// A second, silent player that only jumps to key frames. All of it runs on its own queue.
private final class Reel:@unchecked Sendable {
    private let queue = DispatchQueue(label:"player.peek",qos:.userInitiated)
    private let lock = NSLock()
    private let done:@Sendable (Int,CGImage) -> Void
    private var next:(Int,Double)?
    private var closed = false
    private var mpv:OpaquePointer?

    init(_ stream:Stream,_ done:@escaping @Sendable (Int,CGImage) -> Void) {
        self.done = done
        queue.async { self.open(stream) }
    }
    func want(_ slot:Int,_ time:Double) {
        lock.withLock { next = (slot,time) }
        queue.async { self.work() }
    }
    func close() {
        lock.withLock { closed = true; next = nil }
        queue.async { if let mpv = self.mpv { mpv_terminate_destroy(mpv) }; self.mpv = nil }
    }
    private var over:Bool { lock.withLock { closed } }

    private func open(_ stream:Stream) {
        guard !over, let shared = try? PlaybackSession.reading(stream), let mpv = mpv_create() else { return }
        self.mpv = mpv
        let own = [("vo","null"),("hwdec","videotoolbox-copy"),("aid","no"),("sid","no"),("pause","yes"),("hr-seek","no"),
                   ("demuxer-readahead-secs","0"),("demuxer-max-bytes","8MiB"),("vf","scale=w=400:h=-2")]
        for (key,value) in shared.settings + own { mpv_set_option_string(mpv,key,value) }
        guard mpv_initialize(mpv) >= 0, run(["loadfile",shared.path]), wait(MPV_EVENT_PLAYBACK_RESTART,15) else {
            mpv_terminate_destroy(mpv)
            self.mpv = nil
            return
        }
    }
    private func work() {
        guard let (slot,time) = lock.withLock({ () -> (Int,Double)? in defer { next = nil }; return next }), mpv != nil else { return }
        guard run(["seek",String(time),"absolute+keyframes"]), wait(MPV_EVENT_PLAYBACK_RESTART,6), let image = grab() else { return }
        done(slot,image)
    }
    private func wait(_ kind:mpv_event_id,_ seconds:Double) -> Bool {
        let end = Date().addingTimeInterval(seconds)
        while Date() < end, !over, let mpv {
            guard let event = mpv_wait_event(mpv,0.1) else { return false }
            if event.pointee.event_id == kind { return true }
            if event.pointee.event_id == MPV_EVENT_END_FILE || event.pointee.event_id == MPV_EVENT_SHUTDOWN { return false }
        }
        return false
    }
    private func run(_ words:[String],_ result:UnsafeMutablePointer<mpv_node>? = nil) -> Bool {
        guard let mpv else { return false }
        var args:[UnsafePointer<CChar>?] = words.map { UnsafePointer(strdup($0)) }
        args.append(nil)
        defer { for one in args { if let one { free(UnsafeMutablePointer(mutating:one)) } } }
        return result.map { mpv_command_ret(mpv,&args,$0) >= 0 } ?? (mpv_command(mpv,&args) >= 0)
    }
    private func grab() -> CGImage? {
        var node = mpv_node()
        guard run(["screenshot-raw","video"],&node) else { return nil }
        defer { mpv_free_node_contents(&node) }
        guard node.format == MPV_FORMAT_NODE_MAP, let list = node.u.list?.pointee, let names = list.keys, let values = list.values else { return nil }
        var width = 0, height = 0, stride = 0, data:Data?
        for i in 0..<Int(list.num) {
            guard let key = names[i] else { continue }
            switch String(cString:key) {
            case "w": width = Int(values[i].u.int64)
            case "h": height = Int(values[i].u.int64)
            case "stride": stride = Int(values[i].u.int64)
            case "data": if let bytes = values[i].u.ba?.pointee, let start = bytes.data { data = Data(bytes:start,count:bytes.size) }
            default: break
            }
        }
        guard width > 0, height > 0, let data, data.count >= stride*height, let source = CGDataProvider(data:data as CFData) else { return nil }
        return CGImage(width:width,height:height,bitsPerComponent:8,bitsPerPixel:32,bytesPerRow:stride,space:space,
                       bitmapInfo:[.byteOrder32Little,CGBitmapInfo(rawValue:CGImageAlphaInfo.noneSkipFirst.rawValue)],
                       provider:source,decode:nil,shouldInterpolate:true,intent:.defaultIntent)
    }
    /// The picture keeps the film's own colors, and the screen maps HDR down
    private var space:CGColorSpace {
        let curve = mpv.flatMap { mpv_get_property_string($0,"video-params/gamma") }
        defer { mpv_free(curve) }
        let name = switch curve.map({ String(cString:$0) }) {
        case "pq": CGColorSpace.itur_2100_PQ
        case "hlg": CGColorSpace.itur_2100_HLG
        default: CGColorSpace.sRGB
        }
        return CGColorSpace(name:name) ?? CGColorSpaceCreateDeviceRGB()
    }
}
