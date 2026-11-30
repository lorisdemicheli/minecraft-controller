package it.lorisdemicheli.minecraft_servers_controller.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class ServerInstanceDto {
  private String name;
  private SmartServerTypeDto type;
  private int cpu = 1000; // milli cpu
  private int memory = 1024; // mega byte

  private boolean eula;
  private String version;
  private String modrinthProjectId;
  private String curseforgePageUrl;

  // ---- advanced options (optional, null/blank = image default)
  /** CurseForge file id of the modpack release to install (CF_FILE_ID). Blank = latest. */
  private String curseforgeFileId;
  /** Substring that the modpack file name must contain (CF_FILENAME_MATCHER). */
  private String curseforgeFilenameMatcher;
  /** Mods (slugs or ids, comma separated) not to install (CF_EXCLUDE_MODS). */
  private String curseforgeExcludeMods;
  /** Mods (slugs or ids, comma separated) to install even if excluded (CF_FORCE_INCLUDE_MODS). */
  private String curseforgeForceIncludeMods;
  /** Version id or number of the Modrinth modpack (MODRINTH_VERSION). Blank = latest. */
  private String modrinthVersion;

  /**
   * Minecraft version of the modpack release, found by the server (it decides the Java image).
   * Filled by the server; whatever is sent is ignored.
   */
  @Schema(accessMode = Schema.AccessMode.READ_ONLY)
  private String minecraftVersion;

  /** Filled by the server on reads; ignored on create/update. */
  @Schema(accessMode = Schema.AccessMode.READ_ONLY)
  private ServerState state;
}
