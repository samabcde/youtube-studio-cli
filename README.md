## Youtube Studio CLI

- reference https://developers.google.com/youtube/data/reference/rest
- CLI tool to manage youtube studio, including upload video, update video info, list videos, list comments, etc.

### Build and run

Requires JDK 25 to build and run from source:

```shell
./gradlew run --args="--help"
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

### List your uploaded videos

1. In [Google Cloud Console](https://console.cloud.google.com/), create a project,
   enable the YouTube Data API v3, and create an OAuth client ID for a **Desktop app**.
2. Download the OAuth client JSON, then authorize yts:

   ```shell
   yts auth login --client-secrets path/to/client_secret.json
   ```

   When running from source, use
   `./gradlew run --args="auth login --client-secrets path/to/client_secret.json"`
   (or `gradlew.bat` on Windows).
3. List the latest uploads:

   ```shell
   yts videos list
   yts videos list --limit 50
   ```

The login opens Google authorization in your browser and requests the
`youtube` scope, which allows yts to view and manage videos on your account,
including uploading, editing, and deleting them. Re-run `yts auth login` to
grant the updated access if you previously authorized with the read-only scope.
OAuth client configuration and refresh tokens are
stored in your OS user configuration directory (`%APPDATA%\yts` on Windows,
`~/.config/yts` on Linux, and `~/Library/Application Support/yts` on macOS).
Token files are owner-readable/writable on POSIX systems and stored under your
user profile on Windows. Remove the saved authorization with `yts auth logout`.
The Google OAuth consent screen may need to be configured and your account added
as a test user while the Google Cloud project is in testing mode.

### Upload, update, and delete videos

Uploads default to **private** so a new video is not published unexpectedly.
Choose `--privacy unlisted` or `--privacy public` when you intend to change that:

```shell
yts videos upload --file "path/to/video.mp4" --title "Video title" \
  --description "Video description" --tag tutorial --tag demo
yts videos upload --file "path/to/video.mp4" --title "Public video" --privacy public
```

The default category is `22` (People & Blogs); set `--category-id` to another
YouTube category ID if needed. Subscribers are notified by default; add
`--no-notify-subscribers` to suppress the notification.

Update only the metadata you specify; existing title, description, tags,
category, and privacy settings are otherwise preserved:

```shell
yts videos update VIDEO_ID --title "Updated title"
yts videos update VIDEO_ID --description "Updated description" --privacy unlisted
yts videos update VIDEO_ID --tag tutorial --tag updated
yts videos update VIDEO_ID --clear-tags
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
