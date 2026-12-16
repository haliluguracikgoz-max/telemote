# Google Play screenshots

Taken from the real Android app by the Robolectric + Roborazzi test
`android/app/src/test/kotlin/app/telemote/store/StoreScreenshotTest.kt` (#45), with the Demo TV and stand-in
TVs, an account that subscribes (no free-time banner, no price), in the dark look and in portrait. They are not
part of the normal test run; take them again after a visible change:

```powershell
& android/gw.ps1 -Tag app :app:testDebugUnitTest '-Ptelemote.storeScreenshots' --tests 'app.telemote.store.*'
```

(The property is quoted: PowerShell would split it at its dot.) The test overwrites the files below; review the
diff before committing.

## Layout

`<locale>/<device>/NN_<name>.png`, in the order of the iOS listing (`ios/AppUITests/StoreScreenshotUITests.swift`):

| File | Screen |
| --- | --- |
| `01_remote` | The Demo TV's remote, connected |
| `02_tv-list` | The TV list with three TVs of different brands and the Demo TV |
| `03_pairing` | Pairing while the TV asks to be allowed |
| `04_numberpad` | The number pad (phone only: tablets show it on the remote) |
| `05_source` | The Source list |
| `06_welcome` | The first screen of the first run |
| `07_troubleshooting` | The troubleshooting center |

| Device folder | Size (px) | Play Console slot |
| --- | --- | --- |
| `phone` | 1080 x 1920 | Phone screenshots |
| `tablet-7` | 1206 x 2144 | 7-inch tablet screenshots |
| `tablet-10` | 1602 x 2848 | 10-inch tablet screenshots |

Every file is a 24-bit PNG without alpha, in 9:16, with each side between 320 and 3840 px, as Google Play
requires.

Locale folders follow the listings in `../listings`: `en-US`, `fr-FR`, `es-ES`, `tr-TR` and `ar`. The other
listings use the screenshots of their language: `en-AU`, `en-CA` and `en-GB` those of `en-US`, `es-419` those of
`es-ES`, `fr-CA` those of `fr-FR`. TV names are test data in each language; the addresses are reserved for
documentation (RFC 5737).
