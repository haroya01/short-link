package com.example.short_link;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmDeployOptionsTest {

  private static final Pattern OPTIONS =
      Pattern.compile("JAVA_TOOL_OPTIONS: \\$\\{JAVA_TOOL_OPTIONS-([^}]*)}");
  private static final String LOG_IN_THE_IMAGE = "file=/app/gc.log";
  private static final String AS_ON_THE_SMALL_SERVER = "-XX:+NeverActAsServerClassMachine";

  @Test
  void aJvmStartsOnG1WithTheOptionsComposePassesAndWritesTheGcLogTheyName(@TempDir Path dir)
      throws IOException, InterruptedException {
    Matcher options = OPTIONS.matcher(Files.readString(Path.of("deploy/docker-compose.yml")));
    assertThat(options.find())
        .as("docker-compose.yml passes JAVA_TOOL_OPTIONS and leaves an empty server value empty")
        .isTrue();
    assertThat(options.group(1)).contains(LOG_IN_THE_IMAGE);
    Path gcLog = dir.resolve("gc.log");
    Path output = dir.resolve("java.out");
    ProcessBuilder java =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                AS_ON_THE_SMALL_SERVER,
                "-version")
            .redirectErrorStream(true)
            .redirectOutput(output.toFile());
    java.environment()
        .put("JAVA_TOOL_OPTIONS", options.group(1).replace(LOG_IN_THE_IMAGE, "file=" + gcLog));

    Process process = java.start();
    boolean exited = process.waitFor(1, TimeUnit.MINUTES);
    if (!exited) {
      process.destroyForcibly();
    }

    assertThat(exited && process.exitValue() == 0)
        .as("java -version exited 0:%n%s", Files.readString(output))
        .isTrue();
    assertThat(gcLog).content().contains("Using G1").contains("Heap Max Capacity");
  }
}
