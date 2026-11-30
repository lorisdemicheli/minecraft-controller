package it.lorisdemicheli.minecraft_servers_controller.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which Java a Minecraft version needs, so that every server runs on the matching tag of the itzg
 * image (java8, java17, java21, java25) instead of the moving default, which jumps to a newer Java
 * that older modded versions cannot load.
 */
public final class JavaRuntime {

  /** Tag for modpacks whose Minecraft version is not known: the most common one today. */
  public static final String MODPACK_DEFAULT = "java21";

  private static final Pattern RELEASE = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?$");

  private JavaRuntime() {
  }

  /** The itzg image tag for a Minecraft release ("1.21.1" gives "java21"); empty if not known. */
  public static Optional<String> tagFor(String minecraftVersion) {
    if (minecraftVersion == null) {
      return Optional.empty();
    }
    Matcher m = RELEASE.matcher(minecraftVersion.strip());
    if (!m.matches()) {
      return Optional.empty(); // LATEST, SNAPSHOT, 24w14a ...
    }
    int major = Integer.parseInt(m.group(1));
    int minor = Integer.parseInt(m.group(2));
    int patch = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
    if (major >= 26) {
      return Optional.of("java25");
    }
    if (major != 1) {
      return Optional.empty();
    }
    if (minor > 20 || (minor == 20 && patch >= 5)) {
      return Optional.of("java21");
    }
    if (minor >= 17) {
      return Optional.of("java17");
    }
    return Optional.of("java8");
  }

  /**
   * The server image to run: the configured one, with the Java tag of the Minecraft version. An
   * image that already has a tag (or a digest) is the operator's explicit choice and stays.
   */
  public static String image(String configured, String minecraftVersion, boolean modpack) {
    String name = configured.substring(configured.lastIndexOf('/') + 1);
    if (name.contains(":") || configured.contains("@")) {
      return configured;
    }
    Optional<String> tag = tagFor(minecraftVersion);
    if (tag.isEmpty() && modpack) {
      tag = Optional.of(MODPACK_DEFAULT);
    }
    return tag.map(t -> configured + ":" + t).orElse(configured);
  }

  /** The highest Minecraft release among the game versions of a CurseForge file, or null. */
  public static String minecraftVersionOf(List<String> gameVersions) {
    if (gameVersions == null) {
      return null;
    }
    return gameVersions.stream().filter(v -> v != null && RELEASE.matcher(v).matches())
        .max(Comparator.comparing(JavaRuntime::sortKey)).orElse(null);
  }

  private static long sortKey(String v) {
    Matcher m = RELEASE.matcher(v);
    m.matches();
    return Long.parseLong(m.group(1)) * 1_000_000L + Long.parseLong(m.group(2)) * 1_000L
        + (m.group(3) == null ? 0 : Long.parseLong(m.group(3)));
  }
}
