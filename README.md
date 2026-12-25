# Inline for Android

Shows your waiting room in your app while there is a line, and lets people through when there isn't. Android 7 and newer, no other libraries.

## Install it

It is on Maven Central. In your app's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("app.useinline:inline:0.1.0")
}
```

## Use it

```kotlin
val room = InlineRoom(context, "your room's ID")

fun checkOut() {
    val response = api.post("/checkout", headers = room.headers)
    if (room.mustWait(response.status, response.body)) {
        room.enter(activity) { entry ->
            when (entry) {
                is Entry.LetIn -> checkOut()
                Entry.Closed -> {}       // they keep their place
                Entry.Unavailable -> {}  // only with WhenDown.HOLD
            }
        }
    }
}
```

- `room.headers` holds the pass, or says that there is none. Send it with every request to your protected API.
- Your API needs an [Inline guard](https://useinline.app/docs/snippets), which checks the pass. Without one, the waiting room can be got around.
- **Release your update before you turn the guard on for everyone.** Older versions of your app can't show the waiting room.
- Turning the phone while someone waits rebuilds your activity, and `room.enter` still answers the old one. Keep what happens next in a `ViewModel`, or handle the change yourself with `android:configChanges`.
- `room.enter` can also be called first, before any request. Someone who still has a pass goes straight through.
- `room.forget()` ends the pass early, for example after a purchase.
- `whenDown = WhenDown.HOLD` holds people when the waiting room can't be reached. The standard is to let them in.
- To translate the close button's label, define the string `inline_close`.

Your room's secret and API key never belong in an app.

## Help

Unit tests: `./gradlew :inline:testDebugUnitTest`. The tests that run it against a real waiting room are in our own repository. Tell us about problems at contact@useinline.app.
