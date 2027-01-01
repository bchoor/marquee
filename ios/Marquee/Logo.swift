// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI

/// The gold ticket and MARQUEE, as on the TV: side by side, or the ticket on top
struct Logo:View {
    var height:CGFloat = 26
    var stacked = false
    var body:some View {
        let lay = stacked ? AnyLayout(VStackLayout(spacing:height*0.3)) : AnyLayout(HStackLayout(spacing:height*0.4))
        lay {
            Image("Ticket").resizable().scaledToFit().frame(height:height)
            // the words' picture has room under the line for the Q's tail, and the same above it
            Image("Words").resizable().scaledToFit().frame(height:height*(stacked ? 0.61 : 0.94))
        }.accessibilityElement(children:.ignore).accessibilityLabel("Marquee").accessibilityAddTraits(.isHeader)
    }
}
