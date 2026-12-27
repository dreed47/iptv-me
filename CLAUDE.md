# IPTV Me

This project is meant to be public. Treat every commit as public, including its message.

## Before each commit

1. Search the staged diff for home addresses and host names, provider names and addresses,
   logins, keys, email addresses, and names of people in the household. Remove any you find.
2. Use example values in code, tests and docs: `192.168.1.x`, `10.0.0.x`, `provider.test`.
3. Keep personal choices (teams, stations, people, channels) out of the defaults. They belong
   in the settings database.
4. Keep real values in files Git ignores: `local.properties`, `server/.env` and `server/data/`.
5. Don't add logos or artwork that belong to someone else.

## Writing for other people

- Make features work for any provider, tuner, region and household, not only one home.
- When a change adds or alters something people can see, update the README in the same commit.
- Keep the TMDB and JustWatch credit on the settings page and in the README.
- When a feature needs a newer IPTV Manager, say so in the README.

## Tests

Run both, and commit only when both pass.

- App: `./gradlew testDebugUnitTest assembleDebug` (Java 21)
- Server: the command under **Test** in `server/README.md`
