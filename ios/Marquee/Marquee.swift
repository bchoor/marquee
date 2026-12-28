// SPDX-License-Identifier: GPL-3.0-or-later
#if !targetEnvironment(simulator)
#error("Simulator fixture only")
#endif
import Foundation
import SwiftUI
import AVKit
import Security

// Exercise view tasks and the native player without host input permissions.
private enum Smoke {
    #if DEBUG && targetEnvironment(simulator)
    static let enabled = ProcessInfo.processInfo.arguments.contains("-run-smoke")
    #else
    static let enabled = false
    #endif
    static let restore = enabled && ProcessInfo.processInfo.arguments.contains("-check-resume")
    private static let writer = DispatchQueue(label: "fixture.events")
    static func log(_ event: String) {
        guard enabled else { return }
        writer.async {
            let name = restore ? "restore.log" : "smoke.log"
            let file = URL.documentsDirectory.appendingPathComponent(name)
            let previous = (try? String(contentsOf: file, encoding: .utf8)) ?? ""
            do { try (previous + event + "\n").write(to: file, atomically: true, encoding: .utf8) }
            catch { NSLog("Fixture report unavailable") }
        }
    }
    static func stage(_ name: String) async throws {
        log("STAGE " + name)
        try await Task.sleep(for: .seconds(2))
    }
}

struct Profile: Codable, Identifiable {
    let profile_index: Int
    let name: String
    let uses_primary_addons: Bool?
    var id: Int { profile_index }
}
struct Lock: Decodable { let profile_index: Int; let pin_enabled: Bool }
struct Ticket: Decodable {
    let device_code, user_code: String
    let verification_uri_complete: URL?
    let poll_interval_seconds: Int?
}
struct Source: Codable {
    let url: String
    let enabled: Bool?
    let name: String?
}
struct Catalog: Decodable {
    struct Extra: Decodable { let isRequired: Bool? }
    let id, type: String
    let name: String?
    let extra: [Extra]?
}
struct Manifest: Decodable { let name: String; let catalogs: [Catalog]? }
struct Episode: Decodable, Identifiable {
    let id: String
    let season, episode: Int?
    let title: String?
    var label: String { "S\(season ?? 0) E\(episode ?? 0)  \(title ?? "")" }
}
struct Movie: Codable, Identifiable {
    let id, type, name: String
    let poster, background, description, releaseInfo: String?
}
struct Shelf: Identifiable {
    let id = UUID()
    let name: String
    let movies: [Movie]
}
struct Stream: Identifiable {
    let id = UUID()
    let url: URL
    let label: String
}
struct Playback: Identifiable {
    let id = UUID()
    let stream: Stream
    let videoID: String
}
struct ProgressEntry: Codable {
    let content_id: String
    let video_id: String?
    let position, duration: Double
    let last_watched: Double?
    let content_type: String?
}
struct LibraryEntry: Decodable {
    let content_id, content_type, name: String
    let poster, background, description, release_info: String?
    var movie: Movie {
        Movie(id: content_id, type: content_type, name: name, poster: poster,
              background: background, description: description, releaseInfo: release_info)
    }
}
struct Account: Codable {
    let profile: Profile
    let sources: [Source]
    var saved: [Movie]
    var progress: [String:ProgressEntry]
    var recent: [Movie]
    var channels: [Source] = []
}

// The profile snapshot includes private add-on URLs. Keep it on this device.
actor Vault {
    static let shared = Vault()
    // Only this offline simulator branch can use the synthetic snapshot.
    private let fixtureKey = "simulator.synthetic.snapshot"
    private func useFixtureStore(_ status: OSStatus, operation: String) -> Bool {
        let fallback = status == errSecMissingEntitlement &&
            ProcessInfo.processInfo.arguments.contains("-synthetic-store")
        Smoke.log("KEYCHAIN \(operation) OSStatus=\(status) syntheticStore=\(fallback)")
        print("Smoke Keychain \(operation) OSStatus=\(status) syntheticStore=\(fallback)")
        return fallback
    }
    private var query: [String:Any] {
        [kSecClass as String:kSecClassGenericPassword, kSecAttrService as String:"Marquee",
         kSecAttrAccount as String:"current-profile"]
    }
    func load() throws -> Account? {
        var request = query
        request[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if useFixtureStore(status, operation: "read") {
            guard let data = UserDefaults.standard.data(forKey: fixtureKey) else { return nil }
            return try JSONDecoder().decode(Account.self, from: data)
        }
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw URLError(.cannotOpenFile) }
        return try JSONDecoder().decode(Account.self, from: data)
    }
    func save(_ account: Account?) throws {
        guard let account else {
            let status = SecItemDelete(query as CFDictionary)
            if useFixtureStore(status, operation: "delete") {
                UserDefaults.standard.removeObject(forKey: fixtureKey)
                return
            }
            guard status == errSecSuccess || status == errSecItemNotFound else { throw URLError(.cannotRemoveFile) }
            return
        }
        let data = try JSONEncoder().encode(account)
        let fields: [String:Any] = [kSecValueData as String:data,
            kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        var status = SecItemUpdate(query as CFDictionary, fields as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(fields) { _, new in new } as CFDictionary, nil)
        }
        if useFixtureStore(status, operation: "save") {
            UserDefaults.standard.set(data, forKey: fixtureKey)
            return
        }
        guard status == errSecSuccess else { throw URLError(.cannotWriteToFile) }
    }
}

actor API {
    static let shared = API()
    private let host = "https://fixture.invalid"
    private var key = ""
    private var access = ""
    private var nonce = ""
    private let rpc = "/rest/v1/rpc/"
    private var polls = 0
    private struct Attempt: Decodable { let p_profile_id: Int; let p_pin: String }
    private func read<T: Decodable>(_ request: URLRequest) async throws -> T {
        guard let url = request.url, url.scheme == "https" else { throw URLError(.badURL) }
        // Stop at the transport boundary. Unknown requests never reach the network.
        let json: String
        switch url.path {
        case "/.well-known/nuvio":
            json = #"{"backend_url":"https://fixture.invalid","publishable_key":"sample"}"#
        case rpc+"start_device_login_session":
            polls = 0
            json = #"[{"device_code":"sample","user_code":"TEST-1234","poll_interval_seconds":4}]"#
        case rpc+"poll_tv_login_session":
            polls += 1
            json = polls < 2 ? #"[{"status":"pending"}]"# : #"[{"status":"approved"}]"#
        case "/functions/v1/tv-logins-exchange":
            json = #"{"access_token":"sample"}"#
        case rpc+"sync_pull_profiles":
            json = #"[{"profile_index":1,"name":"Guest"},{"profile_index":2,"name":"Studio","uses_primary_addons":true}]"#
        case rpc+"sync_pull_profile_locks":
            json = #"[{"profile_index":2,"pin_enabled":true}]"#
        case rpc+"verify_profile_pin":
            let attempt = try JSONDecoder().decode(Attempt.self, from: request.httpBody ?? Data())
            let ok = attempt.p_profile_id == 2 && attempt.p_pin == "1234"
            json = ok ? #"[{"unlocked":true}]"# : #"[{"unlocked":false}]"#
        case rpc+"get_sync_owner":
            json = #""00000000-0000-4000-8000-000000000001""#
        case "/rest/v1/addons":
            guard url.query?.contains("profile_id=eq.1") == true else { throw URLError(.badURL) }
            json = #"[{"name":"Lab","url":"https://fixture.invalid/manifest.json","enabled":true},{"name":"Off","url":"https://off.invalid/manifest.json","enabled":false}]"#
        case rpc+"sync_pull_library":
            json = #"[{"content_id":"signal","content_type":"movie","name":"Signal"}]"#
        case rpc+"sync_pull_watch_progress":
            json = #"[{"content_id":"signal","position":60000,"duration":100000}]"#
        case "/manifest.json":
            json = #"{"name":"Lab","catalogs":[{"id":"demo","name":"Samples","type":"movie"}]}"#
        case "/catalog/movie/demo.json", "/catalog/movie/top.json", "/catalog/movie/top/search=Signal.json":
            json = #"{"metas":[{"id":"signal","type":"movie","name":"Signal"}]}"#
        case "/catalog/series/top.json", "/catalog/series/top/search=Signal.json":
            json = #"{"metas":[]}"#
        case "/stream/movie/signal.json":
            json = #"{"streams":[{"url":"https://fixture.invalid/signal.mp4","name":"Pattern"}]}"#
        default:
            throw URLError(.unsupportedURL)
        }
        return try JSONDecoder().decode(T.self, from: Data(json.utf8))
    }
    private func call<T: Decodable>(_ path: String, _ body: [String:Any]? = [:]) async throws -> T {
        guard let url = URL(string: host + path) else { throw URLError(.badURL) }
        var r = URLRequest(url: url, timeoutInterval: 20)
        r.setValue(key, forHTTPHeaderField:"apikey")
        r.setValue("Bearer " + (access.isEmpty ? key : access), forHTTPHeaderField:"Authorization")
        if let body {
            r.httpMethod = "POST"
            r.setValue("application/json", forHTTPHeaderField:"Content-Type")
            r.httpBody = try JSONSerialization.data(withJSONObject:body)
        }
        return try await read(r)
    }
    func begin() async throws -> Ticket {
        struct Discovery: Decodable { let backend_url, publishable_key: String }
        let d: Discovery = try await read(URLRequest(url: URL(string:host + "/.well-known/nuvio")!))
        guard d.backend_url.trimmingCharacters(in: CharacterSet(charactersIn:"/")) == host else { throw URLError(.badURL) }
        key = d.publishable_key
        access = ""
        nonce = UUID().uuidString
        let tickets: [Ticket] = try await call(rpc+"start_device_login_session",
            ["p_device_nonce":nonce, "p_redirect_base_url":"https://fixture.invalid/link",
             "p_device_type":"tv", "p_device_name":"Marquee iPhone"])
        guard let ticket = tickets.first else { throw URLError(.badServerResponse) }
        return ticket
    }
    func waitForApproval(_ ticket: Ticket) async throws -> ([Profile],Set<Int>) {
        struct Poll: Decodable { let status: String }
        struct Session: Decodable { let access_token: String }
        let deadline = Date().addingTimeInterval(600)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(max(2,ticket.poll_interval_seconds ?? 3)))
            let states: [Poll] = try await call(rpc+"poll_tv_login_session",
                ["p_device_nonce":nonce,"p_code":ticket.device_code])
            if states.first?.status == "pending" { continue }
            guard states.first?.status == "approved" else { break }
            let session: Session = try await call("/functions/v1/tv-logins-exchange",
                ["device_nonce":nonce,"code":ticket.device_code])
            access = session.access_token
            let profiles: [Profile] = try await call(rpc+"sync_pull_profiles")
            let locks: [Lock] = try await call(rpc+"sync_pull_profile_locks")
            guard !profiles.isEmpty else { throw URLError(.zeroByteResource) }
            return (profiles.sorted { $0.id < $1.id },Set(locks.filter(\.pin_enabled).map(\.profile_index)))
        }
        throw URLError(.timedOut)
    }

    func load(_ profile: Profile, pin: String?) async throws -> Account {
        if let pin {
            struct Unlock: Decodable { let unlocked: Bool }
            let checks: [Unlock] = try await call(rpc+"verify_profile_pin",
                ["p_profile_id":profile.id,"p_pin":pin])
            guard checks.first?.unlocked == true else { throw URLError(.userAuthenticationRequired) }
        }
        let owner: UUID = try await call(rpc+"get_sync_owner")
        let index = profile.uses_primary_addons == true ? 1 : profile.id
        let path = "/rest/v1/addons?select=url,name,enabled,sort_order&user_id=eq.\(owner.uuidString)&profile_id=eq.\(index)&order=sort_order.asc"
        let rows: [Source] = try await call(path,nil)
        var library: [Movie] = []
        while true {
            let items: [LibraryEntry] = try await call(rpc+"sync_pull_library",
                ["p_profile_id":profile.id,"p_limit":200,"p_offset":library.count])
            library += items.map(\.movie)
            if items.count < 200 { break }
        }
        let entries: [ProgressEntry] = try await call(rpc+"sync_pull_watch_progress",["p_profile_id":profile.id])
        var latest: [String:ProgressEntry] = [:]
        for item in entries.sorted(by:{ ($0.last_watched ?? 0) < ($1.last_watched ?? 0) }) {
            latest[item.content_id] = item
        }
        latest = latest.filter { $0.value.position > 0 && $0.value.position < 0.9 * $0.value.duration }
        access = ""
        return Account(profile:profile, sources:rows.filter { $0.enabled != false }, saved:library,
                       progress:latest, recent:[])
    }
    private let metadata = Source(url:"https://metadata.invalid",enabled:true,name:"Cinemeta")
    private func fetch<T:Decodable>(_ source:Source, _ parts:[String]) async throws -> T {
        guard var u = URLComponents(string:source.url), u.scheme == "https", u.host != nil,
              u.user == nil, u.password == nil else { throw URLError(.badURL) }
        let base = u.percentEncodedPath.hasSuffix("/manifest.json") ? String(u.percentEncodedPath.dropLast(14)) : u.percentEncodedPath
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn:"-_:="))
        u.percentEncodedPath = "/" + (base.split(separator:"/").map(String.init) +
            parts.map { $0.addingPercentEncoding(withAllowedCharacters:allowed) ?? "" }).joined(separator:"/") + ".json"
        guard let url = u.url else { throw URLError(.badURL) }
        return try await read(URLRequest(url:url,timeoutInterval:16))
    }
    func catalog(_ type:String, search:String = "") async throws -> [Movie] {
        struct Results: Decodable { let metas: [Movie] }
        var parts = ["catalog",type,"top"]
        if !search.isEmpty { parts.append("search="+search) }
        let result: Results = try await fetch(metadata,parts)
        return result.metas
    }
    func shelves(_ source:Source) async throws -> [Shelf] {
        struct Results: Decodable { let metas: [Movie] }
        let manifest: Manifest = try await fetch(source,["manifest"])
        var rows: [Shelf] = []
        for c in (manifest.catalogs ?? []).prefix(8) where c.extra?.contains(where:{$0.isRequired == true}) != true {
            if let result: Results = try? await fetch(source,["catalog",c.type,c.id]), !result.metas.isEmpty {
                rows.append(Shelf(name:c.name ?? manifest.name,movies:result.metas))
            }
        }
        return rows
    }
    func info(_ type:String,_ id:String) async throws -> Movie {
        struct Result: Decodable { let meta: Movie }
        let r: Result = try await fetch(metadata,["meta",type,id])
        return r.meta
    }
    func episodes(_ id:String) async throws -> [Episode] {
        struct Meta: Decodable { let videos: [Episode] }
        struct Result: Decodable { let meta: Meta }
        let result: Result = try await fetch(metadata,["meta","series",id])
        return result.meta.videos.sorted { ($0.season ?? 0,$0.episode ?? 0) < ($1.season ?? 0,$1.episode ?? 0) }
    }
    func streams(_ sources:[Source], type:String, id:String) async -> [Stream] {
        struct Row: Decodable { let url,name,title,description: String? }
        struct Response: Decodable { let streams: [Row] }
        return await withTaskGroup(of:(Int,[Stream]).self) { group in
            for (i,s) in sources.enumerated() {
                group.addTask {
                    guard let response: Response = try? await self.fetch(s,["stream",type,id]) else { return (i,[]) }
                    let streams: [Stream] = response.streams.compactMap { item in
                        guard let url = URL(string:item.url ?? ""), url.scheme == "https" else { return nil }
                        let text = [s.name,item.name,item.title ?? item.description].compactMap{$0}.joined(separator:" · ")
                        return Stream(url:url,label:text.isEmpty ? "Play" : text)
                    }
                    return (i,streams)
                }
            }
            var all: [(Int,[Stream])] = []
            for await row in group { all.append(row) }
            return all.sorted { $0.0 < $1.0 }.flatMap { $0.1 }
        }
    }
}

@main
struct MarqueeApp: App {
    @State private var account: Account?
    @State private var restoring = true
    @State private var storageError = false
    var body: some Scene {
        WindowGroup {
            Group {
                if restoring { ProgressView() }
                else if let current = account {
                    Library(account: Binding(get: { account ?? current }, set: { update($0) })) { update(nil) }
                } else {
                    Connect { update($0) }
                }
            }
            .preferredColorScheme(.dark)
            .tint(.red)
            .task {
                guard restoring else { return }
                do { account = try await Vault.shared.load() }
                catch { Smoke.log("FAIL storage-read"); storageError = true }
                if Smoke.enabled && (account != nil) != Smoke.restore {
                    Smoke.log("FAIL unexpected-snapshot")
                }
                restoring = false
            }
            .alert("Could not access the saved profile",isPresented:$storageError) {
                Button("OK",role:.cancel) {}
            }
        }
    }
    private func update(_ value:Account?) {
        account = value
        Task {
            do {
                try await Vault.shared.save(value)
                if Smoke.enabled, let position = value?.progress["signal"]?.position, position >= 65000 {
                    Smoke.log("SAVED " + String(position))
                }
            } catch { Smoke.log("FAIL storage-write"); storageError = true }
        }
    }
}

struct Connect: View {
    var connected: (Account) -> Void
    @State private var ticket: Ticket?
    @State private var profiles: [Profile] = []
    @State private var locked = Set<Int>()
    @State private var selected: Profile?
    @State private var pin = ""
    @State private var busy = false
    @State private var message = ""
    @State private var attempt = 0

    var body: some View {
        ZStack {
            LinearGradient(colors:[.red.opacity(0.32),.black,.black],startPoint:.topLeading,endPoint:.bottomTrailing)
                .ignoresSafeArea()
            ScrollView {
                VStack(spacing:22) {
                    Image(systemName:"play.rectangle.fill").font(.system(size:54)).foregroundStyle(.red)
                    Text("Marquee").font(.largeTitle.bold())
                    if !profiles.isEmpty {
                        Text("Who’s watching?").font(.title2.bold())
                        ForEach(profiles) { profile in
                            Button {
                                if locked.contains(profile.id) { selected = profile }
                                else { choose(profile,nil) }
                            } label: {
                                Label(profile.name,systemImage:locked.contains(profile.id) ? "lock.fill" : "person.circle")
                                    .frame(maxWidth:.infinity)
                            }.buttonStyle(.bordered).disabled(busy)
                        }
                        Text("Your add-ons, list and progress will be copied to this iPhone. Changes stay on this device.")
                            .foregroundStyle(.secondary)
                        if busy { ProgressView() }
                    } else if let ticket {
                        Text("Synthetic activation code").foregroundStyle(.secondary)
                        Text(ticket.user_code).font(.system(.largeTitle,design:.monospaced).bold()).textSelection(.enabled)
                        Text("Simulation • auto-approval")
                    } else if busy { ProgressView() }
                    else {
                        Text("Simulator • synthetic data only").foregroundStyle(.secondary)
                        Button("Connect Nuvio") { attempt += 1 }.buttonStyle(.borderedProminent)
                    }
                    if !message.isEmpty { Text(message) }
                    if ticket != nil || !profiles.isEmpty {
                        Button("Start over") { profiles = []; ticket = nil; attempt += 1 }.disabled(busy)
                    }
                }.padding(.horizontal,28).padding(.top,90)
            }
        }
        .multilineTextAlignment(.center)
        .task(id:attempt) {
            if Smoke.enabled && attempt == 0 && !Smoke.restore {
                do { try await Smoke.stage("onboarding") } catch { return }
                attempt += 1
                return
            }
            guard attempt > 0 else { return }
            busy = true
            message = ""
            do {
                let code = try await API.shared.begin()
                try Task.checkCancellation()
                ticket = code
                if Smoke.enabled {
                    guard code.user_code == "TEST-1234" else { Smoke.log("FAIL ticket"); return }
                    Smoke.log("STAGE activation")
                }
                busy = false
                let result = try await API.shared.waitForApproval(code)
                try Task.checkCancellation()
                profiles = result.0
                locked = result.1
                ticket = nil
                if Smoke.enabled {
                    guard profiles.map({ $0.name }) == ["Guest", "Studio"],
                          let studio = profiles.last, locked == Set([studio.id]) else {
                        Smoke.log("FAIL profiles"); return
                    }
                    try await Smoke.stage("profiles")
                    do {
                        _ = try await API.shared.load(studio, pin: "0000")
                        Smoke.log("FAIL wrong-pin-accepted")
                        return
                    } catch let error as URLError where error.code == .userAuthenticationRequired {
                        Smoke.log("PASS wrong-pin-rejected")
                    }
                    choose(studio, "1234")
                }
            } catch {
                Smoke.log("FAIL activation-or-pin")
                guard !Task.isCancelled else { return }
                ticket = nil
                busy = false
                message = "The code expired or Nuvio could not be reached. Please try again."
            }
        }
        .alert("Profile PIN",isPresented:Binding(get:{ selected != nil },set:{ if !$0 { selected = nil } })) {
            SecureField("PIN",text:$pin).keyboardType(.numberPad)
            Button("Unlock") { if let selected { choose(selected,pin) }; pin = "" }
            Button("Cancel",role:.cancel) { pin = "" }
        }
    }
    func choose(_ profile:Profile,_ pin:String?) {
        busy = true
        message = ""
        Task {
            defer { busy = false }
            do { connected(try await API.shared.load(profile,pin:pin)) }
            catch { Smoke.log("FAIL profile-load"); message = "Could not open this profile. Check your PIN and connection." }
        }
    }
}

struct Artwork: View {
    let address: String?
    let title: String
    var body: some View {
        GeometryReader { geo in
            AsyncImage(url:URL(string:address ?? "")) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                ZStack { Color.secondary.opacity(0.15); Text(title).font(.headline).padding() }
            }.frame(width:geo.size.width,height:geo.size.height).clipped()
        }
    }
}

struct Library: View {
    @Binding var account: Account
    let disconnect: () -> Void
    @State private var shelves: [Shelf] = []
    @State private var recent: [Movie] = []
    @State private var detail: Movie?
    @State private var search = ""
    @State private var results: [Movie] = []
    @State private var notice = ""
    @State private var channel = ""
    @State private var address = ""
    @State private var live: Stream?
    @State private var reset = false
    @State private var searching = false

    var body: some View {
        TabView {
            NavigationStack {
                ScrollView {
                    if let hero = shelves.first?.movies.first {
                        Button { detail = hero } label: {
                            ZStack(alignment:.bottomLeading) {
                                Artwork(address:hero.background ?? hero.poster,title:hero.name)
                                LinearGradient(colors:[.clear,.black.opacity(0.9)],startPoint:.center,endPoint:.bottom)
                                VStack(alignment:.leading,spacing:10) {
                                    Text(hero.name).font(.largeTitle.bold())
                                    Label("Play",systemImage:"play.fill").padding(.horizontal,28)
                                        .padding(.vertical,10).background(.red,in:Capsule())
                                }.padding()
                            }.frame(height:335)
                        }.buttonStyle(.plain)
                    }
                    if !notice.isEmpty { Text(notice).foregroundStyle(.secondary).padding() }
                    if !recent.isEmpty { rail("Continue Watching",recent) }
                    ForEach(shelves) { row in rail(row.name,row.movies) }
                }.navigationTitle("Marquee").refreshable { await load() }
            }.tabItem { Label("Home",systemImage:"house.fill") }
            NavigationStack {
                ScrollView {
                    if searching { ProgressView() }
                    else if !search.isEmpty && results.isEmpty { Text("No results. Check the title or connection.") }
                    grid(results)
                }.navigationTitle("Search").searchable(text:$search,prompt:"Movies and series")
                .task(id:search) {
                    results = []
                    searching = !search.isEmpty
                    guard !search.isEmpty else { return }
                    do {
                        try await Task.sleep(for:.milliseconds(350))
                        async let movies = API.shared.catalog("movie",search:search)
                        async let shows = API.shared.catalog("series",search:search)
                        let found = (try? await movies) ?? []
                        let more = (try? await shows) ?? []
                        guard !Task.isCancelled else { return }
                        results = found + more
                    } catch { return }
                    searching = false
                }
            }.tabItem { Label("Search",systemImage:"magnifyingglass") }
            Text("Disabled for synthetic data").tabItem { Label("Live TV",systemImage:"tv") }
            NavigationStack {
                ScrollView { grid(account.saved) }.navigationTitle("My List")
            }.tabItem { Label("My List",systemImage:"bookmark.fill") }
            NavigationStack {
                Form {
                    Section("Nuvio") {
                        Text(account.profile.name)
                        Button("Disconnect or switch profile",role:.destructive) { reset = true }
                    }
                    Section("Enabled add-ons") {
                        ForEach(account.sources.indices,id:\.self) { i in
                            Text(account.sources[i].name ?? "Add-on \(i+1)")
                        }
                    }
                }.navigationTitle("Profile")
                .confirmationDialog("Remove this iPhone’s profile, including local list, channels and progress?",isPresented:$reset,titleVisibility:.visible) {
                    Button("Disconnect",role:.destructive,action:disconnect)
                }
            }.tabItem { Label("Profile",systemImage:"person.crop.circle") }
        }
        .task {
            await load()
            guard Smoke.enabled else { return }
            guard account.profile.name == "Studio", account.sources.compactMap({ $0.name }) == ["Lab"],
                  account.sources.count == 1, account.saved.first?.id == "signal",
                  recent.first?.id == "signal", let position = account.progress["signal"]?.position,
                  shelves.first?.name == "Popular Movies",
                  let movie = shelves.first(where: { $0.name == "Samples" })?.movies.first,
                  movie.id == "signal" else { Smoke.log("FAIL profile-or-catalog"); return }
            if Smoke.restore {
                Smoke.log("RESTORED " + String(position))
                guard position >= 65000 else { Smoke.log("FAIL stale-progress"); return }
            } else if position != 60000 { Smoke.log("FAIL initial-progress"); return }
            Smoke.log("PASS profile-library-catalog")
            do {
                try await Smoke.stage("home")
                let matches = try await API.shared.catalog("movie", search: "Signal")
                guard matches.first?.id == movie.id else { Smoke.log("FAIL search"); return }
                Smoke.log("PASS search-response")
                detail = movie
            } catch { Smoke.log("FAIL catalog-navigation") }
        }
        .sheet(item:$detail,onDismiss:{ recent = account.recent }) { movie in
            Details(movie:movie,account:$account).presentationDragIndicator(.visible)
        }
        .fullScreenCover(item:$live) { stream in
            Player(url:stream.url,start:0) { _,_ in }
        }
    }
    func rail(_ name:String,_ items:[Movie]) -> some View {
        VStack(alignment:.leading) {
            Text(name).font(.title2.bold()).padding(.horizontal)
            ScrollView(.horizontal,showsIndicators:false) {
                LazyHStack(spacing:12) {
                    ForEach(items) { movie in card(movie).frame(width:122) }
                }.padding(.horizontal)
            }
        }.padding(.vertical,8)
    }
    func grid(_ items:[Movie]) -> some View {
        LazyVGrid(columns:[GridItem(.adaptive(minimum:100))]) {
            ForEach(items) { movie in card(movie) }
        }.padding()
    }
    func card(_ movie:Movie) -> some View {
        Button { detail = movie } label: {
            Artwork(address:movie.poster,title:movie.name).aspectRatio(2.0/3,contentMode:.fit)
                .clipShape(RoundedRectangle(cornerRadius:10))
        }.buttonStyle(.plain).accessibilityLabel(movie.name)
    }
    func load() async {
        notice = "Loading catalogs…"
        var rows: [Shelf] = []
        for type in ["movie","series"] {
            if let movies = try? await API.shared.catalog(type), !movies.isEmpty {
                rows.append(Shelf(name:type == "movie" ? "Popular Movies" : "Popular Series",movies:movies))
                shelves = rows
            }
        }
        notice = account.sources.isEmpty ? "No enabled add-ons on this profile." : ""
        let sources = account.sources
        await withTaskGroup(of:[Shelf].self) { group in
            for source in sources { group.addTask { (try? await API.shared.shelves(source)) ?? [] } }
            for await extra in group { rows += extra; shelves = rows }
        }
        if rows.isEmpty { notice = "No catalogs available. Pull down to retry." }
        let entries = account.progress.values.sorted { ($0.last_watched ?? 0) > ($1.last_watched ?? 0) }
        var watched: [Movie] = []
        for entry in entries.prefix(20) {
            if let movie = (account.recent + account.saved).first(where:{ $0.id == entry.content_id }) {
                watched.append(movie)
            } else if let movie = try? await API.shared.info(entry.content_type ?? "movie",entry.content_id) {
                watched.append(movie)
            }
            if Task.isCancelled { return }
            recent = watched
        }
        if !watched.isEmpty { account.recent = watched }
    }
}

struct Details: View {
    let movie: Movie
    @Binding var account: Account
    @State private var videoID = ""
    @State private var episodes: [Episode] = []
    @State private var sources: [Stream] = []
    @State private var notice = "Loading…"
    @State private var playback: Playback?
    @Environment(\.dismiss) var dismiss

    var body: some View {
        ScrollView {
            Artwork(address:movie.background ?? movie.poster,title:movie.name).frame(height:240)
            VStack(alignment:.leading,spacing:16) {
                Text(movie.name).font(.largeTitle.bold())
                if let year = movie.releaseInfo { Text(year).foregroundStyle(.secondary) }
                if let description = movie.description { Text(description) }
                let saved = account.saved.contains { $0.id == movie.id }
                Button(saved ? "Remove from My List" : "Add to My List") {
                    if saved { account.saved.removeAll { $0.id == movie.id } }
                    else { account.saved.insert(movie,at:0) }
                }.buttonStyle(.bordered)
                if !episodes.isEmpty {
                    Picker("Episode",selection:$videoID) {
                        ForEach(episodes) { ep in Text(ep.label).tag(ep.id) }
                    }
                }
                if let progress = account.progress[movie.id], (progress.video_id ?? movie.id) == videoID {
                    ProgressView(value:progress.position,total:progress.duration)
                    Text("Resume at \(Int(progress.position/60000)) min")
                }
                Text("Sources").font(.title2.bold())
                if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
                ForEach(sources) { source in
                    Button { playback = Playback(stream:source,videoID:videoID) } label: {
                        Label(source.label,systemImage:"play.fill").frame(maxWidth:.infinity,alignment:.leading)
                    }.buttonStyle(.borderedProminent)
                }
            }.padding()
        }
        .overlay(alignment:.topTrailing) {
            Button { dismiss() } label: { Image(systemName:"xmark.circle.fill").font(.title) }
                .foregroundStyle(.white).padding()
        }
        .task {
            if movie.type == "series" {
                episodes = (try? await API.shared.episodes(movie.id)) ?? []
                let last = account.progress[movie.id]?.video_id
                videoID = episodes.first { $0.id == last }?.id ?? episodes.first?.id ?? ""
                if videoID.isEmpty { notice = "Episodes unavailable." }
            } else { videoID = movie.id }
        }
        .task(id:videoID) {
            guard !videoID.isEmpty else { return }
            sources = []
            notice = "Checking add-ons…"
            let found = await API.shared.streams(account.sources,type:movie.type,id:videoID)
            guard !Task.isCancelled else { return }
            sources = found
            if Smoke.enabled {
                guard found.count == 1, let stream = found.first,
                      stream.url.absoluteString == "https://fixture.invalid/signal.mp4" else {
                    Smoke.log("FAIL streams"); return
                }
                do { try await Smoke.stage("details") } catch { return }
                playback = Playback(stream: stream, videoID: videoID)
            }
            notice = found.isEmpty ? "No direct HTTPS streams available from this profile." : ""
        }
        .fullScreenCover(item:$playback) { item in
            let entry = account.progress[movie.id]
            let start = (entry?.video_id ?? movie.id) == item.videoID ? (entry?.position ?? 0)/1000 : 0
            Player(url:item.stream.url,start:start) { time,duration in
                var updated = account
                updated.recent.removeAll { $0.id == movie.id }
                if time >= duration * 0.98 { updated.progress[movie.id] = nil }
                else {
                    updated.recent.insert(movie,at:0)
                    updated.progress[movie.id] = ProgressEntry(content_id:movie.id,video_id:item.videoID,
                        position:time*1000,duration:duration*1000,last_watched:Date().timeIntervalSince1970*1000,
                        content_type:movie.type)
                }
                account = updated
            }
        }
    }
}

struct Player: View {
    let url: URL
    let start: Double
    let remember: (Double,Double) -> Void
    @Environment(\.dismiss) var dismiss
    @State private var player = AVPlayer()
    @State private var failed = false
    var body: some View {
        ZStack(alignment:.topTrailing) {
            Color.black.ignoresSafeArea()
            VideoPlayer(player:player)
            Button { dismiss() } label: { Image(systemName:"xmark.circle.fill").font(.title) }
                .padding().foregroundStyle(.white)
            if failed { Text("Cannot play this source. Try another stream.").frame(maxWidth:.infinity,maxHeight:.infinity).allowsHitTesting(false) }
        }
        .task {
            let audio = AVAudioSession.sharedInstance()
            try? audio.setCategory(.playback,mode:.moviePlayback)
            try? audio.setActive(true)
            guard let media = Bundle.main.url(forResource:"signal",withExtension:"mp4") else {
                Smoke.log("FAIL missing-media")
                failed = true
                return
            }
            let item = AVPlayerItem(url:media)
            player.replaceCurrentItem(with:item)
            if start > 0 { await player.seek(to:CMTime(seconds:start,preferredTimescale:600)) }
            guard !Task.isCancelled else { return }
            player.play()
            var first: Double?
            var ticks = 0
            while !Task.isCancelled {
                if item.status == .failed { Smoke.log("FAIL player"); failed = true; return }
                if Smoke.enabled {
                    ticks += 1
                    let t = player.currentTime().seconds
                    if ticks > 25 { Smoke.log("FAIL playback-timeout"); return }
                    if item.status == .readyToPlay && player.timeControlStatus == .playing && t.isFinite {
                        if first == nil {
                            guard abs(t - start) < 4, abs(item.duration.seconds - 100) < 1 else {
                                Smoke.log("FAIL resume-or-duration"); return
                            }
                            first = t
                            Smoke.log("STAGE playing")
                        }
                        Smoke.log("TIME " + String(t))
                        if let initial = first, t - initial >= 5 {
                            Smoke.log("PASS playback")
                            if !Smoke.restore { dismiss() }
                            return
                        }
                    }
                }
                do { try await Task.sleep(for:.seconds(1)) } catch { return }
            }
        }
        .onDisappear {
            player.pause()
            let time = player.currentTime().seconds
            if let duration = player.currentItem?.duration.seconds, time.isFinite, duration.isFinite, time > 0, duration > 0 {
                remember(time,duration)
            }
            player.replaceCurrentItem(with:nil)
            try? AVAudioSession.sharedInstance().setActive(false,options:.notifyOthersOnDeactivation)
        }
    }
}
