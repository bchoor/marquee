// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// The download button: an arrow until it is tapped, then what the download is doing. A tap on one that is on its way, or here, opens what can be done with it.
struct KeepButton:View {
    let video:String
    var size:CGFloat = 36
    let keep:() -> Void
    @Environment(Store.self) private var store
    var body:some View {
        if let item = store.downloads.item(video) {
            Menu { KeepMenu(item:item) } label: { KeepRing(stage:store.stage(item),size:size) }
                .accessibilityLabel("Download").accessibilityValue(store.says(item).text).accessibilityIdentifier("keep-state")
        } else {
            Button(action:keep) { KeepRing(stage:.none,size:size) }.accessibilityLabel("Download")
        }
    }
}
/// The same for the next episodes of a show, taken together
struct KeepNextButton:View {
    let movie:Movie
    let adding:Bool
    let keep:() -> Void
    @Environment(Store.self) private var store
    var body:some View {
        let keeper = store.downloads, coming = keeper.coming.filter { $0.movie.id == movie.id }
        if adding { Button {} label: { HStack(spacing:8) { KeepRing(stage:.waiting("arrow.down"),size:24); Text("Starting") } }.disabled(true) }
        else if coming.isEmpty { Button(action:keep) { Label("Next \(keeper.rules.ahead)",systemImage:"arrow.down.to.line") } }
        else {
            let part = coming.reduce(0) { $0 + $1.whole }/Double(coming.count), held = coming.allSatisfy { $0.state == .paused }
            Menu {
                Section(coming.count == 1 ? "1 episode on its way" : "\(coming.count) episodes on their way") {
                    if held { Button("Go on",systemImage:"arrow.down.to.line") { for one in coming { keeper.resume(one.id) } } }
                    else { Button("Pause",systemImage:"pause") { for one in coming where one.state == .running || one.state == .shrinking { keeper.pause(one.id) } } }
                    Button("Cancel",systemImage:"xmark",role:.destructive) { for one in coming { keeper.remove(one.id) } }
                }
            } label: {
                HStack(spacing:8) { KeepRing(stage:held ? .held(part) : .moving(part,Look.accent),size:24,number:false); Text(held ? "Paused" : percent(part,long:false)).monospacedDigit() }
            }.accessibilityLabel("Next episodes").accessibilityValue(held ? "Paused" : percent(part,long:false))
        }
    }
}
private struct KeepMenu:View {
    let item:Download
    @Environment(Store.self) private var store
    var body:some View {
        let keeper = store.downloads
        Section(store.says(item).text) {
            if item.file != nil && !item.ready {
                if keeper.stuck, keeper.work?.id == item.id { Button("Try again",systemImage:"arrow.clockwise") { keeper.again(item.id) } }
                Button("Keep the full file, \(gigabytes(item.bytes))",systemImage:"checkmark") { keeper.keepFull(item.id) }
            }
            switch item.state {
            case .running,.shrinking: Button("Pause",systemImage:"pause") { keeper.pause(item.id) }
            case .paused: Button("Go on",systemImage:"arrow.down.to.line") { keeper.resume(item.id) }
            case .failed: Button("Try again",systemImage:"arrow.clockwise") { Task { await store.retry(item) } }
            case .ready: Button(item.pinned ? "Stop keeping" : "Keep until I remove it",systemImage:item.pinned ? "pin.slash" : "pin") { keeper.pin(item.id) }
            }
            Button(item.ready ? "Remove from this \(Screen.here.name)" : "Cancel download",systemImage:item.ready ? "trash" : "xmark",role:.destructive) { keeper.remove(item.id) }
        }
    }
}
/// What the button draws
enum KeepStage:Equatable { case none, waiting(String), moving(Double,Color), held(Double), failed, here }
struct KeepRing:View {
    let stage:KeepStage
    let size:CGFloat
    /// The percentage inside the ring
    var number = true
    @Environment(\.accessibilityReduceMotion) private var still
    var body:some View {
        ZStack {
            switch stage {
            case .none: sign("arrow.down.to.line",.body)
            case .waiting(let icon):
                TimelineView(.animation(paused:still)) { time in ring(0.25,Look.accent).rotationEffect(.degrees(time.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy:1.2)*300)) }
                sign(icon)
            case .moving(let part,let color):
                ring(part,color)
                if number { Text(percent(part,long:false)).font(.system(size:size*0.3,weight:.bold)).monospacedDigit().foregroundStyle(Look.text) }
            case .held(let part): ring(part,Look.muted); sign("pause.fill")
            case .failed: ring(1,Look.warn); sign("exclamationmark").foregroundStyle(Look.warn)
            case .here: ring(1,Look.go); sign("checkmark").foregroundStyle(Look.go)
            }
        }.frame(width:size,height:size).frame(minWidth:size > 30 ? 44 : nil,minHeight:size > 30 ? 44 : nil).contentShape(Rectangle())
    }
    private func ring(_ part:Double,_ color:Color) -> some View {
        let line = size > 30 ? 3.0 : 2.5
        return Circle().inset(by:line/2).stroke(Look.line,lineWidth:line).overlay {
            Circle().inset(by:line/2).trim(from:0,to:max(0.03,part)).stroke(color,style:.init(lineWidth:line,lineCap:.round)).rotationEffect(.degrees(-90))
        }
    }
    private func sign(_ name:String,_ font:Font? = nil) -> some View {
        Image(systemName:name).font(font.map { $0.weight(.semibold) } ?? .system(size:size*0.36,weight:.bold))
    }
}
/// What a download is doing, in two lines
struct KeepWords:View {
    let item:Download
    @Environment(Store.self) private var store
    var body:some View {
        let (text,more,color) = store.says(item)
        VStack(alignment:.leading,spacing:2) {
            Text(text).font(.footnote.weight(.semibold)).foregroundStyle(color)
            if let more { Text(more).font(.footnote).foregroundStyle(Look.muted) }
        }.monospacedDigit().lineLimit(2).accessibilityElement(children:.combine).accessibilityIdentifier("keep-says")
    }
}

extension Store {
    func stage(_ item:Download) -> KeepStage {
        switch item.state {
        case .running: item.received > 0 && item.bytes > 0 ? .moving(item.whole,Look.accent) : .waiting(item.wifiOnly && cellular ? "wifi" : "arrow.down")
        case .shrinking: downloads.stuck && downloads.work?.id == item.id ? .failed : downloads.resting || downloads.yielding ? .held(item.whole) : .moving(item.whole,Look.accent)
        case .paused: .held(item.whole)
        case .failed: .failed
        case .ready: .here
        }
    }
    /// How far it is, and what is going on
    func says(_ item:Download) -> (text:String,more:String?,color:Color) {
        let keeper = downloads, size = gigabytes(item.bytes), here = item.bytes > 0 ? progress(item.received,item.bytes) : gigabytes(item.received)
        let head = percent(item) + " · " + (keeper.left(item).map(lasts) ?? "estimating time")
        switch item.state {
        case .running where item.received == 0: return (item.wifiOnly && cellular ? "Waiting for Wi-Fi" : "Starting",item.bytes > 0 ? size : nil,Look.peach)
        case .running: return (head,"Downloading · " + here,Look.peach)
        case .shrinking where keeper.yielding: return ("Paused at " + percent(item),"Paused while you watch, then it goes on",Look.muted)
        case .shrinking where keeper.resting: return ("Paused at " + percent(item),"Waits for a charger, then gets smaller",Look.muted)
        case .shrinking:
            guard let work = keeper.work, work.id == item.id, work.total > 0 else { return (head,item.shrunk == 1 && keeper.playing == item.id ? "Smaller file ready, used after you watch" : "Downloaded, next it gets smaller",Look.peach) }
            if keeper.stuck { return ("Stuck at " + percent(item),"Nothing has moved for a minute. Try again, or keep the full file.",Look.warn) }
            return (head,"Making it smaller · \(Int(work.at/60)) of \(Int((work.total/60).rounded())) min" + (work.fps.map { " · \(Int($0)) frames a second" } ?? ""),Look.peach)
        case .paused: return ("Paused at " + percent(item),item.file == nil ? here : "Downloaded, not yet smaller",Look.muted)
        case .failed(let why): return ("Stopped at " + percent(item),why,Look.warn)
        case .ready: return ("On this \(Screen.here.name)",size,Look.muted)
        }
    }
}
