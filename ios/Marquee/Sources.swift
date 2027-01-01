// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// The picked source, on one line. A tap opens the rest.
struct SourceLine:View {
    let finder:Finder
    let local:Stream?
    let open:() -> Void
    var body:some View {
        Button(action:open) {
            HStack(spacing:10) {
                if let pick = local ?? finder.ranked.pick {
                    PictureTag(picture:pick.picture)
                    Text([pick.quality,pick.byteCount.map(gigabytes),note].compactMap { $0 }.joined(separator:" · ")).lineLimit(1)
                } else if finder.busy { ProgressView().controlSize(.small); Text("Finding sources") }
                else { Image(systemName:"exclamationmark.circle"); Text("No sources found") }
                Spacer(minLength:0)
                Image(systemName:"chevron.right").foregroundStyle(Look.muted)
            }.font(.subheadline).padding(.horizontal,14).frame(minHeight:48).background(Look.surface.opacity(0.9),in:RoundedRectangle(cornerRadius:Look.corner))
        }.buttonStyle(RowPress()).accessibilityIdentifier("sources")
    }
    private var note:String {
        local != nil ? "on this \(Screen.here.name)" : finder.ranked.best.isEmpty ? "closest there is" : !finder.ranked.sure ? "language not stated" : "best fit for this \(Screen.here.name)"
    }
}

/// The few that suit this device, then everything else grouped by why it isn't one of them
struct SourceList:View {
    let finder:Finder
    let movie:Movie
    var titled = true
    let play:([Stream]) -> Void
    @Environment(Store.self) private var store
    @State private var everything = false
    @State private var more = false
    @State private var open = Set<Ranked.Group>()
    @State private var notes = false
    /// The filter stays with the title: every episode and the download sheet share it
    private var sift:Binding<Sift> { Binding(get:{ store.sifts[movie.id] ?? Sift() },set:{ store.sifts[movie.id] = $0 }) }
    @State private var sifted = Sift.Result()
    @State private var done:Ask?
    private struct Ask:Equatable { let sift:Sift, list:UUID }
    var body:some View {
        let ranked = finder.ranked, name = Screen.here.name, sift = self.sift.wrappedValue
        let ask = Ask(sift:sift,list:ranked.stamp)
        VStack(alignment:.leading,spacing:12) {
            if titled { Text("Sources").font(.title3.bold()) }
            if ranked.count > 0 { SiftBar(sift:self.sift,result:sifted) }
            if !sift.on { Segments(options:[(false,"For this \(name) · \(ranked.best.count)"),(true,"Everything · \(ranked.count)")],picked:$everything) }
            if finder.busy { HStack(spacing:8) { ProgressView().controlSize(.small); Text("Asking your add-ons") }.font(.footnote).foregroundStyle(Look.muted) }
            if sift.on {
                Text(sifted.left.isEmpty ? done == ask && !finder.busy ? "No source matches all of this." : " " : "\(sifted.left.count) of \(ranked.count), best for this \(name) first").font(.footnote).foregroundStyle(Look.muted)
                rows(sifted.left,ranked)
            } else if everything {
                rows(ranked.all,ranked)
            } else {
                if !ranked.best.isEmpty {
                    Text("Sharp enough for this screen, light enough to start fast.").font(.footnote).foregroundStyle(Look.muted)
                } else if !finder.busy {
                    Text(ranked.count == 0 ? "No add-on gave a source. What each one said is below." : "Nothing here suits this \(name) well. The rest are below.").font(.subheadline).foregroundStyle(Look.muted)
                }
                rows(ranked.best,ranked)
                let rest = ranked.count - ranked.best.count
                if rest > 0 { others(ranked,rest) }
            }
            if store.cellular { Label("On cellular, the limit is 5 Mbps.",systemImage:"antenna.radiowaves.left.and.right").font(.footnote).foregroundStyle(Look.muted) }
            if !finder.busy && !finder.notes.isEmpty { answers }
        }
        .task(id:ask) {
            let all = ranked.all
            let now = await Task.detached(priority:.userInitiated) { sift.run(all) }.value
            if !Task.isCancelled { sifted = now; done = ask }
        }
    }
    private func rows(_ streams:[Stream],_ ranked:Ranked) -> some View {
        LazyVStack(spacing:8) {
            ForEach(streams) { one in
                Button { play([one] + ranked.best.filter { $0.id != one.id }) } label: {
                    SourceCard(stream:one,minutes:movie.minutes,best:ranked.sure && one.id == ranked.best.first?.id)
                }.buttonStyle(RowPress())
            }
        }
    }
    private func others(_ ranked:Ranked,_ count:Int) -> some View {
        VStack(alignment:.leading,spacing:0) {
            Button { withAnimation { more.toggle() } } label: {
                HStack { Text("More sources").font(.headline); Spacer(); Text("\(count)").foregroundStyle(Look.muted); Image(systemName:more ? "chevron.up" : "chevron.down").foregroundStyle(Look.muted) }
                    .frame(minHeight:52).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityIdentifier("more")
            if more {
                ForEach(Ranked.Group.allCases,id:\.self) { group in
                    let list = ranked.others[group] ?? []
                    if !list.isEmpty {
                        Divider().overlay(Look.line)
                        Button { withAnimation { if open.remove(group) == nil { open.insert(group) } } } label: {
                            HStack {
                                VStack(alignment:.leading,spacing:2) { Text(group.rawValue); Text(note(group,list)).font(.footnote).foregroundStyle(Look.muted) }
                                Spacer()
                                Text("\(list.count)").foregroundStyle(Look.peach).fontWeight(.semibold)
                            }.frame(minHeight:56).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                        if open.contains(group) { rows(list,ranked).padding(.bottom,10) }
                    }
                }
            }
        }.padding(.horizontal,16).background(titled ? Look.raised : Look.raised.opacity(0.8),in:RoundedRectangle(cornerRadius:16))
    }
    private func note(_ group:Ranked.Group,_ list:[Stream]) -> String {
        let sizes = list.compactMap(\.byteCount)
        guard group == .big, let low = sizes.min(), let high = sizes.max() else { return group.note }
        return (low == high ? gigabytes(low) : "\(gigabytes(low)) to \(gigabytes(high))") + ", made for a TV"
    }
    private var answers:some View {
        DisclosureGroup("What each add-on said",isExpanded:$notes) {
            VStack(alignment:.leading,spacing:10) {
                ForEach(finder.notes.keys.sorted(),id:\.self) { i in
                    VStack(alignment:.leading,spacing:2) {
                        Text(store.account.sources.indices.contains(i) ? store.account.sources[i].safeName ?? "Add-on \(i+1)" : "Add-on").font(.footnote.weight(.semibold))
                        Text(finder.notes[i] ?? "").font(.footnote).foregroundStyle(Look.muted)
                    }
                }
            }.frame(maxWidth:.infinity,alignment:.leading).padding(.top,8)
        }.font(.footnote).tint(Look.muted)
    }
}
struct SourceCard:View {
    let stream:Stream
    let minutes:Int?
    let best:Bool
    var body:some View {
        HStack(spacing:12) {
            VStack(spacing:5) {
                Text(stream.quality ?? "?").font(.subheadline.bold().monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7)
                PictureTag(picture:stream.picture)
            }.frame(width:62,height:62).background(Look.tile,in:RoundedRectangle(cornerRadius:10))
            VStack(alignment:.leading,spacing:4) {
                HStack(spacing:6) {
                    if best { Tag(text:"BEST FIT",fill:Look.peach,ink:Look.ink) }
                    let n = stream.label.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) & 0xffff }
                    Tag(text:stream.label.uppercased(),fill:Look.addons[n % Look.addons.count])
                    Spacer(minLength:0)
                    Text(stream.byteCount.map(gigabytes) ?? "Size unknown").font(.subheadline.weight(.semibold)).lineLimit(1).layoutPriority(1)
                }
                Text(verbatim:stream.file.isEmpty ? "Unnamed file" : stream.file).font(.footnote).lineLimit(1).truncationMode(.middle)
                HStack(spacing:5) {
                    Image(systemName:stream.wait.icon).foregroundStyle(stream.wait.tint)
                    Text(stream.wait.name).fontWeight(.semibold).foregroundStyle(stream.wait.tint).layoutPriority(1)
                    Text("· " + facts).foregroundStyle(Look.muted)
                }.font(.caption).lineLimit(1)
            }
        }
        .padding(10).background(Look.raised,in:RoundedRectangle(cornerRadius:16))
        .overlay { if best { RoundedRectangle(cornerRadius:16).stroke(Look.accent,lineWidth:1.5) } }
        .contentShape(Rectangle()).accessibilityElement(children:.ignore).accessibilityLabel("Play " + stream.summary)
    }
    private var facts:String {
        var out = [String]()
        if let rate = stream.mbps(minutes) { out.append(rate < 10 ? String(format:"%.1f Mbps",rate) : "\(Int(rate.rounded())) Mbps") }
        out.append(stream.spoken)
        out += [stream.sound,stream.codec].compactMap { $0 }
        return out.joined(separator:" · ")
    }
}

struct Keeping:Identifiable {
    let movie:Movie
    let episode:Episode?
    var id:String { episode?.id ?? movie.id }
}
/// Pick a size, see the real file behind it, download
struct KeepSheet:View {
    let item:Keeping
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var finder = Finder()
    @State private var picks = [CopySize:Stream]()
    @State private var closest:Stream?
    @State private var size = CopySize.balanced
    @State private var wifi = true
    @State private var pinned = false
    @State private var other:Stream?
    @State private var choosing = false
    @State private var ready = false
    @State private var whole = false
    private var chosen:Stream? { other ?? picks[size] ?? (picks.isEmpty ? closest : nil) }
    private var small:Bool { !picks.isEmpty && other == nil }
    /// What the file would weigh after shrinking, when that is worth doing
    private func shrunk(_ stream:Stream,_ size:CopySize) -> Int64? {
        guard !small, let bytes = stream.byteCount, let minutes = item.movie.minutes else { return nil }
        let after = Int64(size.cap(Screen.here)*Double(minutes)/60*1e9)
        return after*3/2 < bytes ? after : nil
    }
    private var sizes:[CopySize] { chosen.map { one in CopySize.allCases.filter { shrunk(one,$0) != nil } } ?? [] }
    private var shrinks:Bool { !whole && sizes.contains(size) }
    var body:some View {
        let keeper = store.downloads
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                SheetTitle(title:"Download")
                HStack(spacing:14) {
                    Art(address:item.movie.poster,title:item.movie.name,pixels:300).frame(width:62,height:92).clipShape(RoundedRectangle(cornerRadius:8))
                    VStack(alignment:.leading,spacing:4) {
                        Text(item.movie.name).font(.headline)
                        Text([item.episode.map { $0.code + " · " + $0.title } ?? item.movie.year,item.movie.minutes.map(spell)].compactMap { $0 }.joined(separator:" · "))
                            .font(.subheadline).foregroundStyle(Look.muted)
                    }
                }
                if let old = keeper.item(item.id) { existing(old) }
                else if !ready { HStack(spacing:10) { ProgressView(); Text("Looking for a small copy") }.frame(maxWidth:.infinity).padding(40) }
                else if choosing {
                    SourceList(finder:finder,movie:item.movie,titled:false) { other = $0.first; choosing = false }
                } else if let chosen { offer(chosen) }
                else { Notice(icon:"arrow.down.to.line",title:"Nothing to download",text:"None of your add-ons has a file of this one.") }
            }.padding(20)
        }
        .background(Look.surface).presentationBackground(Look.surface).presentationDetents([.large])
        .safeAreaInset(edge:.bottom) {
            if ready, !choosing, let chosen, keeper.item(item.id) == nil {
                VStack(spacing:4) {
                    Button { add(chosen) } label: { Label("Download " + (chosen.byteCount.map(gigabytes) ?? ""),systemImage:"arrow.down.to.line") }
                        .buttonStyle(PlayStyle()).accessibilityIdentifier("download")
                    Button("Choose another source") { choosing = true }.font(.headline).foregroundStyle(Look.peach).frame(minHeight:48)
                }.padding(.horizontal,20).padding(.top,10).background(Look.surface)
            }
        }
        .alert("No room for this one",isPresented:Binding(get:{ keeper.problem != nil },set:{ if !$0 { keeper.problem = nil } })) {
            Button("OK",role:.cancel) {}
        } message: { Text(keeper.problem ?? "") }
        .task {
            guard keeper.item(item.id) == nil else { return }
            size = keeper.rules.size
            wifi = keeper.rules.wifiOnly
            await finder.find(item.movie,item.episode,store.account.sources,.keep(size))
            for one in CopySize.allCases {
                let ranked = await finder.settle(.keep(one),item.movie.minutes)
                picks[one] = ranked.best.first
                if one == .balanced { closest = ranked.closest }
            }
            if picks[size] == nil, let first = CopySize.allCases.first(where:{ picks[$0] != nil }) { size = first }
            ready = true
        }
    }
    private func add(_ stream:Stream) {
        guard store.downloads.add(item.movie,item.episode,stream,size:size,wifiOnly:wifi,shrinks:shrinks) else { return }
        if pinned { store.downloads.pin(item.id) }
        dismiss()
    }
    @ViewBuilder private func offer(_ chosen:Stream) -> some View {
        HStack(spacing:14) {
            Image(systemName:small ? "checkmark" : "exclamationmark.triangle").font(.headline).foregroundStyle(small ? Look.go : Look.warn)
            VStack(alignment:.leading,spacing:2) {
                Text(small ? "A small copy already exists" : other != nil ? "Your pick" : "Every copy is big").font(.headline).foregroundStyle(small ? Look.go : Look.warn)
                Text(small ? "It downloads as it is, with almost no battery used." : shrinks ? "It downloads whole, then this \(Screen.here.name) makes it smaller. That takes a while and uses battery." : other != nil ? "This is the file that will be saved." : "This is the smallest one that plays here.").font(.footnote)
            }
            Spacer(minLength:0)
        }.padding(14).background(small ? Look.goBack : Look.raised,in:RoundedRectangle(cornerRadius:16))
        if small {
            ForEach(CopySize.allCases,id:\.self) { one in
                if let stream = picks[one] { choice(one.rawValue,about(stream),stream.byteCount.map(gigabytes),size == one) { size = one } }
            }
        } else {
            ForEach(sizes,id:\.self) { one in
                choice(one.rawValue,"Shrunk here to 1080p or less",shrunk(chosen,one).map { "About " + gigabytes($0) },shrinks && size == one) { size = one; whole = false }
            }
            choice(sizes.isEmpty ? chosen.label : "As it is",about(chosen),chosen.byteCount.map(gigabytes),!shrinks) { whole = true }
        }
        Panel(fill:Look.raised) {
            Setting(title:"Keep it") {
                Picker("Keep it",selection:$pinned) {
                    Text(store.downloads.rules.watchedDays < 0 ? "Until space runs out" : store.downloads.rules.watchedDays == 0 ? "Until I watch it" : "\(days(store.downloads.rules.watchedDays)) after I watch").tag(false)
                    Text("Until I remove it").tag(true)
                }
            }
            Setting(title:"Wi-Fi only") { Toggle("Wi-Fi only",isOn:$wifi).labelsHidden().tint(Look.accent) }
        }
        let keeper = store.downloads, after = keeper.used + keeper.onTheWay + ((shrinks ? shrunk(chosen,size) : nil) ?? chosen.byteCount ?? 0)
        VStack(spacing:8) {
            HStack { Text("Marquee’s space on this \(Screen.here.name)"); Spacer(); Text("\(gigabytes(after)) of \(keeper.rules.limit) GB after this").fontWeight(.semibold) }.font(.footnote)
            Bar(value:Double(after)/Double(keeper.limit),height:7)
        }
    }
    private func about(_ stream:Stream) -> String {
        [[stream.quality,stream.picture].compactMap { $0 }.joined(separator:" "),stream.spoken,stream.sound].compactMap { $0 }.joined(separator:" · ")
    }
    private func choice(_ name:String,_ detail:String,_ weight:String?,_ on:Bool,_ pick:@escaping () -> Void) -> some View {
        Button(action:pick) {
            HStack(spacing:14) {
                Image(systemName:on ? "largecircle.fill.circle" : "circle").font(.title2).foregroundStyle(on ? Look.accent : Look.muted)
                VStack(alignment:.leading,spacing:2) {
                    Text(name).font(.headline)
                    Text(detail).font(.footnote).foregroundStyle(Look.muted)
                }
                Spacer()
                Text(weight ?? "Size unknown").font(.headline)
            }.padding(14).background(Look.raised,in:RoundedRectangle(cornerRadius:16))
                .overlay { if on { RoundedRectangle(cornerRadius:16).stroke(Look.accent,lineWidth:1.5) } }
        }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
    }
    private func existing(_ old:Download) -> some View {
        VStack(spacing:12) {
            CopyCard(item:old)
            Button("Remove from this \(Screen.here.name)",role:.destructive) { store.downloads.remove(old.id); dismiss() }.buttonStyle(QuietStyle())
        }
    }
}
func days(_ n:Int) -> String { n == 1 ? "1 day" : "\(n) days" }
