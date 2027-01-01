// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

struct Connect: View {
    @Environment(Store.self) private var store
    private var accounts:[Provider:Account] { store.accounts }
    @State private var ticket: Ticket?
    @State private var profiles: [Profile] = []
    @State private var busy = false
    @State private var message = ""
    @State private var attempt = 0
    @State private var challenge: Stremio.Challenge?
    @State private var linking = false

    private func chooseProvider(_ source:Provider) {
        message = ""
        if accounts[source] != nil, store.renewing != source { store.use(source) }
        else if source == .stremio { linking = true }
        else { attempt += 1 }
    }

    private var providers: some View {
        VStack(spacing:14) {
            Text("Choose an account").font(.title2.bold())
            ForEach(Provider.allCases,id:\.self) { source in
                Button { chooseProvider(source) } label: {
                    HStack {
                        Image(systemName:accounts[source] == nil ? "plus.circle" : "person.crop.circle.fill")
                        Text(accounts[source] == nil ? "Connect " + source.rawValue : "Open " + source.rawValue)
                        Spacer()
                        Image(systemName:"chevron.right")
                    }
                }.buttonStyle(QuietStyle())
            }
            Text("Your add-ons, list and progress are copied to this device. What you watch and add here goes back to the account.")
                .font(.footnote).foregroundStyle(Look.muted)
            if !accounts.isEmpty { Button("Cancel") { store.cancelChoosing() }.font(.headline).foregroundStyle(Look.peach).frame(minHeight:48) }
        }
    }

    private func linkAccount() async {
        let client = Stremio.shared
        do {
            let code = try await client.begin()
            try Task.checkCancellation()
            guard linking else { return }
            challenge = code
            let snapshot = try await client.finish(code)
            try Task.checkCancellation()
            guard linking else { return }
            challenge = nil
            linking = false
            store.use(.stremio,snapshot)
        } catch {
            guard !Task.isCancelled else { return }
            challenge = nil
            linking = false
            message = "Couldn’t link Stremio. Start again with a new code. Your saved accounts are unchanged."
        }
    }


    var body: some View {
        ZStack {
            LinearGradient(colors:[Look.raised,Look.page],startPoint:.top,endPoint:.center).ignoresSafeArea()
            ScrollView {
                VStack(spacing:22) {
                    Image(systemName:"play.rectangle.fill").font(.system(size:54)).foregroundStyle(Look.accent)
                    Text("Marquee").font(.largeTitle.bold())
                    if !profiles.isEmpty {
                        WhoPicker(people:profiles,current:nil) { who,pin in store.use(.nuvio,try await Nuvio.shared.load(who,pin:pin,fresh:true)) }
                        Text("This device gets the profile’s add-ons, list and progress. What you watch and add here goes back to this profile.")
                            .font(.footnote).foregroundStyle(Look.muted)
                    } else if let ticket {
                        Text("Enter this code at nuvio.tv/link").foregroundStyle(Look.muted)
                        Text(ticket.user_code).font(.system(.largeTitle,design:.monospaced).bold()).textSelection(.enabled)
                        Link("Approve on Nuvio", destination:approvalLink(ticket))
                            .buttonStyle(PlayStyle())
                        Text("Return to Marquee after approving.").foregroundStyle(Look.muted)
                    } else if linking {
                        if let challenge {
                            Text("Enter this code at link.stremio.com")
                            Text(challenge.code).font(.system(.largeTitle,design:.monospaced).bold()).privacySensitive()
                            Link("Approve on Stremio",destination:challenge.approval).buttonStyle(PlayStyle())
                            Text("Approve only your own code. Return here to import the main profile.").foregroundStyle(Look.muted)
                        } else { ProgressView() }
                        Button("Cancel") { linking = false; challenge = nil }
                    } else if busy { ProgressView() }
                    else { providers }
                    if !message.isEmpty { Text(message) }
                    if ticket != nil || !profiles.isEmpty {
                        Button("Back to accounts") { profiles = []; ticket = nil; attempt = 0; message = "" }.disabled(busy)
                    }
                }.padding(.horizontal,28).padding(.top,70).frame(maxWidth:520).frame(maxWidth:.infinity)
            }
        }
        .multilineTextAlignment(.center)
        .task { if let one = store.renewing { chooseProvider(one) } }
        .task(id:linking) { if linking { await linkAccount() } }
        .task(id:attempt) {
            guard attempt > 0 else { return }
            busy = true
            message = ""
            do {
                let code = try await Nuvio.shared.begin()
                try Task.checkCancellation()
                ticket = code
                busy = false
                let found = try await Nuvio.shared.waitForApproval(code)
                try Task.checkCancellation()
                ticket = nil
                // Nothing to choose with one open profile
                if found.count == 1, let only = found.first, only.locked != true {
                    busy = true
                    store.use(.nuvio,try await Nuvio.shared.load(only,pin:nil,fresh:true))
                } else { profiles = found }
            } catch {
                guard !Task.isCancelled else { return }
                ticket = nil
                busy = false
                message = "The code expired or Nuvio could not be reached. Please try again."
            }
        }
    }
    func approvalLink(_ code:Ticket) -> URL {
        if let url = code.verification_uri_complete, url.scheme == "https", url.host == "nuvio.tv" { return url }
        return URL(string:"https://nuvio.tv/link")!
    }
}
