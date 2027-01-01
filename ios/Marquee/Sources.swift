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
    /// The one in use, when the list is for choosing another
    var chosen:UUID?
    /// What picking a source would lead to, under each one
    var note:((Stream) -> (text:String,color:Color))?
    /// The search field was tapped, so the page can make room above the keyboard
    var typing:() -> Void = {}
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
            if ranked.count > 0 { SiftBar(sift:self.sift,result:sifted,began:typing) }
            if !sift.on { Segments(options:[(false,"For this \(name) · \(ranked.best.count)"),(true,"Everything · \(ranked.count)")],picked:$everything) }
            if finder.busy { HStack(spacing:8) { ProgressView().controlSize(.small); Text("Asking your add-ons") }.font(.footnote).foregroundStyle(Look.muted) }
            if sift.on {
                Text(sifted.left.isEmpty ? done == ask && !finder.busy ? "No source matches all of this." : " " : "\(sifted.left.count) of \(ranked.count), best for this \(name) first").font(.footnote).foregroundStyle(Look.muted)
                rows(sifted.left,ranked)
            } else if everything {
                rows(ranked.all,ranked)
            } else {
                if !ranked.best.isEmpty {
                    Text(note == nil ? "Sharp enough for this screen, light enough to start fast." : "Small enough to download as they are.").font(.footnote).foregroundStyle(Look.muted)
                } else if !finder.busy {
                    Text(ranked.count == 0 ? "No add-on gave a source. What each one said is below." : note == nil ? "Nothing here suits this \(name) well. The rest are below." : "No copy is this small. A bigger one gets made smaller here.").font(.subheadline).foregroundStyle(Look.muted)
                }
                rows(ranked.best,ranked)
                let rest = ranked.count - ranked.best.count
                if rest > 0 { others(ranked,rest) }
            }
            if store.cellular, note == nil { Label("On cellular, the limit is 5 Mbps.",systemImage:"antenna.radiowaves.left.and.right").font(.footnote).foregroundStyle(Look.muted) }
            if !finder.busy && !finder.notes.isEmpty { answers }
        }
        .onAppear { if note != nil { more = true; open = [.big] } }
        .task(id:ask) {
            let all = ranked.all, order = finder.rows
            let now = await Task.detached(priority:.userInitiated) { sift.run(all,order:order) }.value
            if !Task.isCancelled { sifted = now; done = ask }
        }
    }
    private func rows(_ streams:[Stream],_ ranked:Ranked) -> some View {
        LazyVStack(spacing:8) {
            ForEach(streams) { one in
                Button { play([one] + ranked.best.filter { $0.id != one.id }) } label: {
                    SourceCard(stream:one,minutes:finder.length(movie.minutes),best:ranked.sure && one.id == ranked.best.first?.id,note:note?(one),on:chosen == one.id)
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
    var note:(text:String,color:Color)?
    var on = false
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
                if let note { Text(note.text).font(.footnote.weight(.semibold)).foregroundStyle(note.color).lineLimit(1) }
            }
        }
        .padding(10).background(Look.raised,in:RoundedRectangle(cornerRadius:16))
        .overlay { if on || best && note == nil { RoundedRectangle(cornerRadius:16).stroke(Look.accent,lineWidth:1.5) } }
        .contentShape(Rectangle()).accessibilityElement(children:.ignore).accessibilityLabel((note.map { "Use, " + $0.text + ", " } ?? "Play ") + stream.summary).accessibilityAddTraits(on ? .isSelected : [])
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
/// Set a size, see what it is made from, download
struct KeepSheet:View {
    let item:Keeping
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var finder = Finder()
    /// Gigabytes an hour
    @State private var goal = 0.7
    @State private var own:Stream?
    @State private var choosing = false
    @State private var ready = false
    @State private var whole = false
    @State private var every = false
    @State private var wifi = true
    @State private var pinned = false
    private var film:Bool { item.episode == nil }
    private var minutes:Int? { finder.length(item.movie.minutes) }
    private var hours:Double? { minutes.map { Double($0)/60 } }
    private var chosen:Stream? { own ?? finder.ranked.pick }
    /// Whether the file is enough over the size to make it smaller. One of unknown length is measured once it is here.
    private func over(_ stream:Stream) -> Bool { stream.rate(minutes).map { $0 > goal*Shrinker.slack } ?? true }
    /// A little over the size: making it again would cost more detail than it saves room
    private func near(_ stream:Stream) -> Bool { !over(stream) && stream.rate(minutes).map { $0 > goal } ?? true }
    private func shrinks(_ stream:Stream) -> Bool { !whole && over(stream) }
    /// The size in this title's own terms, or an hour's worth when its length isn't known
    private func size(_ rate:Double) -> String { hours.map { gigabytes(Int64(rate*$0*1e9)) } ?? hourly(rate) }
    private func result(_ stream:Stream) -> Int64? { shrinks(stream) ? hours.map { Int64(goal*$0*1e9) } : stream.byteCount }

    var body:some View {
        let keeper = store.downloads
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                if choosing { chooser } else {
                    SheetTitle(title:"Download")
                    HStack(spacing:14) {
                        Art(address:item.movie.poster,title:item.movie.name,pixels:300).frame(width:48,height:72).clipShape(RoundedRectangle(cornerRadius:8))
                        VStack(alignment:.leading,spacing:4) {
                            Text(item.movie.name).font(.headline)
                            Text([item.episode.map { $0.code + " · " + $0.title } ?? item.movie.year,minutes.map(spell) ?? (!ready || chosen == nil ? nil : finder.measuring ? "Checking the length…" : "Length unknown")].compactMap { $0 }.joined(separator:" · "))
                                .font(.subheadline).foregroundStyle(Look.muted)
                        }
                    }
                    if let old = keeper.item(item.id) { existing(old) }
                    else if !ready { HStack(spacing:10) { ProgressView(); Text("Looking for a small copy") }.frame(maxWidth:.infinity).padding(40) }
                    else if let chosen { offer(chosen) }
                    else { Notice(icon:"arrow.down.to.line",title:"Nothing to download",text:"None of your add-ons has a file of this one.") }
                }
            }.padding(20)
        }
        .scrollDismissesKeyboard(.immediately)
        .background(Look.surface).presentationBackground(Look.surface).presentationDetents([.large])
        .safeAreaInset(edge:.bottom) {
            if ready, !choosing, let chosen, keeper.item(item.id) == nil {
                VStack(spacing:2) {
                    Button { add(chosen) } label: { Label("Download " + (chosen.byteCount.map(gigabytes) ?? ""),systemImage:"arrow.down.to.line") }
                        .buttonStyle(PlayStyle()).accessibilityIdentifier("download")
                    Button { if add(chosen) { store.play(item.movie,item.episode) } } label: { Label("Download and watch now",systemImage:"play.fill").font(.headline).foregroundStyle(Look.peach).frame(maxWidth:.infinity,minHeight:48).contentShape(Rectangle()) }
                        .buttonStyle(.plain).accessibilityIdentifier("download-watch")
                }.padding(.horizontal,20).padding(.top,10).background(Look.surface)
            }
        }
        .alert("No room for this one",isPresented:Binding(get:{ keeper.problem != nil },set:{ if !$0 { keeper.problem = nil } })) {
            Button("OK",role:.cancel) {}
        } message: { Text(keeper.problem ?? "") }
        .task {
            guard keeper.item(item.id) == nil else { return }
            goal = keeper.rules.rate(film:film)
            wifi = keeper.rules.wifiOnly
            await finder.find(item.movie,item.episode,store.account.sources,.keep(goal))
            guard !Task.isCancelled else { return }
            ready = true
        }
        // Another size can mean another file
        .task(id:"\(ready) \(goal)") { if ready { await finder.aim(.keep(goal),item.movie.minutes) } }
        // A file picked by hand may be the first to say how long the title is
        .task(id:own?.id) { if let own { await finder.measure(own,item.movie.minutes) } }
    }
    @discardableResult private func add(_ stream:Stream) -> Bool {
        let keeper = store.downloads
        var movie = item.movie
        if movie.minutes == nil { movie.runtime = minutes.map { "\($0) min" } }
        guard keeper.add(movie,item.episode,stream,rate:goal,wifiOnly:wifi,whole:whole) else { return false }
        if every { keeper.rules.set(goal,film:film) }
        if pinned { keeper.pin(item.id) }
        dismiss()
        return true
    }

    // MARK: The size and the file
    @ViewBuilder private func offer(_ chosen:Stream) -> some View {
        let shrinks = shrinks(chosen), looks = looks(chosen), usual = store.downloads.rules.rate(film:film)
        VStack(alignment:.leading,spacing:12) {
            HStack { Text("Size").foregroundStyle(Look.muted); Spacer(); Text(looks.text).fontWeight(.semibold).foregroundStyle(looks.color) }.font(.subheadline)
            Text(result(chosen).map { (shrinks ? "About " : "") + gigabytes($0) } ?? (shrinks ? hourly(goal) : "Size unknown"))
                .font(.largeTitle.bold()).contentTransition(.numericText()).accessibilityIdentifier("size")
            Slider(value:Binding(get:{ goal },set:{ goal = $0; whole = false }),in:KeepRules.dial,step:0.05) { Text("Size") }
                .tint(Look.accent).accessibilityValue(size(goal)).accessibilityIdentifier("dial")
            HStack(spacing:0) {
                ForEach(CopySize.allCases,id:\.self) { one in
                    let rate = one.cap(Screen.here), on = abs(goal-rate) < 0.01
                    Button { goal = rate; whole = false } label: {
                        VStack(spacing:1) { Text(one.rawValue).fontWeight(.semibold); Text(size(rate)) }.font(.footnote).lineLimit(1).minimumScaleFactor(0.8)
                            .foregroundStyle(on ? Look.ink : Look.text).frame(maxWidth:.infinity,minHeight:44)
                            .background(on ? Look.peach : .clear,in:Capsule()).contentShape(Capsule())
                    }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
                }
            }.padding(4).background(Look.surface,in:Capsule())
        }.padding(16).background(Look.raised,in:RoundedRectangle(cornerRadius:18))
        Button { choosing = true } label: {
            HStack(spacing:12) {
                VStack(alignment:.leading,spacing:3) {
                    Text("Made from · " + (own == nil ? "Picked for you" : "Your pick")).font(.footnote).foregroundStyle(Look.muted)
                    Text(about(chosen)).font(.subheadline.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading)
                }
                Spacer(minLength:0)
                Text(chosen.byteCount.map(gigabytes) ?? "Size unknown").font(.headline)
                Image(systemName:"chevron.right").foregroundStyle(Look.muted)
            }.padding(16).background(Look.raised,in:RoundedRectangle(cornerRadius:18)).contentShape(Rectangle())
        }.buttonStyle(RowPress()).accessibilityIdentifier("made-from")
        Label(says(chosen,shrinks) + (store.downloads.expects(chosen.byteCount,shrinks ? minutes : nil,chosen.quality,shrinks).map { " Ready in " + lasts($0,"") + "." } ?? ""),systemImage:shrinks ? "bolt.fill" : "checkmark").font(.footnote).foregroundStyle(shrinks || over(chosen) ? Look.warn : Look.go).padding(.horizontal,4)
        Panel(fill:Look.raised) {
            if over(chosen) {
                Setting(title:"Keep the full size",note:chosen.byteCount.map { "All " + gigabytes($0) + ", nothing made smaller" }) { Toggle("Keep the full size",isOn:$whole).labelsHidden().tint(Look.accent) }
            }
            Setting(title:film ? "Use for every movie" : "Use for every episode",note:hourly(goal) + (film ? ", for all movies" : ", for all shows")) {
                Toggle("Use for every one",isOn:Binding(get:{ every || abs(goal-usual) < 0.01 },set:{ every = $0 })).labelsHidden().tint(Look.accent).disabled(abs(goal-usual) < 0.01)
            }
            Setting(title:"Keep it") {
                Picker("Keep it",selection:$pinned) {
                    Text(store.downloads.rules.watchedDays < 0 ? "Until space runs out" : store.downloads.rules.watchedDays == 0 ? "Until I watch it" : "\(days(store.downloads.rules.watchedDays)) after I watch").tag(false)
                    Text("Until I remove it").tag(true)
                }
            }
            Setting(title:"Wi-Fi only") { Toggle("Wi-Fi only",isOn:$wifi).labelsHidden().tint(Look.accent) }
        }
        let keeper = store.downloads, after = keeper.used + keeper.onTheWay + (result(chosen) ?? chosen.byteCount ?? 0)
        VStack(spacing:8) {
            HStack { Text("Marquee’s space on this \(Screen.here.name)"); Spacer(); Text("\(gigabytes(after)) of \(keeper.rules.limit) GB after this").fontWeight(.semibold) }.font(.footnote)
            Bar(value:Double(after)/Double(keeper.limit),height:7)
        }
    }
    private func says(_ stream:Stream,_ shrinks:Bool) -> String {
        if shrinks {
            let from = stream.byteCount.map(gigabytes) ?? "it"
            return "Downloads \(from), then this \(Screen.here.name) makes it \(hours == nil ? hourly(goal) : size(goal)). The big file goes after that."
        }
        return over(stream) ? "This is bigger than your size. It stays as it is." : near(stream) ? "This copy is just over your size, so it stays as it is." : "This copy is already the right size. No shrinking, hardly any battery."
    }
    /// How the result will look on this screen
    private func looks(_ stream:Stream) -> (text:String,color:Color) {
        // A copy made here is HEVC; an older format needs more for the same picture
        let old = !["HEVC","H265","X265","AV1"].contains(stream.codec?.replacingOccurrences(of:".",with:"") ?? "")
        let rate = shrinks(stream) ? goal : (stream.rate(minutes) ?? goal)/(old ? 1.6 : 1)
        let lines = stream.lines ?? 0
        if rate >= 0.69 && lines >= 720 { return ("Sharp on this \(Screen.here.name)",Look.go) }
        if rate >= 0.5 && lines >= 720 { return ("Good, a little soft in fast scenes",Look.warn) }
        return (lines > 0 && lines < 720 ? "Soft on this \(Screen.here.name)" : "Soft in fast scenes",Look.warn)
    }
    private func about(_ stream:Stream) -> String {
        [[stream.quality,stream.picture].compactMap { $0 }.joined(separator:" "),stream.spoken,stream.sound,stream.codec].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator:" · ")
    }

    // MARK: Another file
    @ViewBuilder private var chooser:some View {
        HStack(spacing:12) {
            Button("Back",systemImage:"chevron.left") { choosing = false }.labelStyle(.iconOnly).buttonStyle(QuietStyle(round:true)).accessibilityIdentifier("back")
            VStack(alignment:.leading,spacing:2) {
                Text("Make it from").font(.title3.bold())
                Text("Aiming for " + size(goal)).font(.footnote).foregroundStyle(Look.muted)
            }
            Spacer(minLength:0)
            if own != nil { Button("Let Marquee pick") { own = nil; whole = false; choosing = false }.font(.subheadline.weight(.semibold)).foregroundStyle(Look.peach).frame(minHeight:44) }
        }
        SourceList(finder:finder,movie:item.movie,titled:false,chosen:chosen?.id,note:{ one in
            guard over(one) else { return near(one) ? ("Just over your size, no shrinking",Look.muted) : ("Small enough, no shrinking",Look.go) }
            return ("Shrinks to about " + size(goal),Look.warn)
        }) { own = $0.first; whole = false; choosing = false }
    }
    private func existing(_ old:Download) -> some View {
        VStack(spacing:12) {
            CopyCard(item:old)
            Button("Remove from this \(Screen.here.name)",role:.destructive) { store.downloads.remove(old.id); dismiss() }.buttonStyle(QuietStyle())
        }
    }
}
/// "0.7 GB an hour"
func hourly(_ rate:Double) -> String { rate.formatted(.number.precision(.fractionLength(1...2))) + " GB an hour" }
func days(_ n:Int) -> String { n == 1 ? "1 day" : "\(n) days" }
