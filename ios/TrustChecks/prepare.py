# SPDX-License-Identifier: GPL-3.0-or-later
from pathlib import Path
import shutil
p=Path("ios/Marquee/Marquee.swift")
s=p.read_text().replace('            Group {\n                if restoring','            Group {\n                if true { NetLibrary() } else if restoring').replace('guard restoring else','guard false else').replace('TabView {','TabView(selection:.constant(2)) {').replace('Label("Live TV",systemImage:"tv") }','Label("Live TV",systemImage:"tv") }.tag(2)').replace('.task { await load() }','')
assert 'NetLibrary()' in s
p.write_text(s+'''
private struct NetLibrary:View {
    @State private var account = Account(profile:Profile(profile_index:1,name:"Fixture",uses_primary_addons:false),sources:[],saved:[],progress:[:],recent:[],
        channels:[Source(url:"https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_ts/master.m3u8",enabled:true,name:"Test Pattern")])
    var body:some View { Library(account:$account,provider:.nuvio,switchAccount:{},disconnect:{}) }
}
''')
p=Path('ios/Marquee/LiveTV.swift')
s=p.read_text().replace('private func open(_ channel:TVChannel) {','@State private var started = false\\n    private func open(_ channel:TVChannel) {'.replace('\\n','\n')).replace('}.buttonStyle(.plain).accessibilityIdentifier("live-play-', '''}.task {
                guard !started else {return}
                try? await Task.sleep(for:.seconds(2))
                if !Task.isCancelled { started = true; open(channel) }
            }.buttonStyle(.plain).accessibilityIdentifier("live-play-''')
p.write_text(s)
p=Path('ios/Marquee/Playback.swift')
s=p.read_text().replace('        let url = stream.url','''        let mode = ProcessInfo.processInfo.environment["MEDIA_CHECK"] ?? ""
        let url = mode == "mkv" ? Bundle.main.bundleURL.appendingPathComponent("SampleHLS/signal.mkv") :
                  mode == "hls" ? Bundle.main.bundleURL.appendingPathComponent("SampleHLS/index.m3u8") : stream.url''').replace('settings.append(("tls-ca-file",roots.path))','''let selected = mode == "negative" ? Bundle.main.bundleURL.appendingPathComponent("SampleHLS/unrelated.pem") : roots
            settings.append(("tls-ca-file",selected.path))''').replace('            ticks += 1','''            ticks += 1
                if ticks % 5 == 0 { report("TIME "+String(position)+" "+value("file-format")) }''').replace('            close()\n        }\n    }\n    func reset()', '''            report("ERROR "+String(errorCode ?? 0)+" "+(failure ?? ""))
            close()
        }
    }
    private func report(_ message:String) {
        let path = URL.documentsDirectory.appendingPathComponent("receipt")
        let old = (try? String(contentsOf:path,encoding:.utf8)) ?? ""
        try? (old + message + "\\n").write(to:path,atomically:true,encoding:.utf8)
    }
    func reset()''')
assert 'func report' in s
p.write_text(s)
p=Path('ios/Marquee.xcodeproj/project.pbxproj')
s=p.read_text().replace('files = (A00000000000000000000019,','files = (A00000000000000000000019,A00000000000000000000047,').replace('}; rootObject','''A00000000000000000000046 = {isa = PBXFileReference; lastKnownFileType = folder; path = SampleHLS; sourceTree = "<group>";};
A00000000000000000000047 = {isa = PBXBuildFile; fileRef = A00000000000000000000046;};
}; rootObject''')
p.write_text(s)
