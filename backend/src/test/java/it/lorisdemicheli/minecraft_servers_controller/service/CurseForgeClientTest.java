package it.lorisdemicheli.minecraft_servers_controller.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.sun.net.httpserver.HttpServer;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerOptions;
import it.lorisdemicheli.minecraft_servers_controller.config.TestOptions;
import it.lorisdemicheli.minecraft_servers_controller.exception.ConflictException;
import it.lorisdemicheli.minecraft_servers_controller.exception.InvalidRequestException;
import it.lorisdemicheli.minecraft_servers_controller.exception.ResourceNotFoundException;
import it.lorisdemicheli.minecraft_servers_controller.exception.ServerException;
import it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient;
import tools.jackson.databind.ObjectMapper;

/** Against a local fake of the CurseForge API: no network access. */
class CurseForgeClientTest {

  HttpServer server;
  AtomicReference<String> apiKey = new AtomicReference<>();
  AtomicReference<String> posted = new AtomicReference<>();
  int status = 200;
  MinecraftServerOptions options = TestOptions.valid();

  @BeforeEach
  void setUp() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/v1/mods/search", exchange -> {
      apiKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
      byte[] body = ("{\"data\":[{\"id\":7,\"slug\":\"atm9\",\"name\":\"ATM9\",\"summary\":\"s\",\"downloadCount\":5,"
          + "\"logo\":{\"url\":\"https://x/logo.png\"},\"links\":{\"websiteUrl\":"
          + "\"https://www.curseforge.com/minecraft/modpacks/atm9\"}}]}").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/v1/mods/7/files", exchange -> {
      apiKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
      byte[] body = ("{\"data\":["
          + "{\"id\":11,\"displayName\":\"ATM9-0.2.0\",\"fileName\":\"ATM9-0.2.0.zip\","
          + "\"fileDate\":\"2024-05-01T10:00:00Z\",\"releaseType\":1,"
          + "\"gameVersions\":[\"1.20.1\",\"Forge\"]},"
          + "{\"id\":12,\"displayName\":\"ATM9-0.3.0-beta\",\"fileName\":\"ATM9-0.3.0.zip\","
          + "\"fileDate\":\"2024-06-01T10:00:00Z\",\"releaseType\":2,\"gameVersions\":[\"1.20.1\"]},"
          + "{\"id\":13,\"displayName\":\"Server Pack\",\"fileName\":\"server.zip\","
          + "\"fileDate\":\"2024-06-02T10:00:00Z\",\"releaseType\":1,\"isServerPack\":true,"
          + "\"gameVersions\":[]}]}").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/v1/mods/7/files/11/download-url", exchange -> {
      byte[] body = ("{\"data\":\"http://127.0.0.1:" + server.getAddress().getPort()
          + "/dl/pack.zip\"}").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/v1/mods/7/files/11", exchange -> {
      byte[] body = "{\"data\":{\"id\":11}}".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.createContext("/dl/pack.zip", exchange -> {
      java.io.ByteArrayOutputStream zip = new java.io.ByteArrayOutputStream();
      try (var out = new java.util.zip.ZipOutputStream(zip)) {
        out.putNextEntry(new java.util.zip.ZipEntry("overrides/config/a.toml"));
        out.write("x".getBytes(StandardCharsets.UTF_8));
        out.putNextEntry(new java.util.zip.ZipEntry("manifest.json"));
        out.write(("{\"files\":[{\"projectID\":100,\"fileID\":1},{\"projectID\":200,\"fileID\":2},"
            + "{\"projectID\":100,\"fileID\":3}]}").getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
      exchange.sendResponseHeaders(200, zip.size());
      exchange.getResponseBody().write(zip.toByteArray());
      exchange.close();
    });
    server.createContext("/v1/mods", exchange -> {
      if (!"POST".equals(exchange.getRequestMethod())) {
        exchange.sendResponseHeaders(404, -1);
        exchange.close();
        return;
      }
      posted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = ("{\"data\":["
          + "{\"id\":200,\"slug\":\"zeta\",\"name\":\"Zeta\",\"summary\":\"z\","
          + "\"logo\":{\"thumbnailUrl\":\"https://x/z.png\"},\"authors\":[{\"name\":\"bob\"}]},"
          + "{\"id\":100,\"slug\":\"alpha\",\"name\":\"Alpha\",\"summary\":\"a\","
          + "\"logo\":{\"url\":\"https://x/a.png\"},\"authors\":[]}]}")
          .getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    options.setCurseForgeApiUrl("http://127.0.0.1:" + server.getAddress().getPort());
  }

  @AfterEach
  void tearDown() {
    server.stop(0);
  }

  @Test
  void searchUsesTheServerSideKey() {
    options.setCurseForgeApiKey("server-key");
    var hits = new CurseForgeClient(options, new ObjectMapper()).searchModpacks("all the mods");
    assertEquals(1, hits.size());
    assertEquals("ATM9", hits.get(0).name());
    assertEquals("https://www.curseforge.com/minecraft/modpacks/atm9", hits.get(0).websiteUrl());
    assertEquals("server-key", apiKey.get());
  }

  @Test
  void filesAreNewestFirstWithoutServerPacks() {
    options.setCurseForgeApiKey("server-key");
    var files = new CurseForgeClient(options, new ObjectMapper()).listFiles("atm9");
    assertEquals(2, files.size());
    assertEquals(12, files.get(0).id());
    assertEquals("BETA", files.get(0).releaseType());
    assertEquals(11, files.get(1).id());
    assertEquals(java.util.List.of("1.20.1", "Forge"), files.get(1).gameVersions());
    assertEquals("server-key", apiKey.get());
  }

  @Test
  void filesOfAnUnknownSlugAreNotFound() {
    options.setCurseForgeApiKey("server-key");
    assertThrows(ResourceNotFoundException.class,
        () -> new CurseForgeClient(options, new ObjectMapper()).listFiles("other-pack"));
  }

  @Test
  void filesRefuseOddSlugs() {
    options.setCurseForgeApiKey("server-key");
    var client = new CurseForgeClient(options, new ObjectMapper());
    assertThrows(InvalidRequestException.class, () -> client.listFiles("a/../b"));
    assertThrows(InvalidRequestException.class, () -> client.listFiles("a?x=1"));
  }

  @Test
  void disabledWithoutKey() {
    CurseForgeClient client = new CurseForgeClient(options, new ObjectMapper());
    assertFalse(client.enabled());
    assertThrows(ConflictException.class, () -> client.searchModpacks("x"));
  }

  @Test
  void refusedKeyIsAServerError() {
    options.setCurseForgeApiKey("bad");
    status = 403;
    assertThrows(ServerException.class,
        () -> new CurseForgeClient(options, new ObjectMapper()).searchModpacks("x"));
  }

  @Test
  void modsOfAReleaseAreReadFromItsManifestAndDescribedByName() {
    options.setCurseForgeApiKey("server-key");
    var client = new CurseForgeClient(options, new ObjectMapper());
    var mods = client.listMods("atm9", 11);
    assertEquals(2, mods.size());
    assertEquals("Alpha", mods.get(0).name());
    assertEquals("alpha", mods.get(0).slug());
    assertEquals("https://x/a.png", mods.get(0).logoUrl());
    assertEquals("Zeta", mods.get(1).name());
    assertEquals("https://x/z.png", mods.get(1).logoUrl());
    assertEquals(java.util.List.of("bob"), mods.get(1).authors());
    // project ids once each
    assertEquals("{\"modIds\":[100, 200]}", posted.get());
    // the second time it is not asked again
    posted.set(null);
    assertEquals(2, client.listMods("atm9", 11).size());
    assertEquals(null, posted.get());
  }

  @Test
  void modsRefuseOddInput() {
    options.setCurseForgeApiKey("server-key");
    var client = new CurseForgeClient(options, new ObjectMapper());
    assertThrows(InvalidRequestException.class, () -> client.listMods("a/../b", 11));
    assertThrows(InvalidRequestException.class, () -> client.listMods("atm9", 0));
  }
}
