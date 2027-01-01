// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// The sources filter: ticks in groups, as on the TV, plus words to search for.
/// Any tick of a group will do, and every group with ticks has to agree.
struct Sift:Equatable,Sendable {
    enum Group:String,CaseIterable,Sendable {
        case plays = "Plays", from = "From", resolution = "Resolution", sound = "Sound", picture = "Picture", source = "Source", edition = "Edition"
        /// The ticks in their order. An add-on's own name is not known beforehand.
        var all:[String] {
            switch self {
            case .plays: return ["Instant","Download first","Not stated"]
            case .from: return []
            case .resolution: return ["4K","1080p","720p","Other"]
            case .sound: return ["Atmos","TrueHD","DD+","DD","DTS","Other"]
            case .picture: return ["Dolby Vision","HDR","SDR"]
            case .source: return ["Remux","Blu-ray","WEB-DL","WEBRip","HDTV","Other"]
            case .edition: return ["Theatrical","Extended","Director's Cut","IMAX","Other"]
            }
        }
    }
    var picked = [Group:Set<String>]()
    var words = ""
    var on:Bool { !words.trimmingCharacters(in:.whitespaces).isEmpty || picked.values.contains { !$0.isEmpty } }

    /// What the list holds of each tick, and the sources left
    struct Result:Sendable {
        var there = [Group:[(name:String,count:Int)]]()
        var left = [Stream]()
    }
    /// `order` holds the same sources in the add-ons' own order, which the From ticks follow
    func run(_ rows:[Stream],order:[Stream]) -> Result {
        var out = Result(), counts = [Group:[String:Int]](), names = [String]()
        for row in order where !names.contains(row.label) { names.append(row.label) }
        let words = words.split(separator:" ").map(String.init), ticks = picked.filter { !$0.value.isEmpty }
        for row in rows {
            let hits = words.allSatisfy { row.summary.localizedStandardContains($0) }
            let chips = Dictionary(uniqueKeysWithValues:Group.allCases.map { ($0,row.chip($0)) })
            for group in Group.allCases { counts[group,default:[:]][chips[group]!,default:0] += 1 }
            if hits && ticks.allSatisfy({ $0.value.contains(chips[$0.key]!) }) { out.left.append(row) }
        }
        for group in Group.allCases {
            let have = counts[group] ?? [:]
            // A ticked one always shows, so it can be unticked
            let extra = (picked[group] ?? []).subtracting(names).sorted()
            out.there[group] = (group == .from ? names + extra : group.all).compactMap { name in
                have[name] != nil || picked[group]?.contains(name) == true ? (name,have[name] ?? 0) : nil
            }
        }
        return out
    }
}
extension Stream {
    func chip(_ group:Sift.Group) -> String {
        switch group {
        case .plays: return wait.name
        case .from: return label
        case .resolution: return (lines ?? 0) >= 2160 ? "4K" : (lines ?? 0) >= 1080 ? "1080p" : (lines ?? 0) >= 720 ? "720p" : "Other"
        case .sound:
            guard let sound else { return "Other" }
            return sound.contains("Atmos") ? "Atmos" : sound.hasPrefix("DTS") ? "DTS" : ["TrueHD","DD+","DD"].contains(sound) ? sound : "Other"
        case .picture: return picture == "DV" ? "Dolby Vision" : picture == nil || picture == "SDR" ? "SDR" : "HDR"
        case .source: return origin ?? "Other"
        case .edition: return edition ?? "Theatrical"
        }
    }
}
extension Stream.Wait {
    var name:String { self == .instant ? "Instant" : self == .download ? "Download first" : "Not stated" }
    var icon:String { self == .instant ? "bolt.fill" : self == .download ? "hourglass" : "questionmark.circle" }
    var tint:Color { self == .instant ? Look.go : self == .download ? Look.warn : Look.muted }
}

/// Search and one token per group. A tap on a token opens its ticks; a token with ticks says them.
struct SiftBar:View {
    @Binding var sift:Sift
    let result:Sift.Result
    var began:() -> Void = {}
    @FocusState private var typing:Bool
    var body:some View {
        VStack(alignment:.leading,spacing:10) {
            HStack(spacing:8) {
                Image(systemName:"magnifyingglass").foregroundStyle(Look.muted)
                TextField("Search sources",text:$sift.words).textInputAutocapitalization(.never).autocorrectionDisabled().submitLabel(.search).focused($typing).accessibilityIdentifier("sift-words")
                if !sift.words.isEmpty { Button("Clear search",systemImage:"xmark.circle.fill") { sift.words = "" }.labelStyle(.iconOnly).foregroundStyle(Look.muted) }
            }.padding(.horizontal,14).frame(minHeight:44).background(Look.raised,in:Capsule()).overlay(Capsule().stroke(Look.line))
            ScrollView(.horizontal) {
                HStack(spacing:8) {
                    if sift.on { Button("Clear filters",systemImage:"xmark") { sift = Sift(); typing = false }.labelStyle(.iconOnly).font(.subheadline.weight(.semibold)).frame(width:40,height:40).background(Look.raised,in:Circle()).accessibilityIdentifier("sift-clear") }
                    ForEach(Sift.Group.allCases,id:\.self) { group in
                        if let there = result.there[group], !there.isEmpty { token(group,there) }
                    }
                }.padding(.horizontal,20)
            }.scrollIndicators(.hidden).padding(.horizontal,-20)
        }.onChange(of:typing) { if typing { began() } }
    }
    private func token(_ group:Sift.Group,_ there:[(name:String,count:Int)]) -> some View {
        let on = sift.picked[group] ?? []
        return Menu {
            ForEach(there,id:\.name) { one in
                Toggle(isOn:Binding(get:{ on.contains(one.name) },set:{ now in
                    if now { sift.picked[group,default:[]].insert(one.name) } else { sift.picked[group]?.remove(one.name) }
                })) { Text(one.name); Text("\(one.count)") }
            }
        } label: {
            HStack(spacing:5) {
                Text(on.isEmpty ? group.rawValue : there.map(\.name).filter(on.contains).joined(separator:" / ")).lineLimit(1)
                Image(systemName:"chevron.down").font(.caption2.weight(.bold))
            }.font(.subheadline.weight(.semibold)).foregroundStyle(on.isEmpty ? Look.text : Look.ink)
                .padding(.horizontal,14).frame(minHeight:40)
                .background(on.isEmpty ? Look.raised : Look.peach,in:Capsule()).overlay(Capsule().stroke(Look.line)).contentShape(Capsule())
        }.menuActionDismissBehavior(.disabled).menuOrder(.fixed).accessibilityIdentifier("sift-\(group.rawValue.lowercased())")
    }
}
