# NewGen Launcher

A minimal home screen for Android TV, NVIDIA Shield and Fire TV.

Your favourite apps sit in one row along the bottom. Behind them, trending movie and TV artwork rotates, with the title, rating and a short description. Press Up to watch the trailer behind the UI or open the title in Nuvio. When Spotify or SoundCloud is playing, the track shows up on screen too.

![Home screen](docs/home.jpg)

## Features

**Home screen**
- Full-screen backdrops that slowly drift and crossfade between titles
- Title logo, genres, year, runtime and IMDb rating, laid out like Nuvio's hero
- A thin line by the buttons shows when the next title is due
- Clock and date in the corner

**Apps**
- Favourites row along the bottom, with an All apps grid at the end
- Hold OK on any app to add or remove it from favourites, move it, open App info or uninstall
- Hold OK to hide an app from All apps while keeping its favourite. Use Settings → Hidden apps to show it again.
- Hold OK → Choose banner (16:9) or Choose icon (square) to select a local image. Reset artwork restores the original tile. NewGen saves a small private copy.
- The focused tile glows in its own main colour with a slow breathing pulse

**Movies and shows**
- Press Up for **OPEN** and **TRAILER**; Left and Right there skip between titles
- **OPEN** jumps straight to the title's page in Nuvio
- **TRAILER** plays the YouTube trailer full-screen behind the UI, which then disappears completely. Any button brings it back; Back stops it.

**Music**
- When something is playing, the cover, track, artist and a progress bar show in the top corner
- After the idle timeout (30 seconds by default), the screen switches to a music view: blurred album art, a large cover and progress

**Ambient mode**
- After the idle timeout, the app row fades away, leaving the artwork, title and clock. Any button brings everything back.

**Settings** (the gear tile at the end of the row)

| Setting | Options |
|---|---|
| Show | Movies & TV, Movies only, TV only |
| List | Popular, New, Featured, Top rated all time |
| Genre | Any, or one of the catalogue's genres |
| Change every | 10s, 15s, 30s, 60s |
| Trailers | Manual, Autoplay muted, Autoplay with sound |
| When music plays | Music view, Keep movies |
| Screensaver | Off, 15s, 30s, 1, 2, 5 or 10 minutes. Off still allows manual fullscreen with Up. |
| Animation speed | Fast, Normal, Slow. This leaves the title interval unchanged. |
| Live traffic | Optional connection type and device-wide download/upload Mbps under the date, sampled every two seconds |
| Speed test | Run a Cloudflare ping, download and upload measurement. This can use significant data. Back cancels. |
| Hidden apps | Select apps to show again in All apps |
| Back up / Restore settings | Save or open a NewGen JSON file using the system file picker |
| Updates | Check GitHub for a newer stable release. Select again to open its page if available. |

A backup includes settings, ordered favourites and hidden app IDs. It excludes artwork, caches, system permissions and installed apps. Restore asks before replacing preferences. Apps missing on the destination stay in the saved list and reappear when installed. Save the backup outside NewGen’s app data. File operations require a compatible document picker.

<p>
  <img src="docs/trailer.jpg" width="49%" alt="Trailer playing behind the UI">
  <img src="docs/settings.jpg" width="49%" alt="Settings panel">
</p>
<p>
  <img src="docs/music-view.jpg" width="49%" alt="Music view">
  <img src="docs/ambient.jpg" width="49%" alt="Ambient mode">
</p>

## Install

Download `NewGen-x.y.apk` from the [latest release](../../releases/latest) and sideload it, for example with adb:

```sh
adb connect <tv-ip>:5555
adb install -r NewGen-x.y.apk
```

Builds are debug-signed. If you built your own copy earlier, uninstall it before installing a release.

### Allow the music widget

The now-playing widget reads the TV's media sessions, which needs notification access. Without it the widget simply stays hidden.

```sh
adb shell cmd notification allow_listener com.newgen.launcher/com.newgen.launcher.MediaListenerService
```

### Make it your Home screen

**Android TV / NVIDIA Shield**

```sh
adb shell cmd package set-home-activity com.newgen.launcher/.MainActivity
```

If you've removed other launchers, Android may also just ask which home app to use when you press Home.

**Fire TV**

Fire OS doesn't let another app be the default Home, so NewGen includes an accessibility service that opens NewGen when Amazon's home screen comes up. Turn it on under Settings → Accessibility if it is listed there, or run this helper from the repository in PowerShell after connecting with adb. It preserves the other enabled accessibility services.

```powershell
.\enable-home.ps1 -Device '<tv-ip>:5555'  # replace with your TV address
```

- Holding Home goes to Amazon's home screen instead.
- Fire OS switches the service off when NewGen is updated, so run the helper again after installing a new version.

## Build from source

Needs JDK 17+ and the Android SDK (compileSdk 34). Put your SDK path in `local.properties`:

```properties
sdk.dir=C:/path/to/Android/Sdk
```

Then, with Gradle 9.1 (there is no wrapper in the repo):

```sh
gradle assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`build-install.sh` does the same using the JDK and Gradle 9.1 bundled with a Unity install, which is how the releases are built.

## Notes

- Movie and show data, artwork and logos come from the public [Cinemeta](https://v3-cinemeta.strem.io/manifest.json) catalogue. The last list is cached, so the screen isn't blank offline.
- "Featured" is Cinemeta's own featured list. "Top rated all time" is a curated set of about 150 all-time great movies and series, shuffled each time it loads.
- Some logos come straight from the catalogue and don't always match the title.
- Trailers play through YouTube's embedded player.
- Requires Android 8.0 (API 26) or newer. Tested on an NVIDIA Shield (Android 11) and a Fire TV Stick 4K Max (Fire OS 7).
- NewGen has no analytics and no account. The only network requests are to Cinemeta, the artwork it links to, YouTube when a trailer plays, Cloudflare (speed.cloudflare.com) when you run the speed test, and GitHub when you select Check GitHub. Live traffic reads local counters without a network probe.

Not affiliated with Nuvio, Stremio, Spotify, SoundCloud, NVIDIA or Amazon.

## Licence

MIT. See [LICENSE](LICENSE).
