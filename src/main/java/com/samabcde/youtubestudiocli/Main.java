package com.samabcde.youtubestudiocli;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(
        name = "yts",
        description = "Manage your YouTube Studio content.",
        mixinStandardHelpOptions = true,
        versionProvider = Main.VersionProvider.class,
        subcommands = {Main.AuthCommand.class, Main.VideosCommand.class, Main.PlaylistsCommand.class})
public class Main implements Runnable {
    static class VersionProvider implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            String version = Main.class.getPackage().getImplementationVersion();
            return new String[] {"yts " + (version == null || version.isBlank() ? "dev" : version)};
        }
    }
    public static void main(String[] args) {
        CommandLine commandLine = new CommandLine(new Main());
        commandLine.setExecutionExceptionHandler((exception, command, parseResult) -> {
            command.getErr().println("Error: " + exception.getMessage());
            return 1;
        });
        System.exit(commandLine.execute(args));
    }

    @Override
    public void run() {
        CommandLine.usage(this, System.out);
    }

    @Command(name = "auth", description = "Manage YouTube authorization.",
            mixinStandardHelpOptions = true,
            subcommands = {LoginCommand.class, LogoutCommand.class})
    static class AuthCommand implements Runnable {
        @Override
        public void run() {
            CommandLine.usage(this, System.out);
        }
    }

    @Command(name = "login", description = "Authorize access to your YouTube channel.",
            mixinStandardHelpOptions = true)
    static class LoginCommand implements Callable<Integer> {
        @Option(names = "--client-secrets", required = true,
                description = "Path to the OAuth client JSON for a Desktop app.")
        private Path clientSecrets;

        @Override
        public Integer call() throws Exception {
            OAuthService.login(clientSecrets);
            System.out.println("YouTube account authorized.");
            return 0;
        }
    }

    @Command(name = "logout", description = "Revoke and remove saved YouTube authorization.",
            mixinStandardHelpOptions = true)
    static class LogoutCommand implements Callable<Integer> {
        @Override
        public Integer call() throws Exception {
            OAuthService.logout();
            System.out.println("Saved YouTube authorization removed.");
            return 0;
        }
    }

    @Command(name = "videos", description = "Manage videos.",
            mixinStandardHelpOptions = true,
            subcommands = {ListVideosCommand.class, GetVideoCommand.class, UploadVideoCommand.class,
                    UpdateVideoCommand.class, DeleteVideoCommand.class})
    static class VideosCommand implements Runnable {
        @Override
        public void run() {
            CommandLine.usage(this, System.out);
        }
    }

    @Command(name = "list", description = "List videos uploaded to your channels.",
            mixinStandardHelpOptions = true)
    static class ListVideosCommand implements Callable<Integer> {
        @Option(names = {"-n", "--limit"}, defaultValue = "20",
                description = "Maximum number of videos to list (1-500).")
        private int limit;

        @Override
        public Integer call() throws Exception {
            if (limit < 1 || limit > 500) {
                throw new IllegalArgumentException("--limit must be between 1 and 500.");
            }

            var credentials = OAuthService.loadCredentials();
            if (credentials == null) {
                throw new IllegalStateException(
                        "Not authorized. Run `yts auth login --client-secrets <path-to-desktop-client.json>` first.");
            }

            var videos = new YouTubeApi(credentials).listMyUploads(limit);
            if (videos.isEmpty()) {
                System.out.println("No uploaded videos found.");
                return 0;
            }

            System.out.println("CHANNEL\tPUBLISHED\tVIDEO_ID\tTITLE");
            for (YouTubeApi.Video video : videos) {
                System.out.printf("%s\t%s\t%s\t%s%n",
                        clean(video.channelTitle()),
                        clean(video.publishedAt()),
                        clean(video.id()),
                        clean(video.title()));
            }
            return 0;
        }
    }

    @Command(name = "get", description = "Get details for a video.",
            mixinStandardHelpOptions = true)
    static class GetVideoCommand implements Callable<Integer> {
        static final String DEFAULT_PARTS =
                "snippet,status,contentDetails,statistics,recordingDetails,paidProductPlacementDetails,localizations";

        @Parameters(index = "0", paramLabel = "<video-id>", description = "YouTube video ID.")
        private String videoId;

        @Option(names = "--part", split = ",", defaultValue = DEFAULT_PARTS,
                description = "Comma-separated video resource parts (default: ${DEFAULT-VALUE}).")
        private List<String> parts;

        @Option(names = "--json", description = "Print the raw API JSON response.")
        private boolean json;

        @Override
        public Integer call() throws Exception {
            if (videoId.isBlank()) {
                throw new IllegalArgumentException("Video ID cannot be blank.");
            }
            List<String> normalizedParts = parts.stream()
                    .map(String::trim)
                    .filter(part -> !part.isEmpty())
                    .toList();
            if (normalizedParts.isEmpty()) {
                throw new IllegalArgumentException("--part must include at least one non-blank part.");
            }

            JsonNode video = new YouTubeApi(requireCredentials()).getVideo(videoId, normalizedParts);
            if (json) {
                System.out.println(video.toPrettyString());
            } else {
                printVideo(video);
            }
            return 0;
        }

        private static void printVideo(JsonNode video) {
            System.out.println("id: " + video.path("id").asText(""));
            printSection("snippet", video.get("snippet"));
            printSection("status", video.get("status"));
            printSection("contentDetails", video.get("contentDetails"));
            printSection("statistics", video.get("statistics"));
            printSection("recordingDetails", video.get("recordingDetails"));
            printSection("paidProductPlacementDetails", video.get("paidProductPlacementDetails"));
            printSection("localizations", video.get("localizations"));
            // Print any other requested parts (e.g. topicDetails, liveStreamingDetails)
            var fields = video.fields();
            List<String> handled = List.of("kind", "etag", "id", "snippet", "status", "contentDetails",
                    "statistics", "recordingDetails", "paidProductPlacementDetails", "localizations");
            while (fields.hasNext()) {
                var entry = fields.next();
                if (!handled.contains(entry.getKey())) {
                    printSection(entry.getKey(), entry.getValue());
                }
            }
        }

        private static void printSection(String name, JsonNode section) {
            if (section == null || section.isNull() || section.isMissingNode()) {
                return;
            }
            System.out.println();
            System.out.println("[" + name + "]");
            var fields = section.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                JsonNode value = entry.getValue();
                if (value.isTextual()) {
                    System.out.println("  " + entry.getKey() + ": " + value.asText());
                } else if (value.isValueNode()) {
                    System.out.println("  " + entry.getKey() + ": " + value);
                } else if (value.isArray()) {
                    List<String> items = new ArrayList<>();
                    value.forEach(item -> items.add(item.isTextual() ? item.asText() : item.toString()));
                    System.out.println("  " + entry.getKey() + ": " + String.join(", ", items));
                } else {
                    System.out.println("  " + entry.getKey() + ": " + value);
                }
            }
        }
    }

    @Command(name = "playlists", description = "Manage playlists.",
            mixinStandardHelpOptions = true,
            subcommands = {ListPlaylistsCommand.class})
    static class PlaylistsCommand implements Runnable {
        @Override
        public void run() {
            CommandLine.usage(this, System.out);
        }
    }

    @Command(name = "list", description = "List playlists on your channel.",
            mixinStandardHelpOptions = true)
    static class ListPlaylistsCommand implements Callable<Integer> {
        @Option(names = {"-n", "--limit"}, defaultValue = "20",
                description = "Maximum number of playlists to list (1-500).")
        private int limit;

        @Override
        public Integer call() throws Exception {
            if (limit < 1 || limit > 500) {
                throw new IllegalArgumentException("--limit must be between 1 and 500.");
            }
            var playlists = new YouTubeApi(requireCredentials()).listMyPlaylists(limit);
            if (playlists.isEmpty()) {
                System.out.println("No playlists found.");
                return 0;
            }
            System.out.println("PLAYLIST_ID\tITEMS\tTITLE");
            for (YouTubeApi.Playlist playlist : playlists) {
                System.out.printf("%s\t%d\t%s%n",
                        clean(playlist.id()),
                        playlist.itemCount(),
                        clean(playlist.title()));
            }
            return 0;
        }
    }

    @Command(name = "upload", description = "Upload a video file.",
            mixinStandardHelpOptions = true)
    static class UploadVideoCommand implements Callable<Integer> {
        @Option(names = "--file", required = true, paramLabel = "<path>",
                description = "Path to the video file.")
        private Path file;

        @Option(names = "--title", required = true, description = "Video title.")
        private String title;

        @Option(names = "--description", description = "Video description.")
        private String description;

        @Option(names = "--description-file", paramLabel = "<path>",
                description = "Read the video description from a UTF-8 text file.")
        private Path descriptionFile;

        @Option(names = "--category-id", defaultValue = "22",
                description = "YouTube video category ID (default: 22).")
        private String categoryId;

        @Option(names = "--default-language", defaultValue = "en",
                description = "Default language for video metadata (default: en).")
        private String defaultLanguage;

        @Option(names = "--default-audio-language",
                description = "Default language spoken in the video.")
        private String defaultAudioLanguage;

        @Option(names = "--privacy", defaultValue = "private",
                description = "Privacy: private, unlisted, or public (default: private).")
        private String privacy;

        @Option(names = "--publish-at",
                description = "Scheduled publish time in ISO 8601 format (requires --privacy private).")
        private String publishAt;

        @Option(names = "--self-declared-made-for-kids", defaultValue = "false", arity = "0..1",
                description = "Whether the video is made for kids (default: false).")
        private Boolean selfDeclaredMadeForKids;

        @Option(names = "--contains-synthetic-media", arity = "0..1",
                description = "Whether the video contains altered or synthetic media.")
        private Boolean containsSyntheticMedia;

        @Option(names = "--license",
                description = "Video license: youtube or creativeCommon.")
        private String license;

        @Option(names = "--embeddable", arity = "0..1",
                description = "Whether the video can be embedded on another website.")
        private Boolean embeddable;

        @Option(names = "--public-stats-viewable", arity = "0..1",
                description = "Whether extended video statistics are publicly viewable.")
        private Boolean publicStatsViewable;

        @Option(names = "--recording-date",
                description = "Date and time when the video was recorded (ISO 8601).")
        private String recordingDate;

        @Option(names = "--has-paid-product-placement", defaultValue = "false", arity = "0..1",
                description = "Whether the video includes paid product placement (default: false).")
        private Boolean hasPaidProductPlacement;

        @Option(names = "--localizations", paramLabel = "<path>",
                description = "Path to a JSON file mapping language codes to localized title/description.")
        private Path localizationsFile;

        @Option(names = "--tag", split = ",", description = "Video tag; repeat or comma-separate.")
        private List<String> tags = new ArrayList<>();

        @Option(names = "--no-notify-subscribers",
                description = "Do not notify channel subscribers about the upload.")
        private boolean noNotifySubscribers;

        @Option(names = "--thumbnail", paramLabel = "<path>",
                description = "Path to a custom thumbnail image (JPEG or PNG).")
        private Path thumbnail;

        @Option(names = "--playlist-id", split = ",",
                description = "Add the uploaded video to a playlist ID; repeat or comma-separate.")
        private List<String> playlistIds = new ArrayList<>();

        @Option(names = "--caption", paramLabel = "<path>",
                description = "Path to a caption/subtitle file to upload.")
        private Path caption;

        @Option(names = "--caption-language",
                description = "Language code for --caption (default: --default-language).")
        private String captionLanguage;

        @Option(names = "--caption-name", defaultValue = "",
                description = "Track name for --caption.")
        private String captionName;

        @Override
        public Integer call() throws Exception {
            validateVideoMetadata(title, categoryId, privacy);
            validateOptionalFields(license, publishAt, privacy);
            validateReadableNonEmptyFile(file, "Video");
            String resolvedDescription = resolveDescription(description, descriptionFile, "");
            JsonNode localizations = localizationsFile == null
                    ? null : YouTubeApi.readLocalizationsFile(localizationsFile);
            validateAttachments(thumbnail, caption);

            var api = new YouTubeApi(requireCredentials());
            var video = api.uploadVideo(new YouTubeApi.VideoUploadOptions(
                    file,
                    title,
                    resolvedDescription,
                    categoryId,
                    defaultLanguage,
                    defaultAudioLanguage,
                    privacy,
                    publishAt,
                    selfDeclaredMadeForKids,
                    containsSyntheticMedia,
                    license,
                    embeddable,
                    publicStatsViewable,
                    recordingDate,
                    hasPaidProductPlacement,
                    localizations,
                    tags,
                    !noNotifySubscribers));
            System.out.printf("Uploaded video %s: https://youtu.be/%s%n", video.title(), video.id());

            applyAttachments(api, video.id(), thumbnail, playlistIds, caption,
                    captionLanguage == null ? defaultLanguage : captionLanguage, captionName);
            return 0;
        }
    }

    @Command(name = "update", description = "Update a video's metadata.",
            mixinStandardHelpOptions = true)
    static class UpdateVideoCommand implements Callable<Integer> {
        @Parameters(index = "0", paramLabel = "<video-id>", description = "YouTube video ID.")
        private String videoId;

        @Option(names = "--title", description = "New video title.")
        private String title;

        @Option(names = "--description", description = "Replace the video description.")
        private String description;

        @Option(names = "--description-file", paramLabel = "<path>",
                description = "Replace the video description from a UTF-8 text file.")
        private Path descriptionFile;

        @Option(names = "--category-id", description = "YouTube video category ID.")
        private String categoryId;

        @Option(names = "--default-language",
                description = "Default language for video metadata.")
        private String defaultLanguage;

        @Option(names = "--default-audio-language",
                description = "Default language spoken in the video.")
        private String defaultAudioLanguage;

        @Option(names = "--privacy",
                description = "Set privacy: private, unlisted, or public.")
        private String privacy;

        @Option(names = "--publish-at",
                description = "Scheduled publish time in ISO 8601 format (requires private privacy).")
        private String publishAt;

        @Option(names = "--self-declared-made-for-kids", arity = "0..1",
                description = "Whether the video is made for kids.")
        private Boolean selfDeclaredMadeForKids;

        @Option(names = "--contains-synthetic-media", arity = "0..1",
                description = "Whether the video contains altered or synthetic media.")
        private Boolean containsSyntheticMedia;

        @Option(names = "--license",
                description = "Video license: youtube or creativeCommon.")
        private String license;

        @Option(names = "--embeddable", arity = "0..1",
                description = "Whether the video can be embedded on another website.")
        private Boolean embeddable;

        @Option(names = "--public-stats-viewable", arity = "0..1",
                description = "Whether extended video statistics are publicly viewable.")
        private Boolean publicStatsViewable;

        @Option(names = "--recording-date",
                description = "Date and time when the video was recorded (ISO 8601).")
        private String recordingDate;

        @Option(names = "--has-paid-product-placement", arity = "0..1",
                description = "Whether the video includes paid product placement.")
        private Boolean hasPaidProductPlacement;

        @Option(names = "--localizations", paramLabel = "<path>",
                description = "Path to a JSON file mapping language codes to localized title/description.")
        private Path localizationsFile;

        @Option(names = "--tag", split = ",", description = "Replace tags; repeat or comma-separate.")
        private List<String> tags;

        @Option(names = "--clear-tags", description = "Remove all video tags.")
        private boolean clearTags;

        @Option(names = "--thumbnail", paramLabel = "<path>",
                description = "Path to a custom thumbnail image (JPEG or PNG).")
        private Path thumbnail;

        @Option(names = "--playlist-id", split = ",",
                description = "Add the video to a playlist ID; repeat or comma-separate.")
        private List<String> playlistIds = new ArrayList<>();

        @Option(names = "--caption", paramLabel = "<path>",
                description = "Path to a caption/subtitle file to upload.")
        private Path caption;

        @Option(names = "--caption-language", defaultValue = "en",
                description = "Language code for --caption (default: en).")
        private String captionLanguage;

        @Option(names = "--caption-name", defaultValue = "",
                description = "Track name for --caption.")
        private String captionName;

        @Override
        public Integer call() throws Exception {
            if (videoId.isBlank()) {
                throw new IllegalArgumentException("Video ID cannot be blank.");
            }
            if (title != null && title.isBlank()) {
                throw new IllegalArgumentException("--title cannot be blank.");
            }
            if (categoryId != null && !categoryId.matches("\\d+")) {
                throw new IllegalArgumentException("--category-id must be a numeric YouTube category ID.");
            }
            if (privacy != null) {
                validatePrivacy(privacy);
            }
            validateOptionalFields(license, publishAt, privacy);
            if (clearTags && tags != null) {
                throw new IllegalArgumentException("--clear-tags cannot be combined with --tag.");
            }

            String resolvedDescription = resolveDescription(description, descriptionFile, null);
            JsonNode localizations = localizationsFile == null
                    ? null : YouTubeApi.readLocalizationsFile(localizationsFile);
            validateAttachments(thumbnail, caption);

            var updateOptions = new YouTubeApi.VideoUpdateOptions(
                    title,
                    resolvedDescription,
                    categoryId,
                    defaultLanguage,
                    defaultAudioLanguage,
                    tags,
                    clearTags,
                    privacy,
                    publishAt,
                    selfDeclaredMadeForKids,
                    containsSyntheticMedia,
                    license,
                    embeddable,
                    publicStatsViewable,
                    recordingDate,
                    hasPaidProductPlacement,
                    localizations);
            boolean hasAttachments = thumbnail != null || !playlistIds.isEmpty() || caption != null;
            if (!updateOptions.hasVideoResourceUpdates() && !hasAttachments) {
                throw new IllegalArgumentException("Specify at least one field or attachment option to update.");
            }

            var api = new YouTubeApi(requireCredentials());
            if (updateOptions.hasVideoResourceUpdates()) {
                var video = api.updateVideo(videoId, updateOptions);
                System.out.printf("Updated video %s: https://youtu.be/%s%n", video.title(), video.id());
            }
            applyAttachments(api, videoId, thumbnail, playlistIds, caption, captionLanguage, captionName);
            return 0;
        }
    }

    @Command(name = "delete", description = "Permanently delete a video.",
            mixinStandardHelpOptions = true)
    static class DeleteVideoCommand implements Callable<Integer> {
        @Parameters(index = "0", paramLabel = "<video-id>", description = "YouTube video ID.")
        private String videoId;

        @Option(names = "--yes", description = "Skip the confirmation prompt.")
        private boolean yes;

        @Override
        public Integer call() throws Exception {
            if (videoId.isBlank()) {
                throw new IllegalArgumentException("Video ID cannot be blank.");
            }
            if (!yes) {
                java.io.Console console = System.console();
                if (console == null) {
                    throw new IllegalStateException(
                            "Deletion requires an interactive console or explicit confirmation with --yes.");
                }
                String confirmation = console.readLine(
                        "Permanently delete video %s? Type the video ID to confirm: ", videoId);
                if (!videoId.equals(confirmation)) {
                    throw new IllegalStateException("Video ID did not match; nothing was deleted.");
                }
            }

            new YouTubeApi(requireCredentials()).deleteVideo(videoId);
            System.out.printf("Deleted video %s.%n", videoId);
            return 0;
        }
    }

    private static com.google.auth.oauth2.UserCredentials requireCredentials() throws Exception {
        var credentials = OAuthService.loadCredentials();
        if (credentials == null) {
            throw new IllegalStateException(
                    "Not authorized. Run `yts auth login --client-secrets <path-to-desktop-client.json>` first.");
        }
        return credentials;
    }

    private static void validateVideoMetadata(String title, String categoryId, String privacy) {
        if (title.isBlank()) {
            throw new IllegalArgumentException("--title cannot be blank.");
        }
        if (!categoryId.matches("\\d+")) {
            throw new IllegalArgumentException("--category-id must be a numeric YouTube category ID.");
        }
        validatePrivacy(privacy);
    }

    private static void validatePrivacy(String privacy) {
        if (!List.of("private", "unlisted", "public").contains(privacy.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("--privacy must be private, unlisted, or public.");
        }
    }

    private static void validateOptionalFields(String license, String publishAt, String privacy) {
        if (license != null && !List.of("youtube", "creativeCommon").contains(license)) {
            throw new IllegalArgumentException("--license must be youtube or creativeCommon.");
        }
        if (publishAt != null && privacy != null && !"private".equalsIgnoreCase(privacy)) {
            throw new IllegalArgumentException("--publish-at requires --privacy private.");
        }
    }

    private static void validateReadableNonEmptyFile(Path file, String label) throws IOException {
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IllegalArgumentException(label + " file does not exist or is not readable: " + file);
        }
        if (Files.size(file) == 0) {
            throw new IllegalArgumentException(label + " file is empty: " + file);
        }
    }

    private static void validateAttachments(Path thumbnail, Path caption) throws IOException {
        if (thumbnail != null) {
            validateReadableNonEmptyFile(thumbnail, "Thumbnail");
        }
        if (caption != null) {
            validateReadableNonEmptyFile(caption, "Caption");
        }
    }

    private static String resolveDescription(String description, Path descriptionFile, String defaultValue)
            throws IOException {
        if (description != null && descriptionFile != null) {
            throw new IllegalArgumentException("--description cannot be combined with --description-file.");
        }
        if (descriptionFile != null) {
            if (!Files.isRegularFile(descriptionFile) || !Files.isReadable(descriptionFile)) {
                throw new IllegalArgumentException(
                        "Description file does not exist or is not readable: " + descriptionFile);
            }
            return Files.readString(descriptionFile, StandardCharsets.UTF_8);
        }
        return description == null ? defaultValue : description;
    }

    private static void applyAttachments(
            YouTubeApi api,
            String videoId,
            Path thumbnail,
            List<String> playlistIds,
            Path caption,
            String captionLanguage,
            String captionName) throws IOException, InterruptedException {
        if (thumbnail != null) {
            api.setThumbnail(videoId, thumbnail);
            System.out.printf("Set thumbnail for %s.%n", videoId);
        }
        for (String playlistId : playlistIds) {
            if (!playlistId.isBlank()) {
                api.addVideoToPlaylist(playlistId.trim(), videoId);
                System.out.printf("Added %s to playlist %s.%n", videoId, playlistId.trim());
            }
        }
        if (caption != null) {
            api.uploadCaption(videoId, caption, captionLanguage, captionName);
            System.out.printf("Uploaded caption (%s) for %s.%n", captionLanguage, videoId);
        }
    }

    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder cleaned = new StringBuilder(value.length());
        for (char character : value.toCharArray()) {
            cleaned.append(Character.isISOControl(character) ? ' ' : character);
        }
        return cleaned.toString();
    }
}
