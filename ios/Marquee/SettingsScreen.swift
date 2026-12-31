// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

extension View {
    /// Apple's own list, on Marquee's colours
    func sheetList() -> some View { scrollContentBackground(.hidden).background(Look.page) }
}

struct SettingsScreen:View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var leaving = false
    var body:some View {
        NavigationStack {
            List {
                Group {
                    Section {
                        HStack(spacing:14) {
                            Face(name:store.account.profile.name,size:48)
                            VStack(alignment:.leading) { Text(store.account.profile.name).font(.headline); Text(store.provider.rawValue).font(.footnote).foregroundStyle(Look.muted) }
                        }
                        Button("Switch or add an account") { dismiss(); store.choose() }
                        Button("Disconnect \(store.provider.rawValue)",role:.destructive) { leaving = true }.foregroundStyle(Look.warn)
                    }
                    Section {
                        NavigationLink { StorageScreen() } label: { Label("Storage and quality",systemImage:"internaldrive") }
                        NavigationLink { AddonList() } label: { Label("Add-ons",systemImage:"puzzlepiece.extension") }
                        NavigationLink { LiveSettings() } label: { Label("Live TV",systemImage:"tv") }.accessibilityIdentifier("settings-live")
                        NavigationLink { Languages() } label: { Label("Languages",systemImage:"captions.bubble") }
                    }
                }.listRowBackground(Look.surface)
            }
            .sheetList().navigationTitle("Settings")
            .toolbar { ToolbarItem(placement:.confirmationAction) { Button("Done") { dismiss() } } }
            .confirmationDialog("Remove this account’s list, channels and progress from this \(Screen.here.name)? The account itself isn’t changed.",isPresented:$leaving,titleVisibility:.visible) {
                Button("Disconnect",role:.destructive) { dismiss(); store.disconnect() }
            }
        }.foregroundStyle(Look.text).tint(Look.accent).preferredColorScheme(.dark)
    }
}
private struct AddonList:View {
    @Environment(Store.self) private var store
    @State private var can = [Int:String]()
    var body:some View {
        List {
            Group {
                if store.account.sources.isEmpty { Text("This account has no add-ons turned on.") }
                ForEach(Array(store.account.sources.enumerated()),id:\.offset) { i,source in
                    VStack(alignment:.leading,spacing:3) {
                        Text(source.safeName ?? "Add-on \(i+1)")
                        Text(can[i] ?? "Asking").font(.footnote).foregroundStyle(Look.muted)
                    }
                }
            }.listRowBackground(Look.surface)
        }.sheetList().navigationTitle("Add-ons")
        .task {
            for (i,source) in store.account.sources.enumerated() {
                do { can[i] = try await API.shared.manifest(source).capabilities } catch { can[i] = lookupMessage(error) }
            }
        }
    }
}
private struct Languages:View {
    @AppStorage("player.audio") private var audio = ""
    @AppStorage("player.captions") private var captions = ""
    var body:some View {
        List {
            Group {
                Section {
                    LabeledContent("Audio",value:audio.isEmpty ? "English first" : "Your last pick")
                    LabeledContent("Subtitles",value:captions.isEmpty ? "Automatic" : captions == "off" ? "Off" : "Your last pick")
                    Button("Go back to automatic") { audio = ""; captions = "" }.disabled(audio.isEmpty && captions.isEmpty)
                } footer: { Text("Pick a track in the player and it’s used from then on. Automatic shows English subtitles when the audio isn’t English.") }
            }.listRowBackground(Look.surface)
        }.sheetList().navigationTitle("Languages")
    }
}
