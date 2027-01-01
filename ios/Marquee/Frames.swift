import CoreMedia
import Foundation
import Libavcodec
import Libavutil
import VideoToolbox

/// Reads H.264 and HEVC pictures through the video chip, several at once. Waiting for each one before handing over the next leaves the chip idle most of the time.
final class Frames:@unchecked Sendable {
    enum Failure:Error { case lost(OSStatus) }
    private var session:VTDecompressionSession?
    private let shape:CMVideoFormatDescription
    private let lock = NSCondition()
    /// The times of those on their way
    private var flying = [Int64]()
    private var here = [(time:Int64,picture:CVPixelBuffer)]()
    private var bad = 0
    private var lost:OSStatus?
    /// Pictures arrive in the order they are stored. This many are held back to hand them out in the order they are shown.
    private let depth:Int
    private let most = 6

    /// Nil when this file needs the slower way
    init?(_ par:AVCodecParameters,deep:Bool) {
        guard let (kind,box) = [AV_CODEC_ID_H264:(kCMVideoCodecType_H264,"avcC"),AV_CODEC_ID_HEVC:(kCMVideoCodecType_HEVC,"hvcC")][par.codec_id],
              par.extradata_size > 8, par.extradata[0] == 1 else { return nil }
        let atoms = [box:Data(bytes:par.extradata,count:Int(par.extradata_size))]
        var made:CMVideoFormatDescription?
        CMVideoFormatDescriptionCreate(allocator:nil,codecType:kind,width:par.width,height:par.height,
                                       extensions:[kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms:atoms] as CFDictionary,formatDescriptionOut:&made)
        guard let made else { return nil }
        shape = made
        depth = max(Int(par.video_delay),min(16,184_320/max(1,Int(par.width)*Int(par.height)/256)))
        let form = deep ? kCVPixelFormatType_420YpCbCr10BiPlanarVideoRange : kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        let wants = [kCVPixelBufferPixelFormatTypeKey:form,kCVPixelBufferIOSurfacePropertiesKey:[:] as CFDictionary] as [CFString:Any]
        #if targetEnvironment(simulator)
        let must = false
        #else
        let must = true
        #endif
        let how = [kVTVideoDecoderSpecification_RequireHardwareAcceleratedVideoDecoder:must] as CFDictionary
        guard VTDecompressionSessionCreate(allocator:nil,formatDescription:made,decoderSpecification:how,imageBufferAttributes:wants as CFDictionary,outputCallback:nil,decompressionSessionOut:&session) == noErr else { return nil }
    }
    deinit {
        guard let session else { return }
        VTDecompressionSessionWaitForAsynchronousFrames(session)
        VTDecompressionSessionInvalidate(session)
    }

    /// Hands over one packet, and waits only when enough are on their way
    func take(_ packet:AVPacket) throws {
        guard let session, let data = packet.data, packet.size > 0 else { return }
        var block:CMBlockBuffer?
        let size = Int(packet.size)
        guard CMBlockBufferCreateWithMemoryBlock(allocator:nil,memoryBlock:nil,blockLength:size,blockAllocator:nil,customBlockSource:nil,offsetToData:0,dataLength:size,flags:kCMBlockBufferAssureMemoryNowFlag,blockBufferOut:&block) == noErr,
              let block, CMBlockBufferReplaceDataBytes(with:data,blockBuffer:block,offsetIntoDestination:0,dataLength:size) == noErr else { return }
        var sample:CMSampleBuffer?, length = size
        guard CMSampleBufferCreateReady(allocator:nil,dataBuffer:block,formatDescription:shape,sampleCount:1,sampleTimingEntryCount:0,sampleTimingArray:nil,sampleSizeEntryCount:1,sampleSizeArray:&length,sampleBufferOut:&sample) == noErr, let sample else { return }
        let time = packet.pts
        guard time != Int64.min else { throw Failure.lost(0) }
        lock.lock()
        while flying.count >= most { lock.wait() }
        flying.append(time)
        let gone = lost
        lock.unlock()
        if let gone { throw Failure.lost(gone) }
        let code = VTDecompressionSessionDecodeFrame(session,sampleBuffer:sample,flags:[._EnableAsynchronousDecompression],infoFlagsOut:nil) { [self] code,_,picture,_,_ in
            lock.lock()
            land(time)
            if let picture, code == noErr { here.append((time,picture)); bad = 0 } else { missed(code) }
            lock.signal()
            lock.unlock()
        }
        if code != noErr { lock.lock(); land(time); missed(code); lock.unlock() }
    }
    private func land(_ time:Int64) { if let i = flying.firstIndex(of:time) { flying.remove(at:i) } }
    /// One damaged picture isn't worth losing the film for. A chip that was taken away, or a file that changes its shape on the way, is.
    private func missed(_ code:OSStatus) {
        bad += 1
        if code == kVTInvalidSessionErr || code == kVTVideoDecoderMalfunctionErr || bad > 60 { lost = code }
    }
    /// The next picture to show, if it is certain that none before it is still to come. `all` empties it at the end.
    func next(all:Bool = false) throws -> (time:Int64,picture:CVPixelBuffer)? {
        if all, let session { VTDecompressionSessionWaitForAsynchronousFrames(session) }
        lock.lock()
        defer { lock.unlock() }
        if let lost { throw Failure.lost(lost) }
        guard all || here.count + flying.count > depth, let i = here.indices.min(by:{ here[$0].time < here[$1].time }),
              flying.allSatisfy({ $0 > here[i].time }) else { return nil }
        return here.remove(at:i)
    }
}
