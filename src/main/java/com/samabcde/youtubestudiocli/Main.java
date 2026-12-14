package com.samabcde.youtubestudiocli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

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
            subcommands = ListVideosCommand.class)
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
}
