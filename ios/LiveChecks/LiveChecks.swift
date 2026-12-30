// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

@main struct Checks {
    static func main() async throws {
        let base = URL(string:"https://fixture.invalid/lists/lab.m3u8")!
        let epg = URL(string:"https://fixture.invalid/guide.xml.gz")!
        let input = Data("""
        #EXTM3U
        #EXTINF:-1 tvg-id="lab" tvg-name="Studio" group-title="Arts, Culture" tvg-logo="../mark.png",Signal, East
        ../channel.m3u8
        #EXTINF:-1 tvg-name="Weather",
        #EXTGRP:Science
        http://fixture.invalid/test
        #EXTINF:-1,No
        file:///forbidden
        https://user:password@fixture.invalid/test
        https://fixture.invalid/channel.m3u8
        """.replacingOccurrences(of:"\n",with:"\r\n").utf8)
        let hls = Data("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\npart.ts".utf8)
        let master = Data("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=500000\nvariant.m3u8".utf8)
        let (rows,skipped) = try M3U.parse(input,base:base,previous:[])
        precondition(rows.count == 2 && skipped == 3 && rows[0].name == "Signal, East")
        precondition(rows[0].tvgName == "Studio" && rows[0].tvgID == "lab" && rows[0].group == "Arts, Culture")
        precondition(rows[0].logo?.path == "/mark.png" && rows[0].url.path == "/channel.m3u8")
        precondition(rows[1].name == "Weather" && rows[1].group == "Science")
        for bad in [hls,master] {
            do { _ = try M3U.parse(bad,base:base,previous:[]); fatalError("Accepted HLS") } catch LiveError.hls {}
        }
        for bad in ["file:///sample","ftp://fixture.invalid","https://user:secret@fixture.invalid","https://fixture.invalid/a|Cookie=value"] {
            precondition(M3U.address(bad) == nil)
        }
        print("PASS M3U metadata, relative paths, deduplication, invalid links and HLS detection")
        let compressed = Data(base64Encoded:"H4sIAAAAAAACA7MpKbOzKSjKTy9KzM1NVUjOSMzLS82xVcpJTFJSKC5JLCqxVTIyMDI1MARCIwMgUNAGsgxAkvkFSHLGSHJ2NiWZJTmpdj6JJalFNvoQjo0+3BribTTEY6MRFhuDM9PzEnMosNLUwABqrAGGlWYocjArXSuSc0pTUlOwWqoPDF4AbeFdxGMBAAA=")!
        let shows = try XMLGuide(ids:["lab"],now:Date(timeIntervalSince1970:1735689600)).parse(compressed)
        precondition(shows["lab"]?.map(\.title) == ["Signal","Later"])
        precondition(shows["lab"]?.first?.start.timeIntervalSince1970 == 1735689600)
        for bad in [Data(compressed.dropLast(5)),Data("<!DOCTYPE tv [<!ENTITY test 'x'>]><tv/>".utf8)] {
            do { _ = try XMLGuide(ids:[],now:Date()).parse(bad); fatalError("Accepted invalid XMLTV") } catch LiveError.guide {}
        }
        print("PASS XMLTV gzip, timezone, time window, sort, corrupt gzip and entity rejection")
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at:root) }
        let files = LiveFiles(directory:root)
        let one = UUID(), two = UUID()
        let spec = TVFeed(name:"Lab",url:base,guide:epg)
        let clock = DateFormatter()
        clock.locale = Locale(identifier:"en_US_POSIX")
        clock.dateFormat = "yyyyMMddHHmmss Z"
        let xml = Data("""
        <tv><programme channel="lab" start="\(clock.string(from:Date().addingTimeInterval(-60)))" stop="\(clock.string(from:Date().addingTimeInterval(1800)))"><title>Motion</title></programme></tv>
        """.utf8)
        var feeds = try await files.apply(.save(spec),to:[],profile:one) { url,guide in (guide ? xml : input,url) }
        precondition(!feeds[0].guideWarning)
        feeds = try await files.apply(.favorite(feeds[0].channels[0].id),to:feeds,profile:one)
        let page = await LivePage.make(feeds,manual:[],query:LiveQuery(search:"motion",group:"Arts, Culture",favorites:true),now:Date())
        precondition(page.rows.count == 1 && page.rows[0].current?.title == "Motion")
        for invalid in [hls,Data(),Data("<html>error</html>".utf8)] {
            do { _ = try await files.apply(.save(spec),to:feeds,profile:one) { url,_ in (invalid,url) }; fatalError("Replaced valid list") }
            catch LiveError.hls {} catch LiveError.empty {}
        }
        let restored = try await files.read(one)
        precondition(restored[0].channels.count == 2 && restored[0].channels[0].favorite)
        var edit = spec
        edit.name = "Renamed"
        feeds = try await files.apply(.save(edit),to:restored,profile:one) { url,guide in (guide ? Data() : input,url) }
        precondition(feeds[0].guideWarning && feeds[0].shows["lab"]?.first?.title == "Motion" && feeds[0].channels[0].favorite)
        let separate = try await files.read(two)
        precondition(separate.isEmpty)
        try await files.write(feeds,two)
        _ = try await files.apply(.delete(spec.id),to:feeds,profile:one)
        let deleted = try await files.read(one)
        precondition(deleted.isEmpty)
        try await files.removeProfile(one)
        do { try await files.write(feeds,one); fatalError("Resurrected removed profile") } catch LiveError.storage {}
        let other = try await files.read(two)
        precondition(other.first?.name == "Renamed")
        print("PASS favorites, search, edit, stale guide, failed refresh retention, removal and profile isolation")
    }
}
