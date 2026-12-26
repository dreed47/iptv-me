# IPTV Me

Watch your own IPTV Manager channels on an Android TV, with control over how
much video is held ready before playback.

| Folder | What it is |
|---|---|
| `app/` | Android TV app (Kotlin, Compose for TV, Media3) |
| `server/` | Settings server and web page (FastAPI in Docker) |

You need your own IPTV Manager and your own provider. This repo contains no
channels, provider addresses or logins.

## Server

See [server/README.md](server/README.md).

## TV app

1. Create `local.properties` (Git ignores it):

   ```properties
   sdk.dir=/path/to/android-sdk
   iptv.server=http://YOUR-IPTV-MANAGER:5102
   ```

2. Build with Java 21:

   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```

## License

MIT. See [LICENSE](LICENSE).
