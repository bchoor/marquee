// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// A profile's picture, or its letter on its own colour
struct Face:View {
    let who:Profile
    var size:CGFloat = 42
    private var tint:Color { who.avatar_color_hex.flatMap(Color.init(written:)) ?? Look.accent }
    var body:some View {
        Text(who.name.prefix(1).uppercased()).font(.system(size:size*0.45,weight:.bold)).foregroundStyle(Look.ink)
            .frame(width:size,height:size).background(tint,in:Circle())
            .overlay { if let picture = who.avatar_url { Art(address:picture,pixels:300,clear:true).clipShape(Circle()) } }
    }
}
private extension Color {
    /// "#1E88E5", as a service writes it
    init?(written text:String) {
        guard text.hasPrefix("#"), text.count == 7, let n = UInt32(text.dropFirst(),radix:16) else { return nil }
        self.init(red:Double(n>>16&255)/255,green:Double(n>>8&255)/255,blue:Double(n&255)/255)
    }
}

/// Who's watching? Every profile of the account, a PIN for the ones that have it
struct WhoPicker:View {
    let people:[Profile]
    let current:Int?
    let pick:(Profile,String?) async throws -> Void
    @State private var asked:Profile?
    @State private var pin = ""
    @State private var opening:Int?
    @State private var message = ""
    var body:some View {
        VStack(spacing:26) {
            Text("Who’s watching?").font(.title.bold())
            LazyVGrid(columns:[GridItem(.adaptive(minimum:100,maximum:160),spacing:14)],spacing:26) {
                ForEach(people) { who in
                    Button { if who.id == current { open(who,nil) } else if who.locked == true { asked = who } else { open(who,nil) } } label: {
                        VStack(spacing:12) {
                            Face(who:who,size:96)
                                .overlay { if opening == who.id { Circle().fill(.black.opacity(0.5)); ProgressView() } }
                                .padding(6).overlay { Circle().strokeBorder(who.id == current ? Look.text : .clear,lineWidth:3) }
                                .overlay(alignment:.bottomTrailing) {
                                    if who.locked == true { Image(systemName:"lock.fill").font(.footnote).frame(width:30,height:30).background(Look.raised,in:Circle()).padding(4) }
                                }
                            Text(who.name).font(.headline).lineLimit(1).foregroundStyle(who.id == current ? Look.text : Look.muted)
                        }.frame(maxWidth:.infinity).contentShape(Rectangle())
                    }.buttonStyle(.plain).disabled(opening != nil).accessibilityIdentifier("who-\(who.name)")
                        .accessibilityValue(who.id == current ? "Watching now" : who.locked == true ? "Needs a PIN" : "")
                }
            }
            if !message.isEmpty { Text(message).font(.callout).foregroundStyle(Look.warn) }
        }
        .alert("PIN for \(asked?.name ?? "")",isPresented:Binding(get:{ asked != nil },set:{ if !$0 { asked = nil } }),presenting:asked) { who in
            SecureField("PIN",text:$pin).keyboardType(.numberPad)
            Button("Open") { open(who,pin); pin = "" }
            Button("Cancel",role:.cancel) { pin = "" }
        }
    }
    private func open(_ who:Profile,_ pin:String?) {
        message = ""
        opening = who.id
        Task {
            defer { opening = nil }
            do { try await pick(who,pin) }
            catch let no as Nuvio.Refusal { message = no.wait > 0 ? "Too many tries. Try again in \(no.wait) seconds." : "Wrong PIN. Try again." }
            catch { message = "Couldn’t open \(who.name). Check your connection and try again." }
        }
    }
}

/// The same choice while signed in
struct WhoScreen:View {
    @Environment(Store.self) private var store
    let done:() -> Void
    var body:some View {
        ScrollView {
            WhoPicker(people:store.people,current:store.account.profile.id) { who,pin in
                if who.id != store.account.profile.id { try await store.become(who,pin) }
                done()
            }.padding(.horizontal,28).padding(.top,30).frame(maxWidth:620).frame(maxWidth:.infinity)
        }.background(Look.page).task { await store.meet() }
    }
}

/// The name on every main page: who is watching, the others one tap away, and Settings
struct WhoMenu<Label:View>:View {
    @Environment(Store.self) private var store
    @Binding var settings:Bool
    @ViewBuilder let label:Label
    @State private var choosing = false
    var body:some View {
        Menu {
            if store.people.count > 1 { Button("Switch profile",systemImage:"person.2") { choosing = true } }
            else if !store.signedIn { Button("Sign in again to switch profile",systemImage:"person.2") { store.choose(again:true) } }
            Button("Settings",systemImage:"gearshape") { settings = true }
        } label: { label }
        .buttonStyle(.plain).accessibilityLabel("\(store.account.profile.name), profile and settings").accessibilityIdentifier("who")
        .sheet(isPresented:$choosing) { WhoScreen { choosing = false }.presentationDetents([.medium,.large]).presentationBackground(Look.page) }
    }
}
