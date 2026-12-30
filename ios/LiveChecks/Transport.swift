// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
@main struct TestNet {
 static func main() async throws {
    let base=URL(string:"http://127.0.0.1:"+CommandLine.arguments[1]+"/list")!
    let root=FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at:root) }
    let files=LiveFiles(directory:root)
    let id=UUID()
    let spec=TVFeed(name:"Test",url:base,guide:base.appendingPathComponent("epg"))
    let result=try await files.apply(.save(spec),to:[],profile:id)
    precondition(result[0].channels[0].url.path == "/new/test.m3u8")
    precondition(result[0].shows["signal"]?.first?.title == "Test Programme")
    print("PASS HTTP loopback redirect URL, relative channel, gzip guide")
    do { _ = try await files.apply(.save(spec),to:result,profile:id);fatalError() } catch LiveError.response {}
    let old=try await files.read(id)
    precondition(old[0].channels.count==1)
    print("PASS HTTP 503 kept prior cache")
 }
}
