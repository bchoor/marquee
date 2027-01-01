// SPDX-License-Identifier: GPL-3.0-or-later
import CoreVideo
import Foundation
import Libavcodec
import Libavformat
import Libavutil
import Libswresample

/// Makes a smaller copy of a file on this device. The picture goes through the video chip both ways, whatever the container.
enum Shrinker {
    struct Goal:Sendable { let gigabytesAnHour:Double }
    /// How far over the goal a file may be before shrinking it is worth the battery and the lost detail
    static let slack = 1.2
    enum Failure:Error { case cancelled, unsupported, changed, broken(Int32) }
    /// How far it is, in seconds of the film, and how many pictures this run has made
    struct Step:Sendable { let at,total:Double; let frames:Int; var spent = Spent() }
    /// Seconds each part of the work has taken, which shows what holds it up. Sound runs beside the rest, and `waiting` is how long the rest stood still for it.
    struct Spent:Sendable { var reading = 0.0, decoding = 0.0, encoding = 0.0, sound = 0.0, waiting = 0.0 }

    private static let again = -EAGAIN, ended:Int32 = -541478725 // AVERROR_EOF
    private static let none = Int64.min // AV_NOPTS_VALUE
    @discardableResult private static func check(_ code:Int32) throws -> Int32 {
        guard code >= 0 else { throw Failure.broken(code) }
        return code
    }

    /// Whether a file takes more space an hour than the goal allows. Blocks; yes when its length can't be read.
    static func over(_ file:URL,_ gigabytesAnHour:Double) -> Bool {
        var opened:UnsafeMutablePointer<AVFormatContext>?
        guard avformat_open_input(&opened,file.path,nil,nil) >= 0 else { return true }
        defer { avformat_close_input(&opened) }
        guard let input = opened, avformat_find_stream_info(input,nil) >= 0, input.pointee.duration > 0,
              let bytes = (try? file.resourceValues(forKeys:[.fileSizeKey]))?.fileSize else { return true }
        let hours = Double(input.pointee.duration)/Double(AV_TIME_BASE)/3600
        return Double(bytes)/1e9/hours > gigabytesAnHour*slack
    }

    /// Blocks until done, going on from what an earlier run left. `step` says whether to go on.
    static func run(from source:URL,to target:URL,_ goal:Goal,quick:Bool = true,_ step:(Step) -> Bool) throws {
        var pieces = Piece.kept(target)
        if let cut = Piece.end(target), cut > (pieces.last?.until ?? 0) + 10_000 {
            let piece = Piece(file:Piece.name(target,cut),until:cut)
            try FileManager.default.moveItem(at:target,to:piece.file)
            pieces.append(piece)
        } else { try? FileManager.default.removeItem(at:target) }
        do { try make(from:source,to:target,goal,pieces.last,quick:quick,step) }
        catch is Frames.Failure {
            // The quick way lost its chip or didn't take this file. What it made is kept, and the plain way goes on.
            return try run(from:source,to:target,goal,quick:false,step)
        }
        catch Failure.changed {
            // The pieces were made another way, so they can't be put together with this one
            for piece in pieces { try? FileManager.default.removeItem(at:piece.file) }
            pieces = []
            try make(from:source,to:target,goal,nil,quick:quick,step)
        }
        if !pieces.isEmpty { try join(pieces,target) }
    }
    private static func make(from source:URL,to target:URL,_ goal:Goal,_ before:Piece?,quick:Bool,_ step:(Step) -> Bool) throws {
        var opened:UnsafeMutablePointer<AVFormatContext>?
        try check(avformat_open_input(&opened,source.path,nil,nil))
        defer { avformat_close_input(&opened) }
        guard let input = opened else { throw Failure.unsupported }
        try check(avformat_find_stream_info(input,nil))
        var made:UnsafeMutablePointer<AVFormatContext>?
        try check(avformat_alloc_output_context2(&made,nil,"matroska",target.path))
        guard let output = made else { throw Failure.unsupported }
        defer { avio_closep(&output.pointee.pb); avformat_free_context(output) }

        let index = av_find_best_stream(input,AVMEDIA_TYPE_VIDEO,-1,-1,nil,0)
        guard index >= 0, let film = input.pointee.streams[Int(index)] else { throw Failure.unsupported }
        let sounds = pickSounds(input,index)
        var budget = goal.gigabytesAnHour*8e9/3600
        var lanes = [Int32:Lane]()
        // The picture needs most of it, so the sound gets a quarter at most
        let most = Int64(budget/4/Double(max(1,sounds.count)))
        for one in sounds {
            let lane = try Sound(input.pointee.streams[Int(one)]!,output,most:most)
            budget -= Double(lane.rate)
            lanes[one] = lane
        }
        let picture = try Picture(film,input,output,rate:Int64(max(500_000,budget)),quick:quick)
        lanes[index] = picture
        for i in 0..<Int32(input.pointee.nb_streams) where input.pointee.streams[Int(i)]!.pointee.codecpar.pointee.codec_type == AVMEDIA_TYPE_SUBTITLE {
            lanes[i] = try Copy(input.pointee.streams[Int(i)]!,output)
        }
        av_dict_copy(&output.pointee.metadata,input.pointee.metadata,0)
        try check(avio_open(&output.pointee.pb,target.path,AVIO_FLAG_WRITE))
        try check(avformat_write_header(output,nil))
        if let before {
            guard try before.fits(picture.to) else { throw Failure.changed }
            for lane in lanes.values { lane.begins = before.until }
            // Without an index this fails, and it reads on from the start
            let time = av_rescale_q(before.until,Piece.clock,film.pointee.time_base)
            avformat_seek_file(input,index,Int64.min,time,time,0)
        }

        // Sound that is made anew is work for the processor, so it goes on beside the picture, each track by itself
        let sides = lanes.filter { ($0.value as? Sound)?.copies == false }.mapValues { Side($0) }
        defer { for side in sides.values { side.stop() } }
        var packet = av_packet_alloc()
        defer { av_packet_free(&packet) }
        let length = Double(input.pointee.duration)/Double(AV_TIME_BASE)
        var told = Date.distantPast
        var spent = Spent()
        while true {
            let from = now()
            let code = av_read_frame(input,packet)
            spent.reading += now()-from
            if code == ended { break }
            try check(code)
            defer { av_packet_unref(packet) }
            let i = packet!.pointee.stream_index
            guard let lane = lanes[i] else { continue }
            if i == index, packet!.pointee.pts != none, Date().timeIntervalSince(told) > 0.5 {
                told = Date()
                let time = Double(packet!.pointee.pts)*av_q2d(film.pointee.time_base)
                spent.decoding = picture.decoding; spent.encoding = picture.encoding
                spent.sound = sides.values.map(\.busy).max() ?? 0
                guard step(.init(at:max(0,time),total:length,frames:picture.count,spent:spent)) else { throw Failure.cancelled }
            }
            if let side = sides[i] {
                let start = now()
                try side.take(packet!)
                spent.waiting += now()-start
            } else { try lane.take(packet) }
        }
        for (i,lane) in lanes where sides[i] == nil { try lane.take(nil) }
        for side in sides.values { try side.finish() }
        try check(av_write_trailer(output))
        guard picture.count > 0 else { throw Failure.unsupported }
        _ = step(.init(at:length,total:length,frames:picture.count,spent:spent))
    }
    private static func now() -> Double { Double(DispatchTime.now().uptimeNanoseconds)/1e9 }

    /// The film's main sound, and the wanted language when that is another track
    private static func pickSounds(_ input:UnsafeMutablePointer<AVFormatContext>,_ film:Int32) -> [Int32] {
        let main = av_find_best_stream(input,AVMEDIA_TYPE_AUDIO,-1,film,nil,0)
        guard main >= 0 else { return [] }
        let skip = AV_DISPOSITION_COMMENT | AV_DISPOSITION_VISUAL_IMPAIRED
        func language(_ i:Int32) -> String {
            Track.normalized(av_dict_get(input.pointee.streams[Int(i)]!.pointee.metadata,"language",nil,0).map { String(cString:$0.pointee.value) } ?? "")
        }
        let want = Tongue.audio
        guard language(main) != want else { return [main] }
        let other = (0..<Int32(input.pointee.nb_streams)).first {
            let one = input.pointee.streams[Int($0)]!.pointee
            return one.codecpar.pointee.codec_type == AVMEDIA_TYPE_AUDIO && one.disposition & skip == 0 && language($0) == want
        }
        return [main] + (other.map { [$0] } ?? [])
    }

    // MARK: Going on after a stop
    /// What a run that was cut off left behind. It holds up to `until`, in thousandths of a second, where the next one starts with a whole picture.
    private struct Piece {
        let file:URL
        let until:Int64
        static let clock = AVRational(num:1,den:1000)
        static func name(_ target:URL,_ until:Int64) -> URL { target.deletingPathExtension().appendingPathExtension("\(until).mkv") }
        static func kept(_ target:URL) -> [Piece] {
            let start = target.deletingPathExtension().lastPathComponent + "."
            let all = (try? FileManager.default.contentsOfDirectory(at:target.deletingLastPathComponent(),includingPropertiesForKeys:nil)) ?? []
            return all.compactMap { file in
                let name = file.lastPathComponent
                guard name.hasPrefix(start), let until = Int64(name.dropFirst(start.count).dropLast(4)) else { return nil }
                return Piece(file:file,until:until)
            }.sorted { $0.until < $1.until }
        }
        /// The last whole picture far enough from the end that the sound and subtitles up to it are there too
        static func end(_ file:URL) -> Int64? {
            guard FileManager.default.fileExists(atPath:file.path) else { return nil }
            var opened:UnsafeMutablePointer<AVFormatContext>?
            guard avformat_open_input(&opened,file.path,nil,nil) >= 0 else { return nil }
            defer { avformat_close_input(&opened) }
            guard let input = opened else { return nil }
            let index = av_find_best_stream(input,AVMEDIA_TYPE_VIDEO,-1,-1,nil,0)
            guard index >= 0 else { return nil }
            var packet = av_packet_alloc(), whole = [Int64](), last = Int64.min
            defer { av_packet_free(&packet) }
            while av_read_frame(input,packet) >= 0 {
                if let one = packet?.pointee, one.stream_index == index, one.pts != none {
                    last = av_rescale_q(one.pts,input.pointee.streams[Int(index)]!.pointee.time_base,clock)
                    if one.flags & AV_PKT_FLAG_KEY != 0 { whole.append(last) }
                }
                av_packet_unref(packet)
            }
            return whole.last { $0 <= last-15_000 }
        }
        /// Only pictures described the same way can follow one another
        func fits(_ film:UnsafeMutablePointer<AVStream>) throws -> Bool {
            var opened:UnsafeMutablePointer<AVFormatContext>?
            try check(avformat_open_input(&opened,file.path,nil,nil))
            defer { avformat_close_input(&opened) }
            let index = av_find_best_stream(opened,AVMEDIA_TYPE_VIDEO,-1,-1,nil,0)
            guard index >= 0, let old = opened?.pointee.streams[Int(index)]?.pointee.codecpar.pointee else { return false }
            let new = film.pointee.codecpar.pointee
            guard old.width == new.width, old.height == new.height, old.extradata_size > 0, new.extradata_size > 0 else { return false }
            // The file keeps the encoder's three descriptions in a wrapping of its own, so each is looked for inside it
            let kept = Data(bytes:old.extradata,count:Int(old.extradata_size)), made = Data(bytes:new.extradata,count:Int(new.extradata_size))
            var parts = [Data](), from = made.range(of:Data([0,0,1]))
            while let mark = from {
                let next = made.range(of:Data([0,0,1]),in:mark.upperBound..<made.endIndex)
                var part = made[mark.upperBound..<(next?.lowerBound ?? made.endIndex)]
                while part.last == 0 { part.removeLast() }
                if let first = part.first, (32...34).contains(first >> 1 & 63) { parts.append(part) }
                from = next
            }
            return parts.count >= 3 && parts.allSatisfy { kept.range(of:$0) != nil }
        }
    }
    /// Puts the pieces and the last run into one file, without touching the pictures
    private static func join(_ pieces:[Piece],_ target:URL) throws {
        let whole = target.deletingPathExtension().appendingPathExtension("whole.mkv")
        try? FileManager.default.removeItem(at:whole)
        var made:UnsafeMutablePointer<AVFormatContext>?
        try check(avformat_alloc_output_context2(&made,nil,"matroska",whole.path))
        guard let output = made else { throw Failure.unsupported }
        defer { avio_closep(&output.pointee.pb); avformat_free_context(output) }
        var packet = av_packet_alloc(), from = Int64.min
        defer { av_packet_free(&packet) }
        for piece in pieces + [Piece(file:target,until:Int64.max)] {
            var opened:UnsafeMutablePointer<AVFormatContext>?
            try check(avformat_open_input(&opened,piece.file.path,nil,nil))
            defer { avformat_close_input(&opened) }
            guard let input = opened else { throw Failure.unsupported }
            if output.pointee.nb_streams == 0 {
                for i in 0..<Int(input.pointee.nb_streams) {
                    guard let old = input.pointee.streams[i], let new = avformat_new_stream(output,nil) else { throw Failure.unsupported }
                    try check(avcodec_parameters_copy(new.pointee.codecpar,old.pointee.codecpar))
                    new.pointee.codecpar.pointee.codec_tag = 0
                    new.pointee.time_base = old.pointee.time_base
                    new.pointee.avg_frame_rate = old.pointee.avg_frame_rate
                    new.pointee.disposition = old.pointee.disposition
                    av_dict_copy(&new.pointee.metadata,old.pointee.metadata,0)
                    av_dict_set(&new.pointee.metadata,"DURATION",nil,0)
                }
                av_dict_copy(&output.pointee.metadata,input.pointee.metadata,0)
                try check(avio_open(&output.pointee.pb,whole.path,AVIO_FLAG_WRITE))
                try check(avformat_write_header(output,nil))
            }
            guard input.pointee.nb_streams == output.pointee.nb_streams else { throw Failure.changed }
            while true {
                let code = av_read_frame(input,packet)
                if code == ended { break }
                try check(code)
                defer { av_packet_unref(packet) }
                let i = Int(packet!.pointee.stream_index), base = input.pointee.streams[i]!.pointee.time_base
                let time = av_rescale_q(packet!.pointee.pts,base,Piece.clock)
                guard time >= from, time < piece.until else { continue }
                av_packet_rescale_ts(packet,base,output.pointee.streams[i]!.pointee.time_base)
                packet!.pointee.pos = -1
                try check(av_interleaved_write_frame(output,packet))
            }
            from = piece.until
        }
        try check(av_write_trailer(output))
        avio_closep(&output.pointee.pb)
        _ = try FileManager.default.replaceItemAt(target,withItemAt:whole)
        for piece in pieces { try? FileManager.default.removeItem(at:piece.file) }
    }

    // MARK: One stream each
    /// Gives a stream a thread of its own. It may fall a few seconds behind, no more, so that the streams stay side by side in the file.
    private final class Side:@unchecked Sendable {
        private let lane:Lane
        private let lock = NSCondition()
        private var waiting = [(packet:UnsafeMutablePointer<AVPacket>,at:Double)]()
        private var last = false, over = false, gone = false
        private var fault:Error?
        private var took = 0.0
        private let most = 3.0
        var busy:Double { lock.withLock { took } }
        init(_ lane:Lane) {
            self.lane = lane
            let thread = Thread { self.work() }
            thread.qualityOfService = .userInitiated
            thread.stackSize = 1 << 20
            thread.start()
        }
        func take(_ packet:UnsafeMutablePointer<AVPacket>) throws {
            let time = packet.pointee.pts != none ? Double(packet.pointee.pts)*av_q2d(lane.from.pointee.time_base) : nil
            guard let copy = av_packet_clone(packet) else { throw Failure.unsupported }
            lock.lock()
            defer { lock.unlock() }
            let at = time ?? waiting.last?.at ?? 0
            while fault == nil, let first = waiting.first, at-first.at > most { lock.wait() }
            if let fault { var copy:UnsafeMutablePointer<AVPacket>? = copy; av_packet_free(&copy); throw fault }
            waiting.append((copy,at))
            lock.broadcast()
        }
        /// Waits until all of it is written
        func finish() throws {
            lock.lock()
            defer { lock.unlock() }
            last = true
            lock.broadcast()
            while !gone { lock.wait() }
            if let fault { throw fault }
        }
        /// Ends it where it is. Nothing of it runs after this.
        func stop() {
            lock.lock()
            defer { lock.unlock() }
            over = true
            lock.broadcast()
            while !gone { lock.wait() }
            for one in waiting { var packet:UnsafeMutablePointer<AVPacket>? = one.packet; av_packet_free(&packet) }
            waiting = []
        }
        private func work() {
            lock.lock()
            while !over, fault == nil {
                guard !waiting.isEmpty || last else { lock.wait(); continue }
                var packet = waiting.isEmpty ? nil : waiting.removeFirst().packet
                let end = packet == nil
                lock.broadcast()
                lock.unlock()
                let start = now()
                var bad:Error?
                do { try lane.take(packet) } catch { bad = error }
                av_packet_free(&packet)
                lock.lock()
                took += now()-start
                fault = bad
                if end { break }
            }
            gone = true
            lock.broadcast()
            lock.unlock()
        }
    }
    private static let writing = NSLock()
    private class Lane {
        let from:UnsafeMutablePointer<AVStream>
        let to:UnsafeMutablePointer<AVStream>
        let output:UnsafeMutablePointer<AVFormatContext>
        /// Everything before this is in an earlier piece
        var begins = Int64.min
        init(_ from:UnsafeMutablePointer<AVStream>,_ output:UnsafeMutablePointer<AVFormatContext>) throws {
            guard let to = avformat_new_stream(output,nil) else { throw Failure.unsupported }
            self.from = from; self.to = to; self.output = output
            to.pointee.disposition = from.pointee.disposition
            av_dict_copy(&to.pointee.metadata,from.pointee.metadata,0)
            // The old sizes and bit rates no longer hold
            for key in ["BPS","NUMBER_OF_BYTES","NUMBER_OF_FRAMES","BPS-eng","NUMBER_OF_BYTES-eng","NUMBER_OF_FRAMES-eng"] { av_dict_set(&to.pointee.metadata,key,nil,0) }
        }
        /// A packet of this stream; nil at the end
        func take(_ packet:UnsafeMutablePointer<AVPacket>?) throws {}
        func write(_ packet:UnsafeMutablePointer<AVPacket>,_ base:AVRational) throws {
            av_packet_rescale_ts(packet,base,to.pointee.time_base)
            packet.pointee.stream_index = to.pointee.index
            packet.pointee.pos = -1
            if begins != Int64.min, packet.pointee.pts != none, av_rescale_q(packet.pointee.pts,to.pointee.time_base,Piece.clock) < begins { return }
            try writing.withLock { _ = try check(av_interleaved_write_frame(output,packet)) }
        }
    }
    private class Copy:Lane {
        override init(_ from:UnsafeMutablePointer<AVStream>,_ output:UnsafeMutablePointer<AVFormatContext>) throws {
            try super.init(from,output)
            try check(avcodec_parameters_copy(to.pointee.codecpar,from.pointee.codecpar))
            to.pointee.codecpar.pointee.codec_tag = 0
            to.pointee.time_base = from.pointee.time_base
        }
        override func take(_ packet:UnsafeMutablePointer<AVPacket>?) throws {
            if let packet { try write(packet,from.pointee.time_base) }
        }
    }
    /// Decodes and encodes; what happens to a frame in between is the subclass's business
    private class Remake:Lane {
        var decoder:UnsafeMutablePointer<AVCodecContext>?
        var encoder:UnsafeMutablePointer<AVCodecContext>?
        private var frame = av_frame_alloc()
        private var out = av_packet_alloc()
        fileprivate(set) var decoding = 0.0, encoding = 0.0
        deinit {
            avcodec_free_context(&decoder); avcodec_free_context(&encoder)
            av_frame_free(&frame); av_packet_free(&out)
        }
        func reader() throws -> UnsafeMutablePointer<AVCodecContext> {
            let par = from.pointee.codecpar!
            guard let codec = avcodec_find_decoder(par.pointee.codec_id), let made = avcodec_alloc_context3(codec) else { throw Failure.unsupported }
            decoder = made
            try check(avcodec_parameters_to_context(made,par))
            made.pointee.pkt_timebase = from.pointee.time_base
            return made
        }
        func maker(_ name:String) throws -> UnsafeMutablePointer<AVCodecContext> {
            guard let codec = avcodec_find_encoder_by_name(name), let made = avcodec_alloc_context3(codec) else { throw Failure.unsupported }
            encoder = made
            made.pointee.flags |= AV_CODEC_FLAG_GLOBAL_HEADER
            return made
        }
        func frame(_ frame:UnsafeMutablePointer<AVFrame>?) throws {}
        override func take(_ packet:UnsafeMutablePointer<AVPacket>?) throws {
            // One damaged packet isn't worth losing the film for
            var start = now()
            let sent = avcodec_send_packet(decoder,packet)
            if sent < 0 && sent != -1094995529 { try check(sent) } // AVERROR_INVALIDDATA
            while true {
                let code = avcodec_receive_frame(decoder,frame)
                decoding += now()-start
                defer { start = now() }
                if code == again { return }
                if code == ended { break }
                try check(code)
                defer { av_frame_unref(frame) }
                try frame(frame)
            }
            try frame(nil)
            try encode(nil)
        }
        func encode(_ frame:UnsafeMutablePointer<AVFrame>?) throws {
            let start = now()
            defer { encoding += now()-start }
            try check(avcodec_send_frame(encoder,frame))
            while true {
                let code = avcodec_receive_packet(encoder,out)
                if code == again || code == ended { return }
                try check(code)
                try write(out!,encoder!.pointee.time_base)
                av_packet_unref(out)
            }
        }
    }
    private final class Picture:Remake {
        private(set) var count = 0
        private var last = Int64.min
        private var chip:Frames?
        init(_ from:UnsafeMutablePointer<AVStream>,_ input:UnsafeMutablePointer<AVFormatContext>,_ output:UnsafeMutablePointer<AVFormatContext>,rate:Int64,quick:Bool) throws {
            try super.init(from,output)
            let par = from.pointee.codecpar!, sides = UnsafeBufferPointer(start:par.pointee.coded_side_data,count:Int(par.pointee.nb_coded_side_data))
            // Dolby Vision with no ordinary picture underneath would come out in the wrong colors
            for side in sides where side.type == AV_PKT_DATA_DOVI_CONF {
                let conf = UnsafeRawPointer(side.data!).load(as:AVDOVIDecoderConfigurationRecord.self)
                if conf.dv_bl_signal_compatibility_id == 0 { throw Failure.unsupported }
            }
            let deep = av_pix_fmt_desc_get(AVPixelFormat(par.pointee.format)).map { $0.pointee.comp.0.depth > 8 } ?? false
            chip = quick ? Frames(par.pointee,deep:deep) : nil
            if chip == nil { try plain() }

            let encoder = try maker("hevc_videotoolbox")
            // With few bits to go round, fewer pixels look better than smeared ones
            let box = rate < 1_500_000 ? (1280.0,720.0) : (1920.0,1080.0)
            let scale = min(1,box.0/Double(par.pointee.width),box.1/Double(par.pointee.height))
            encoder.pointee.width = Int32(Double(par.pointee.width)*scale/2)*2
            encoder.pointee.height = Int32(Double(par.pointee.height)*scale/2)*2
            encoder.pointee.sample_aspect_ratio = par.pointee.sample_aspect_ratio
            encoder.pointee.pix_fmt = AV_PIX_FMT_VIDEOTOOLBOX
            encoder.pointee.sw_pix_fmt = deep ? AV_PIX_FMT_P010LE : AV_PIX_FMT_NV12
            encoder.pointee.profile = deep ? AV_PROFILE_HEVC_MAIN_10 : AV_PROFILE_HEVC_MAIN
            encoder.pointee.color_range = AVCOL_RANGE_MPEG
            encoder.pointee.color_primaries = par.pointee.color_primaries
            encoder.pointee.color_trc = par.pointee.color_trc
            encoder.pointee.colorspace = par.pointee.color_space
            encoder.pointee.time_base = from.pointee.time_base
            encoder.pointee.framerate = av_guess_frame_rate(input,from,nil)
            encoder.pointee.bit_rate = rate
            encoder.pointee.gop_size = Int32(max(24,av_q2d(encoder.pointee.framerate)*4))
            var options:OpaquePointer?
            #if targetEnvironment(simulator)
            av_dict_set(&options,"allow_sw","1",0)
            #endif
            defer { av_dict_free(&options) }
            try check(avcodec_open2(encoder,encoder.pointee.codec,nil))
            try check(avcodec_parameters_from_context(to.pointee.codecpar,encoder))
            to.pointee.time_base = encoder.pointee.time_base
            to.pointee.avg_frame_rate = encoder.pointee.framerate
            for side in sides where [AV_PKT_DATA_MASTERING_DISPLAY_METADATA,AV_PKT_DATA_CONTENT_LIGHT_LEVEL].contains(side.type) {
                let kept = av_packet_side_data_new(&to.pointee.codecpar.pointee.coded_side_data,&to.pointee.codecpar.pointee.nb_coded_side_data,side.type,side.size,0)
                if let kept { memcpy(kept.pointee.data,side.data,side.size) }
            }
        }
        /// Through FFmpeg, one picture at a time. It takes every format the chip knows.
        private func plain() throws {
            let decoder = try reader()
            var chip:UnsafeMutablePointer<AVBufferRef>?
            try check(av_hwdevice_ctx_create(&chip,AV_HWDEVICE_TYPE_VIDEOTOOLBOX,nil,nil,0))
            decoder.pointee.hw_device_ctx = chip
            decoder.pointee.get_format = { _,offered in
                var one = offered
                while let format = one?.pointee, format != AV_PIX_FMT_NONE {
                    if format == AV_PIX_FMT_VIDEOTOOLBOX { return format }
                    one = one?.advanced(by:1)
                }
                return AV_PIX_FMT_NONE
            }
            try check(avcodec_open2(decoder,decoder.pointee.codec,nil))
        }
        override func take(_ packet:UnsafeMutablePointer<AVPacket>?) throws {
            guard let chip else { return try super.take(packet) }
            var start = now()
            if let packet { try chip.take(packet.pointee) }
            while let one = try chip.next(all:packet == nil) {
                decoding += now()-start
                var made = av_frame_alloc()
                defer { av_frame_free(&made); start = now() }
                let held = Unmanaged.passRetained(one.picture).toOpaque()
                made!.pointee.format = AV_PIX_FMT_VIDEOTOOLBOX.rawValue
                made!.pointee.width = from.pointee.codecpar.pointee.width
                made!.pointee.height = from.pointee.codecpar.pointee.height
                made!.pointee.data.3 = held.assumingMemoryBound(to:UInt8.self)
                made!.pointee.buf.0 = av_buffer_create(made!.pointee.data.3,1,{ _,data in Unmanaged<CVPixelBuffer>.fromOpaque(data!).release() },nil,0)
                made!.pointee.best_effort_timestamp = one.time
                try frame(made)
            }
            decoding += now()-start
            if packet == nil { try encode(nil) }
        }
        override func frame(_ frame:UnsafeMutablePointer<AVFrame>?) throws {
            guard let frame else { return }
            guard frame.pointee.format == AV_PIX_FMT_VIDEOTOOLBOX.rawValue else { throw Failure.unsupported }
            let time = frame.pointee.best_effort_timestamp
            guard time != Int64.min, time > last else { return }
            last = time
            if begins != Int64.min, av_rescale_q(time,from.pointee.time_base,Piece.clock) < begins { return }
            frame.pointee.pts = time
            frame.pointee.pict_type = AV_PICTURE_TYPE_NONE
            count += 1
            try encode(frame)
        }
    }
    /// Light tracks are copied as they are; heavy ones become AAC
    private final class Sound:Remake {
        private(set) var rate:Int64
        let copies:Bool
        private var mixer:OpaquePointer?
        private var line:OpaquePointer?
        private var clock:Int64 = 0
        private var began = false
        init(_ from:UnsafeMutablePointer<AVStream>,_ output:UnsafeMutablePointer<AVFormatContext>,most:Int64) throws {
            let par = from.pointee.codecpar!, dolby = [AV_CODEC_ID_AC3,AV_CODEC_ID_EAC3].contains(par.pointee.codec_id)
            let surround = par.pointee.ch_layout.nb_channels > 2
            // A track that doesn't say what it takes is reckoned at what its kind usually does
            let takes = par.pointee.bit_rate > 0 ? par.pointee.bit_rate : surround ? (dolby ? 640_000 : 384_000) : (dolby ? 224_000 : 128_000)
            copies = (dolby || [AV_CODEC_ID_AAC,AV_CODEC_ID_OPUS,AV_CODEC_ID_MP3].contains(par.pointee.codec_id)) && takes <= max(128_000,min(450_000,most))
            // Six channels need room to sound better than two
            let wide = surround && most >= 192_000
            rate = copies ? takes : max(96_000,min(most,wide ? 320_000 : 160_000))
            try super.init(from,output)
            if copies {
                try check(avcodec_parameters_copy(to.pointee.codecpar,par))
                to.pointee.codecpar.pointee.codec_tag = 0
                to.pointee.time_base = from.pointee.time_base
                return
            }
            let decoder = try reader()
            try check(avcodec_open2(decoder,decoder.pointee.codec,nil))
            let encoder = try maker("aac")
            encoder.pointee.sample_fmt = AV_SAMPLE_FMT_FLTP
            encoder.pointee.sample_rate = 48000
            encoder.pointee.bit_rate = rate
            encoder.pointee.time_base = AVRational(num:1,den:48000)
            av_channel_layout_default(&encoder.pointee.ch_layout,wide ? 6 : 2)
            try check(avcodec_open2(encoder,encoder.pointee.codec,nil))
            try check(avcodec_parameters_from_context(to.pointee.codecpar,encoder))
            to.pointee.time_base = encoder.pointee.time_base
            line = av_audio_fifo_alloc(AV_SAMPLE_FMT_FLTP,encoder.pointee.ch_layout.nb_channels,1024)
        }
        deinit {
            swr_free(&mixer)
            if let line { av_audio_fifo_free(line) }
        }
        override func take(_ packet:UnsafeMutablePointer<AVPacket>?) throws {
            guard copies else { return try super.take(packet) }
            if let packet { try write(packet,from.pointee.time_base) }
        }
        override func frame(_ frame:UnsafeMutablePointer<AVFrame>?) throws {
            guard let encoder else { return }
            if let frame {
                if mixer == nil {
                    try check(swr_alloc_set_opts2(&mixer,&encoder.pointee.ch_layout,AV_SAMPLE_FMT_FLTP,48000,&frame.pointee.ch_layout,
                                                  AVSampleFormat(frame.pointee.format),frame.pointee.sample_rate,0,nil))
                    try check(swr_init(mixer))
                }
                if !began, frame.pointee.pts != Int64.min {
                    began = true
                    clock = av_rescale_q(frame.pointee.pts,from.pointee.time_base,encoder.pointee.time_base)
                }
            }
            var mixed = av_frame_alloc()
            defer { av_frame_free(&mixed) }
            mixed!.pointee.format = AV_SAMPLE_FMT_FLTP.rawValue
            mixed!.pointee.sample_rate = 48000
            av_channel_layout_copy(&mixed!.pointee.ch_layout,&encoder.pointee.ch_layout)
            if mixer != nil {
                let room = swr_get_out_samples(mixer,frame?.pointee.nb_samples ?? 0)
                if room > 0 {
                    mixed!.pointee.nb_samples = room
                    try check(av_frame_get_buffer(mixed,0))
                    let got = try check(swr_convert(mixer,mixed!.pointee.extended_data,room,
                                                    frame.map { UnsafeMutableRawPointer($0.pointee.extended_data).assumingMemoryBound(to:UnsafePointer<UInt8>?.self) },frame?.pointee.nb_samples ?? 0))
                    try mixed!.pointee.extended_data.withMemoryRebound(to:UnsafeMutableRawPointer?.self,capacity:8) { _ = try check(av_audio_fifo_write(line,$0,got)) }
                }
            }
            let size = encoder.pointee.frame_size
            while av_audio_fifo_size(line) >= size || (frame == nil && av_audio_fifo_size(line) > 0) {
                var piece = av_frame_alloc()
                defer { av_frame_free(&piece) }
                piece!.pointee.format = AV_SAMPLE_FMT_FLTP.rawValue
                piece!.pointee.sample_rate = 48000
                piece!.pointee.nb_samples = min(size,av_audio_fifo_size(line))
                av_channel_layout_copy(&piece!.pointee.ch_layout,&encoder.pointee.ch_layout)
                try check(av_frame_get_buffer(piece,0))
                try piece!.pointee.extended_data.withMemoryRebound(to:UnsafeMutableRawPointer?.self,capacity:8) { _ = try check(av_audio_fifo_read(line,$0,piece!.pointee.nb_samples)) }
                piece!.pointee.pts = clock
                clock += Int64(piece!.pointee.nb_samples)
                try encode(piece)
            }
        }
    }
}
