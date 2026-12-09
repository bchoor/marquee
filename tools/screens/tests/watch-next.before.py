# The "before" build is main's app/: WatchNext.kt is new in this change, so it is removed too (main has no tvprovider)
import os
os.remove("app/src/main/java/dev/icaruslab/marquee/marquee/WatchNext.kt")
