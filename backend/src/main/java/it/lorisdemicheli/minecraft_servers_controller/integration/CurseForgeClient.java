package it.lorisdemicheli.minecraft_servers_controller.integration;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.stereotype.Component;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerOptions;
import it.lorisdemicheli.minecraft_servers_controller.exception.ConflictException;
import it.lorisdemicheli.minecraft_servers_controller.exception.InvalidRequestException;
import it.lorisdemicheli.minecraft_servers_controller.exception.ResourceNotFoundException;
import it.lorisdemicheli.minecraft_servers_controller.exception.ServerException;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Modpack search on CurseForge done by the controller, so that the API key stays on the server
 * (it used to be compiled into the web console, i.e. public).
 */
@Slf4j
@Component
public class CurseForgeClient {

  private static final int MINECRAFT_GAME_ID = 432;
  private static final int MODPACK_CLASS_ID = 4471;
  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  public record Modpack(long id, String name, String summary, String logoUrl, long downloadCount,
      String websiteUrl) {
  }

  /** A mod of a modpack release, as CurseForge shows it: no ids needed by who reads it. */
  public record ModpackMod(long id, String slug, String name, String summary, String logoUrl,
      List<String> authors, String websiteUrl) {
  }

  private static final int MAX_MODPACK_BYTES = 1024 * 1024 * 1024;
  private static final int MAX_MANIFEST_BYTES = 8 * 1024 * 1024;
  private static final int MAX_CACHED_MODPACKS = 20;
  private static final int MODS_PER_REQUEST = 200;

  /** The mods of a release never change: asked once, kept (the most recent ones). */
  private final Map<String, List<ModpackMod>> modsCache =
      java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<ModpackMod>> eldest) {
          return size() > MAX_CACHED_MODPACKS;
        }
      });

  private final MinecraftServerOptions options;
  private final ObjectMapper mapper;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();

  public CurseForgeClient(MinecraftServerOptions options, ObjectMapper mapper) {
    this.options = options;
    this.mapper = mapper;
  }

  public boolean enabled() {
    String key = options.getCurseForgeApiKey();
    return key != null && !key.isBlank();
  }

  /** A release of a modpack: its {@code id} is what {@code CF_FILE_ID} wants. */
  public record ModpackFile(long id, String displayName, String fileName, String fileDate,
      List<String> gameVersions, String releaseType) {
  }

  private static final Pattern SLUG = Pattern.compile("[A-Za-z0-9_-]{1,100}");
  private static final int MAX_FILES = 50;

  public List<Modpack> searchModpacks(String query) {
    if (query == null || query.isBlank() || query.length() > 100) {
      throw new InvalidRequestException("query is required (max 100 characters)");
    }
    JsonNode body = get("/v1/mods/search?gameId=" + MINECRAFT_GAME_ID + "&classId="
        + MODPACK_CLASS_ID + "&pageSize=12&searchFilter="
        + URLEncoder.encode(query.strip(), StandardCharsets.UTF_8), "search");
    List<Modpack> result = new ArrayList<>();
    for (JsonNode hit : body.path("data")) {
      result.add(new Modpack(hit.path("id").asLong(), hit.path("name").asString(),
          hit.path("summary").asString(), text(hit.path("logo").path("url")),
          hit.path("downloadCount").asLong(), text(hit.path("links").path("websiteUrl"))));
    }
    return result;
  }

  /**
   * The releases of a modpack, newest first, found by the slug of its CurseForge page. Server
   * packs are left out: {@code CF_FILE_ID} wants the modpack file itself.
   */
  public List<ModpackFile> listFiles(String slug) {
    if (slug == null || !SLUG.matcher(slug).matches()) {
      throw new InvalidRequestException("slug is not valid");
    }
    long modId = findModpackId(slug);
    JsonNode body = get("/v1/mods/" + modId + "/files?pageSize=" + MAX_FILES, "files");
    List<ModpackFile> files = new ArrayList<>();
    for (JsonNode file : body.path("data")) {
      if (file.path("isServerPack").asBoolean(false)) {
        continue;
      }
      List<String> versions = new ArrayList<>();
      for (JsonNode version : file.path("gameVersions")) {
        versions.add(version.asString());
      }
      files.add(new ModpackFile(file.path("id").asLong(), file.path("displayName").asString(),
          file.path("fileName").asString(), text(file.path("fileDate")), versions,
          releaseType(file.path("releaseType").asInt())));
    }
    // ISO dates sort as text
    files.sort(Comparator.comparing((ModpackFile f) -> f.fileDate() == null ? "" : f.fileDate())
        .reversed());
    return files;
  }

  /**
   * The mods of one release of a modpack, by name. CurseForge's API has no such list: it is the
   * {@code manifest.json} inside the release's zip, whose project ids are then described by the
   * API (name, logo, authors).
   *
   * @throws ConflictException when the release cannot be read (no manifest, download not allowed)
   */
  public List<ModpackMod> listMods(String slug, long fileId) {
    if (slug == null || !SLUG.matcher(slug).matches()) {
      throw new InvalidRequestException("slug is not valid");
    }
    if (fileId <= 0) {
      throw new InvalidRequestException("fileId is not valid");
    }
    String key = slug.toLowerCase(java.util.Locale.ROOT) + ":" + fileId;
    List<ModpackMod> cached = modsCache.get(key);
    if (cached != null) {
      return cached;
    }
    long modId = findModpackId(slug);
    JsonNode info = get("/v1/mods/" + modId + "/files/" + fileId, "file");
    if (info.path("data").path("id").asLong() != fileId) {
      throw new ResourceNotFoundException("Release " + fileId + " not found for " + slug);
    }
    String downloadUrl = text(get("/v1/mods/" + modId + "/files/" + fileId + "/download-url",
        "download url").path("data"));
    if (downloadUrl == null || downloadUrl.isBlank()) {
      downloadUrl = text(info.path("data").path("downloadUrl"));
    }
    if (downloadUrl == null || downloadUrl.isBlank()) {
      throw new ConflictException("CurseForge does not allow downloading this release");
    }
    List<Long> projectIds = readManifestProjects(downloadUrl);
    List<ModpackMod> mods = describe(projectIds);
    modsCache.put(key, mods);
    return mods;
  }

  /** Project ids listed by {@code manifest.json}, read while the zip is streamed. */
  private List<Long> readManifestProjects(String downloadUrl) {
    URI uri = URI.create(downloadUrl);
    if (!allowedDownloadHost(uri)) {
      throw new ServerException("Unexpected download address from CurseForge");
    }
    HttpClient downloader = HttpClient.newBuilder().connectTimeout(TIMEOUT)
        .followRedirects(HttpClient.Redirect.NORMAL).build();
    HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5)).GET().build();
    try {
      HttpResponse<InputStream> response =
          downloader.send(request, HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream body = response.body()) {
        if (response.statusCode() != 200) {
          throw new ServerException("CurseForge download failed (" + response.statusCode() + ")");
        }
        return manifestProjects(body);
      }
    } catch (IOException e) {
      log.warn("Download of the modpack failed: {}", e.getMessage());
      throw new ServerException("CurseForge is not reachable", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ServerException("Interrupted", e);
    }
  }

  private boolean allowedDownloadHost(URI uri) {
    String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
    String apiHost = URI.create(options.getCurseForgeApiUrl()).getHost();
    boolean cdn = host.equals("forgecdn.net") || host.endsWith(".forgecdn.net")
        || host.equals("curseforge.com") || host.endsWith(".curseforge.com");
    return ("https".equals(uri.getScheme()) && cdn)
        || (apiHost != null && apiHost.equalsIgnoreCase(host)
            && uri.getScheme().equals(URI.create(options.getCurseForgeApiUrl()).getScheme()));
  }

  private List<Long> manifestProjects(InputStream zip) throws IOException {
    long read = 0;
    try (ZipInputStream entries = new ZipInputStream(zip)) {
      ZipEntry entry;
      while ((entry = entries.getNextEntry()) != null) {
        if (entry.getName().equals("manifest.json")) {
          byte[] content = entries.readNBytes(MAX_MANIFEST_BYTES + 1);
          if (content.length > MAX_MANIFEST_BYTES) {
            throw new ConflictException("The modpack manifest is too large");
          }
          List<Long> ids = new ArrayList<>();
          for (JsonNode file : mapper.readTree(content).path("files")) {
            long id = file.path("projectID").asLong();
            if (id > 0 && !ids.contains(id)) {
              ids.add(id);
            }
          }
          return ids;
        }
        // skipped by the next getNextEntry(); counted to not read a bomb without end
        read += Math.max(entry.getCompressedSize(), 0);
        if (read > MAX_MODPACK_BYTES) {
          break;
        }
      }
    }
    throw new ConflictException("This modpack release has no mod list (manifest.json)");
  }

  /** Name, logo and authors of the projects, asked in blocks. */
  private List<ModpackMod> describe(List<Long> projectIds) {
    List<ModpackMod> mods = new ArrayList<>();
    for (int from = 0; from < projectIds.size(); from += MODS_PER_REQUEST) {
      List<Long> block = projectIds.subList(from, Math.min(from + MODS_PER_REQUEST, projectIds.size()));
      JsonNode body = post("/v1/mods", "{\"modIds\":" + block + "}", "mods");
      for (JsonNode mod : body.path("data")) {
        List<String> authors = new ArrayList<>();
        for (JsonNode author : mod.path("authors")) {
          authors.add(author.path("name").asString());
        }
        mods.add(new ModpackMod(mod.path("id").asLong(), mod.path("slug").asString(),
            mod.path("name").asString(), mod.path("summary").asString(),
            text(mod.path("logo").path("thumbnailUrl")) != null
                ? text(mod.path("logo").path("thumbnailUrl")) : text(mod.path("logo").path("url")),
            authors, text(mod.path("links").path("websiteUrl"))));
      }
    }
    mods.sort(Comparator.comparing((ModpackMod m) -> m.name().toLowerCase(java.util.Locale.ROOT)));
    return mods;
  }

  private long findModpackId(String slug) {
    JsonNode body = get("/v1/mods/search?gameId=" + MINECRAFT_GAME_ID + "&classId="
        + MODPACK_CLASS_ID + "&slug=" + URLEncoder.encode(slug, StandardCharsets.UTF_8), "search");
    for (JsonNode hit : body.path("data")) {
      if (slug.equalsIgnoreCase(hit.path("slug").asString())) {
        return hit.path("id").asLong();
      }
    }
    throw new ResourceNotFoundException("Modpack " + slug + " not found on CurseForge");
  }

  private static String releaseType(int type) {
    return switch (type) {
      case 1 -> "RELEASE";
      case 2 -> "BETA";
      case 3 -> "ALPHA";
      default -> "UNKNOWN";
    };
  }

  /** GET on the CurseForge API with the server-side key; the answer's JSON. */
  private JsonNode get(String pathAndQuery, String what) {
    return send(request(pathAndQuery).GET().build(), what);
  }

  private JsonNode post(String path, String json, String what) {
    return send(request(path).header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(json)).build(), what);
  }

  private HttpRequest.Builder request(String pathAndQuery) {
    if (!enabled()) {
      throw new ConflictException("The CurseForge API key is not configured on the server");
    }
    return HttpRequest.newBuilder(URI.create(options.getCurseForgeApiUrl() + pathAndQuery))
        .timeout(TIMEOUT).header("x-api-key", options.getCurseForgeApiKey())
        .header("Accept", "application/json");
  }

  private JsonNode send(HttpRequest request, String what) {
    HttpResponse<String> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (java.io.IOException e) {
      log.warn("CurseForge {} failed: {}", what, e.getMessage());
      throw new ServerException("CurseForge is not reachable", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ServerException("Interrupted", e);
    }
    if (response.statusCode() == 401 || response.statusCode() == 403) {
      log.error("CurseForge refused the configured API key ({})", response.statusCode());
      throw new ServerException("The CurseForge API key was refused");
    }
    if (response.statusCode() != 200) {
      log.warn("CurseForge {} answered {}", what, response.statusCode());
      throw new ServerException("CurseForge " + what + " failed (" + response.statusCode() + ")");
    }
    return mapper.readTree(response.body());
  }

  private static String text(JsonNode node) {
    return node.isMissingNode() || node.isNull() ? null : node.asString();
  }
}
