package com.samabcde.youtubestudiocli;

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
        version = "yts 1.0.0",
        subcommands = {Main.AuthCommand.class, Main.VideosCommand.class})
public class Main implements Runnable {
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
            subcommands = {ListVideosCommand.class, UploadVideoCommand.class,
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

    @Command(name = "upload", description = "Upload a video file.",
            mixinStandardHelpOptions = true)
    static class UploadVideoCommand implements Callable<Integer> {
        @Option(names = "--file", required = true, paramLabel = "<path>",
                description = "Path to the video file.")
        private Path file;

        @Option(names = "--title", required = true, description = "Video title.")
        private String title;

        @Option(names = "--description", defaultValue = "",
                description = "Video description.")
        private String description;

        @Option(names = "--category-id", defaultValue = "22",
                description = "YouTube video category ID (default: 22).")
        private String categoryId;

        @Option(names = "--privacy", defaultValue = "private",
                description = "Privacy: private, unlisted, or public (default: private).")
        private String privacy;

        @Option(names = "--tag", split = ",", description = "Video tag; repeat or comma-separate.")
        private List<String> tags = new ArrayList<>();

        @Option(names = "--no-notify-subscribers",
                description = "Do not notify channel subscribers about the upload.")
        private boolean noNotifySubscribers;

        @Override
        public Integer call() throws Exception {
            validateVideoMetadata(title, categoryId, privacy);
            if (!java.nio.file.Files.isRegularFile(file) || !java.nio.file.Files.isReadable(file)) {
                throw new IllegalArgumentException("Video file does not exist or is not readable: " + file);
            }
            if (java.nio.file.Files.size(file) == 0) {
                throw new IllegalArgumentException("Video file is empty: " + file);
            }

            var video = new YouTubeApi(requireCredentials()).uploadVideo(
                    file, title, description, categoryId, privacy, tags, !noNotifySubscribers);
            System.out.printf("Uploaded video %s: https://youtu.be/%s%n", video.title(), video.id());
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

        @Option(names = "--privacy",
                description = "Set privacy: private, unlisted, or public.")
        private String privacy;

        @Option(names = "--tag", split = ",", description = "Replace tags; repeat or comma-separate.")
        private List<String> tags;

        @Option(names = "--clear-tags", description = "Remove all video tags.")
        private boolean clearTags;

        @Override
        public Integer call() throws Exception {
            if (videoId.isBlank()) {
                throw new IllegalArgumentException("Video ID cannot be blank.");
            }
            if (title == null && description == null && privacy == null && tags == null && !clearTags) {
                throw new IllegalArgumentException(
                        "Specify at least one of --title, --description, --privacy, --tag, or --clear-tags.");
            }
            if (title != null && title.isBlank()) {
                throw new IllegalArgumentException("--title cannot be blank.");
            }
            if (privacy != null) {
                validatePrivacy(privacy);
            }
            if (clearTags && tags != null) {
                throw new IllegalArgumentException("--clear-tags cannot be combined with --tag.");
            }

            var video = new YouTubeApi(requireCredentials()).updateVideo(
                    videoId, title, description, tags, clearTags, privacy);
            System.out.printf("Updated video %s: https://youtu.be/%s%n", video.title(), video.id());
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
}
