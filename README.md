## Youtube Studio CLI

- reference https://developers.google.com/youtube/data/reference/rest
- CLI tool to manage youtube studio, including upload video, update video info, list videos, list comments, etc.

### Build and run

Requires JDK 25 to build and run from source:

```shell
./gradlew run --args="--help"
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

### Create a standalone app image

Run this on the target operating system:

```shell
./gradlew jpackage
```

The app image is written to `build/jpackage/youtube-studio`. It includes a Java
runtime, so users do not need to install Java. Distribute the image directory
as a ZIP for that operating system. `jpackage` builds for the current platform;
build and distribute separately for each supported OS and architecture.

The CLI currently provides `--help` and `--version`; YouTube commands can be
added as picocli subcommands.