# NewGen Launcher

A minimal home screen for Android TV, NVIDIA Shield and Fire TV.

Your favourite apps sit in one row along the bottom. Behind them, trending movie and TV artwork rotates, with the title, rating and a short description. Press Up to focus **Open in Nuvio**, then Up again for fullscreen. When Spotify or SoundCloud is playing, the track shows up on screen too.

![Home screen](docs/home.jpg)

## Features

**Home screen**
- Full-screen backdrops that slowly drift and crossfade between titles
- Title logo, genres, year, runtime and IMDb rating, laid out like Nuvio's hero
- A thin line inside **Open in Nuvio** shows when the next title is due
- Clock and date in the corner

**Apps**
- Favourites row along the bottom, with an All apps grid at the end
- Hold OK on any app to add or remove it from favourites, move it, open App info or uninstall
- Hold OK to hide an app from All apps while keeping its favourite. Use Settings → Hidden apps to show it again.
- Hold OK → Choose banner (16:9) or Choose icon (square) to select a local image. Reset artwork restores the original tile. NewGen saves a small private copy.
- The focused tile grows slightly and settles into a soft glow in the app's own colour.

**Movies and shows**
- Press Up from the apps to focus **Open in Nuvio**. OK opens the title's details. Press Up again to hide the controls and browse fullscreen with Left and Right.
- With **Autoplay with sound**, NewGen requests a trailer after four seconds on Home and after 0.4 seconds in fullscreen. Actual playback depends on YouTube and the connection. Left and Right on **Open in Nuvio** switch titles directly. Back stops a preview and restores the **Trailer** action for replay.
- Manual mode keeps **Trailer**. Muted previews offer **Unmute**. A manually started trailer has a **Stop** action.
- If a video fails, NewGen tries up to two alternatives and remembers which worked. The Trailer button disappears when no trailer is available. Removed or blocked videos are skipped for the session. Temporary failures get a two-minute break before another attempt.
- A preview stuck buffering for five seconds advances to the next title. A trailer you started yourself gets 15 seconds to recover, then you can retry it.
- When memory allows, NewGen prepares the next player and artwork ahead of time. Only one player gets a playback request at a time. The artwork fades into the trailer after playback stabilises. YouTube controls its own branding and may still display a title or playback icons.

**Music**
- When something is playing, the cover, track, artist and a progress bar show in the top corner
- After the idle timeout (30 seconds by default), the screen switches to a music view: blurred album art, a large cover and progress

**Ambient mode**
- The idle screensaver and **Up twice** use the same fullscreen view. Left and Right browse titles in catalogue order and restart the interval. Back restores the controls.
- **Total time** keeps the existing **Change every** interval. At 15 seconds that includes loading and buffering. **Playback time** pauses the countdown during those waits. A preview that ends or stalls can move on sooner. Trailers started manually can play to the end.
- Automatic fullscreen playback favours different videos, avoids recent repeats when possible and shuffles after each pass. **All titles** lets you browse every title and falls back to rotating artwork. **Trailers only** skips titles without a playable preview, even while browsing. If only one trailer works, it can finish. Artwork stays on screen while no trailer is available.

**Settings** (the gear tile at the end of the row)

Settings opens on the right. Use Up and Down to move between options and Left and Right to change values. If a verified update is ready, the panel opens on **Install**.

| Setting | Options |
|---|---|
| Show | Movies & TV, Movies only, TV only |
| List | Popular, New, Featured, Top rated all time |
| Genre | Any, or one of the catalogue's genres |
| Change every | 10s, 15s, 30s, 60s. Controls artwork rotation and fullscreen previews. |
| Trailers | Manual, Autoplay muted, Autoplay with sound |
| Fullscreen timer | Total time (default), Playback time |
| Fullscreen titles | All titles (default), Trailers only |
| When music plays | Music view, Keep movies |
| Screensaver | Off, 15s, 30s, 1, 2, 5 or 10 minutes. Off still allows manual fullscreen with Up. |
| Animation speed | Fast, Normal, Slow. This leaves the title interval unchanged. |
| Live traffic | Optional connection type and device-wide download/upload Mbps under the date, sampled every two seconds |
| Speed test | Run a Cloudflare ping, download and upload measurement. This can use significant data. Back cancels. |
| Hidden apps | Select apps to show again in All apps |
| Back up / Restore settings | Save or open a NewGen JSON file using the system file picker |
| Auto updates | Daily by default. Choose Off for manual checks only. |
| Update | Check now, see download progress or install a verified update. |
| Diagnostics | View startup and buffering times, failures, stalls, available memory and connection type. |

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

## Updating NewGen

Install 1.5 or newer once on each TV to enable the updater. While Home is open, NewGen checks for a newer stable [GitHub release](https://github.com/NASTYWORKZ/Newgen-Launcher/releases/latest) once a day. It retries failed checks after an hour. Pushing a commit alone does not trigger an update.

With automatic updates on, NewGen downloads the APK on an unmetered connection. On a metered connection, choose **Download** in settings. Choose **Install** and confirm on the TV. If prompted, allow NewGen to install apps, then select **Install** again. If Fire OS disables the Home override after an update, repeat the Home setup above.

For maintainers, increase both the version name and version code, sign with the existing key and publish a stable release. For example, tag `v1.6` should contain `NewGen-1.6.apk` with version name `1.6`. The updater requires GitHub's SHA-256 digest, a matching file size up to 64 MiB, the same package and signing certificates, and a higher version code.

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
- NewGen has no analytics and no account. Network requests go to Cinemeta, the artwork it links to, YouTube when a trailer is prepared or played, Cloudflare (speed.cloudflare.com) when you run the speed test, and GitHub for automatic or manual update checks and downloads. Live traffic reads local counters without a network probe.
- NewGen remembers up to 128 working YouTube video IDs on the device to choose between trailers. Diagnostics are kept in memory for the current session. Neither is included in a settings backup.

Not affiliated with Nuvio, Stremio, Spotify, SoundCloud, NVIDIA or Amazon.

## Licence

MIT. See [LICENSE](LICENSE).
