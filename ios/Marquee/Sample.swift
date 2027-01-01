// SPDX-License-Identifier: GPL-3.0-or-later
#if DEBUG
import Foundation

/// Debug builds only: opens on a stand-in add-on instead of a real account.
/// Launch with `-standIn https://localhost:PORT/manifest.json`.
enum Sample {
    @MainActor static func account() -> Account? {
        let words = CommandLine.arguments
        if words.contains("-services") { return nil }
        guard let i = words.firstIndex(of:"-standIn"), i+1 < words.count else { return nil }
        let address = words[i+1]
        let sources = address.split(separator:",").enumerated().map { Source(url:String($1),enabled:true,name:"Add-on \($0+1)") }
        return Account(profile:Profile(profile_index:1,name:"Sample",uses_primary_addons:nil),sources:sources,saved:[],progress:[:],recent:[])
    }
}
#endif
