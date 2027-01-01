// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Security

// The profile snapshot includes private add-on URLs. Keep it on this device.
actor Vault {
    static let shared = Vault()
    private func item(_ slot:String) -> [String:Any] {
        [kSecClass as String:kSecClassGenericPassword, kSecAttrService as String:"Marquee", kSecAttrAccount as String:slot]
    }
    private func read<T:Decodable>(_ slot:String) throws -> T? {
        var request = item(slot)
        request[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw URLError(.cannotOpenFile) }
        return try JSONDecoder().decode(T.self, from: data)
    }
    private func write<T:Encodable>(_ value:T?,_ slot:String) throws {
        let query = item(slot)
        guard let value else {
            let status = SecItemDelete(query as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw URLError(.cannotRemoveFile) }
            return
        }
        let fields: [String:Any] = [kSecValueData as String:try JSONEncoder().encode(value),
            kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        var status = SecItemUpdate(query as CFDictionary, fields as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(fields) { _, new in new } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw URLError(.cannotWriteToFile) }
    }
    func load(_ source:Provider) throws -> Account? { try read(source.slot) }
    func save(_ account: Account?,_ source:Provider) throws { try write(account,source.slot) }
    /// The account's other profiles as this device last had them
    func others() throws -> [Int:Account] { try read("other-profiles") ?? [:] }
    func save(others:[Int:Account]) throws { try write(others.isEmpty ? nil : others,"other-profiles") }
    func pass(_ slot:String) throws -> Pass? { try read("pass-"+slot) }
    func keep(_ pass:Pass?,_ slot:String) throws { try write(pass,"pass-"+slot) }
}

actor API {
    static let shared = API()
    private let session = URLSession(configuration: .ephemeral)
    private func read<T: Decodable>(_ request: URLRequest) async throws -> T {
        let (data,response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard (200..<300).contains(http.statusCode) else { throw LookupFailure(status:http.statusCode) }
        return try JSONDecoder().decode(T.self, from: data)
    }
    /// Used only when none of the account's add-ons can list or describe titles
    private static let standard = Source(url:"https://v3-cinemeta.strem.io",enabled:true,name:"Cinemeta")
    private var manifests = [String:Manifest]()
    private var asking = [String:Task<Manifest,Error>]()

    private func fetch<T:Decodable>(_ source:Source, _ parts:[String]) async throws -> T {
        guard var u = URLComponents(string:source.url), let scheme = u.scheme else { throw URLError(.badURL) }
        guard ["https","http"].contains(scheme.lowercased()) else { throw URLError(.unsupportedURL) }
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
            // Without a length, no file's size can be judged
            if let whole, !whole.name.isEmpty, whole.background != nil, whole.minutes != nil, type != "series" || whole.videos?.isEmpty == false { break }
        }
        whole?.videos?.sort { ($0.season ?? 0,$0.number ?? 0) < ($1.season ?? 0,$1.number ?? 0) }
        return whole
    }
    struct Answer: Sendable { let index: Int; let streams: [Stream]; let note: String? }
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
        // As on the TV: only an add-on that says it has sources for this kind of title is asked, and only those asked have a note
        guard let manifest = try? await self.manifest(source), manifest.supports("stream",type:type,id:id) else {
            return Answer(index:i,streams:[],note:nil)
        }
        do {
            let response: StreamResponse = try await fetch(source,["stream",type,id])
            let (items,issue) = response.choices(from:source,index:i)
            return Answer(index:i,streams:items,note:issue)
        } catch { return Answer(index:i,streams:[],note:lookupMessage(error)) }
    }
}

enum Provider: String, CaseIterable, Identifiable, Codable {
    var id: String { rawValue }
    case nuvio = "Nuvio"
    case stremio = "Stremio"
    var slot: String { self == .nuvio ? "current-profile" : "linked-profile" }
}
