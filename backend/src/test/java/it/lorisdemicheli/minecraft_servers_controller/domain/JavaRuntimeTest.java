package it.lorisdemicheli.minecraft_servers_controller.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JavaRuntimeTest {

  @Test
  void javaTagFollowsTheMinecraftVersion() {
    assertEquals(Optional.of("java8"), JavaRuntime.tagFor("1.12.2"));
    assertEquals(Optional.of("java8"), JavaRuntime.tagFor("1.16.5"));
    assertEquals(Optional.of("java17"), JavaRuntime.tagFor("1.17.1"));
    assertEquals(Optional.of("java17"), JavaRuntime.tagFor("1.20.4"));
    assertEquals(Optional.of("java21"), JavaRuntime.tagFor("1.20.5"));
    assertEquals(Optional.of("java21"), JavaRuntime.tagFor("1.21.1"));
    assertEquals(Optional.of("java25"), JavaRuntime.tagFor("26.1"));
    assertEquals(Optional.empty(), JavaRuntime.tagFor("LATEST"));
    assertEquals(Optional.empty(), JavaRuntime.tagFor("24w14a"));
    assertEquals(Optional.empty(), JavaRuntime.tagFor(null));
  }

  @Test
  void imageGetsTheTagUnlessTheOperatorSetOne() {
    assertEquals("itzg/minecraft-server:java21",
        JavaRuntime.image("itzg/minecraft-server", "1.21.1", true));
    assertEquals("itzg/minecraft-server:java21", // modpack of unknown version
        JavaRuntime.image("itzg/minecraft-server", null, true));
    assertEquals("itzg/minecraft-server", // vanilla LATEST: the image's own default
        JavaRuntime.image("itzg/minecraft-server", "LATEST", false));
    assertEquals("registry:5000/itzg/minecraft-server:java17",
        JavaRuntime.image("registry:5000/itzg/minecraft-server", "1.20.1", false));
    assertEquals("itzg/minecraft-server:java25",
        JavaRuntime.image("itzg/minecraft-server:java25", "1.21.1", false));
  }

  @Test
  void highestMinecraftReleaseOfAFile() {
    assertEquals("1.21.1",
        JavaRuntime.minecraftVersionOf(List.of("NeoForge", "1.21", "1.21.1", "Java 21")));
    assertNull(JavaRuntime.minecraftVersionOf(List.of("NeoForge")));
    assertNull(JavaRuntime.minecraftVersionOf(null));
  }
}
