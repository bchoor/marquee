# Play Console answers

Ready-to-paste answers for the forms in Play Console under Policy > App content.
These were checked against Google's help pages on 2026-11-26: Data safety (answer 10787469), graphic assets (9866151) and testing requirements (14151465).

## App access

The Play build opens without any sign-in. A Stremio account is optional (Settings > Account & app), so choose **All functionality in my app is available without any access restrictions**. No reviewer account is needed.

If Console offers a field for instructions, paste this:

> Marquee comes empty and plays what the user connects. To try playback, open Settings > Local library > Channel playlist and paste https://marquee.icaruslab.dev/demo.m3u. It lists two open films from the Blender Foundation (Big Buck Bunny, Tears of Steel) and Apple's test stream. Then open Live TV from the side menu and pick a channel.

## Ads

**No**, the app contains no ads.

## Content rating (IARC questionnaire)

- **Category:** All other app types.
- **Violence, sex, language, drugs, gambling:** No to each. Marquee ships no content of its own.
- **Users interact or exchange content:** No. There's no chat, no sharing and no accounts.
- **Shares the user's location:** No.
- **Digital purchases:** No.
- **Unrestricted internet or web browser:** No.

**Expected result:** the lowest rating (Everyone / PEGI 3). The questionnaire decides this, so it isn't confirmed until it's submitted.

## Target audience and content

- **Target age:** 18 and over only.
- **Appeals to children:** No.

Choosing 18+ keeps the app out of the Families policy, because it plays whatever the user connects.

## News app

No.

## Data safety

Google defines collection as "transmitting data from your app off a user's device". That holds even when the data goes to a third party rather than to the developer. Marquee does send a few things off the TV to services the user connects. So the safe answer is to declare those things as collected but not shared.

Sharing them is covered by the exception for "a specific user-initiated action, where the user reasonably expects the data to be shared". The developer receives nothing.

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | Yes |
| Is all of the user data collected by your app encrypted in transit? | No. A home media server can be plain HTTP. |
| Do you provide a way for users to request that their data is deleted? | Yes. Sign out in Settings, or clear Marquee's data. There's no developer-side account. |

Data types to declare, all marked **collected, not shared, optional, for app functionality only**:

| Data type | What it is |
|---|---|
| Personal info > User IDs | The Emby user name, or the Trakt account, when the user signs in to that service |
| App activity > Other actions | Watch progress sent to the user's own Emby server, and to Trakt if it's connected |
| App activity > App interactions | Search text sent to TMDB and to the user's media server |

Not collected: location, contacts, financial info, health, messages, photos, files, audio, calendar, device IDs, crash logs, diagnostics.

The privacy policy at https://marquee.icaruslab.dev/privacy already covers this. It says the developer receives nothing, and that data goes only to the services the user connects.

## Government apps, financial features, health

No to each.

## Release setup

- **Countries:** all.
- **Devices:** Android TV only. The Play build marks leanback as required, so phones and tablets aren't offered it.
- **App signing:** Play App Signing with Marquee's existing key, so sideloaded copies and Play updates install over each other. In Console choose "Use a different key / Export and upload a key from Java keystore". Google's PEPK tool then encrypts the existing key with Google's public key. A CI job can run PEPK from the repository secrets once the maintainer pastes the encryption key that Console shows.
- **New personal developer account:** a closed test with at least 12 testers, opted in for 14 days in a row, is required before production access. Google reviews that application in "seven days or less".
