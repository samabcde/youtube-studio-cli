## Youtube Studio CLI

- reference https://developers.google.com/youtube/data/reference/rest
- CLI tool to manage youtube studio, including upload video, update video info, list videos, list comments, etc.

### Build and run

Requires JDK 25 to build and run from source:

```shell
./gradlew run --args="--help"
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

### Setup and authorization

Each user creates their own Google Cloud project so they get their own YouTube
Data API quota (`10,000` units/day by default; a video upload costs `1,600`
units). You do not need to publish or verify the app for personal use.

1. **Create a Google Cloud project**
   - Go to [Google Cloud Console](https://console.cloud.google.com/).
   - Create a new project (or select an existing one).
2. **Enable the YouTube Data API v3**
   - Open **APIs & Services → Library**.
   - Search for **YouTube Data API v3** and click **Enable**.
3. **Configure the OAuth consent screen**
   - Open **Google Auth Platform** (or **APIs & Services → OAuth consent screen**).
   - If prompted, click **Get started**, enter an app name and your email, and
     choose **External** as the audience (keep it in **Testing** mode).
   - Under **Audience** / **Test users**, click **Add users** and add the
     Google account email you will sign in with.
4. **Create a Desktop app OAuth client ID**
   - Open **Clients** (or **APIs & Services → Credentials → Create Credentials → OAuth client ID**).
   - Select **Desktop app** as the application type and give it a name.
   - Click **Create**, then click **Download JSON** to save `client_secret.json`.
5. **Authorize yts**

   ```shell
   yts auth login --client-secrets path/to/client_secret.json
   ```

   When running from source, use
   `./gradlew run --args="auth login --client-secrets path/to/client_secret.json"`
   (or `gradlew.bat` on Windows).

   > Your browser will show an "unverified app" warning because the project is in
   > Testing mode — click **Continue** (or **Advanced → Go to ...**).

6. **Verify it works**

   ```shell
   yts videos list
   yts videos list --limit 50
   yts videos get VIDEO_ID
   yts videos get VIDEO_ID --part snippet,status,statistics
   yts videos get VIDEO_ID --part snippet,statistics --json
   yts playlists list
   ```

**Notes on authorization and tokens:**
- `yts` requests the `youtube` scope, which lets it view and manage videos and
  playlists on your account (including uploading, editing, and deleting). Re-run
  `yts auth login` if you previously authorized with a read-only scope.
- While your Google Cloud project stays in **Testing** mode, Google expires
  refresh tokens after **7 days** — simply re-run `yts auth login` when that
  happens.
- OAuth client configuration and refresh tokens are stored in your OS user
  configuration directory (`%APPDATA%\yts` on Windows, `~/.config/yts` on
  Linux, and `~/Library/Application Support/yts` on macOS). Token files are
  owner-readable/writable on POSIX systems.
- Remove the saved authorization anytime with `yts auth logout`.

### Upload, update, and delete videos

Uploads default to **private** so a new video is not published unexpectedly.
Choose `--privacy unlisted` or `--privacy public` when you intend to change that:

```shell
yts videos upload --file "path/to/video.mp4" --title "Video title" \
  --description "Video description" --tag tutorial --tag demo
yts videos upload --file "path/to/video.mp4" --title "Public video" --privacy public
```

The default category is `22` (People & Blogs), `--default-language` defaults
to `en`, `--self-declared-made-for-kids` defaults to `false`, and
`--has-paid-product-placement` defaults to `false`. Subscribers are notified by
default; add `--no-notify-subscribers` to suppress the notification.

Additional optional fields (kebab-case matching YouTube Data API v3 names) are
omitted on upload unless specified, and preserved on update unless specified:

- Snippet: `--category-id`, `--default-language`, `--default-audio-language`,
  `--description-file <path>`
- Status: `--publish-at <iso-8601>` (requires `--privacy private`),
  `--self-declared-made-for-kids[=true|false]`,
  `--contains-synthetic-media[=true|false]`,
  `--license youtube|creativeCommon`,
  `--embeddable[=true|false]`,
  `--public-stats-viewable[=true|false]`
- Other parts: `--recording-date <iso-8601>`,
  `--has-paid-product-placement[=true|false]`,
  `--localizations <json-file>`
- Attachments (separate API calls): `--thumbnail <path>`,
  `--playlist-id <id>` (repeatable or comma-separated),
  `--caption <path>` (with `--caption-language` and `--caption-name`)

List your playlists to find playlist IDs for `--playlist-id`:

```shell
yts playlists list
yts playlists list --limit 50
```

#### Chapters template for `--description-file`

YouTube automatically creates chapters when the first timestamp is `00:00`,
there are at least 3 timestamps in ascending order, and each chapter is at least
10 seconds long:

```text
Short summary of what this video is about.

Chapters:
00:00 Intro
00:45 Topic 1
03:20 Topic 2
07:10 Wrap-up

Links:
- Resource: https://example.com
```

Update only the metadata you specify; existing title, description, tags,
category, and privacy settings are otherwise preserved:

```shell
yts videos update VIDEO_ID --title "Updated title"
yts videos update VIDEO_ID --description-file description.txt --thumbnail thumb.png
yts videos update VIDEO_ID --tag tutorial --tag updated
yts videos update VIDEO_ID --clear-tags
yts videos update VIDEO_ID --playlist-id PLAYLIST_ID
```

Deletion is permanent. The command asks you to type the exact video ID before
deleting. For scripts, `--yes` explicitly skips that prompt:

```shell
yts videos delete VIDEO_ID
yts videos delete VIDEO_ID --yes
```

### Create a standalone app image

Run this on the target operating system:

```shell
./gradlew jpackage
```

The app image is written to `build/jpackage/yts`. It includes a Java
runtime, so users do not need to install Java. Distribute the image directory
as a ZIP for that operating system. `jpackage` builds for the current platform;
build and distribute separately for each supported OS and architecture.
On Windows, run `yts.exe` from PowerShell or Command Prompt to see CLI output.
