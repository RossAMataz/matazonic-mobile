# Security

## Reporting a problem

Please open an [issue](https://github.com/RossAMataz/matazonic-mobile/issues), or for anything sensitive, contact the maintainer through GitHub before posting details publicly.

## How Matazonic Mobile handles your data

- **Navidrome login** (server address, username, password) is kept in the app's private storage on the phone and isn't included in Android's backups. Other apps can't read it, but anyone with root access to the phone could.
- **Navidrome requests** use Subsonic token authentication: a random salt plus an MD5 hash of your password and that salt. The password itself isn't sent with each request. Use an `https://` address when connecting over the internet; plain `http://` is allowed so local addresses work.
- **Audiobookshelf**: only the sign-in tokens the server gives out are stored, never your password.
- **Updates** come only from this repository's GitHub releases, and Android only installs an update signed with the same key as the installed app.

## On your own Wi-Fi

Opening the cast menu looks for Matazonic TVs and DLNA speakers on your network. A TV has to be paired once with a 4-digit code shown on its screen.

DLNA speakers can't sign in, so while you're casting to one the phone fetches the music and passes it on over plain HTTP, at a random address that only lasts for that session. The speaker never sees your login.
