# Tonal

A Pixel-style Android launcher for Android 12 and newer. It has Material You themed icons, icon pack support, widgets, a personal news feed, and Home Assistant light controls built in.

## Download

Get the APK from the [latest release](../../releases/latest). There are two versions, signed with the same key, so you can switch between them without losing your layout:

| File | Google's own feed | Notes |
| --- | --- | --- |
| `Tonal-<version>.apk` | No | A normal locked-down app build. |
| `Tonal-<version>-feed.apk` | Yes | Built as *debuggable*, because the Google app only shows its feed to debuggable third-party launchers. The catch: anyone who has your unlocked phone connected to a computer with USB debugging on can read Tonal's stored data, including your Home Assistant token. |

After installing, set Tonal as your home app: long-press the home screen, open **Home settings**, then tap **Set as default home app**.

## Features

- **Pixel-style home screen:**
  - pages
  - dock
  - date header
  - search bar with mic
  - app drawer with search and suggestions
  - folders
  - drag and drop
- **Themed icons:** Material You icons tinted from your wallpaper, with an optional "theme all apps" mode for apps that don't provide one.
- **Icon packs:** any pack in the standard ADW/Nova `appfilter.xml` format, including calendar icons and iconback/iconmask.
- **Widgets:** a widget picker grouped by app, and widgets you can resize.
- **Pinned shortcuts:** "Add to home screen" from other apps works, for example Google Maps routes or Chrome pages.
- **News feed:** swipe right from the first page. It's Tonal's own page, so it works in every build and doesn't need the Google app.
  - built-in topics, anything you type in (teams, games, places), and any site with an RSS feed
  - orders stories by what you open, "More like this" and "Less like this", all kept on your phone
  - can be switched to Google Discover, which only works in the `-feed` build; see the table above
- **Home Assistant:**
  - a lights panel, opened from the bulb in the search bar or the long-press menu, grouped by area
  - tap a tile to toggle, drag across it for brightness, or long-press it for color temperature and color
  - weather from a `weather.*` entity, shown in the search bar

## Using it

| Gesture | Result |
| --- | --- |
| Swipe up on home | App drawer |
| Swipe right on the first page | News feed |
| Swipe down on home | Notification shade |
| Long-press empty space | Wallpaper, widgets, lights, settings |
| Long-press an app | Shortcuts, app info, remove, or drag to move |
| Drag an app onto another | Create a folder |
| Long-press a widget | Resize, remove, or drag to move |

### Home Assistant

In **Home settings > Home Assistant**, set:

- **Home address:** for example `http://homeassistant.local:8123` or a Tailscale address.
- **Remote address** (optional): for example Nabu Casa or your own domain.
- **Access token:** a long-lived access token. Create one under your Home Assistant profile > Security.

Then tap **Test connection**. Tonal tries the home address first and falls back to the remote one.

Other controls in the same section:

- **Choose lights** picks which lights appear in the panel. LED strip segments are hidden until you choose for yourself.
- **Weather entity** picks the weather shown in the search bar.
- **PC to wake** adds a PC card with a **Wake** button to the top of the panel. Enter one of:
  - an entity that wakes the PC: a `switch.*` (such as a Wake on LAN switch), `button.*`, `input_button.*` or `script.*`
  - the PC's MAC address, which needs `wake_on_lan:` in your Home Assistant configuration
- **PC name** sets the card's title.
- **PC status entity** is optional, for example a ping `binary_sensor`. It shows whether the PC is on; a switch used for waking is read automatically.

The token is stored in the app's private storage. It's only sent to the addresses you enter.

### News feed

Tap the gear on the feed page, or open **Home settings > News feed**:

- **Topics** turns the built-in topics on and off.
- **Follow anything** takes names, places or hobbies separated by commas. Those stories come from Bing News.
- **Your sites** takes website or RSS addresses. For a plain address like `hackaday.com`, Tonal finds the site's feed.
- **Reset recommendations** forgets what the feed has learned and brings back hidden sources.

The feed downloads stories directly from each publisher, with no account and no server in between. It refreshes when you open it, if the stories are more than 30 minutes old.

### If Google's own feed won't open

This is only for **Use the Google app's feed**, which is off by default.

The Google app only shows its feed to one launcher at a time. If another launcher, or a feed companion such as Hyperion's dock, is installed and running, it can take the feed, and Tonal will show a warning under **Home settings > Feed connection**. Close or uninstall the other app, then return to the home screen.

## Building

You need Android Studio, or JDK 17 or newer plus the Android SDK.

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug
./gradlew testDebugUnitTest    # runs on the JVM with Robolectric, no device needed
```

Release builds (`assembleRelease`, `assembleFeed`) are signed with the key described in `~/.tonal/keystore.properties`:

```properties
storeFile=/path/to/your.jks
storePassword=...
keyAlias=...
keyPassword=...
```

You can also pass `-Ptonal.signing=/path/to/keystore.properties`. Without that file, the release builds come out unsigned.

`testiconpack/` is a small icon pack and pin-request tester for checking those features on a device.

## Not included yet

- Notification dots
- Calendar events in the header
- Widgets pinned from inside other apps
- An A-Z scroller in the drawer
- Per-app icon overrides
