// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import ImageIO

/// The colours of the Android TV app, by name. No other file types a colour.
enum Look {
    static let page = Color(0x0B1026)
    static let surface = Color(0x141A36)
    static let raised = Color(0x1F2647)
    static let text = Color(0xF2F3F5)
    static let muted = Color(0xA3A8B3)
    static let accent = Color(0xF5B544)
    /// Ticket paper: the chosen option, quiet links
    static let peach = Color(0xFFE9BF)
    static let go = Color(0x6FE3BC)
    static let goBack = Color(0x173A30)
    /// Cautions only: far enough from the gold to be told apart
    static let warn = Color(0xFF8A3D)
    static let down = Color(0xD64545)
    static let hdr = Color(0x7FB2FF)
    static let ink = Color(0x0B1026)
    static let line = Color.white.opacity(0.10)
    static let tile = Color.black.opacity(0.45)
    static let chips = [Color(0x5A3A2A),Color(0x55304F),Color(0x1F4A50),Color(0x2F3566),Color(0x3A4256)]
    static let addons = [Color(0x5B45B8),Color(0x1F6F78),Color(0x8A5A14),Color(0x8A3A5E),Color(0x3A5FA8)]
    static let edge:CGFloat = 20
    static let corner:CGFloat = 14
}
private extension Color {
    init(_ hex:UInt32) {
        self.init(red:Double(hex >> 16 & 255)/255,green:Double(hex >> 8 & 255)/255,blue:Double(hex & 255)/255)
    }
}

/// Reads, shrinks and decodes pictures away from the screen thread
actor Pictures {
    static let shared = Pictures()
    private let kept = NSCache<NSString,UIImage>()
    private var asking = [String:Task<UIImage?,Never>]()
    private let session:URLSession = {
        let c = URLSessionConfiguration.default
        c.urlCache = URLCache(memoryCapacity:16_000_000,diskCapacity:300_000_000)
        c.requestCachePolicy = .returnCacheDataElseLoad
        return URLSession(configuration:c)
    }()
    init() { kept.totalCostLimit = 160_000_000 }

    func image(_ address:String,_ pixels:Int) async -> UIImage? {
        let key = "\(pixels)|\(address)"
        if let hit = kept.object(forKey:key as NSString) { return hit }
        let work = asking[key] ?? Task.detached(priority:.userInitiated) { [session] in
            guard let url = URL(string:address), let (data,_) = try? await session.data(from:url),
                  let source = CGImageSourceCreateWithData(data as CFData,nil),
                  let small = CGImageSourceCreateThumbnailAtIndex(source,0,[
                    kCGImageSourceCreateThumbnailFromImageAlways:true, kCGImageSourceThumbnailMaxPixelSize:pixels,
                    kCGImageSourceCreateThumbnailWithTransform:true, kCGImageSourceShouldCacheImmediately:true
                  ] as CFDictionary) else { return nil }
            return UIImage(cgImage:small)
        }
        asking[key] = work
        let image = await work.value
        asking[key] = nil
        if let image { kept.setObject(image,forKey:key as NSString,cost:pixels*pixels*2) }
        return image
    }
}

/// A picture that fills its frame, with the title in its place until it comes
struct Art:View {
    let address:String?
    var title = ""
    var pixels = 700
    var top = false
    /// Nothing behind it until the picture comes
    var clear = false
    @State private var image:UIImage?
    var body:some View {
        (clear ? Color.clear : Look.surface)
            .overlay {
                if let image {
                    Image(uiImage:image).resizable().scaledToFill().transition(.opacity)
                } else if !title.isEmpty {
                    Text(title).font(.footnote.weight(.semibold)).foregroundStyle(Look.muted)
                        .multilineTextAlignment(.center).padding(8)
                }
            }
            .clipped()
            .contentShape(Rectangle())
            .task(id:address) {
                guard let address else { image = nil; return }
                let found = await Pictures.shared.image(address,pixels)
                guard !Task.isCancelled else { return }
                withAnimation(.easeOut(duration:0.2)) { image = found }
            }
            .accessibilityHidden(true)
    }
}

/// The one main action on a page: a white capsule
struct PlayStyle:ButtonStyle {
    var wide = true
    func makeBody(configuration:Configuration) -> some View {
        configuration.label.font(.headline).lineLimit(1).foregroundStyle(Look.ink)
            .frame(maxWidth:wide ? .infinity : nil).frame(minHeight:52).padding(.horizontal,wide ? 12 : 26)
            .background(.white,in:Capsule()).opacity(configuration.isPressed ? 0.75 : 1).contentShape(Capsule())
    }
}
/// Every other action
struct QuietStyle:ButtonStyle {
    var round = false
    func makeBody(configuration:Configuration) -> some View {
        configuration.label.font(.headline).lineLimit(1).foregroundStyle(Look.text)
            .frame(minWidth:52,minHeight:52).padding(.horizontal,round ? 0 : 18)
            .background(.ultraThinMaterial,in:Capsule()).background(Look.raised.opacity(0.7),in:Capsule())
            .overlay(Capsule().stroke(Look.line)).opacity(configuration.isPressed ? 0.6 : 1).contentShape(Capsule())
    }
}
struct RowPress:ButtonStyle {
    func makeBody(configuration:Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.7 : 1)
            .scaleEffect(configuration.isPressed ? 0.98 : 1).animation(.easeOut(duration:0.12),value:configuration.isPressed)
    }
}

struct Chip:View {
    let text:String
    var body:some View {
        // The same word always gets the same colour, whatever it says
        let n = text.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) & 0xffff }
        Text(text).font(.caption.weight(.semibold)).foregroundStyle(Look.text)
            .padding(.horizontal,9).padding(.vertical,4)
            .background(Look.chips[n % Look.chips.count],in:RoundedRectangle(cornerRadius:7))
    }
}
struct Tag:View {
    let text:String
    var fill = Look.raised
    var ink = Look.text
    var body:some View {
        Text(text).font(.caption2.weight(.bold)).foregroundStyle(ink).lineLimit(1)
            .padding(.horizontal,6).padding(.vertical,3).background(fill,in:RoundedRectangle(cornerRadius:5))
    }
}
struct PictureTag:View {
    let picture:String?
    var body:some View {
        let sdr = picture == nil || picture == "SDR"
        Tag(text:picture ?? "SDR",fill:sdr ? Look.raised : Look.hdr,ink:sdr ? Look.muted : Look.ink)
    }
}
struct Bar:View {
    let value:Double
    var height:CGFloat = 4
    var body:some View {
        GeometryReader { box in
            Capsule().fill(.white.opacity(0.28)).overlay(alignment:.leading) {
                Capsule().fill(Look.accent).frame(width:box.size.width*min(1,max(0,value)))
            }
        }.frame(height:height)
    }
}

/// The year, length, rating and genres under a title
struct Facts:View {
    let movie:Movie
    var seasons:Int?
    var body:some View {
        ViewThatFits(in:.horizontal) {
            line(3); line(2); line(1); line(0)
        }.font(.subheadline)
    }
    private func line(_ genres:Int) -> some View {
        HStack(spacing:10) {
            if let year = movie.year { Text(year).fontWeight(.semibold) }
            if let seasons, seasons > 0 { Text(seasons == 1 ? "1 season" : "\(seasons) seasons") }
            else if let minutes = movie.minutes { Text(spell(minutes)) }
            if let rating = movie.rating { Text("IMDb ") + Text(rating).fontWeight(.bold) }
            ForEach((movie.genres ?? []).prefix(genres),id:\.self) { Chip(text:$0) }
        }.fixedSize()
    }
}
func spell(_ minutes:Int) -> String {
    minutes < 60 ? "\(minutes) min" : minutes % 60 == 0 ? "\(minutes/60)h" : "\(minutes/60)h \(minutes % 60)m"
}
func gigabytes(_ bytes:Int64) -> String {
    let gb = Double(bytes)/1e9
    return gb >= 0.95 ? String(format:gb >= 99.5 ? "%.0f GB" : "%.1f GB",gb).replacingOccurrences(of:".0 GB",with:" GB")
        : "\(max(1,Int((gb*1000).rounded()))) MB"
}

struct Heading:View {
    let title:String
    var count:Int?
    var kind:String?
    var body:some View {
        HStack(alignment:.firstTextBaseline,spacing:8) {
            Text(title).font(.title3.bold())
            if let note = kind ?? count.map(String.init) { Text(note).font(.subheadline).foregroundStyle(Look.muted) }
            Spacer(minLength:0)
        }.padding(.horizontal,Look.edge).accessibilityAddTraits(.isHeader)
    }
}
/// A titled row that scrolls sideways
struct Rail<Items:RandomAccessCollection,Card:View>:View where Items.Element:Identifiable {
    let title:String
    var count:Int?
    var kind:String?
    let items:Items
    @ViewBuilder let card:(Items.Element) -> Card
    var body:some View {
        VStack(alignment:.leading,spacing:12) {
            Heading(title:title,count:count,kind:kind)
            ScrollView(.horizontal) {
                LazyHStack(alignment:.top,spacing:12) { ForEach(items) { card($0) } }
                    .padding(.horizontal,Look.edge)
            }.scrollIndicators(.hidden).scrollClipDisabled()
        }
    }
}
struct Poster:View {
    let movie:Movie
    var body:some View {
        Art(address:movie.poster,title:movie.name,pixels:600).aspectRatio(2/3,contentMode:.fit)
            .clipShape(RoundedRectangle(cornerRadius:12))
    }
}
struct PosterLink:View {
    let movie:Movie
    @Environment(\.horizontalSizeClass) private var width
    var body:some View {
        NavigationLink(value:movie) { Poster(movie:movie) }.buttonStyle(RowPress())
            .frame(width:width == .regular ? 148 : 118).accessibilityLabel(movie.name)
    }
}
struct PosterGrid:View {
    let movies:[Movie]
    @Environment(\.horizontalSizeClass) private var width
    var body:some View {
        LazyVGrid(columns:[GridItem(.adaptive(minimum:width == .regular ? 140 : 104),spacing:12)],spacing:12) {
            ForEach(movies) { movie in
                NavigationLink(value:movie) { Poster(movie:movie) }.buttonStyle(RowPress()).accessibilityLabel(movie.name)
            }
        }.padding(.horizontal,Look.edge)
    }
}

/// Peach marks the picked one
struct Segments<Value:Hashable>:View {
    let options:[(Value,String)]
    @Binding var picked:Value
    var body:some View {
        HStack(spacing:0) {
            ForEach(options,id:\.0) { value,name in
                Button { picked = value } label: {
                    Text(name).font(.subheadline.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.8)
                        .foregroundStyle(picked == value ? Look.ink : Look.text)
                        .frame(maxWidth:.infinity,minHeight:40)
                        .background(picked == value ? Look.peach : .clear,in:Capsule()).contentShape(Capsule())
                }.buttonStyle(.plain).accessibilityAddTraits(picked == value ? .isSelected : [])
            }
        }.padding(4).background(Look.raised,in:Capsule()).overlay(Capsule().stroke(Look.line))
    }
}
/// A group of settings rows
struct Panel<Content:View>:View {
    var title:String?
    var fill = Look.surface
    @ViewBuilder let content:Content
    var body:some View {
        VStack(alignment:.leading,spacing:8) {
            if let title { Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(Look.muted).padding(.leading,4) }
            VStack(spacing:0) {
                Group(subviews:content) { rows in
                    ForEach(rows) { row in
                        row.padding(.vertical,12).frame(minHeight:52)
                        if row.id != rows.last?.id { Divider().overlay(Look.line) }
                    }
                }
            }.padding(.horizontal,16).background(fill,in:RoundedRectangle(cornerRadius:18))
        }
    }
}
/// The value keeps one line beside its name, and moves below it when the text is too large for that
struct Setting<Control:View>:View {
    let title:String
    var note:String?
    @ViewBuilder let control:Control
    var body:some View {
        ViewThatFits(in:.horizontal) {
            beside(nil)
            beside(120)
            VStack(alignment:.leading,spacing:8) { name; control }.frame(maxWidth:.infinity,alignment:.leading)
        }.tint(Look.peach)
    }
    /// The name on one line, or wrapped with at least `room` left for it
    private func beside(_ room:CGFloat?) -> some View {
        HStack(spacing:12) { name.frame(minWidth:room,idealWidth:room,maxWidth:.infinity,alignment:.leading); control.fixedSize() }
    }
    private var name:some View {
        VStack(alignment:.leading,spacing:2) {
            Text(title).font(.body)
            if let note { Text(note).font(.footnote).foregroundStyle(Look.muted).frame(idealWidth:0,maxWidth:.infinity,alignment:.leading) }
        }
    }
}
struct Notice:View {
    let icon:String
    let title:String
    var text = ""
    var body:some View {
        VStack(spacing:10) {
            Image(systemName:icon).font(.largeTitle).foregroundStyle(Look.accent)
            Text(title).font(.headline)
            if !text.isEmpty { Text(text).font(.subheadline).foregroundStyle(Look.muted) }
        }.multilineTextAlignment(.center).frame(maxWidth:360).padding(32).frame(maxWidth:.infinity)
    }
}
struct SheetTitle:View {
    let title:String
    @Environment(\.dismiss) private var dismiss
    var body:some View {
        HStack {
            Text(title).font(.title2.bold())
            Spacer()
            Button("Close",systemImage:"xmark") { dismiss() }.labelStyle(.iconOnly).buttonStyle(QuietStyle(round:true))
        }
    }
}
