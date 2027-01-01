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
                            Face(who:store.account.profile,size:48)
                            VStack(alignment:.leading) { Text(store.account.profile.name).font(.headline); Text("Watching now · "+store.provider.rawValue).font(.footnote).foregroundStyle(Look.muted) }
                        }
                        if store.people.count > 1 { NavigationLink("Switch profile") { WhoScreen(done:{ dismiss() }) }.accessibilityIdentifier("switch") }
                        Button("Switch or add an account") { dismiss(); store.choose() }
                        Button("Disconnect \(store.provider.rawValue)",role:.destructive) { leaving = true }.foregroundStyle(Look.warn)
                    }
                    Section {
                        if store.signedIn { LabeledContent(store.provider.rawValue,value:"In sync") }
                        else { Button("Sign in to \(store.provider.rawValue) again") { dismiss(); store.choose(again:true) } }
                        NavigationLink { TraktScreen() } label: { LabeledContent("Trakt",value:store.traktName ?? "Not connected") }
                    } header: { Text("Sync") } footer: {
                        Text(store.signedIn ? "Watched marks, your place and My List go to your account, and to Trakt when it’s connected."
                                            : "Changes wait on this device until you sign in again.")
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
private struct TraktScreen:View {
    @Environment(Store.self) private var store
    @AppStorage("trakt.client") private var client = ""
    @State private var secret = ""
    @State private var code:Trakt.Code?
    @State private var attempt = 0
    @State private var message = ""
    var body:some View {
        List {
            Group {
                if let name = store.traktName {
                    Section { LabeledContent("Signed in as",value:name); Button("Sign out of Trakt",role:.destructive) { Task { await store.leaveTrakt() } }.foregroundStyle(Look.warn) }
                } else if let code {
                    Section {
                        LabeledContent("Your code") { Text(code.user_code).font(.title2.monospaced().bold()).foregroundStyle(Look.text).textSelection(.enabled).privacySensitive() }
                        Link("Approve on Trakt",destination:URL(string:"https://trakt.tv/activate")!)
                        Button("Cancel") { attempt = 0 }
                    } footer: { Text("Enter the code at trakt.tv/activate, then come back here.") }
                } else {
                    if Trakt.built.isEmpty {
                        Section {
                            TextField("Client ID",text:$client).textInputAutocapitalization(.never).autocorrectionDisabled()
                            SecureField("Client secret, if your app has one",text:$secret)
                        } footer: { Text("From your own app at trakt.tv/oauth/applications.") }
                    }
                    Section { Button(attempt > 0 ? "Asking Trakt" : "Sign in to Trakt") { attempt += 1 }.disabled(attempt > 0 || client.isEmpty && Trakt.built.isEmpty) } footer: { Text(message) }
                }
            }.listRowBackground(Look.surface)
        }.sheetList().navigationTitle("Trakt")
        .task(id:attempt) {
            code = nil
            guard attempt > 0 else { return }
            message = ""
            do {
                if !secret.isEmpty { try await Vault.shared.keep(Pass(access:secret),"trakt-app"); secret = "" }
                let one = store.seat, made = try await Trakt.shared.begin()
                code = made
                _ = try await Trakt.shared.finish(made,one)
                await store.refresh(now:true)
            } catch { if !Task.isCancelled { message = "Couldn’t sign in to Trakt. Try again with a new code." } }
            if !Task.isCancelled { attempt = 0 }
        }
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
    @AppStorage(Tongue.audioKey) private var audio = ""
    @AppStorage(Tongue.captionKey) private var captions = ""
    @AppStorage(Tongue.showKey) private var show = Tongue.Captions.auto.rawValue
    var body:some View {
        List {
            Group {
                Section {
                    language("Audio",$audio,"This \(Screen.here.name)’s · \(Tongue.name(Tongue.home))")
                    language("Subtitles",$captions,"Same as audio")
                    Picker("Show subtitles",selection:$show) {
                        Text("For other languages").tag(Tongue.Captions.auto.rawValue)
                        Text("Always").tag(Tongue.Captions.always.rawValue)
                        Text("Off").tag(Tongue.Captions.off.rawValue)
                    }
                } footer: { Text("Sources in your language come first. A track picked in the player holds for that film or show.") }
            }.listRowBackground(Look.surface)
        }.sheetList().navigationTitle("Languages")
    }
    private func language(_ name:String,_ pick:Binding<String>,_ standard:String) -> some View {
        Picker(name,selection:pick) {
            Text(standard).tag("")
            ForEach(Tongue.common.sorted { Tongue.name($0) < Tongue.name($1) },id:\.self) { Text(Tongue.name($0)).tag($0) }
        }
    }
}
