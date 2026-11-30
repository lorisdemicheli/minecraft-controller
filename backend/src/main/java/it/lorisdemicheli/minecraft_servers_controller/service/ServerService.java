package it.lorisdemicheli.minecraft_servers_controller.service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import io.kubernetes.client.openapi.models.V1StatefulSet;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerOptions;
import it.lorisdemicheli.minecraft_servers_controller.domain.JavaRuntime;
import it.lorisdemicheli.minecraft_servers_controller.domain.ServerInstanceDto;
import it.lorisdemicheli.minecraft_servers_controller.domain.SmartServerTypeDto;
import it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient;
import it.lorisdemicheli.minecraft_servers_controller.exception.ConflictException;
import it.lorisdemicheli.minecraft_servers_controller.exception.InvalidRequestException;
import it.lorisdemicheli.minecraft_servers_controller.storage.ServerNames;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Application rules for servers: validation, reads and mapping between the API's DTOs and the
 * Kubernetes objects. The multi-step operations (create, update, delete, start, stop) are run by
 * {@link ServerLifecycleManager}, which handles locking, rollback and recovery.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ServerService {

  private final KubernetesGateway kubernetes;
  private final ServerManifestFactory factory;
  private final ServerLifecycleManager lifecycle;
  private final MinecraftServerOptions options;
  private final CurseForgeClient curseForge;

  // ---------------------------------------------------------------- CRUD

  public ServerInstanceDto create(ServerInstanceDto dto) {
    validate(dto, true);
    pinCurseForgeRelease(dto, null);
    return toDto(lifecycle.create(dto));
  }

  /**
   * A CurseForge server always runs one specific release. Without a file id the newest release is
   * pinned now (updates keep the release the server already has), so the server never moves to
   * a newer one on its own: changing release is an explicit edit.
   */
  private void pinCurseForgeRelease(ServerInstanceDto dto, ServerInstanceDto current) {
    if (dto.getType() != SmartServerTypeDto.CURSEFORGE) {
      dto.setMinecraftVersion(null); // only meaningful for a pinned CurseForge release
      return;
    }
    boolean samePack = current != null && current.getType() == SmartServerTypeDto.CURSEFORGE
        && java.util.Objects.equals(current.getCurseforgePageUrl(), dto.getCurseforgePageUrl());
    if (isBlank(dto.getCurseforgeFileId()) && samePack
        && !isBlank(current.getCurseforgeFileId())) {
      dto.setCurseforgeFileId(current.getCurseforgeFileId());
    }
    boolean sameRelease = samePack
        && java.util.Objects.equals(current.getCurseforgeFileId(), dto.getCurseforgeFileId());
    if (sameRelease && !isBlank(current.getMinecraftVersion())) {
      dto.setMinecraftVersion(current.getMinecraftVersion());
      return;
    }
    List<CurseForgeClient.ModpackFile> files;
    try {
      files = curseForge.listFiles(SmartServerTypeDto.slugOf(dto.getCurseforgePageUrl()));
    } catch (RuntimeException e) {
      if (isBlank(dto.getCurseforgeFileId())) {
        throw e; // nothing to pin without the list
      }
      log.warn("Cannot read the CurseForge releases of {}: {}", dto.getCurseforgePageUrl(),
          e.getMessage());
      dto.setMinecraftVersion(sameRelease ? current.getMinecraftVersion() : null);
      return;
    }
    CurseForgeClient.ModpackFile release;
    if (isBlank(dto.getCurseforgeFileId())) {
      release = files.stream().filter(f -> "RELEASE".equals(f.releaseType())).findFirst()
          .or(() -> files.stream().findFirst())
          .orElseThrow(() -> new ConflictException(
              "No release found on CurseForge for " + dto.getCurseforgePageUrl()));
      dto.setCurseforgeFileId(String.valueOf(release.id()));
      log.info("Pinned CurseForge release {} ({}) for server {}", release.id(),
          release.fileName(), dto.getName());
    } else {
      String id = dto.getCurseforgeFileId().strip();
      release = files.stream().filter(f -> id.equals(String.valueOf(f.id()))).findFirst()
          .orElse(null);
    }
    dto.setMinecraftVersion(
        release == null ? null : JavaRuntime.minecraftVersionOf(release.gameVersions()));
  }

  private ServerInstanceDto tryRead(String name) {
    try {
      return read(name);
    } catch (RuntimeException e) {
      return null;
    }
  }

  public ServerInstanceDto read(String name) {
    return toDto(statefulSet(name));
  }

  public List<ServerInstanceDto> list() {
    return kubernetes.listStatefulSets(namespace(), ServerManifestFactory.SELECTOR).stream()
        .map(sts -> {
          Optional<ServerInstanceDto> dto = tryToDto(sts);
          if (dto.isEmpty()) {
            log.warn("Ignoring StatefulSet {}: no valid configuration annotation (created by an "
                + "older version? recreate the server)", sts.getMetadata().getName());
          }
          return dto;
        }) //
        .flatMap(Optional::stream) //
        .sorted(Comparator.comparing(ServerInstanceDto::getName)) //
        .toList();
  }

  public ServerInstanceDto update(String name, ServerInstanceDto dto) {
    if (dto == null) {
      throw new InvalidRequestException("Request body is required");
    }
    dto.setName(name);
    validate(dto, false);
    pinCurseForgeRelease(dto, tryRead(name));
    return toDto(lifecycle.update(dto));
  }

  /**
   * Removes the server. With {@code deleteData} its folder is moved to the trash (purged after the
   * retention period) once the pod has stopped; otherwise the data stays in place and a new server
   * with the same name adopts it.
   */
  public ServerLifecycleManager.DeleteOutcome delete(String name, boolean deleteData) {
    return lifecycle.delete(ServerNames.requireValid(name), deleteData);
  }

  // ---------------------------------------------------------------- lifecycle

  public void start(String name) {
    lifecycle.start(ServerNames.requireValid(name));
  }

  /** Graceful: the server gets time to save the world. */
  public void stop(String name) {
    lifecycle.stop(ServerNames.requireValid(name));
  }

  /** Immediate kill. */
  public void terminate(String name) {
    lifecycle.terminate(ServerNames.requireValid(name));
  }

  // ---------------------------------------------------------------- internals

  private String namespace() {
    return options.getNamespace();
  }

  private V1StatefulSet statefulSet(String name) {
    return kubernetes.getStatefulSet(namespace(), ServerNames.requireValid(name));
  }

  private ServerInstanceDto toDto(V1StatefulSet sts) {
    return tryToDto(sts).orElseThrow(() -> new ConflictException("Server "
        + sts.getMetadata().getName() + " has no valid configuration: recreate it"));
  }

  private Optional<ServerInstanceDto> tryToDto(V1StatefulSet sts) {
    return factory.readConfig(sts).map(config -> {
      ServerInstanceDto dto = config.toDto(sts.getMetadata().getName());
      dto.setState(ServerStates.of(sts));
      return dto;
    });
  }

  private void validate(ServerInstanceDto dto, boolean creating) {
    if (dto == null) {
      throw new InvalidRequestException("Request body is required");
    }
    if (creating) {
      ServerNames.requireNew(dto.getName());
    } else {
      ServerNames.requireValid(dto.getName());
    }
    if (dto.getType() == null) {
      throw new InvalidRequestException("type is required");
    }
    if (dto.getCpu() < 100 || dto.getCpu() > 64_000) {
      throw new InvalidRequestException("cpu must be between 100 and 64000 (milli cpu)");
    }
    if (dto.getMemory() < 512 || dto.getMemory() > 262_144) {
      throw new InvalidRequestException("memory must be between 512 and 262144 (MB)");
    }
    if (creating && !dto.isEula()) {
      throw new InvalidRequestException("The Minecraft EULA must be accepted (eula=true)");
    }
    if (!isBlank(dto.getVersion()) && !VERSION.matcher(dto.getVersion()).matches()) {
      throw new InvalidRequestException(
          "version must be LATEST, SNAPSHOT or a Minecraft version such as 1.21.4");
    }
    switch (dto.getType()) {
      case MODRINTH -> {
        if (isBlank(dto.getModrinthProjectId())
            || !MODRINTH_PROJECT.matcher(dto.getModrinthProjectId()).matches()) {
          throw new InvalidRequestException(
              "modrinthProjectId is required for MODRINTH servers (project id or slug)");
        }
        requireMatching(dto.getModrinthVersion(), MODRINTH_VERSION, "modrinthVersion",
            "a version id or number");
      }
      case CURSEFORGE -> {
        if (isBlank(dto.getCurseforgePageUrl())
            || !CURSEFORGE_URL.matcher(dto.getCurseforgePageUrl()).matches()) {
          throw new InvalidRequestException("curseforgePageUrl is required for CURSEFORGE servers"
              + " (https://www.curseforge.com/minecraft/modpacks/...)");
        }
        requireMatching(dto.getCurseforgeFileId(), CURSEFORGE_FILE_ID, "curseforgeFileId",
            "a numeric CurseForge file id");
        requireMatching(dto.getCurseforgeFilenameMatcher(), FILENAME_MATCHER,
            "curseforgeFilenameMatcher", "letters, digits, spaces and . _ - + ( )");
        requireMatching(dto.getCurseforgeExcludeMods(), MOD_LIST, "curseforgeExcludeMods",
            "a comma separated list of mod slugs or ids");
        requireMatching(dto.getCurseforgeForceIncludeMods(), MOD_LIST,
            "curseforgeForceIncludeMods", "a comma separated list of mod slugs or ids");
        if (isBlank(options.getCurseForgeApiKey())) {
          throw new ConflictException("The CurseForge API key is not configured on the server");
        }
      }
      default -> {
      }
    }
  }

  /** Values accepted by the itzg image's VERSION. */
  private static final Pattern VERSION =
      Pattern.compile("(?i)LATEST|SNAPSHOT|[0-9]+(\\.[0-9]+){1,2}(-(pre|rc)[0-9]+)?|[0-9]{2}w[0-9]{2}[a-z]");
  private static final Pattern MODRINTH_PROJECT = Pattern.compile("[A-Za-z0-9_.-]{1,100}");
  private static final Pattern CURSEFORGE_URL =
      Pattern.compile("https://(www\\.)?curseforge\\.com/minecraft/modpacks/[A-Za-z0-9_-]+/?");

  private static final Pattern MODRINTH_VERSION = Pattern.compile("[A-Za-z0-9_.+-]{1,100}");
  private static final Pattern CURSEFORGE_FILE_ID = Pattern.compile("[0-9]{1,12}");
  private static final Pattern FILENAME_MATCHER = Pattern.compile("[A-Za-z0-9_.+() -]{1,100}");
  private static final Pattern MOD_LIST = Pattern.compile("[A-Za-z0-9_.,\\- ]{1,1000}");

  /** Blank means "not set"; anything else must match, so no odd text reaches the pod's env. */
  private static void requireMatching(String value, Pattern pattern, String field,
      String expected) {
    if (!isBlank(value) && !pattern.matcher(value.strip()).matches()) {
      throw new InvalidRequestException(field + " must be " + expected);
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}
