# Player interaction gates

Use the Mac mini with Xcode 27.3, iOS 27.3 simulator runtime, and Homebrew ffmpeg. Run one suite at a time. Never use an existing device or install the fixture app on a phone.

## Clean app

From the checkout of ios/player-touch-ui, fetch the clean candidate into a separate checkout. The runner uses only the specified commit for the application. It records the commit, builds the untouched iOS project and a simulator-only profile seeder separately, and uses a newly created iPhone simulator. The helper adds a synthetic profile with Apple's public HLS demo and a guaranteed invalid example host. It cannot replace an existing profile. The clean app replaces the seeder. The runner checks executable identity before launching through external XCUITest with no launch arguments. The standard simulator build uses no Apple account or paid provisioning.

    export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
    git fetch origin ios/player-touch
    clean=$(mktemp -d)/app
    git worktree add --detach "$clean" 4ce58160b6c5b872713383c46755deaad1fb89b4
    bash ios/CleanChecks/check.sh "$clean"

Inspect Normal.xcresult, normal.log, Marquee-Live-Clean.mp4 and exported attachments. Require restoration to Home, guide navigation, Close during opening and error, successful playback, pause, audio and stats dismissal, paused hide, Close and re-entry in both orientations. Check the continuous screen recording for picture centering and unwanted changes of position. The HLS demo requires Internet access. This suite does not supply any VOD provider.

## Instrumented tests

    bash ios/touch.sh

These tests use a separate synthetic profile, a local MKV through My List and a local HLS recording through Live TV. The simulator-only checkout supplies fixtures and readouts in place of Keychain restoration, add-on lookup and a remote channel. It must never ship. The UI test drives real buttons, taps, presses, swipes and elevated scrubbing. Review both test logs and recordings. Off-center hits must work, inactive areas must never seek or accelerate playback, each intentional skip must move exactly ten seconds away from a boundary, and an elevated 30% drag must move about 23.5 seconds on the 100-second sample. The held speed must restore to 1.25×. Confirm that relaunching the player repeatedly returns to the expected guide or source list.
