// SPDX-License-Identifier: GPL-3.0-or-later
#if !targetEnvironment(simulator)
#error("Simulator-only synthetic profile")
#endif
import SwiftUI
import Security
@main struct Seed:App {
    var body: some Scene {
        WindowGroup {
            Text("Preparing synthetic profile").task {
                let apple = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_ts/master.m3u8"
                let profile:[String:Any] = ["profile":["profile_index":1,"name":"Lab"],"sources":[],"saved":[],"progress":[:],"recent":[],
                    "channels":[["name":"Apple Test","url":apple,"enabled":true],["name":"Offline Test","url":"https://fixture.invalid/failure.m3u8","enabled":true]]]
                let fields:[String:Any] = [kSecClass as String:kSecClassGenericPassword,kSecAttrService as String:"Marquee", kSecAttrAccount as String:"current-profile",kSecAttrAccessible as String:kSecAttrAccessibleWhenUnlockedThisDeviceOnly,kSecValueData as String:try! JSONSerialization.data(withJSONObject:profile)]
                let result = SecItemAdd(fields as CFDictionary,nil)
                try! String(result).write(to:URL.documentsDirectory.appending(path:"seed-status"),atomically:true,encoding:.utf8)
            }
        }
    }
}
