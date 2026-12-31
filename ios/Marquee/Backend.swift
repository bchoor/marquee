// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Security

// The profile snapshot includes private add-on URLs. Keep it on this device.
actor Vault {
    static let shared = Vault()
    private func keychainQuery(_ source:Provider) -> [String:Any] {
        [kSecClass as String:kSecClassGenericPassword, kSecAttrService as String:"Marquee",
         kSecAttrAccount as String:source.slot]
    }
    func load(_ source:Provider) throws -> Account? {
        let query = keychainQuery(source)
        var request = query
        request[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw URLError(.cannotOpenFile) }
        return try JSONDecoder().decode(Account.self, from: data)
    }
    func save(_ account: Account?,_ source:Provider) throws {
        let query = keychainQuery(source)
        guard let account else {
            let status = SecItemDelete(query as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw URLError(.cannotRemoveFile) }
            return
        }
        let fields: [String:Any] = [kSecValueData as String:try JSONEncoder().encode(account),
            kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        var status = SecItemUpdate(query as CFDictionary, fields as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(fields) { _, new in new } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw URLError(.cannotWriteToFile) }
    }
}

actor API {
    static let shared = API()
    private let host = "https://api.nuvio.tv"
    private let session = URLSession(configuration: .ephemeral)
    private var key = ""
    private var access = ""
    private var nonce = ""
    private let rpc = "/rest/v1/rpc/"
    private func read<T: Decodable>(_ request: URLRequest) async throws -> T {
        guard request.url?.scheme == "https" else { throw URLError(.badURL) }
        let (data,response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard (200..<300).contains(http.statusCode) else { throw LookupFailure(status:http.statusCode) }
        return try JSONDecoder().decode(T.self, from: data)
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
            ["p_device_nonce":nonce, "p_redirect_base_url":"https://nuvio.tv/link",
             "p_device_type":"tv", "p_device_name":"Marquee iOS"])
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
        let watched = Set(entries.filter { $0.duration > 0 && $0.position >= 0.9 * $0.duration }.map { $0.video_id ?? $0.content_id })
        latest = latest.filter { $0.value.position > 0 && $0.value.position < 0.9 * $0.value.duration }
        access = ""
        return Account(profile:profile, sources:rows.filter { $0.enabled != false }, saved:library,
                       progress:latest, recent:[], watched:watched)
    }
    /// Used only when none of the account's add-ons can list or describe titles
    private static let standard = Source(url:"https://v3-cinemeta.strem.io",enabled:true,name:"Cinemeta")
    private var manifests = [String:Manifest]()
    private var asking = [String:Task<Manifest,Error>]()

    private func fetch<T:Decodable>(_ source:Source, _ parts:[String]) async throws -> T {
        guard var u = URLComponents(string:source.url), let scheme = u.scheme else { throw URLError(.badURL) }
        guard scheme.lowercased() == "https" else { throw URLError(.unsupportedURL) }
        guard let host = u.host, !host.isEmpty,
              u.user == nil, u.password == nil else { throw URLError(.badURL) }
        let base = u.percentEncodedPath.hasSuffix("/manifest.json") ? String(u.percentEncodedPath.dropLast(14)) : u.percentEncodedPath
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn:"-_:="))
        var segments: [String] = base.split(separator:"/").map { String($0) }
        for part in parts {
            guard let segment = part.addingPercentEncoding(withAllowedCharacters:allowed) else {
                throw URLError(.badURL)
            }
            segments.append(segment)
        }
        u.percentEncodedPath = "/" + segments.joined(separator:"/") + ".json"
        guard let url = u.url else { throw URLError(.badURL) }
        var request = URLRequest(url:url,timeoutInterval:16)
        if parts.first == "stream" { request.cachePolicy = .reloadIgnoringLocalCacheData }
        return try await read(request)
    }
    private struct Results: Decodable {
        let metas: [Loose<Movie>]
        var movies: [Movie] {
            var seen = Set<String>()
            return metas.compactMap(\.value).filter { !$0.name.isEmpty && seen.insert($0.id).inserted }
        }
    }
    func manifest(_ source:Source) async throws -> Manifest {
        if let kept = manifests[source.url] { return kept }
        // Callers that ask at the same moment share one request
        let work = asking[source.url] ?? Task { try await self.fetch(source,["manifest"]) }
        asking[source.url] = work
        defer { asking[source.url] = nil }
        let fresh = try await work.value
        manifests[source.url] = fresh
        return fresh
    }
    /// The account's add-ons that offer a resource, in their own order, or the standard one when none does
    private func offering(_ resource:String,_ sources:[Source],where match:(Manifest) -> Bool) async -> [(Source,Manifest)] {
        for source in sources where manifests[source.url] == nil { Task { _ = try? await manifest(source) } }
        var out = [(Source,Manifest)]()
        for source in sources {
            if let found = try? await manifest(source), match(found) { out.append((source,found)) }
        }
        if out.isEmpty, let found = try? await manifest(Self.standard), match(found) { out = [(Self.standard,found)] }
        return out
    }
    struct Row: Sendable { let source: Source; let catalog: Catalog; let addon: String }
    /// Every catalog that opens with nothing asked first
    func rows(_ sources:[Source]) async -> [Row] {
        await offering("catalog",sources) { $0.catalogs?.contains(where:\.open) == true }.flatMap { source,manifest in
            (manifest.catalogs ?? []).filter(\.open).prefix(12).map { Row(source:source,catalog:$0,addon:manifest.name ?? "Add-on") }
        }
    }
    func shelf(_ row:Row) async -> Shelf? {
        guard let found: Results = try? await fetch(row.source,["catalog",row.catalog.type,row.catalog.id]),
              !found.movies.isEmpty else { return nil }
        return Shelf(id:[row.source.url,row.catalog.type,row.catalog.id].joined(separator:"|"),
                     name:row.catalog.name ?? row.addon,type:row.catalog.type,movies:found.movies)
    }
    private func ask(_ extra:String,_ value:String,type:String?,_ sources:[Source]) async -> [Movie] {
        let able = await offering("catalog",sources) { $0.catalogs?.contains { $0.takes(extra) } == true }
        let asks = able.flatMap { source,manifest in
            (manifest.catalogs ?? []).filter { $0.takes(extra) && (type == nil || $0.type == type) }.map { (source,$0) }
        }
        return await withTaskGroup(of:(Int,[Movie]).self) { group in
            for (i,(source,catalog)) in asks.prefix(8).enumerated() {
                group.addTask {
                    let found: Results? = try? await self.fetch(source,["catalog",catalog.type,catalog.id,extra+"="+value])
                    return (i,found?.movies ?? [])
                }
            }
            var all = [(Int,[Movie])]()
            for await answer in group { all.append(answer) }
            var seen = Set<String>()
            return all.sorted { $0.0 < $1.0 }.flatMap(\.1).filter { seen.insert($0.id).inserted }
        }
    }
    func search(_ text:String,_ sources:[Source]) async -> [Movie] { await ask("search",text,type:nil,sources) }
    func similar(_ movie:Movie,_ sources:[Source]) async -> [Movie] {
        guard let genre = movie.genres?.first else { return [] }
        return await ask("genre",genre,type:movie.type,sources).filter { $0.id != movie.id }
    }
    /// A title's details: the first add-on's answer, with what it leaves out filled from the next ones
    func info(_ type:String,_ id:String,_ sources:[Source]) async -> Movie? {
        struct Result: Decodable { let meta: Movie }
        var whole: Movie?
        for (source,_) in await offering("meta",sources,where:{ $0.supports("meta",type:type,id:id) }) {
            guard let answer: Result = try? await fetch(source,["meta",type,id]) else { continue }
            whole = whole?.filled(from:answer.meta) ?? answer.meta
            if let whole, !whole.name.isEmpty, whole.background != nil, type != "series" || whole.videos?.isEmpty == false { break }
        }
        whole?.videos?.sort { ($0.season ?? 0,$0.number ?? 0) < ($1.season ?? 0,$1.number ?? 0) }
        return whole
    }
    struct Answer: Sendable { let index: Int; let streams: [Stream]; let note: String }
    /// Each add-on's sources as they arrive, so a slow add-on never holds back a fast one
    nonisolated func streams(_ sources:[Source],type:String,id:String) -> AsyncStream<Answer> {
        AsyncStream { out in
            let work = Task {
                await withTaskGroup(of:Void.self) { group in
                    for (i,source) in sources.enumerated() {
                        group.addTask { out.yield(await self.streams(source,i,type,id)) }
                    }
                }
                out.finish()
            }
            out.onTermination = { _ in work.cancel() }
        }
    }
    private func streams(_ source:Source,_ i:Int,_ type:String,_ id:String) async -> Answer {
        let manifest:Manifest
        do { manifest = try await self.manifest(source) }
        catch { return Answer(index:i,streams:[],note:"Couldn’t reach this add-on. " + lookupMessage(error)) }
        guard manifest.supports("stream",type:type,id:id) else {
            return Answer(index:i,streams:[],note:"Has no sources for this kind of title.")
        }
        do {
            let response: StreamResponse = try await fetch(source,["stream",type,id])
            let (items,issue) = response.choices(from:source,index:i)
            return Answer(index:i,streams:items,note:issue)
        } catch { return Answer(index:i,streams:[],note:lookupMessage(error)) }
    }
}

enum Provider: String, CaseIterable, Identifiable {
    var id: String { rawValue }
    case nuvio = "Nuvio"
    case stremio = "Stremio"
    var slot: String { self == .nuvio ? "current-profile" : "linked-profile" }
}

// Service keys are confined to one import. Never send credentials on redirects.
final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session:URLSession, task:URLSessionTask,
                    willPerformHTTPRedirection response:HTTPURLResponse,
                    newRequest request:URLRequest,
                    completionHandler:@escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

actor AccountLink {
    struct Challenge: Decodable {
        let code: String
        let link: String
        var approval: URL {
            if let url = URL(string:link), url.scheme == "https",
               let host = url.host?.lowercased(),
               ["link.stremio.com","stremio.com","www.stremio.com"].contains(host),
               url.port == nil, url.user == nil, url.password == nil { return url }
            return URL(string:"https://link.stremio.com")!
        }
    }
    private struct Reply<T:Decodable>: Decodable { let result: T? }
    private struct Approval: Decodable { let authKey: String? }
    private struct Collection: Decodable {
        struct Addon: Decodable {
            struct Manifest: Decodable { let name: String? }
            let transportUrl: String?
            let manifest: Manifest?
        }
        let addons: [Addon]
    }
    private struct Entry: Decodable {
        struct State: Decodable {
            let video_id: String?
            let timeOffset, duration: Double?
            let lastWatched: String?
        }
        let _id, type, name, poster: String?
        let background, description, year: Loose<String>?
        let removed, temp: Bool?
        let state: State?
    }
    enum Failure: Error { case invalid, expired, incomplete }
    private let base = "https://link.stremio.com/api/v2/"
    private let service = "https://api.strem.io/api/"
    private let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForRequest = 20
        return URLSession(configuration:configuration,delegate:NoRedirects(),delegateQueue:nil)
    }()
    deinit { session.invalidateAndCancel() }

    private func data(_ request:URLRequest) async throws -> Data {
        let (bytes,response) = try await session.data(for:request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw Failure.invalid
        }
        return bytes
    }

    private func result<T:Decodable>(_ endpoint:String, body:[String:Any]? = nil) async throws -> T? {
        try Task.checkCancellation()
        guard let url = URL(string:endpoint) else { throw Failure.invalid }
        var request = URLRequest(url:url,cachePolicy:.reloadIgnoringLocalCacheData)
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json",forHTTPHeaderField:"Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject:body)
        }
        let bytes = try await data(request)
        try Task.checkCancellation()
        return try JSONDecoder().decode(Reply<T>.self,from:bytes).result
    }

    func begin() async throws -> Challenge {
        guard let challenge: Challenge = try await result(base+"create?type=Create"),
              !challenge.code.isEmpty, challenge.code.count <= 64 else { throw Failure.invalid }
        return challenge
    }

    func finish(_ challenge:Challenge) async throws -> Account {
        guard let code = challenge.code.addingPercentEncoding(withAllowedCharacters:.alphanumerics) else {
            throw Failure.invalid
        }
        let deadline = Date().addingTimeInterval(300)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(3))
            let poll: Approval? = try await result(base+"read?type=Read&code="+code)
            guard let key = poll?.authKey, !key.isEmpty else { continue }
            guard let collection: Collection = try await result(service+"addonCollectionGet",
                body:["type":"AddonCollectionGet","authKey":key,"update":true]),
                  let entries: [Entry] = try await result(service+"datastoreGet",
                body:["authKey":key,"collection":"libraryItem","ids":[String](),"all":true])
            else { throw Failure.incomplete }
            return snapshot(collection,entries)
        }
        throw Failure.expired
    }

    private func snapshot(_ collection:Collection,_ entries:[Entry]) -> Account {
        let sources: [Source] = collection.addons.compactMap { addon in
            guard let address = addon.transportUrl, let url = URL(string:address),
                  url.scheme?.lowercased() == "https", let host = url.host, !host.isEmpty,
                  url.user == nil, url.password == nil else { return nil }
            return Source(url:address,enabled:true,name:addon.manifest?.name)
        }
        let date = ISO8601DateFormatter()
        date.formatOptions = [.withInternetDateTime,.withFractionalSeconds]
        let seconds = ISO8601DateFormatter()
        var saved: [Movie] = []
        var progress: [String:ProgressEntry] = [:]
        var recent: [Movie] = []
        for entry in entries {
            guard entry.removed != true, let id = entry._id, !id.isEmpty,
                  let type = entry.type, ["movie","series"].contains(type),
                  let name = entry.name else { continue }
            let movie = Movie(id:id,type:type,name:name,poster:entry.poster,background:entry.background?.value,
                              description:entry.description?.value,releaseInfo:entry.year?.value)
            if entry.temp != true { saved.append(movie) }
            if let state = entry.state, let offset = state.timeOffset, let duration = state.duration,
               offset > 0, offset < duration * 0.9 {
                let stamp = state.lastWatched.flatMap { date.date(from:$0) ?? seconds.date(from:$0) }
                progress[id] = ProgressEntry(content_id:id,video_id:state.video_id,position:offset,duration:duration,
                    last_watched:(stamp?.timeIntervalSince1970 ?? 0)*1000,content_type:type)
                recent.append(movie)
            }
        }
        return Account(profile:Profile(profile_index:1,name:"Stremio",uses_primary_addons:nil),
                       sources:sources,saved:saved,progress:progress,recent:recent)
    }
}

