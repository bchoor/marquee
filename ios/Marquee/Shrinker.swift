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
    enum Failure:Error { case cancelled, unsupported, broken(Int32) }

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

    /// Blocks until done. `step` gets the part done and says whether to go on.
    static func run(from source:URL,to target:URL,_ goal:Goal,_ step:(Double) -> Bool) throws {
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
        let picture = try Picture(film,input,output,rate:Int64(max(500_000,budget)))
        lanes[index] = picture
        for i in 0..<Int32(input.pointee.nb_streams) where input.pointee.streams[Int(i)]!.pointee.codecpar.pointee.codec_type == AVMEDIA_TYPE_SUBTITLE {
            lanes[i] = try Copy(input.pointee.streams[Int(i)]!,output)
        }
        av_dict_copy(&output.pointee.metadata,input.pointee.metadata,0)
        try check(avio_open(&output.pointee.pb,target.path,AVIO_FLAG_WRITE))
        try check(avformat_write_header(output,nil))

        var packet = av_packet_alloc()
        defer { av_packet_free(&packet) }
        let length = Double(input.pointee.duration)/Double(AV_TIME_BASE)
        var told = Date.distantPast
        while true {
            let code = av_read_frame(input,packet)
            if code == ended { break }
            try check(code)
            defer { av_packet_unref(packet) }
            let i = packet!.pointee.stream_index
            guard let lane = lanes[i] else { continue }
            if i == index, packet!.pointee.pts != none, Date().timeIntervalSince(told) > 0.5 {
                told = Date()
                let time = Double(packet!.pointee.pts)*av_q2d(film.pointee.time_base)
                guard step(length > 0 ? min(1,max(0,time/length)) : 0) else { throw Failure.cancelled }
            }
            try lane.take(packet)
        }
        for lane in lanes.values { try lane.take(nil) }
        try check(av_write_trailer(output))
        guard picture.count > 0 else { throw Failure.unsupported }
        _ = step(1)
    }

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

    // MARK: One stream each
    private class Lane {
        let from:UnsafeMutablePointer<AVStream>
        let to:UnsafeMutablePointer<AVStream>
        let output:UnsafeMutablePointer<AVFormatContext>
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
            try check(av_interleaved_write_frame(output,packet))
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
            let sent = avcodec_send_packet(decoder,packet)
            if sent < 0 && sent != -1094995529 { try check(sent) } // AVERROR_INVALIDDATA
            while true {
                let code = avcodec_receive_frame(decoder,frame)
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
        init(_ from:UnsafeMutablePointer<AVStream>,_ input:UnsafeMutablePointer<AVFormatContext>,_ output:UnsafeMutablePointer<AVFormatContext>,rate:Int64) throws {
            try super.init(from,output)
            let par = from.pointee.codecpar!, sides = UnsafeBufferPointer(start:par.pointee.coded_side_data,count:Int(par.pointee.nb_coded_side_data))
            // Dolby Vision with no ordinary picture underneath would come out in the wrong colors
            for side in sides where side.type == AV_PKT_DATA_DOVI_CONF {
                let conf = UnsafeRawPointer(side.data!).load(as:AVDOVIDecoderConfigurationRecord.self)
                if conf.dv_bl_signal_compatibility_id == 0 { throw Failure.unsupported }
            }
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

            let encoder = try maker("hevc_videotoolbox")
            // With few bits to go round, fewer pixels look better than smeared ones
            let box = rate < 1_500_000 ? (1280.0,720.0) : (1920.0,1080.0)
            let scale = min(1,box.0/Double(par.pointee.width),box.1/Double(par.pointee.height))
            encoder.pointee.width = Int32(Double(par.pointee.width)*scale/2)*2
            encoder.pointee.height = Int32(Double(par.pointee.height)*scale/2)*2
            encoder.pointee.sample_aspect_ratio = par.pointee.sample_aspect_ratio
            encoder.pointee.pix_fmt = AV_PIX_FMT_VIDEOTOOLBOX
            let deep = av_pix_fmt_desc_get(AVPixelFormat(par.pointee.format)).map { $0.pointee.comp.0.depth > 8 } ?? false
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
            try check(avcodec_open2(encoder,encoder.pointee.codec,&options))
            try check(avcodec_parameters_from_context(to.pointee.codecpar,encoder))
            to.pointee.time_base = encoder.pointee.time_base
            to.pointee.avg_frame_rate = encoder.pointee.framerate
            for side in sides where [AV_PKT_DATA_MASTERING_DISPLAY_METADATA,AV_PKT_DATA_CONTENT_LIGHT_LEVEL].contains(side.type) {
                let kept = av_packet_side_data_new(&to.pointee.codecpar.pointee.coded_side_data,&to.pointee.codecpar.pointee.nb_coded_side_data,side.type,side.size,0)
                if let kept { memcpy(kept.pointee.data,side.data,side.size) }
            }
        }
        override func frame(_ frame:UnsafeMutablePointer<AVFrame>?) throws {
            guard let frame else { return }
            guard frame.pointee.format == AV_PIX_FMT_VIDEOTOOLBOX.rawValue else { throw Failure.unsupported }
            let time = frame.pointee.best_effort_timestamp
            guard time != Int64.min, time > last else { return }
            last = time
            frame.pointee.pts = time
            frame.pointee.pict_type = AV_PICTURE_TYPE_NONE
            count += 1
            try encode(frame)
        }
    }
    /// Light tracks are copied as they are; heavy ones become AAC
    private final class Sound:Remake {
        private(set) var rate:Int64
        private let copies:Bool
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
