// SPDX-License-Identifier: GPL-3.0-or-later
import AVFoundation
import AVKit
import CoreVideo
import Libavcodec
import Libavformat
import Libavutil
import Observation
import SwiftUI

/// Reads one file's picture and hands it, still compressed, to the system's own layer. The sound stays with the player.
final class FilmFeed:@unchecked Sendable {
    let layer = AVSampleBufferDisplayLayer()
    private let queue = DispatchQueue(label:"floating.feed",qos:.userInitiated)
    private let lock = NSLock()
    private var gone = false
    private var input:UnsafeMutablePointer<AVFormatContext>?
    private var packet = av_packet_alloc()
    private var index:Int32 = -1
    private var kind:CMFormatDescription?
    /// For a download that is still coming
    private var reader:PartReader?
    private var showsFrom = 0.0
    private var closed:Bool { lock.withLock { gone } }
    let clock:CMTimebase?

    init() {
        var made:CMTimebase?
        CMTimebaseCreateWithSourceClock(allocator:nil,sourceClock:CMClockGetHostTimeClock(),timebaseOut:&made)
        clock = made
        layer.controlTimebase = made
        layer.videoGravity = .resizeAspect
        layer.backgroundColor = UIColor.black.cgColor
    }
    deinit {
        // Hanging up can wait on the network, so never here: the last owner may be the screen
        let own = reader != nil, reader = reader
        let input = input.map { Int(bitPattern:$0) }, packet = packet.map { Int(bitPattern:$0) }
        queue.async {
            var film = input.flatMap { UnsafeMutablePointer<AVFormatContext>(bitPattern:$0) }, piece = packet.flatMap { UnsafeMutablePointer<AVPacket>(bitPattern:$0) }
            film?.pointee.interrupt_callback = AVIOInterruptCB(callback:{ _ in 1 },opaque:nil)
            // A reader of our own isn't closed along with the file
            var pipe = own ? film?.pointee.pb : nil
            avformat_close_input(&film); av_packet_free(&piece)
            if pipe != nil { av_freep(&pipe!.pointee.buffer); avio_context_free(&pipe) }
            withExtendedLifetime(reader) {}
        }
    }

    /// True once the picture is on its way
    func open(_ stream:Stream,at time:Double) async -> Bool {
        await withCheckedContinuation { done in
            queue.async {
                guard let kind = self.look(stream) else { done.resume(returning:false); return }
                self.kind = kind
                self.jump(time)
                done.resume(returning:true)
            }
        }
    }
    func go(to time:Double) { queue.async { self.jump(time) } }
    func close() {
        lock.withLock { gone = true }
        reader?.stop()
        layer.sampleBufferRenderer.stopRequestingMediaData()
        layer.sampleBufferRenderer.flush(removingDisplayedImage:true)
    }

    private func look(_ stream:Stream) -> CMFormatDescription? {
        guard let (path,settings) = try? PlaybackSession.reading(stream) else { return nil }
        let given = Dictionary(settings,uniquingKeysWith:{ $1 })
        var options:OpaquePointer?
        defer { av_dict_free(&options) }
        av_dict_set(&options,"protocol_whitelist",stream.url.isFileURL ? "file,crypto" : stream.url.scheme == "http" ? "http,https,tls,tcp,crypto" : "https,tls,tcp,crypto",0)
        if let roots = given["tls-ca-file"] { av_dict_set(&options,"tls_verify","1",0); av_dict_set(&options,"ca_file",roots,0) }
        if let agent = given["user-agent"] { av_dict_set(&options,"user_agent",agent,0) }
        input = avformat_alloc_context()
        input?.pointee.interrupt_callback = AVIOInterruptCB(callback:{ Unmanaged<FilmFeed>.fromOpaque($0!).takeUnretainedValue().closed ? 1 : 0 },
                                                          opaque:Unmanaged.passUnretained(self).toOpaque())
        if stream.filling {
            guard let part = Transfers.shared.part(named:stream.url.lastPathComponent) else { return nil }
            let reader = PartReader(part) { [weak self] in self?.closed ?? true }
            self.reader = reader
            input?.pointee.pb = avio_alloc_context(av_malloc(65536).assumingMemoryBound(to:UInt8.self),65536,0,Unmanaged.passUnretained(reader).toOpaque(),{ me,to,most in
                guard let me, let to else { return -1 }
                let n = Unmanaged<PartReader>.fromOpaque(me).takeUnretainedValue().read(to,Int(most))
                return n > 0 ? Int32(n) : -541478725 // AVERROR_EOF
            },nil,{ me,to,how in
                let reader = Unmanaged<PartReader>.fromOpaque(me!).takeUnretainedValue()
                return how & AVSEEK_SIZE != 0 ? reader.total : how == SEEK_SET ? reader.seek(to) : -1
            })
        }
        guard avformat_open_input(&input,path,nil,&options) >= 0, let input, avformat_find_stream_info(input,nil) >= 0 else { return nil }
        index = av_find_best_stream(input,AVMEDIA_TYPE_VIDEO,-1,-1,nil,0)
        guard index >= 0, let par = input.pointee.streams[Int(index)]!.pointee.codecpar, let extra = par.pointee.extradata, par.pointee.extradata_size > 6 else { return nil }
        let codec:CMVideoCodecType, atom:String
        switch par.pointee.codec_id {
        case AV_CODEC_ID_HEVC where extra[0] == 1: (codec,atom) = (kCMVideoCodecType_HEVC,"hvcC")
        case AV_CODEC_ID_H264 where extra[0] == 1: (codec,atom) = (kCMVideoCodecType_H264,"avcC")
        case AV_CODEC_ID_AV1 where Screen.av1: (codec,atom) = (kCMVideoCodecType_AV1,"av1C")
        default: return nil
        }
        var about:[CFString:Any] = [kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms:[atom:Data(bytes:extra,count:Int(par.pointee.extradata_size))]]
        about[kCMFormatDescriptionExtension_ColorPrimaries] = CVColorPrimariesGetStringForIntegerCodePoint(Int32(par.pointee.color_primaries.rawValue))?.takeUnretainedValue()
        about[kCMFormatDescriptionExtension_TransferFunction] = CVTransferFunctionGetStringForIntegerCodePoint(Int32(par.pointee.color_trc.rawValue))?.takeUnretainedValue()
        about[kCMFormatDescriptionExtension_YCbCrMatrix] = CVYCbCrMatrixGetStringForIntegerCodePoint(Int32(par.pointee.color_space.rawValue))?.takeUnretainedValue()
        var made:CMFormatDescription?
        CMVideoFormatDescriptionCreate(allocator:nil,codecType:codec,width:par.pointee.width,height:par.pointee.height,extensions:about as CFDictionary,formatDescriptionOut:&made)
        return made
    }
    private var start:Double { input.map { $0.pointee.start_time == Int64.min ? 0 : Double($0.pointee.start_time)/Double(AV_TIME_BASE) } ?? 0 }
    private func jump(_ time:Double) {
        guard let input, !closed else { return }
        let out = layer.sampleBufferRenderer
        out.stopRequestingMediaData()
        out.flush()
        showsFrom = time
        av_seek_frame(input,-1,Int64((time+start)*Double(AV_TIME_BASE)),AVSEEK_FLAG_BACKWARD)
        out.requestMediaDataWhenReady(on:queue) { [weak self] in
            guard let self else { return }
            while out.isReadyForMoreMediaData, !self.closed {
                guard let sample = self.next() else { out.stopRequestingMediaData(); return }
                if out.status == .failed { out.flush() }
                out.enqueue(sample)
            }
        }
    }
    private func next() -> CMSampleBuffer? {
        guard let input, let packet, let kind else { return nil }
        while av_read_frame(input,packet) >= 0 {
            defer { av_packet_unref(packet) }
            guard packet.pointee.stream_index == index, packet.pointee.size > 0, packet.pointee.pts != Int64.min else { continue }
            let unit = av_q2d(input.pointee.streams[Int(index)]!.pointee.time_base), size = Int(packet.pointee.size)
            func at(_ value:Int64) -> CMTime { value == Int64.min ? .invalid : CMTime(seconds:Double(value)*unit-start,preferredTimescale:90000) }
            var block:CMBlockBuffer?, sample:CMSampleBuffer?, length = size
            guard CMBlockBufferCreateWithMemoryBlock(allocator:nil,memoryBlock:nil,blockLength:size,blockAllocator:nil,customBlockSource:nil,offsetToData:0,
                                                     dataLength:size,flags:kCMBlockBufferAssureMemoryNowFlag,blockBufferOut:&block) == noErr, let block,
                  CMBlockBufferReplaceDataBytes(with:packet.pointee.data,blockBuffer:block,offsetIntoDestination:0,dataLength:size) == noErr else { return nil }
            var timing = CMSampleTimingInfo(duration:packet.pointee.duration > 0 ? CMTime(seconds:Double(packet.pointee.duration)*unit,preferredTimescale:90000) : .invalid,
                                            presentationTimeStamp:at(packet.pointee.pts),decodeTimeStamp:at(packet.pointee.dts))
            guard CMSampleBufferCreateReady(allocator:nil,dataBuffer:block,formatDescription:kind,sampleCount:1,sampleTimingEntryCount:1,sampleTimingArray:&timing,
                                            sampleSizeEntryCount:1,sampleSizeArray:&length,sampleBufferOut:&sample) == noErr, let sample else { return nil }
            if let notes = CMSampleBufferGetSampleAttachmentsArray(sample,createIfNecessary:true) as? [NSMutableDictionary], let note = notes.first {
                if packet.pointee.flags & AV_PKT_FLAG_KEY == 0 { note[kCMSampleAttachmentKey_NotSync] = true }
                // Frames before the spot are only there to build the ones after it
                if timing.presentationTimeStamp.seconds < showsFrom - 0.1 { note[kCMSampleAttachmentKey_DoNotDisplay] = true }
            }
            return sample
        }
        return nil
    }
}

/// Picture in Picture: the player keeps the sound and the clock, the system's window follows them
@MainActor @Observable final class Floating:NSObject,AVPictureInPictureControllerDelegate,AVPictureInPictureSampleBufferPlaybackDelegate {
    enum Step { case off, opening, on }
    static let possible = AVPictureInPictureController.isPictureInPictureSupported()
    private(set) var step = Step.off
    private(set) var feed:FilmFeed?
    @ObservationIgnored private var window:AVPictureInPictureController?
    @ObservationIgnored private weak var engine:PlaybackSession?
    @ObservationIgnored private var asleep = false

    /// False when this file's picture can't float
    func open(_ stream:Stream,_ engine:PlaybackSession) async -> Bool {
        guard step == .off else { return true }
        step = .opening
        self.engine = engine
        let feed = FilmFeed()
        self.feed = feed
        let window = AVPictureInPictureController(contentSource:.init(sampleBufferDisplayLayer:feed.layer,playbackDelegate:self))
        window.delegate = self
        self.window = window
        guard await feed.open(stream,at:engine.position) else { close(); return false }
        follow(force:true)
        var asked = false
        // A start can be passed over without a word, so it is asked for again until the window is there
        for turn in 0..<60 where step == .opening {
            if turn % 10 == 0 || !asked, window.isPictureInPicturePossible, feed.layer.isReadyForDisplay { asked = true; window.startPictureInPicture() }
            try? await Task.sleep(for:.milliseconds(100))
        }
        if step == .opening { close() }
        return step == .on
    }
    /// Called as the player moves on
    func follow(force:Bool = false) {
        guard let engine, let feed, let clock = feed.clock else { return }
        let rate = engine.playing && !engine.buffering && !engine.seeking ? Double(engine.value("speed")) ?? 1 : 0
        let off = engine.position - CMTimebaseGetTime(clock).seconds
        if !force, abs(off) > 1.5 { feed.go(to:engine.position) }
        guard force || abs(off) > 0.12 || CMTimebaseGetRate(clock) != rate else { return }
        CMTimebaseSetRateAndAnchorTime(clock,rate:rate,anchorTime:CMTime(seconds:engine.position,preferredTimescale:90000),immediateSourceTime:CMClockGetTime(CMClockGetHostTimeClock()))
        window?.invalidatePlaybackState()
    }
    func back() { window?.stopPictureInPicture() }
    func close() {
        if step == .on { window?.stopPictureInPicture() }
        step = .off
        feed?.close()
        feed = nil
        window = nil
        wake()
    }
    /// The player's own picture needs the screen back
    func wake() {
        guard asleep, step == .off, UIApplication.shared.applicationState != .background else { return }
        asleep = false
        engine?.set("vid","auto")
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ c:AVPictureInPictureController) {
        step = .on
        asleep = true
        engine?.set("vid","no")
    }
    func pictureInPictureController(_ c:AVPictureInPictureController,failedToStartPictureInPictureWithError error:Error) { close() }
    func pictureInPictureControllerDidStopPictureInPicture(_ c:AVPictureInPictureController) {
        guard step == .on else { return }
        step = .off
        if UIApplication.shared.applicationState == .background { engine?.pause(true) }
        close()
    }
    func pictureInPictureController(_ c:AVPictureInPictureController,restoreUserInterfaceForPictureInPictureStopWithCompletionHandler done:@escaping (Bool) -> Void) { done(true) }

    func pictureInPictureController(_ c:AVPictureInPictureController,setPlaying playing:Bool) { engine?.pause(!playing); follow(force:true) }
    func pictureInPictureControllerTimeRangeForPlayback(_ c:AVPictureInPictureController) -> CMTimeRange {
        guard let engine, engine.seekable else { return CMTimeRange(start:.negativeInfinity,duration:.positiveInfinity) }
        return CMTimeRange(start:.zero,duration:CMTime(seconds:engine.duration,preferredTimescale:90000))
    }
    func pictureInPictureControllerIsPlaybackPaused(_ c:AVPictureInPictureController) -> Bool { engine?.playing != true }
    func pictureInPictureController(_ c:AVPictureInPictureController,didTransitionToRenderSize size:CMVideoDimensions) {}
    func pictureInPictureController(_ c:AVPictureInPictureController,skipByInterval by:CMTime,completion done:@escaping () -> Void) {
        if let engine { engine.seek(engine.position + by.seconds) }
        done()
    }
}

struct FilmFeedView:UIViewRepresentable {
    let feed:FilmFeed
    final class Holder:UIView {
        var film:CALayer? { didSet { oldValue?.removeFromSuperlayer(); if let film { layer.addSublayer(film) } } }
        override func layoutSubviews() {
            super.layoutSubviews()
            CATransaction.begin(); CATransaction.setDisableActions(true)
            film?.frame = bounds
            CATransaction.commit()
        }
    }
    func makeUIView(context:Context) -> Holder { let view = Holder(); view.film = feed.layer; return view }
    func updateUIView(_ view:Holder,context:Context) { if view.film !== feed.layer { view.film = feed.layer; view.setNeedsLayout() } }
}
