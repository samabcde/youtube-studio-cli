package com.samabcde.youtubestudiocli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(
        name = "youtube-studio",
        description = "Manage your YouTube Studio content.",
        mixinStandardHelpOptions = true,
        version = "youtube-studio 1.0.0"
)
public class Main implements Runnable {
    public static void main(String[] args) {
        int exitCode = new CommandLine(new Main()).execute(args);
        System.exit(exitCode);
    }

    @Override
    public void run() {
        CommandLine.usage(this, System.out);
    }
}
