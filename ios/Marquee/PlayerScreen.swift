// SPDX-License-Identifier: GPL-3.0-or-later
import AVFAudio
import SwiftUI

struct PlayerScreen:View {
    let first:PlayItem
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(\.verticalSizeClass) private var height
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @StateObject private var engine = PlaybackSession()
    enum Panel:String,Identifiable {
        case tracks = "Audio and subtitles", episodes = "Episodes", sources = "Sources", stats = "Stats", speed = "Speed"
        var id:String { rawValue }
    }
    /// One opening of one source. A new value starts the engine again.
    struct Try:Hashable { var video:String; var index = 0; var again = 0; var start:Double?; var settled = false }
    @State private var item:PlayItem
    @State private var attempt:Try
    @State private var finder = Finder()
    @State private var nothing = false
    /// The first source that opened without the wanted language, in case none has it
    @State private var spare:(index:Int,readable:Bool)?
    @State private var notice = ""
    @State private var ahead = Ahead()
    @State private var panel:Panel?
    @State private var visible = true
    @State private var dragging = false
    @State private var feedback = ""
    @State private var feedbackID = 0
    @State private var fill = false
    /// An iPad's player fills the screen by its button. An iPhone's does when it lies down.
    @State private var large = false
    @State private var peek = Peek()
    @State private var floating = Floating()
    @State private var hideAfter = Date.distantFuture
    @State private var checks = LiveChecks()
    /// A better source than the one playing, offered once for each source tried
    @State private var offer:LiveOffer?
    /// Live TV: whether the viewer chose the source, whether it already moved to a better one, and what failed to play
    @State private var chosen = false
    @State private var moved = false
    @State private var dead = Set<Int>()

    init(first:PlayItem) {
        self.first = first
        _item = State(initialValue:first)
        _attempt = State(initialValue:Try(video:first.video,index:Self.start(first)))
    }
    /// A live channel starts on the best source the checks already know
    private static func start(_ item:PlayItem) -> Int {
        guard item.live else { return 0 }
        let known = LiveChecks()
        let ranks = item.streams.indices.map { rank(item.streams[$0],known.result(item.streams[$0].url),$0) }
        return item.streams.indices.max { ranks[$0] < ranks[$1] } ?? 0
    }
    /// Best first: one that answers, in your language, fast enough, then the biggest picture. Equals keep the list's order.
    private static func rank(_ source:Stream,_ found:LiveProbe.Result?,_ index:Int,playing:(lines:Int,spoken:String?)? = nil) -> (Int,Int,Int,Int,Int) {
        let spoken = playing?.spoken ?? found?.language
        let lines = playing?.lines ?? found.map(\.lines).flatMap { $0 > 0 ? $0 : nil } ?? source.lines ?? 0
        return (found?.failed == true ? 0 : 1, spoken == nil || spoken == Tongue.audio ? 1 : 0,
                playing != nil || (found?.speed ?? 1.5) >= 1.5 ? 1 : 0, lines, -index)
    }
    /// The live sources in the order they are listed and tried
    private var order:[Int] {
        let ranks = item.streams.indices.map { i in
            var one = Self.rank(item.streams[i],checks.result(item.streams[i].url),i,
                                playing:i == attempt.index && engine.ready ? (pictureLines,spoken) : nil)
            if dead.contains(i) { one.0 = 0 }
            return one
        }
        return item.streams.indices.sorted { ranks[$0] > ranks[$1] }
    }
    private var stream:Stream? { item.streams.indices.contains(attempt.index) ? item.streams[attempt.index] : nil }
    private var next:Episode? { store.after(item.movie,item.episode) }
    private var ending:Bool { engine.ready && engine.duration > 300 && engine.position > engine.duration*0.96 }
    private var showing:Bool { visible || voiceOver || dragging || floating.step == .on }
    private var inset:CGFloat { filled ? PlayerChrome.top(height == .compact) : 2 }
    private var filled:Bool { Turning.possible ? height == .compact : large }
    private var edges:Edge.Set { filled ? .all : [] }

    var body:some View {
        GeometryReader { box in
            VStack(spacing:0) {
                stage.frame(maxWidth:.infinity).frame(height:filled ? nil : min(box.size.width*9/16,box.size.height*0.6)).zIndex(1)
                if !filled, item.live {
                    beneath(order)
                } else if !filled {
                    Beneath(item:item,stream:stream,open:open) { change(to:$0) } leave: { movie in store.page = .home; store.asked = movie; dismiss() }.equatable()
                }
            }
        }
        .background { (filled ? Color.black : Look.page).ignoresSafeArea() }
        .background(alignment:.top) { Color.black.ignoresSafeArea() }
        .foregroundStyle(Look.text).tint(Look.accent).preferredColorScheme(.dark).statusBarHidden(filled && (!showing || height == .compact)).persistentSystemOverlays(showing || !filled ? .automatic : .hidden)
        .overlay(alignment:.bottom) { if let offer, floating.step != .on, panel == nil { offerCard(offer) } }
        .sheet(item:$panel) { sheet($0) }
        .task(id:attempt) { await check() }
        .task(id:offer) { guard offer != nil else { return }; do { try await Task.sleep(for:.seconds(10)); offer = nil } catch {} }
        .task(id:attempt) { await begin() }
        .task { await watch() }
        .onChange(of:engine.ready) {
            reveal()
            if engine.ready { store.started(item,engine.position,engine.duration) }
            // A second reader costs data, so on cellular only a kept copy has pictures
            let shows = engine.ready && !item.live && stream?.filling != true && (stream?.url.isFileURL == true || !store.cellular)
            peek.ready(shows ? stream : nil,engine.duration)
        }
        .onChange(of:engine.playing) { floating.follow(); reveal(); UIApplication.shared.isIdleTimerDisabled = engine.playing }
        .onChange(of:dragging) { reveal() }
        .onChange(of:panel) { engine.hold(false); reveal() }
        .onChange(of:phase) {
            if phase == .active { floating.wake(); if stream?.filling == true { Task { _ = await Transfers.shared.watch(item.video) } } }
            else { engine.hold(false); if floating.step == .off { engine.pause(true) }; remember(leaving:true) }
            if phase == .background && floating.step == .off { Transfers.shared.leave() }
        }
        .onChange(of:floating.step) { if phase == .background && floating.step == .off { Transfers.shared.leave() } }
        .onChange(of:engine.position) { floating.follow() }
        .onChange(of:engine.failure) { floating.close(); item.live ? nextChannelSource() : tryNext() }
        .task(id:feedbackID) { do { try await Task.sleep(for:.milliseconds(800)); feedback = "" } catch {} }
        .task(id:notice) { guard !notice.isEmpty else { return }; do { try await Task.sleep(for:.seconds(6)); notice = "" } catch {} }
        .onAppear { Turning.follow() }
        .onReceive(NotificationCenter.default.publisher(for:UIDevice.orientationDidChangeNotification)) { _ in Turning.felt() }
        .onDisappear {
            remember(leaving:true)
            UIApplication.shared.isIdleTimerDisabled = false
            Transfers.shared.leave()
            store.downloads.playing = nil
            floating.close()
            engine.close()
            peek.close()
            Turning.stop()
            try? AVAudioSession.sharedInstance().setActive(false,options:.notifyOthersOnDeactivation)
            if !item.live { Task { await store.loadResumes(); await store.refresh() } }
        }
    }

    private func beneath(_ order:[Int]) -> some View {
        LiveBeneath(item:item,index:order.firstIndex(of:attempt.index) ?? 0,sources:faces(order),pick:{ choose(order[$0]) }) { other in
            floating.close(); engine.reset(); chosen = false; moved = false; dead = []; item = other; attempt = Try(video:other.video,index:Self.start(other))
        }.equatable()
    }

    private var stage:some View {
        ZStack {
            Color.black.ignoresSafeArea(edges:edges)
            if let feed = floating.feed { FilmFeedView(feed:feed).ignoresSafeArea(edges:edges).allowsHitTesting(false) }
            CanvasView(surface:engine.surface,aspect:CGFloat(Double(engine.metrics["video-params/aspect"] ?? "") ?? 0),fill:fill && filled)
                .id(attempt).ignoresSafeArea(edges:edges).allowsHitTesting(false).opacity(floating.step == .on ? 0 : 1)
            if nothing { trouble("No source found",item.live ? "" : "None of your add-ons has this one right now.") }
            else if let failure = engine.failure { trouble("This one won’t play",failure) }
            else if floating.step == .on {
                // The floating window has its own controls
                Button("Back to the player") { floating.back() }.buttonStyle(QuietStyle()).frame(maxHeight:.infinity,alignment:.bottom).padding(.bottom,40).accessibilityIdentifier("unfloat")
            } else if engine.ready {
                touch.ignoresSafeArea(edges:edges).accessibilityHidden(true)
                if showing { controls.transition(.opacity) }
                if ahead.waiting || ahead.fetching { AheadNote(ahead:ahead) { ahead.go(engine) }.offset(y:90) }
                else if engine.buffering { ProgressView().controlSize(.large).offset(y:70).allowsHitTesting(false) }
                if engine.boosted || !feedback.isEmpty {
                    Text(engine.boosted ? "2×" : feedback).font(.headline).padding(.horizontal,16).padding(.vertical,10)
                        .background(Look.surface.opacity(0.9),in:Capsule()).offset(y:-90).allowsHitTesting(false)
                }
            } else { opening }
        }
        .animation(.easeOut(duration:0.18),value:showing)
        .overlay(alignment:.top) {
            VStack(spacing:12) {
                toolbar
                if showing, engine.ready, floating.step != .on, let news { news.allowsHitTesting(false) }
                if !notice.isEmpty { Text(notice).font(.subheadline).padding(.horizontal,16).padding(.vertical,10).background(Look.surface.opacity(0.9),in:Capsule()).padding(.horizontal,20).allowsHitTesting(false).accessibilityIdentifier("notice") }
            }
        }
        .overlay(alignment:.bottomTrailing) { if ending, let next { nextButton(next) } }
    }

    // MARK: Flow
    private func begin() async {
        nothing = false
        ahead.follow(nil)
        // A download on its way plays from what is here already
        if item.streams.isEmpty, store.coming(item.video) {
            store.downloads.playing = item.video
            if let here = await store.downloads.watchable(item.video) { item.streams = [here] }
            guard !Task.isCancelled else { return }
        }
        if item.streams.isEmpty {
            await finder.find(item.movie,item.episode,store.account.sources,store.purpose)
            guard !Task.isCancelled else { return }
            item.streams = finder.ranked.line
        }
        guard let stream else { nothing = true; return }
        store.downloads.playing = item.video
        let spot = store.spot(item.movie,item.video)
        engine.title = item.movie.id
        if stream.filling { ahead.follow(Transfers.shared.part(named:stream.url.lastPathComponent)) }
        await engine.start(stream,at:attempt.start ?? (spot?.position ?? 0)/1000,paused:stream.filling,live:item.live) { accept($0,stream) }
    }
    /// The file's own tracks decide. One without the wanted language gives way to the next that may have it.
    private func accept(_ tracks:[Track],_ stream:Stream) -> Bool {
        guard !item.live else { return true }
        if !stream.url.isFileURL { Ears.keep(tracks,of:stream) }
        var real = stream
        real.heard = Heard(tracks)
        let voice = real.voice
        guard let spoken = real.heard?.audio.first, voice == .no || voice == .readable else { return true }
        let byHand = item.chosen && attempt.index == 0
        if !stream.url.isFileURL && !byHand && !attempt.settled && attempt.again == 0 {
            if spare == nil || (voice == .readable && spare?.readable == false) { spare = (attempt.index,voice == .readable) }
            // A source that says it speaks something else is not worth opening
            let next = item.streams.indices.first { $0 > attempt.index && $0 < 4 && item.streams[$0].voice.rawValue >= Stream.Voice.unknown.rawValue }
            let to = next ?? spare?.index ?? attempt.index
            if to != attempt.index { move(to,settled:next == nil); return false }
        }
        notice = "No \(Tongue.name(Tongue.audio)) audio \(byHand || stream.url.isFileURL ? "in this file" : "found"). Playing \(Tongue.name(spoken))\(voice == .readable && Tongue.show != .off ? " with \(Tongue.name(Tongue.captions)) subtitles" : "")."
        return true
    }
    private func move(_ index:Int,settled:Bool = false) {
        // The engine is still closing the old file when this is called from it
        Task { engine.reset(); attempt = Try(video:item.video,index:index,settled:settled) }
    }
    /// A source that never showed a picture gives way to the next best one
    private func tryNext() {
        guard engine.failure != nil, engine.duration == 0, !attempt.settled else { return }
        if attempt.index+1 < min(4,item.streams.count) { move(attempt.index+1) }
        else if let spare { move(spare.index,settled:true) }
    }
    // MARK: Live sources
    private func tune(_ index:Int) {
        guard item.streams.indices.contains(index) else { return }
        offer = nil
        panel = nil
        floating.close()
        engine.reset()
        attempt = Try(video:item.video,index:index,again:attempt.again+1)
    }
    private func choose(_ index:Int) {
        chosen = true
        dead = []
        tune(index)
    }
    /// A live source that fails, at the start or later, gives way to the next one
    private func nextChannelSource() {
        guard engine.failure != nil, item.streams.count > 1 else { return }
        dead.insert(attempt.index)
        let order = self.order
        guard let next = order.first(where:{ !dead.contains($0) }) else { return }
        notice = "Trying another source"
        tune(next)
    }
    /// The other sources are checked one at a time while this one plays well, or at once while the list is open.
    /// On cellular only the open list checks, for the data it takes.
    private func check() async {
        offer = nil
        guard item.live, item.streams.count > 1 else { return }
        var smooth = 0, offered = false
        var running:Task<Void,Never>?
        defer { running?.cancel() }
        while !Task.isCancelled {
            do { try await Task.sleep(for:.seconds(1)) } catch { return }
            let well = engine.ready && engine.playing && !engine.buffering
            smooth = well ? smooth+1 : 0
            if engine.buffering { running?.cancel() }
            let asked = panel == .sources
            // Until it has settled on a source, the checks start soon
            let settling = !chosen && !moved
            guard asked || smooth >= (settling ? 5 : 20) && !store.cellular else { continue }
            if checks.busy != nil { continue }
            if let next = item.streams.indices.first(where:{ $0 != attempt.index && checks.due(item.streams[$0].url) }) {
                let url = item.streams[next].url
                checks.busy = url
                running = Task { await checks.run(url) }
            } else if !asked && panel == nil && floating.step != .on {
                // A viewer who chose is only asked; otherwise it moves there by itself, once
                if settling, let best = better() {
                    moved = true
                    notice = "Moved to a better source"
                    tune(best.index)
                } else if !offered {
                    offered = true
                    offer = better()
                }
            }
        }
    }
    private var spoken:String? {
        let code = engine.tracks.first { $0.type == "audio" && $0.id == engine.metrics["aid"] }?.language
        return code == "und" ? nil : code
    }
    private var pictureLines:Int { Int(engine.metrics["height"] ?? "") ?? stream?.lines ?? 0 }
    private func better() -> LiveOffer? {
        let others = item.streams.indices.filter { $0 != attempt.index }
            .compactMap { i in checks.result(item.streams[i].url).map { (i,$0) } }
        return LiveOffer.pick(others,lines:pictureLines,spoken:spoken,want:Tongue.audio)
    }
    private func sourceLine(_ index:Int) -> String {
        let source = item.streams[index]
        if index == attempt.index && engine.ready {
            return LiveProbe.line(lines:pictureLines,language:spoken,speed:nil)
        }
        guard let found = checks.result(source.url) else {
            let listed = LiveProbe.line(lines:source.lines ?? 0,language:nil,speed:nil)
            let state = checks.busy == source.url ? "Checking…" : checks.refused(source.url) ? "Not checked" : ""
            return [listed,state].filter { !$0.isEmpty }.joined(separator:" · ")
        }
        if found.failed { return "No answer" }
        return LiveProbe.line(lines:found.lines > 0 ? found.lines : source.lines ?? 0,language:found.language,speed:found.speed)
    }
    /// The one "Next source" goes to: the next in the live list's order, or simply the next
    private var following:Int? {
        guard item.live else { return attempt.index+1 < item.streams.count ? attempt.index+1 : nil }
        let all = order
        return all.firstIndex(of:attempt.index).flatMap { $0+1 < all.count ? all[$0+1] : nil }
    }
    private func faces(_ order:[Int]) -> [SourceFace] { order.enumerated().map { face($1,at:$0) } }
    private func face(_ index:Int,at place:Int) -> SourceFace {
        let on = index == attempt.index, line = sourceLine(index)
        return SourceFace(title:["Source \(place+1)",line].filter { !$0.isEmpty }.joined(separator:" · "),
                          note:on ? "Playing now" : place == 0 ? "Best picture" : "Backup",on:on)
    }
    private func sourceRows(_ order:[Int]) -> some View {
        ForEach(Array(order.enumerated()),id:\.element) { sourceRow($1,at:$0) }
    }
    private func sourceRow(_ index:Int,at place:Int) -> some View {
        let face = face(index,at:place), on = face.on
        return Button { if on { panel = nil } else { choose(index) } } label: {
            HStack {
                VStack(alignment:.leading,spacing:3) {
                    Text(face.title).font(.subheadline.weight(.semibold))
                    Text(face.note).font(.footnote).foregroundStyle(Look.muted)
                }
                Spacer()
                if on { Image(systemName:"checkmark").foregroundStyle(Look.accent) }
            }
        }
        .foregroundStyle(Look.text).accessibilityIdentifier("source-\(place+1)")
        .swipeActions { if !on { Button("Check again") { checks.forget(item.streams[index].url) }.tint(Look.accent) } }
    }
    private func offerCard(_ offer:LiveOffer) -> some View {
        VStack(spacing:10) {
            VStack(spacing:3) {
                Text("Better source found").font(.headline)
                Text("Source \((order.firstIndex(of:offer.index) ?? offer.index)+1) · \(offer.line)").font(.subheadline).foregroundStyle(Look.peach)
            }
            HStack(spacing:10) {
                Button("Switch") { choose(offer.index) }.buttonStyle(PlayStyle(wide:false)).accessibilityIdentifier("offer-switch")
                Button("Stay") { self.offer = nil }.buttonStyle(QuietStyle())
            }
        }.padding(16).background(Look.surface.opacity(0.95),in:RoundedRectangle(cornerRadius:16)).padding(.bottom,90)
    }
    /// Another source picked by hand goes on from the same moment
    private func change(to streams:[Stream]) {
        let spot = engine.position > 0 ? engine.position : nil
        remember(leaving:true)
        floating.close()
        engine.reset()
        spare = nil
        notice = ""
        item.streams = streams
        item.chosen = true
        attempt = Try(video:item.video,again:attempt.again+1,start:spot,settled:true)
    }
    private func again() {
        let spot = engine.position > 0 ? engine.position : nil
        engine.reset()
        // A download may be whole by now, or have failed
        if stream?.filling == true || (!item.chosen && store.downloads.item(item.video) != nil) { item.streams = store.local(item.video).map { [$0] } ?? [] }
        attempt = Try(video:item.video,index:item.streams.isEmpty ? 0 : attempt.index,again:attempt.again+1,start:spot,settled:true)
    }
    private func open(_ episode:Episode) {
        remember(leaving:true)
        panel = nil
        floating.close()
        engine.reset()
        fill = false
        spare = nil
        notice = ""
        item = PlayItem(movie:item.movie,episode:episode,streams:store.local(episode.id).map { [$0] } ?? [])
        attempt = Try(video:episode.id)
    }
    private func remember(leaving:Bool = false) {
        guard engine.duration > 1, engine.position > 0 else { return }
        store.remember(item,engine.position,engine.duration,leaving:leaving)
    }
    private func watch() async {
        var ticks = 0
        while !Task.isCancelled {
            do { try await Task.sleep(for:.milliseconds(300)) } catch { return }
            ahead.look(engine)
            if visible && !dragging && !engine.boosted && panel == nil && engine.playing && Date() > hideAfter { visible = false }
            ticks += 1
            // The spot survives a crash or a dead battery
            if ticks % 50 == 0 && engine.playing && !ending { remember() }
        }
    }
    private func reveal() { visible = true; hideAfter = Date().addingTimeInterval(4) }
    private var fillName:String { fill ? "Fit" : "Fill" }
    private var fillIcon:String { fill ? "rectangle.arrowtriangle.2.inward" : "rectangle.arrowtriangle.2.outward" }
    private func skip(_ seconds:Double) {
        guard engine.seekable && !dragging && !item.live else { return }
        if showing { reveal() }
        engine.seek(engine.position + seconds)
        feedback = seconds > 0 ? "+10 s" : "-10 s"
        feedbackID += 1
    }

    private func float() {
        guard let stream else { return }
        Task {
            guard await !floating.open(stream,engine) else { return }
            feedback = "This file can’t float"
            feedbackID += 1
        }
    }

    // MARK: Pieces
    private var opening:some View {
        ZStack {
            Art(address:item.episode?.thumbnail ?? item.movie.background,pixels:1400).opacity(0.35).ignoresSafeArea(edges:edges)
            VStack(spacing:14) {
                ProgressView().controlSize(.large)
                Text(ahead.active || store.coming(item.video) && !item.chosen ? "Opening your download" : item.streams.isEmpty ? "Finding the best source for this \(Screen.here.name)" : "Opening").font(.subheadline)
            }
        }
    }
    private func trouble(_ title:String,_ text:String) -> some View {
        VStack(spacing:14) {
            Notice(icon:"exclamationmark.triangle",title:title,text:text)
            HStack(spacing:10) {
                if !nothing { Button("Try again",action:again).buttonStyle(PlayStyle(wide:false)) }
                if let next = following {
                    Button("Next source") { engine.reset(); attempt = Try(video:item.video,index:next) }.buttonStyle(QuietStyle())
                }
            }
        }
    }
    private func round(_ label:String,_ icon:String,size:CGFloat = PlayerChrome.button,_ action:@escaping () -> Void) -> some View {
        Button { reveal(); action() } label: {
            Image(systemName:icon).font(size > 60 ? .largeTitle : .title3).frame(width:size,height:size)
                .background(Look.raised.opacity(0.75),in:Circle()).overlay(Circle().stroke(Look.line)).contentShape(Circle())
        }.buttonStyle(.plain).accessibilityLabel(label)
    }
    private var toolbar:some View {
        HStack(spacing:12) {
            if showing || !engine.ready {
                round(filled ? "Close" : "Close player",filled ? "xmark" : "chevron.down") { engine.hold(false); dismiss() }.accessibilityIdentifier("player-close")
                if filled { VStack(alignment:.leading,spacing:1) {
                    Text(item.movie.name).font(.headline).lineLimit(1)
                    if let episode = item.episode { Text(episode.code + " · " + episode.title).font(.subheadline).foregroundStyle(Look.muted).lineLimit(1) }
                }.allowsHitTesting(false) }
                Spacer(minLength:0)
                if item.live && item.streams.count > 1 && floating.step != .on { round("Sources","square.stack") { panel = .sources }.accessibilityIdentifier("sources") }
                if engine.ready, floating.step != .on {
                    if Floating.possible { round("Picture in Picture","pip.enter") { float() }.accessibilityIdentifier("float") }
                    if filled { round(fillName,fillIcon) { fill.toggle() } }
                    round("Audio and subtitles","captions.bubble") { panel = .tracks }.accessibilityIdentifier("tracks")
                    if filled, item.episode != nil { round("Episodes","list.bullet") { panel = .episodes } }
                    if !item.live {
                        Menu {
                            Button("Speed",systemImage:"speedometer") { panel = .speed }
                            Button("Stats",systemImage:"chart.bar") { panel = .stats }
                        } label: {
                            Image(systemName:"ellipsis").font(.title3).frame(width:PlayerChrome.button,height:PlayerChrome.button)
                                .background(Look.raised.opacity(0.75),in:Circle()).overlay(Circle().stroke(Look.line))
                        }.accessibilityLabel("More")
                    }
                }
            }
        }.padding(.horizontal,16).padding(.top,inset)
    }
    /// What goes on with the download being watched
    private var news:AnyView? {
        func pill(_ text:String,_ icon:String) -> AnyView {
            AnyView(Label(text,systemImage:icon).font(.footnote.weight(.semibold)).padding(.horizontal,14).frame(minHeight:34).background(Look.surface.opacity(0.9),in:Capsule()).accessibilityIdentifier("news"))
        }
        guard let kept = store.downloads.item(item.video), !item.chosen, !kept.ready else { return nil }
        if kept.file != nil { return kept.goal == nil ? nil : pill("Shrinking goes on after you watch","bolt.fill") }
        if stream?.filling == true { return pill("Downloading · \(Int(ahead.share*100))%","arrow.down.to.line") }
        return kept.parts == false ? pill("Streaming while it downloads","arrow.down.to.line") : nil
    }
    private var controls:some View {
        ZStack {
            LinearGradient(colors:[.black.opacity(0.75),.clear,.clear,.black.opacity(0.8)],startPoint:.top,endPoint:.bottom)
                .ignoresSafeArea(edges:edges).allowsHitTesting(false)
            VStack {
                Spacer()
                HStack(spacing:14) {
                    if item.live { Label("Live",systemImage:"circle.fill").font(.footnote.bold()).foregroundStyle(Look.down); Spacer() }
                    else if engine.seekable { TravelBar(engine:engine,dragging:$dragging,peek:peek,ahead:ahead) }
                    else { Text("This source can’t be scrubbed").font(.footnote).foregroundStyle(Look.muted); Spacer() }
                    round(filled ? "Leave full screen" : "Full screen",filled ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right",size:44) {
                        if Turning.possible { Turning.turn(to:filled ? .portrait : Turning.sideways) } else { withAnimation(.easeInOut(duration:0.25)) { large.toggle() } }
                    }.accessibilityIdentifier("turn")
                }.frame(height:64)
            }.padding(.horizontal,filled ? 20 : 12)
            HStack(spacing:filled ? 36 : 28) {
                if !item.live { round("Back 10 seconds","gobackward.10",size:filled ? 56 : 44) { skip(-10) }.disabled(!engine.seekable) }
                round(engine.playing ? "Pause" : "Play",engine.playing ? "pause.fill" : "play.fill",size:filled ? 78 : 60) { engine.toggle() }
                if !item.live { round("Forward 10 seconds","goforward.10",size:filled ? 56 : 44) { skip(10) }.disabled(!engine.seekable) }
            }.opacity(dragging ? 0 : 1).offset(y:filled ? 0 : -4)
        }
    }
    private func nextButton(_ next:Episode) -> some View {
        Button { open(next) } label: { Label("Next: " + next.code,systemImage:"forward.end.fill") }
            .buttonStyle(PlayStyle(wide:false)).padding(.trailing,filled ? 24 : 12).padding(.bottom,filled ? 96 : 62)
    }
    private var touch:VideoTouch {
        VideoTouch(top:inset,aspect:CGFloat(Double(engine.metrics["video-params/aspect"] ?? "") ?? 0),fill:fill && filled,shieldCenter:showing,toggle:{
            if visible { visible = false } else { reveal() }
        },skip:skip,hold:{ state in
            if state == .began && !item.live { engine.hold(true) }
            if [.ended,.cancelled,.failed].contains(state) { engine.hold(false) }
        })
    }

    // MARK: Panels
    private func sheet(_ page:Panel) -> some View {
        NavigationStack {
            List {
                switch page {
                case .speed:
                    ForEach(["0.5","1","1.25","1.5","2"],id:\.self) { speed in
                        pick(speed + "×",on:Double(engine.metrics["speed"] ?? "") == Double(speed)) { engine.hold(false); engine.set("speed",speed); panel = nil }
                    }
                case .tracks:
                    ForEach(["audio","sub"],id:\.self) { kind in
                        Section(kind == "audio" ? "Audio" : "Subtitles") {
                            let now = engine.metrics[kind == "audio" ? "aid" : "sid"]
                            if kind == "sub" { pick("Off",on:now == "no") { engine.choose(kind,"off") } }
                            ForEach(engine.tracks.filter { $0.type == kind }) { track in pick(track.name,on:track.id == now) { engine.choose(kind,track.key) } }
                            Button("Choose for me") { engine.choose(kind,"") }.foregroundStyle(Look.peach)
                        }
                    }
                case .episodes:
                    ForEach((item.movie.videos ?? []).filter { $0.season == item.episode?.season && $0.aired }) { episode in
                        Button { open(episode) } label: {
                            HStack(spacing:12) {
                                Art(address:episode.thumbnail,title:episode.code,pixels:420).frame(width:112,height:64).clipShape(RoundedRectangle(cornerRadius:8))
                                VStack(alignment:.leading,spacing:3) {
                                    Text("\(episode.number ?? 0) · \(episode.title)").font(.subheadline.weight(.semibold)).lineLimit(2)
                                    if let kept = store.downloads.item(episode.id) { Text(kept.ready ? "On device" : "Downloading").font(.footnote).foregroundStyle(kept.ready ? Look.go : Look.muted) }
                                }
                            }
                        }.listRowBackground(episode.id == item.episode?.id ? Look.raised : Look.surface)
                    }
                case .sources:
                    sourceRows(order)
                case .stats:
                    ForEach(Self.fields,id:\.0) { key,name in LabeledContent(name,value:engine.metrics[key] ?? "Unknown") }
                    LabeledContent("Stalls",value:String(engine.stalls))
                    if let stream { LabeledContent("Source",value:stream.label) }
                }
            }
            .sheetList().navigationTitle(page.rawValue).navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { panel = nil } }
        }.foregroundStyle(Look.text).presentationDetents([.medium,.large])
    }
    private func pick(_ name:String,on:Bool,_ run:@escaping () -> Void) -> some View {
        Button(action:run) { HStack { Text(name); Spacer(); if on { Image(systemName:"checkmark").foregroundStyle(Look.accent) } } }.foregroundStyle(Look.text)
    }
    private static let fields = [("file-format","Container"),("video-codec","Video"),("width","Width"),("height","Height"),
                                 ("container-fps","Frames a second"),("video-bitrate","Video bits a second"),("hwdec-current","Hardware decoder"),
                                 ("audio-codec","Audio"),("frame-drop-count","Dropped frames"),("demuxer-cache-duration","Seconds buffered")]
}

/// How an iPhone's player lies. It follows the phone; the button turns it by hand, also with the rotation lock on.
@MainActor enum Turning {
    static let possible = UIDevice.current.userInterfaceIdiom == .phone
    /// Set by the button, and held until the phone itself is turned
    private static var held = false
    /// How the phone lay when last felt, and when the button was tapped. Flat on a table says nothing.
    private static var sideLying = false, before = false

    static func follow() {
        guard possible else { return }
        held = false
        UIDevice.current.beginGeneratingDeviceOrientationNotifications()
        sideLying = UIDevice.current.orientation.isLandscape
        allow(.allButUpsideDown)
    }
    static func stop() {
        guard possible else { return }
        held = false
        UIDevice.current.endGeneratingDeviceOrientationNotifications()
        turn(to:.portrait)
        held = false
    }
    static func turn(to way:UIInterfaceOrientationMask) {
        held = true
        before = sideLying
        allow(way)
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes { scene.requestGeometryUpdate(.iOS(interfaceOrientations:way)) }
    }
    /// The side the phone lies on, else the one with the buttons up
    static var sideways:UIInterfaceOrientationMask { UIDevice.current.orientation == .landscapeRight ? .landscapeLeft : .landscapeRight }
    static func felt() {
        let now = UIDevice.current.orientation
        guard now.isLandscape || now == .portrait else { return }
        sideLying = now.isLandscape
        guard held, sideLying != before else { return }
        held = false
        allow(.allButUpsideDown)
    }
    private static func allow(_ ways:UIInterfaceOrientationMask) {
        Launch.turns = ways
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            var top = scene.keyWindow?.rootViewController
            while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
            top?.setNeedsUpdateOfSupportedInterfaceOrientations()
        }
    }
}
