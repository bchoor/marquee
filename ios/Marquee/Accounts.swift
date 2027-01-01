// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

/// What lets the app speak for the person at one service. Kept only in the keychain, apart from the account.
struct Pass:Codable,Sendable {
    var access:String
    var refresh = ""
    var expires = Date.distantFuture
    var key = ""
    var name = ""
}
/// The service answered, but not with a yes
struct Refused:Error {
    let status:Int
    /// Asking again later can help
    var passing:Bool { !(400..<500).contains(status) || [401,408,429].contains(status) }
}
struct SignedOut:Error {}

/// A profile's list, places and marks as its service holds them now
struct Reading:Sendable {
    var saved = [Movie]()
    var progress = [String:ProgressEntry]()
    var recent = [Movie]()
    var watched = Set<String>()
    var fields = [String:String]()
}

// Never send credentials on redirects.
final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session:URLSession, task:URLSessionTask,
                    willPerformHTTPRedirection response:HTTPURLResponse,
                    newRequest request:URLRequest,
                    completionHandler:@escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
enum Wires {
    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForRequest = 20
        return URLSession(configuration:configuration,delegate:NoRedirects(),delegateQueue:nil)
    }()
    /// A service's address. Debug builds can use a stand-in: `-services https://localhost:PORT`
    static func host(_ real:String,_ name:String) -> String {
        #if DEBUG
        let words = CommandLine.arguments
        if let i = words.firstIndex(of:"-services"), i+1 < words.count { return words[i+1]+"/"+name }
        #endif
        return real
    }
    static func ask(_ method:String,_ address:String,_ headers:[String:String] = [:],_ body:Any? = nil) async throws -> (Int,Data) {
        guard let url = URL(string:address), url.scheme == "https" else { throw URLError(.badURL) }
        var request = URLRequest(url:url,cachePolicy:.reloadIgnoringLocalCacheData)
        request.httpMethod = method
        for (name,value) in headers { request.setValue(value,forHTTPHeaderField:name) }
        if let body {
            request.setValue("application/json",forHTTPHeaderField:"Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject:body)
        }
        let (data,response) = try await session.data(for:request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        return (http.statusCode,data)
    }
}
/// A service's pass, renewed by one caller at a time: each renewal ends the pass before it
actor Keyring {
    private var renewing = [String:Task<Pass,Error>]()
    func pass(_ slot:String) async throws -> Pass {
        guard let held = try await Vault.shared.pass(slot) else { throw SignedOut() }
        return held
    }
    func renew(_ slot:String,after old:Pass,_ ask:@escaping @Sendable (Pass) async throws -> (Int,Data)) async throws -> Pass {
        if let work = renewing[slot] { return try await work.value }
        let work = Task { () throws -> Pass in
            let held = try await self.pass(slot)
            if held.access != old.access || held.refresh.isEmpty { return held }
            let (code,data) = try await ask(held)
            // Only a refused pass ends the sign-in. A busy service or no network doesn't
            if (400..<500).contains(code), code != 408, code != 429 { try await Vault.shared.keep(nil,slot); throw SignedOut() }
            guard code < 300 else { throw Refused(status:code) }
            var next = try Grant.read(data)
            next.key = held.key
            next.name = held.name
            try await Vault.shared.keep(next,slot)
            return next
        }
        renewing[slot] = work
        defer { renewing[slot] = nil }
        return try await work.value
    }
}
struct Grant:Decodable {
    let access_token:String
    let refresh_token:String?
    let expires_in:Double?
    static func read(_ data:Data) throws -> Pass {
        let one = try JSONDecoder().decode(Grant.self,from:data)
        return Pass(access:one.access_token,refresh:one.refresh_token ?? "",expires:Date().addingTimeInterval(one.expires_in ?? 3600))
    }
}

actor Nuvio {
    static let shared = Nuvio()
    private let host = Wires.host("https://api.nuvio.tv","nuvio")
    private let keys = Keyring()
    private var key = ""
    private var nonce = ""
    /// The pass of a sign-in that hasn't picked its profile yet
    private static let fresh = "nuvio-new", kept = "nuvio"

    private func call(_ path:String,_ body:[String:Any]?,_ pass:Pass?) async throws -> (Int,Data) {
        let key = pass?.key ?? key
        return try await Wires.ask(body == nil ? "GET" : "POST",host+path,["apikey":key,"Authorization":"Bearer " + (pass?.access ?? key)],body)
    }
    private func open<T:Decodable>(_ path:String,_ body:[String:Any]) async throws -> T {
        let (code,data) = try await call(path,body,nil)
        guard code < 300 else { throw Refused(status:code) }
        return try JSONDecoder().decode(T.self,from:data)
    }
    private func signed(_ slot:String,_ path:String,_ body:[String:Any]?) async throws -> Data {
        var pass = try await keys.pass(slot)
        if pass.expires < Date().addingTimeInterval(60) { pass = try await renew(slot,pass) }
        var (code,data) = try await call(path,body,pass)
        if code == 401 { (code,data) = try await call(path,body,try await renew(slot,pass)) }
        guard code < 300 else { throw Refused(status:code) }
        return data
    }
    private func renew(_ slot:String,_ pass:Pass) async throws -> Pass {
        let address = host+"/auth/v1/token?grant_type=refresh_token"
        return try await keys.renew(slot,after:pass) { held in
            try await Wires.ask("POST",address,["apikey":held.key,"Authorization":"Bearer "+held.key],["refresh_token":held.refresh])
        }
    }
    private func rpc<T:Decodable>(_ slot:String,_ name:String,_ body:[String:Any] = [:]) async throws -> T {
        try JSONDecoder().decode(T.self,from:try await signed(slot,"/rest/v1/rpc/"+name,body))
    }

    func begin() async throws -> Ticket {
        struct Discovery: Decodable { let backend_url, publishable_key: String }
        let (code,data) = try await Wires.ask("GET",host + "/.well-known/nuvio")
        guard code < 300 else { throw Refused(status:code) }
        let d = try JSONDecoder().decode(Discovery.self,from:data)
        guard d.backend_url.trimmingCharacters(in: CharacterSet(charactersIn:"/")) == host else { throw URLError(.badURL) }
        key = d.publishable_key
        nonce = UUID().uuidString
        let tickets: [Ticket] = try await open("/rest/v1/rpc/start_device_login_session",
            ["p_device_nonce":nonce, "p_redirect_base_url":"https://nuvio.tv/link",
             "p_device_type":"tv", "p_device_name":"Marquee iOS"])
        guard let ticket = tickets.first else { throw URLError(.badServerResponse) }
        return ticket
    }
    func waitForApproval(_ ticket: Ticket) async throws -> [Profile] {
        struct Poll: Decodable { let status: String }
        let deadline = Date().addingTimeInterval(600)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(max(2,ticket.poll_interval_seconds ?? 3)))
            let states: [Poll] = try await open("/rest/v1/rpc/poll_tv_login_session",["p_device_nonce":nonce,"p_code":ticket.device_code])
            if states.first?.status == "pending" { continue }
            guard states.first?.status == "approved" else { break }
            let (code,data) = try await call("/functions/v1/tv-logins-exchange",["device_nonce":nonce,"code":ticket.device_code],nil)
            guard code < 300 else { throw Refused(status:code) }
            var pass = try Grant.read(data)
            pass.key = key
            try await Vault.shared.keep(pass,Self.fresh)
            return try await people(Self.fresh)
        }
        throw URLError(.timedOut)
    }
    /// The account's profiles in its own order, with their pictures and who needs a PIN
    func people(_ slot:String = Nuvio.kept) async throws -> [Profile] {
        struct Picture:Decodable { let id:String; let storage_path:String? }
        let profiles: [Profile] = try await rpc(slot,"sync_pull_profiles")
        let locks: [Lock] = try await rpc(slot,"sync_pull_profile_locks")
        guard !profiles.isEmpty else { throw URLError(.zeroByteResource) }
        let locked = Set(locks.filter(\.pin_enabled).map(\.profile_index))
        let stock:[Picture] = profiles.contains { $0.avatar_url?.hasPrefix("http") != true && $0.avatar_id != nil } ? (try? await rpc(slot,"get_avatar_catalog")) ?? [] : []
        return profiles.sorted { $0.id < $1.id }.map { one in
            var one = one
            one.locked = locked.contains(one.id)
            if one.avatar_url?.hasPrefix("http") != true {
                one.avatar_url = stock.first { $0.id == one.avatar_id }?.storage_path.map { $0.hasPrefix("http") ? $0 : host+"/storage/v1/object/public/avatars/"+$0.trimmingCharacters(in:CharacterSet(charactersIn:"/")) }
            }
            return one
        }
    }
    struct Refusal:Error { let wait:Int }
    /// A profile with its add-ons, list and places. A new sign-in is kept for good once its first profile opens
    func load(_ profile: Profile, pin: String?, fresh:Bool) async throws -> Account {
        let slot = fresh ? Self.fresh : Self.kept
        if profile.locked == true {
            struct Unlock: Decodable { let unlocked: Bool; let retry_after_seconds:Int? }
            let checks: [Unlock] = try await rpc(slot,"verify_profile_pin",["p_profile_id":profile.id,"p_pin":pin ?? ""])
            guard checks.first?.unlocked == true else { throw Refusal(wait:checks.first?.retry_after_seconds ?? 0) }
        }
        let owner: String = try await rpc(slot,"get_sync_owner")
        guard let asked = owner.addingPercentEncoding(withAllowedCharacters:.alphanumerics.union(CharacterSet(charactersIn:"-"))) else { throw URLError(.badURL) }
        let index = profile.uses_primary_addons == true ? 1 : profile.id
        let path = "/rest/v1/addons?select=url,name,enabled,sort_order&user_id=eq.\(asked)&profile_id=eq.\(index)&order=sort_order.asc"
        let rows = try JSONDecoder().decode([Source].self,from:try await signed(slot,path,nil))
        let now = try await read(profile.id,slot)
        // Signed in for good: changes go back with this pass from here on
        if fresh {
            try await Vault.shared.keep(try await keys.pass(slot),Self.kept)
            try await Vault.shared.keep(nil,slot)
        }
        return Account(profile:profile, sources:rows.filter { $0.enabled != false }, saved:now.saved,
                       progress:now.progress, recent:[], watched:now.watched, owner:owner)
    }
    func read(_ profile:Int,_ slot:String = Nuvio.kept) async throws -> Reading {
        var out = Reading(), library = [LibraryEntry]()
        while true {
            let items: [LibraryEntry] = try await rpc(slot,"sync_pull_library",["p_profile_id":profile,"p_limit":200,"p_offset":library.count])
            library += items
            if items.count < 200 { break }
        }
        out.saved = library.sorted { ($0.added_at ?? 0) > ($1.added_at ?? 0) }.map(\.movie)
        let entries: [ProgressEntry] = try await rpc(slot,"sync_pull_watch_progress",["p_profile_id":profile])
        for item in entries.sorted(by:{ ($0.last_watched ?? 0) < ($1.last_watched ?? 0) }) { out.progress[item.content_id] = item }
        // A finished episode stays: it says which one is next
        out.progress = out.progress.filter { $0.value.position > 0 && $0.value.duration > 0 && (!$0.value.done || $0.value.content_type != "movie") }
        struct Mark:Decodable { let content_id:String; let content_type:String?; let season,episode:Int? }
        // The service caps a page at 1,000 rows, so a short one is the last
        let size = 900
        for page in 1... {
            let marks: [Mark] = try await rpc(slot,"sync_pull_watched_items",["p_profile_id":profile,"p_page":page,"p_page_size":size])
            for one in marks {
                if let season = one.season, let episode = one.episode { out.watched.insert("\(one.content_id):\(season):\(episode)") }
                else if one.content_type == "movie" { out.watched.insert(one.content_id) }
            }
            if marks.count < size { break }
        }
        return out
    }

    /// The name this device's changes are recorded under
    private var client:String {
        if let kept = UserDefaults.standard.string(forKey:"nuvio.client") { return kept }
        let made = "marquee-" + UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased()
        UserDefaults.standard.set(made,forKey:"nuvio.client")
        return made
    }
    private func push(_ name:String,_ profile:Int,_ field:String,_ rows:[[String:Any]]) async throws {
        _ = try await signed(Self.kept,"/rest/v1/rpc/"+name,["p_profile_id":profile,"p_origin_client_id":client,field:rows])
    }
    private func forget(_ profile:Int,_ keys:[String]) async throws {
        _ = try await signed(Self.kept,"/rest/v1/rpc/sync_delete_watch_progress",["p_profile_id":profile,"p_origin_client_id":client,"p_keys":keys])
    }
    func send(_ one:Change) async throws {
        let film = one.movie.type == "movie", kind = film ? "movie" : "series", id = one.movie.id, none = NSNull()
        let key = one.season.flatMap { s in one.number.map { "\(id)_s\(s)e\($0)" } } ?? id
        func text(_ value:String?) -> Any { value?.isEmpty == false ? value! : none }
        func unlist() async throws { try await push("sync_delete_library_items",one.profile,"p_keys",[["content_id":id,"content_type":kind]]) }
        func place(_ at:Double) async throws {
            try await push("sync_push_watch_progress",one.profile,"p_entries",[["content_id":id,"content_type":kind,"video_id":one.video,
                "season":one.season ?? none as Any,"episode":one.number ?? none as Any,"position":Int(at),"duration":Int(one.length),"last_watched":Int(one.at),"progress_key":key]])
        }
        if one.what == .listed {
            return try await push("sync_push_library_items",one.profile,"p_items",[["content_id":id,"content_type":kind,"name":one.movie.name,"poster":text(one.movie.poster),
                "poster_shape":"POSTER","background":text(one.movie.background),"description":text(one.movie.description),"release_info":text(one.movie.releaseInfo),
                "imdb_rating":one.movie.rating.flatMap(Double.init) ?? none as Any,"genres":[String](),"addon_base_url":none,"added_at":Int(one.at)]])
        }
        if one.what == .unlisted { return try await unlist() }
        // Marks and places are kept by IMDb id only
        guard id.hasPrefix("tt"), film || one.season != nil && one.number != nil else { return }
        switch one.what {
        case .seen,.finished:
            try await push("sync_push_watched_items",one.profile,"p_items",[["content_id":id,"content_type":kind,"title":one.movie.name,
                "season":one.season ?? none as Any,"episode":one.number ?? none as Any,"watched_at":Int(one.at)]])
            if one.what == .finished, !film { try await place(one.length) } else { try await forget(one.profile,[key]) }
            if film { try await unlist() }
        case .unseen:
            var mark:[String:Any] = ["content_id":id]
            if let season = one.season, let number = one.number { mark["season"] = season; mark["episode"] = number }
            try await push("sync_delete_watched_items",one.profile,"p_keys",[mark])
        case .spot: try await place(one.time)
        case .dropped:
            struct Row:Decodable { let content_id:String; let progress_key:String? }
            let rows: [Row] = try await rpc(Self.kept,"sync_pull_watch_progress",["p_profile_id":one.profile])
            let keys = rows.filter { $0.content_id == id }.compactMap(\.progress_key)
            if !keys.isEmpty { try await forget(one.profile,keys) }
        case .started,.listed,.unlisted: break
        }
    }
}

actor Stremio {
    static let shared = Stremio()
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
    enum Failure: Error { case invalid, expired, incomplete }
    private let link = Wires.host("https://link.stremio.com","link")+"/api/v2/"
    private let service = Wires.host("https://api.strem.io","stremio")+"/api/"
    private static let slot = "stremio"

    private func answer(_ address:String,_ body:[String:Any]? = nil) async throws -> Any? {
        try Task.checkCancellation()
        let (code,data) = try await Wires.ask(body == nil ? "GET" : "POST",address,[:],body)
        guard code < 300 else { throw Refused(status:code) }
        let whole = try JSONSerialization.jsonObject(with:data) as? [String:Any]
        // It says no with a 200. Code 1: the sign-in has ended
        if let error = whole?["error"] as? [String:Any] {
            if error["code"] as? Int == 1 { try await Vault.shared.keep(nil,Self.slot); throw SignedOut() }
            throw Refused(status:400)
        }
        return whole?["result"]
    }
    private func library(_ key:String,_ id:String? = nil) async throws -> [[String:Any]] {
        guard let all = try await answer(service+"datastoreGet",["authKey":key,"collection":"libraryItem","ids":id.map { [$0] } ?? [],"all":id == nil]) as? [[String:Any]]
        else { throw Failure.incomplete }
        return all
    }

    func begin() async throws -> Challenge {
        guard let made = try await answer(link+"create?type=Create") as? [String:Any], let code = made["code"] as? String, let page = made["link"] as? String,
              !code.isEmpty, code.count <= 64 else { throw Failure.invalid }
        return Challenge(code:code,link:page)
    }
    func finish(_ challenge:Challenge) async throws -> Account {
        guard let code = challenge.code.addingPercentEncoding(withAllowedCharacters:.alphanumerics) else { throw Failure.invalid }
        let deadline = Date().addingTimeInterval(300)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(3))
            let poll = try? await answer(link+"read?type=Read&code="+code) as? [String:Any]
            guard let key = poll?["authKey"] as? String, !key.isEmpty else { continue }
            guard let collection = try await answer(service+"addonCollectionGet",["type":"AddonCollectionGet","authKey":key,"update":true]) as? [String:Any],
                  let addons = collection["addons"] as? [[String:Any]] else { throw Failure.incomplete }
            let sources: [Source] = addons.compactMap { addon in
                guard let address = addon["transportUrl"] as? String, let url = URL(string:address),
                      ["https","http"].contains(url.scheme?.lowercased() ?? ""), let host = url.host, !host.isEmpty,
                      url.user == nil, url.password == nil else { return nil }
                return Source(url:address,enabled:true,name:(addon["manifest"] as? [String:Any])?["name"] as? String)
            }
            let now = Self.reading(try await library(key))
            try Task.checkCancellation()
            try await Vault.shared.keep(Pass(access:key),Self.slot)
            return Account(profile:Profile(profile_index:1,name:"Stremio",uses_primary_addons:nil),sources:sources,saved:now.saved,
                           progress:now.progress,recent:now.recent,watched:now.watched,fields:now.fields)
        }
        throw Failure.expired
    }
    func read() async throws -> Reading {
        guard let pass = try await Vault.shared.pass(Self.slot) else { throw SignedOut() }
        return Self.reading(try await library(pass.access))
    }
    private static func reading(_ entries:[[String:Any]]) -> Reading {
        var out = Reading(), saved = [(Movie,String)]()
        for entry in entries {
            guard let id = entry["_id"] as? String, !id.isEmpty, let type = entry["type"] as? String, ["movie","series"].contains(type),
                  let name = entry["name"] as? String else { continue }
            let state = entry["state"] as? [String:Any] ?? [:]
            func number(_ key:String) -> Double { (state[key] as? NSNumber)?.doubleValue ?? 0 }
            // A title taken off the list keeps its marks
            if type == "movie" { if number("flaggedWatched") > 0 || number("timesWatched") > 0 { out.watched.insert(id) } }
            else if let field = state["watched"] as? String, !field.isEmpty { out.fields[id] = field }
            guard entry["removed"] as? Bool != true || entry["temp"] as? Bool == true else { continue }
            func text(_ key:String) -> String? { entry[key] as? String ?? (entry[key] as? NSNumber)?.stringValue }
            let movie = Movie(id:id,type:type,name:name,poster:text("poster"),background:text("background"),description:text("description"),releaseInfo:text("year"))
            if entry["temp"] as? Bool != true { saved.append((movie,entry["_ctime"] as? String ?? "")) }
            let offset = number("timeOffset"), duration = number("duration")
            if offset > 0, offset < duration*ProgressEntry.end {
                out.progress[id] = ProgressEntry(content_id:id,video_id:state["video_id"] as? String,position:offset,duration:duration,
                                                 last_watched:Self.date(state["lastWatched"] as? String)*1000,content_type:type)
                out.recent.append(movie)
            }
        }
        out.saved = saved.sorted { $0.1 > $1.1 }.map(\.0)
        return out
    }
    private static func date(_ text:String?) -> Double {
        guard let text else { return 0 }
        return ((try? Date(text,strategy:Date.ISO8601FormatStyle(includingFractionalSeconds:true))) ?? (try? Date(text,strategy:.iso8601)))?.timeIntervalSince1970 ?? 0
    }

    /// An entry is written whole, so each change starts from the account's own copy of it
    func send(_ one:Change,_ sources:[Source]) async throws {
        guard let pass = try await Vault.shared.pass(Self.slot) else { throw SignedOut() }
        let film = one.movie.type == "movie", none = NSNull(), id = one.movie.id
        let held = try await library(pass.access,id).first { $0["_id"] as? String == id }
        if held == nil, [.unseen,.unlisted,.dropped].contains(one.what) { return }
        let now = Date(timeIntervalSince1970:one.at/1000).formatted(Date.ISO8601FormatStyle(includingFractionalSeconds:true))
        var entry = held ?? ["_id":id,"name":one.movie.name,"type":one.movie.type,"poster":one.movie.poster ?? "","posterShape":"poster","removed":one.what == .seen,"temp":true,"_ctime":now,
                             "behaviorHints":["defaultVideoId":none,"featuredVideoId":none,"hasScheduledVideos":false] as [String:Any]]
        var state = entry["state"] as? [String:Any] ?? ["lastWatched":none,"timeWatched":0,"timeOffset":0,"overallTimeWatched":0,"timesWatched":0,"flaggedWatched":0,
                                                        "duration":0,"video_id":none,"watched":none,"noNotif":false]
        let times = (state["timesWatched"] as? NSNumber)?.intValue ?? 0
        func mark(_ on:Bool) async throws {
            guard let whole = await API.shared.info(one.movie.type,id,sources), let videos = whole.videos, !videos.isEmpty else { throw URLError(.resourceUnavailable) }
            // Marks that don't fit the episode list are left as they are
            if let field = Marks.set(state["watched"] as? String ?? "",Marks.order(videos),one.video,on) { state["watched"] = field }
        }
        switch one.what {
        case .listed: entry["removed"] = false; entry["temp"] = false
        case .unlisted: entry["removed"] = true; entry["temp"] = false
        case .seen,.finished:
            if film { state["flaggedWatched"] = 1; entry["removed"] = true } else { try await mark(true) }
            state["timesWatched"] = one.what == .finished ? times+1 : max(1,times)
            if film || one.what == .finished || state["video_id"] as? String == one.video { state["timeOffset"] = 0 }
            if one.what == .finished { state["video_id"] = one.video; state["duration"] = Int(one.length) }
            state["lastWatched"] = now
        case .unseen:
            if film { state["flaggedWatched"] = 0; state["timesWatched"] = 0; state["timeOffset"] = 0 } else { try await mark(false) }
        case .spot:
            // Playing a title that was taken off the list doesn't put it back on
            if entry["removed"] as? Bool == true { entry["removed"] = false; entry["temp"] = true }
            state["timeOffset"] = Int(one.time); state["duration"] = Int(one.length); state["video_id"] = one.video; state["lastWatched"] = now
        case .dropped: state["timeOffset"] = 0
        case .started: return
        }
        entry["state"] = state
        entry["_mtime"] = Date().formatted(Date.ISO8601FormatStyle(includingFractionalSeconds:true))
        _ = try await answer(service+"datastorePut",["authKey":pass.access,"collection":"libraryItem","changes":[entry]])
    }
}

/// One Trakt sign-in per profile on this device. The household's own Trakt app is named in Settings or at build time.
actor Trakt {
    static let shared = Trakt()
    struct Code:Decodable,Sendable { let device_code,user_code,verification_url:String; let interval:Double?; let expires_in:Double? }
    private let host = Wires.host("https://api.trakt.tv","trakt")
    private let keys = Keyring()
    static func slot(_ one:Seat) -> String { "trakt-"+one.provider.slot+(one.provider == .nuvio ? "-\(one.profile)" : "") }
    static let built = Bundle.main.object(forInfoDictionaryKey:"TraktClientID") as? String ?? ""
    private var client:String { let typed = UserDefaults.standard.string(forKey:"trakt.client") ?? ""; return typed.isEmpty ? Self.built : typed }

    private func app(_ more:[String:Any]) async throws -> [String:Any] {
        var body = more
        body["client_id"] = client
        if let secret = try await Vault.shared.pass("trakt-app")?.access, !secret.isEmpty { body["client_secret"] = secret }
        return body
    }
    private func call(_ method:String,_ path:String,_ body:[String:Any]?,_ access:String?) async throws -> (Int,Data) {
        var headers = ["trakt-api-version":"2","trakt-api-key":client,"Content-Type":"application/json"]
        if let access { headers["Authorization"] = "Bearer "+access }
        return try await Wires.ask(method,host+path,headers,body)
    }
    private func signed(_ one:Seat,_ method:String,_ path:String,_ body:[String:Any]? = nil) async throws -> Data {
        let slot = Self.slot(one), pass = try await keys.pass(slot)
        var (code,data) = try await call(method,path,body,pass.access)
        if code == 401 {
            let address = host+"/oauth/token", base = try await app(["redirect_uri":"urn:ietf:wg:oauth:2.0:oob","grant_type":"refresh_token"])
            // Sent as text, since a dictionary of anything can't cross to the renewal
            let words = base.compactMapValues { $0 as? String }
            let next = try await keys.renew(slot,after:pass) { held in try await Wires.ask("POST",address,[:],words.merging(["refresh_token":held.refresh]) { $1 }) }
            (code,data) = try await call(method,path,body,next.access)
        }
        guard code < 300 else { throw Refused(status:code) }
        return data
    }

    func begin() async throws -> Code {
        let (code,data) = try await call("POST","/oauth/device/code",["client_id":client],nil)
        guard code < 300 else { throw Refused(status:code) }
        return try JSONDecoder().decode(Code.self,from:data)
    }
    /// The account's name once the code is approved
    func finish(_ code:Code,_ one:Seat) async throws -> String {
        let deadline = Date().addingTimeInterval(code.expires_in ?? 600)
        while Date() < deadline {
            try await Task.sleep(for:.seconds(max(1,code.interval ?? 5)))
            let (status,data) = try await call("POST","/oauth/device/token",try await app(["code":code.device_code]),nil)
            if status == 400 || status == 429 { continue }
            guard status < 300 else { throw Refused(status:status) }
            var pass = try Grant.read(data)
            try await Vault.shared.keep(pass,Self.slot(one))
            struct Settings:Decodable { struct User:Decodable { let username:String?; let name:String? }; let user:User? }
            let user = (try? await signed(one,"GET","/users/settings")).flatMap { try? JSONDecoder().decode(Settings.self,from:$0) }?.user
            pass.name = [user?.name,user?.username].compactMap { $0 }.first { !$0.isEmpty } ?? "Trakt"
            try await Vault.shared.keep(pass,Self.slot(one))
            return pass.name
        }
        throw URLError(.timedOut)
    }
    func name(_ one:Seat) async -> String? { (try? await Vault.shared.pass(Self.slot(one)))?.name }
    func leave(_ one:Seat) async {
        let pass = try? await Vault.shared.pass(Self.slot(one))
        try? await Vault.shared.keep(nil,Self.slot(one))
        if let pass, let body = try? await app(["token":pass.access]) { _ = try? await call("POST","/oauth/revoke",body,nil) }
    }

    private struct Title:Decodable {
        struct Ids:Decodable { let imdb:String? }
        let title:String?; let year:Int?; let overview:String?; let ids:Ids?
        func movie(_ type:String) -> Movie? {
            guard let id = ids?.imdb, id.hasPrefix("tt") else { return nil }
            return Movie(id:id,type:type,name:title ?? "",poster:"https://images.metahub.space/poster/medium/\(id)/img",
                         background:"https://images.metahub.space/background/medium/\(id)/img",description:overview,releaseInfo:year.map(String.init))
        }
    }
    struct Held:Sendable { let stamp:String; let seen:Set<String>; let list:[Movie]; let whole:Bool }
    /// Marks and the watchlist, or nil when nothing changed there since `stamp`
    func read(_ one:Seat,since stamp:String?) async throws -> Held? {
        struct Activity:Decodable { let all:String? }
        struct Row:Decodable {
            struct Spot:Decodable { let season,number:Int? }
            let type,listed_at:String?; let movie,show:Title?; let episode:Spot?
        }
        func rows(_ path:String) async throws -> [Row] { try JSONDecoder().decode([Row].self,from:try await signed(one,"GET",path)) }
        let latest = try JSONDecoder().decode(Activity.self,from:try await signed(one,"GET","/sync/last_activities")).all ?? ""
        if !latest.isEmpty, latest == stamp { return nil }
        var seen = Set(try await rows("/sync/watched/movies").compactMap { $0.movie?.ids?.imdb })
        var whole = false
        for page in 1...40 {
            let some = try await rows("/sync/history/episodes?limit=500&page=\(page)")
            for row in some {
                if let id = row.show?.ids?.imdb, let season = row.episode?.season, let number = row.episode?.number { seen.insert("\(id):\(season):\(number)") }
            }
            if some.count < 500 { whole = true; break }
        }
        let list = try await rows("/sync/watchlist").sorted { ($0.listed_at ?? "") > ($1.listed_at ?? "") }.compactMap { row in
            row.type == "movie" ? row.movie?.movie("movie") : row.type == "show" ? row.show?.movie("series") : nil
        }
        return Held(stamp:latest,seen:seen,list:list,whole:whole)
    }
    func send(_ one:Change) async throws {
        let film = one.movie.type == "movie", ids = ["ids":["imdb":one.movie.id]]
        guard one.movie.id.hasPrefix("tt") else { return }
        let title:[String:Any] = [film ? "movies" : "shows":[ids]]
        func post(_ path:String,_ body:[String:Any]) async throws { _ = try await signed(one.seat,"POST",path,body) }
        if one.what == .listed { return try await post("/sync/watchlist",title) }
        if one.what == .unlisted { return try await post("/sync/watchlist/remove",title) }
        if one.what == .dropped { return try await unpause(one,whole:true) }
        var mark = title, play:[String:Any] = ["progress":min(99,max(0.1,100*one.time/max(1,one.length)))]
        if film { play["movie"] = ids } else {
            guard let season = one.season, let number = one.number else { return }
            mark = ["shows":[["ids":["imdb":one.movie.id],"seasons":[["number":season,"episodes":[["number":number]]] as [String:Any]]] as [String:Any]]]
            play["show"] = ids
            play["episode"] = ["season":season,"number":number]
        }
        // The mark goes last: a retry after a later step failed would add it twice
        if film, one.what == .seen || one.what == .finished { try await post("/sync/watchlist/remove",title) }
        switch one.what {
        case .seen: try await unpause(one,whole:false); try await post("/sync/history",mark)
        case .unseen: try await post("/sync/history/remove",mark)
        case .started: try await post("/scrobble/start",play)
        // A pause only keeps the place. A stop past 80% would count as watched, earlier than the account does
        case .spot: try await post("/scrobble/pause",play)
        case .finished: try await post("/scrobble/stop",play)
        case .listed,.unlisted,.dropped: break
        }
    }
    /// Takes the title's paused places off, all of them or this video's
    private func unpause(_ one:Change,whole:Bool) async throws {
        struct Row:Decodable { struct Spot:Decodable { let season,number:Int? }; let id:Int; let movie,show:Title?; let episode:Spot? }
        let kind = one.movie.type == "movie" ? "movies" : "episodes"
        let rows = try JSONDecoder().decode([Row].self,from:try await signed(one.seat,"GET","/sync/playback/\(kind)?limit=200"))
        for row in rows where (row.movie ?? row.show)?.ids?.imdb == one.movie.id && (whole || row.episode == nil || row.episode?.season == one.season && row.episode?.number == one.number) {
            _ = try await signed(one.seat,"DELETE","/sync/playback/\(row.id)")
        }
    }
}
