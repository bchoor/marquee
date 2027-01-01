// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// Watches how far a download is ahead of the picture. When it is not far enough it waits, once, until the rest can play through.
@MainActor @Observable final class Ahead {
    /// The stretches that are here, as parts of the whole
    private(set) var spans = [ClosedRange<Double>]()
    private(set) var share = 0.0
    private(set) var waiting = false
    /// Seconds until it starts, once the pace is known
    private(set) var left:Int?
    /// The spot jumped to is being fetched
    private(set) var fetching = false
    private(set) var active = false
    @ObservationIgnored private var part:PartFile?
    /// The person would rather start now and take the stops
    @ObservationIgnored private var eager = false

    func follow(_ part:PartFile?) {
        self.part = part
        active = part != nil
        waiting = part != nil
        eager = false; left = nil; fetching = false; spans = []; share = 0
    }
    /// The end of what can be played from a spot without the rest
    func end(from spot:Double) -> Double? { spans.first { $0.contains(spot) }?.upperBound }
    func go(_ engine:PlaybackSession) { eager = true; waiting = false; left = nil; engine.pause(false) }

    /// Called a few times a second
    func look(_ engine:PlaybackSession) {
        guard let part, active else { return }
        let total = Double(part.total)
        let now = part.spans.map { Double($0.from)/total...Double($0.to)/total }
        if now != spans { spans = now }
        let all = Double(part.got)/total
        if Int(all*100) != Int(share*100) || all == 1 { share = all }
        guard engine.ready, engine.duration > 0 else { return }
        let rate = total/engine.duration, at = min(total,engine.position*rate), rest = total-at
        let have = Double(part.end(from:Int64(at)))-at
        let lost = engine.seeking && have < rate
        if lost != fetching { fetching = lost }
        // What has to be here first, so that the download stays ahead until the end
        let pace = part.speed.map { $0*0.9 }
        let need = min(rest,max(6*rate,pace.map { rest*(1-$0/rate) } ?? 0))
        if waiting {
            if have >= need { waiting = false; left = nil; engine.pause(false); return }
            // Play was pressed: that is a start now
            if engine.playing { eager = true; waiting = false; left = nil; return }
            let time = pace.flatMap { $0 > 0 ? Int(((need-have)/$0).rounded(.up)) : nil }
            if time != left { left = time }
        } else if engine.buffering, !eager, !engine.seeking, have < need {
            waiting = true
            engine.pause(true)
        }
    }
}

/// What the player says about a download it plays from
struct AheadNote:View {
    let ahead:Ahead
    let start:() -> Void
    var body:some View {
        if ahead.fetching { bubble("Getting this part") }
        else if ahead.waiting {
            VStack(spacing:10) {
                bubble(ahead.left.map { $0 > 90 ? "Starts in about \(Int((Double($0)/60).rounded())) min" : $0 > 1 ? "Starts in about \($0) seconds" : "Starting" } ?? "Getting a head start")
                Button("Start now",action:start).font(.subheadline.weight(.semibold)).foregroundStyle(Look.peach).frame(minWidth:120,minHeight:44).contentShape(Rectangle()).buttonStyle(.plain).accessibilityIdentifier("start-now")
            }
        }
    }
    private func bubble(_ text:String) -> some View {
        HStack(spacing:10) { ProgressView().controlSize(.small); Text(text).font(.subheadline.weight(.semibold)) }
            .padding(.horizontal,16).padding(.vertical,10).background(Look.surface.opacity(0.9),in:Capsule()).accessibilityIdentifier("ahead")
    }
}
