# Changelog

## [2026.12.05.2] - 2026-12-05
### Added
- **Share to every fitting service:** the share dialog lists all catalog services that can take what is shared – links (Mastodon, Wallabag, linkding, Linkwarden, URL shortener, Pastebin, Password Pusher, QR code), text (Pastebin, Password Pusher, Password Exchange, SkySend, Translate, Multi Translate, QR code, Mastodon), images (Image Upload, Pixelfed), PDFs (PDF Tools, Documenso) and any file (SkySend, Firefox Send, Secure Upload, NowTransfer, Airdrop, Hat.sh, Nextcloud). Grouped into recently used, post, save & read, send and tools, each with the service icon, a short line saying what happens, and a lock for services that need an account; favorites come first within a group.
- **Direct Share:** the recently used services appear directly in Android's share menu ("Pastebin" with the adminForge badge) and open without the app's dialog.
- **Downloads in the in-app browser:** files are saved to the Download folder, with a "Saved" message and an "Open" button. Normal downloads go through Android's download manager with the page's login; files the page creates itself (Firefox Send, SkySend, hat.sh, QR codes, CryptPad, draw.io, Whiteboard, PDF Tools …) are taken over directly, only on adminForge pages and catalog services. Up to 100 MB.

### Changed
- **Shared text is filled in:** instead of only copying it to the clipboard, the app types it into the service's text field (also URL fields, e.g. the URL shortener); Mastodon, linkding and Wallabag get it through their own share address. The clipboard copy stays as a fallback.
- **Notification icon:** the round adminForge logo as a silhouette (letters traced from the logo), tinted in the logo's green.

### Fixed
- Pages with a multi-file picker received no files.

## [2026.12.05] - 2026-12-05
### Added
- **Camera, microphone and location in the in-app browser:** adminForge services can now use them (video calls in OpenTalk/Matrix, the QR scanner, GPS tracks in Wanderer/Dawarich). Only pages on adminforge.de and the hosts of catalog services get them, and only after Android's permission prompt; other pages are still refused. Previously the WebView silently denied every such request.
- **"System language"** is back in the language picker; once a language had been picked there was no way back to following the phone.

### Changed
- **News dates** are shown in the app language and without the time ("27.11.2026" / "Nov 27, 2026") instead of the feed's English RFC date.
- **DNS setup and share dialogs:** entries are spaced and show the hostname/description smaller underneath. The DNS dialog has two side-by-side buttons ("Cancel", "Set up"); the separate dnsforge.de button was dropped, the DNS Resolver card opens the site.
- **Settings:** switches are green when on; in the brand grey "on" and "off" looked almost the same.
- **Status tab icon:** the selected tab showed a warning sign ("!") instead of the filled info icon.
- New screenshots (6) for README and the F-Droid store.

### Fixed
- **Status and News refresh when opened** if the last check failed or is older than a minute. After a start without internet they could show a spinner until the next 10-minute poll.
- **Bottom bar in the in-app browser:** Home goes to the start page (it went back to News after opening an article, or closed the app when the page was opened via sharing); News/Status/Donate reuse the open tab instead of stacking a second one.
- **In-app browser:** videos and calls pause when the page is left, the WebView is released when it closes, and a crashed page renderer closes only that page instead of the whole app.
- **News notifications:** no notification for an article already shown in the app; the unread counter is reset whenever News is opened (not only via the Home tab).
- **Status page** shows "Status currently unknown" instead of "All systems operational" when there is no heartbeat data.
- Accessibility: the ⋮ menu's "Settings" label was English in the German UI. The news badge on the Status tab is capped at "99+". The update dialog no longer shows "(English)" when the version name is missing.

## [2026.12.02.4] - 2026-12-02
### Fixed
- **Icons after an offline start:** if the app was opened without internet, the service icons stayed empty until the list was rendered again (scrolling a search, restarting the app). The start page now watches the network while it is visible and loads the missing icons once a connection with working internet is back (once per new connection; icons already loaded or in flight are not requested again).

## [2026.12.02.3] - 2026-12-02
### Changed
- **Service icons only from adminforge.de:** the bundled catalog and any older cached catalog listed the logos on the WordPress host (backend.adminforge.de). adminforge.de now serves the same `/wp-content/uploads` paths itself, so the app rewrites such logo URLs to adminforge.de and never contacts the WordPress host. The bundled catalog was updated accordingly.

## [2026.12.02.2] - 2026-12-02
### Changed
- **Version = release date:** `YEAR.MONTH.DAY` of the release (`2026.12.02`); further releases on the same day get `.2`, `.3` … appended. The build number (`versionCode`) is date-coded as well, `YYYYMMDDNN` (this release: 2026120202). The menu shows only the version, e.g. "v2026.12.02.2". Updates are compared by build number only, so updating from 1.3.x or 2026.12.x works as usual. (Replaces the short-lived 2026.12.02 build 391.)
- **Instant screen switches:** tapping Home in the bottom bar no longer slides the start page in. Switching tabs closes the previous screen without animation, and on Android 14+ every screen disables its open/close transition.

### Fixed
- News feed: the gzip ETag Apache sends (`"…-gzip"`) is not recognised when sent back, so the feed was downloaded in full on every check; the app now also sends the plain ETag and gets 304 Not Modified while nothing changed.

## [2026.12.1] - 2026-12-02
### Changed
- **New version scheme:** `YEAR.MONTH.n` (superseded the same day by date-based versions, see 2026.12.02). Build number 390.
- **Catalog and news are fetched conditionally:** the app sends the version it already has (`If-None-Match` / `If-Modified-Since`). While nothing changed, the server answers 304 Not Modified without a body, so checks stay cheap and new services or news still appear right away. On errors or while adminforge.de is unreachable, the cached catalog and news stay visible.
- The two duplicate feed downloads in the news poller were merged into one.

## [1.3.16] - 2026-12-02
### Changed
- **Badges match the website:** "adminForge account" in indigo and "High availability" in amber, with the same tinted background and border as on adminforge.de.
- **Language:** until a language is picked in Settings, the app now follows the system language. Previously the system language at first launch was stored for good, so the app never followed a later change of the phone's language.
- **Notifications** (titles, outage/all-clear texts, channel names) are now in the app language instead of always German. The expedited background sync (Android 8–11 shows it as a foreground notification) uses its own silent, minimum-importance channel and only runs when notifications are enabled.
- **Search and icons:** search re-filters after a short pause instead of on every keystroke; icons come from a memory cache and a 4-thread pool (one download per URL) instead of one thread per card per render, and are written to disk atomically.

### Fixed
- Polling continued only as long as no UnifiedPush endpoint was stored; it now always continues while notifications are enabled.
- The app start no longer appends a step to the background polling chain on every launch.
- The first notification after enabling no longer announces an article that was already there.
- Tapping a notification no longer closes the screens that were open.
- Unread-news badge could be counted twice when the background and in-app polls ran at the same time.
- Status: an active search is kept when the data refreshes; switching "Only favorites" updates the badge immediately.
- Update download: no crash if the screen is recreated during the download (dark mode, split screen); file streams are closed on errors.
- "Set up Private DNS" in the menu did nothing on the News, Status, Donate and browser screens; Private DNS is also detected when a VPN is active.
- Launcher shortcut no longer reopens its service when the app is resumed from recents; favorites are deduplicated.
- The in-app browser keeps its page (and a pending shared file) on split screen, foldable or dark-mode changes.
- Menu links no longer crash when no browser is installed; the UnifiedPush distributor dialog is translated.

## [1.3.15] - 2026-12-01
### Added
- **Live service catalog.** The service list is loaded from the website's service API (`adminforge.de/api.php?path=services`) and cached; the bundled copy (a snapshot of the same API, both languages in one file) is only the offline/first-start fallback. New or retired services no longer need an app release. Responses over 2 MB, with fewer than 20 services, or with non-https links are rejected.
- **Service badges** for high availability (⚡), adminForge account (🔐), new, recommended (📢) and services being shut down (⏳), taken from the flags in the website catalog.
- **Private DNS setup.** One tap on the DNS Resolver card (or the menu) offers the dnsforge.de variants (Normal, Clean, Hard, Blank), shows whether one is already active, copies the hostname and opens the network settings (Android 9+). STUN and NTP cards get a button to copy their server addresses.
- **Share target.** Text shared from other apps can be handed to Pastebin, Translate, Password Pusher, SkySend or QR (via the clipboard, marked sensitive on Android 13+); files to SkySend, Send, Secure Upload, NowTransfer, Image Upload (images) or PDF Tools (PDFs), where the service's first file picker receives them directly. Files only go to the chosen service's site; files from this app's own storage are refused.
- **Shortcuts.** Pinned favorites appear when long-pressing the app icon; long-pressing a service card offers more info, open in browser, copy/share link and add to home screen.

### Changed
- New app icon without the dark border.
- Dialogs use white list text and adminForge-coloured buttons (list items were almost black on the dark background).
- Removed Google Translate (Lingva, discontinued) and Bookmark Sync (shuts down 2026-12-20); detail-page links point to the new `/service-…` pages. Pinned favorites are carried over.

## [1.3.14] - 2026-11-30
### Privacy
- **In-app browser blocks web analytics.** Some service pages embed a self-hosted Matomo page-view counter (cookieless). Requests to Matomo/Piwik trackers (`piwik.*`/`matomo.*` hosts, the standard tracker files, and adminforge.de's first-party proxy) are now answered locally with an empty response, so pages shown in the app no longer report visits. Top-level navigation is never blocked.

### Build
- The F-Droid build is now produced reproducibly (built and signed with F-Droid's own tooling), so f-droid.org can verify it against the published APK.

## [1.3.13] - 2026-11-22
### Changed
- **Favorites-only alerts cover a service's full set of checks.** A pinned service used to be matched only to monitors whose URL is on its host, so checks without a public URL (Fluxer's app backend, SimpleX SMP/XFTP relays, DNS-over-TLS/HTTPS, S3 storage) never raised a favorites alert. Monitors in a status group dedicated to that service are now included too. A group counts as dedicated only if all its monitor URLs are on the service's host or its subdomains, so shared groups like "Tools" are never swept in, and the adminforge.de umbrella domain is excluded.

## [1.3.12] - 2026-11-22
### Fixed
- **File uploads and downloads in the in-app browser.** The WebView had no file chooser and no download handler, so upload and file-sharing services (Secure Upload, Image Upload, Send, SkySend, Airdrop, PDF Tools) silently did nothing. Uploads now open the system file picker; http(s) downloads are handed to the system browser.
- **Back in the in-app browser** now goes back a page instead of closing the screen; links navigate natively instead of being re-issued through `loadUrl`, which dropped redirect semantics and duplicated history entries.
- **Enabling notifications in Settings** now schedules background polling immediately; previously it only started on the next cold start.
- **Home in the bottom navigation** reuses the existing home screen instead of stacking a new one on every tap.
- **Status screen search** is guarded against malformed status-page data, which could crash on the next keystroke.
- **"Check for updates"** now works from the Status, News and Donate screens (main build).

### Security
- The updater now also checks the download host after redirects, not only the initial URL (main build).
- The UnifiedPush service is no longer exported, and its endpoint URL is no longer written to the log (main build).

## [1.3.11] - 2026-11-22
### Added
- Feature: Added Fluxer service (a free, open-source alternative to Discord) to Social & Communication.

## [1.3.10] - 2026-10-01
### Added
- Feature: Added Dawarich service (record and visualize your own location history, an alternative to Google Maps Timeline) to Online Services.

## [1.3.9] - 2026-07-27
### Fixed
- **Background polling could silently slow to a crawl.** A single failed news or status fetch used to skip rescheduling the next poll entirely and hand control to WorkManager's own exponential backoff, which can grow the interval to hours. A failed cycle now still reschedules the next attempt at the normal 5-10 minute cadence.
- **Reopening the app could reset the poll timer.** The background chain was rebuilt from scratch (with a fresh 5-minute delay) every time the app cold-started while notifications were enabled, so a user who reopened the app more often than that would never actually let a background poll fire. It now only starts the chain if one isn't already scheduled.
- **Worker self-rescheduling used the wrong WorkManager policy**, cancelling its own currently-running invocation as a side effect (usually harmless, but undefined and made the retry/backoff bookkeeping unreliable).
- **Favorites-only status could overcount.** An outage affecting several checks of the same pinned service (e.g. a mail service's IMAP and SMTP both going down together) was counted as multiple outages instead of one, inflating the badge and notification count beyond what the user actually pinned.

## [1.3.8] - 2026-07-27
### Fixed
- **Unread-news badge stopped updating.** adminforge.de/feed serves a fixed-size window, so once the site had more articles than that window, the feed's length never grew and the old count-based comparison stopped detecting new articles entirely (push notifications were unaffected, they compare differently). It now tracks the newest article's link instead.
- **Bitcoin donate card could crash the app** on a device with no Bitcoin wallet installed; now shows a toast instead, matching the in-app browser's existing handling of unhandled link schemes.
- **Interactive update check could crash** if the screen was closed while the check was still running.
- Removed a donate-page network fetch that ran on every visit but never affected what was displayed (the cards have been static for a while); also drops the now-unused Jsoup dependency.

### Security
- The in-app updater now only downloads from git.adminforge.de, regardless of what a `version.json` might specify - defense in depth alongside the existing signature check.

### Changed
- News and status network requests now time out instead of blocking indefinitely.

## [1.3.7] - 2026-07-27
### Fixed
- **Favorites-only status ordering bug.** Right after enabling the setting (or on a fresh install), the offline count could briefly use the previous poll's data instead of the one just fetched, so a real outage wasn't reflected until the next cycle.
- **False all-clear notification.** Enabling favorites-only with no pinned service (or none that resolve to a monitor) made the offline count permanently read 0, which could fire an "all clear" notification while an outage was still ongoing. It now falls back to the unrestricted count in that case.
- **Status screen crash risk.** An unexpected shape in the status-page response could crash the screen while typing in its search box; the favorites lookup that could throw is now guarded and computed once per refresh instead of on every keystroke.

## [1.3.6] - 2026-07-27
### Added
- **Favorites-only notifications.** New optional setting (off by default) to only get push notifications and see the status badge for outages of pinned favorite services, instead of every service on the status page.

## [1.3.5] - 2026-07-27
### Security
- **Signing key updated.** Releases are now signed with the current key for Android 13+ and, via an APK Signature Scheme v3.1 lineage, with the previous key for Android 7-12, so existing installs keep updating. Signing credentials moved from the build script into `local.properties`.
- **Updater stages the APK in internal storage.** On Android 7-9 any app holding a storage permission could overwrite the downloaded file between download and install.
- **Reduced permissions.** Dropped SCHEDULE_EXACT_ALARM, USE_EXACT_ALARM and WRITE_EXTERNAL_STORAGE, none of which were used. The F-Droid build additionally drops REQUEST_INSTALL_PACKAGES and FOREGROUND_SERVICE_REMOTE_MESSAGING.
- **Restricted link handling.** Pages in the in-app browser may now only hand a known set of URL schemes to other apps instead of any scheme they choose.

### Fixed
- Service icons are only cached once they decode as an image, so an HTML error page served with HTTP 200 no longer leaves an icon permanently blank.
- Icon and update downloads now use connect/read timeouts instead of blocking indefinitely.
- Icon cache keys no longer derive a file extension from the URL, which produced an invalid path for extensionless icon links.

## [1.3.4] - 2026-07-25
### Added
- Feature: Added giebelWORKSPACE service (fully managed digital workplace: files, email, office, chat & video calls) to Online Services.

## [1.3.3] - 2026-07-24
### Fixed
- Fix: Service icons now refresh after the backend.adminforge.de migration. The icon cache was keyed only by filename, so updated users kept seeing the old cached logos even though the URL changed. The cache is now keyed by the full icon URL and cleared once on update.

## [1.3.2] - 2026-07-21
### Added
- Feature: Added asciinema service (record, stream & share terminal sessions) to Büro & Produktivität.
### Fixed
- Fix: Migrated all service icon URLs to backend.adminforge.de after the wp-content move; icons were previously broken (404).

## [1.2.9] - 2026-04-29
### Added
- Feature: Added FediSuite service to Soziales & Kommunikation.
- Feature: Added Mini QR Code Generator service to Büro & Produktivität.
### Changed
- Refactor: Removed unused info_link field from all services to optimize app performance.

## [1.2.8] - 2026-04-28
### Removed
- Removed: Kategorie "Alternative Frontends" nun komplett aus der App entfernt.

## [1.2.7] - 2026-04-19
### Added
- Feature: Added adminForge Mail service to Soziales & Kommunikation.

## [1.2.6] - 2026-04-05
### Removed
- Removed: Kategorie "Alternative Frontends" mit 6 Diensten von der Startseite entfernt.

## [1.2.5] - 2026-03-28
### Added
- Feature: Added DeltaChat (Relay) service to Soziales & Kommunikation.
