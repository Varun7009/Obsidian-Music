# Privacy Policy — Obsidian Music

**Effective Date:** December 30, 2026

This Privacy Policy explains how **Obsidian Music** (repository: [Varun7009/Obsidian-Music](https://github.com/Varun7009/Obsidian-Music)) and its optional **Discord Rich Presence** integration (Application ID `1557456005737226270`) handle your information.

**Summary:** Obsidian Music does **not** operate its own tracking servers, does **not** sell user data, and stores your library, settings, and connected credentials **locally on your device**.

---

## 1. Data Stored Locally on Your Device

Obsidian Music stores the following data strictly on your Android device (using Room Database and app-private `SharedPreferences`):

- Your playlists, liked tracks, listening history, search history, and app preferences.
- Offline downloaded audio files and artwork saved to folders you choose.
- Optional account credentials/tokens you choose to connect (such as YouTube Music, Spotify Canvas, or Discord), stored in app-private storage. **Discord tokens are encrypted locally using Android Keystore (AES-256-GCM).**

This data is **never** uploaded to any Obsidian Music developer server.

---

## 2. Optional Discord Rich Presence Integration

If you explicitly connect your Discord account in **Settings → Social**:

- **What is accessed:** Your basic Discord account profile (user ID, username, display name, and avatar) to display your connected status inside the app.
- **What is sent to Discord:** While Rich Presence is enabled and music is playing, Obsidian Music sends your currently playing track metadata (song title, artist name, album name, playback position/duration, album artwork URL, and an optional YouTube Music link) directly from your device to Discord.
- **What is NOT collected or stored externally:** Obsidian Music does not read your messages, friend lists, servers, or voice channels, and does not send your Discord credentials to any third-party server.
- **How to remove your data:** Tap the disconnect button inside **Settings → Social** at any time to immediately clear your Discord status and permanently delete your stored Discord credentials from your device.

Your interaction with Discord is also governed by [Discord's Privacy Policy](https://discord.com/privacy).

---

## 3. Third-Party Services

When you use streaming, artwork, lyrics, backup, or social features, your device connects directly to those respective third-party services (for example: YouTube/Google, lyrics providers, artwork CDNs, Spotify, or Discord). Those services may process standard network metadata (such as your IP address and request headers) under their own privacy policies:

- [Discord Privacy Policy](https://discord.com/privacy)
- [Google / YouTube Privacy Policy](https://policies.google.com/privacy)
- [Spotify Privacy Policy](https://www.spotify.com/legal/privacy-policy/)

---

## 4. Analytics, Ads, and Tracking

Obsidian Music does **not** include advertising SDKs, data brokers, or cross-app tracking.

---

## 5. Data Retention and Deletion

Because data is stored locally on your device, you control it completely:

- **Disconnect Discord:** Removes your Discord token and stops status updates immediately via **Settings → Social**.
- **Clear app data / Uninstall:** Permanently deletes all local playlists, history, preferences, and stored tokens from your device.

---

## 6. Children's Privacy

Obsidian Music is not directed at children under 13 (or the minimum age required in your jurisdiction to use third-party services such as Discord). We do not knowingly collect personal information from children.

---

## 7. Security

We take reasonable measures to protect locally stored credentials (including Android Keystore AES-256-GCM encryption for Discord tokens). However, no method of electronic storage or transmission over the internet is 100% secure. For security vulnerabilities, please review [SECURITY.md](SECURITY.md) instead of opening a public issue.

---

## 8. Changes to This Privacy Policy

This Privacy Policy may be updated as Obsidian Music evolves. Any updates will be published in this repository with a revised Effective Date.

---

## 9. Contact

If you have questions about this Privacy Policy or your data:

- **GitHub Issues:** [github.com/Varun7009/Obsidian-Music/issues](https://github.com/Varun7009/Obsidian-Music/issues)
- **Telegram Community:** [t.me/obsidianmusichelp](https://t.me/obsidianmusichelp)
- **Maintainer:** [@Varun7009](https://github.com/Varun7009)
