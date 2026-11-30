package it.lorisdemicheli.minecraft_servers_controller.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1StatefulSet;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerOptions;
import it.lorisdemicheli.minecraft_servers_controller.config.TestOptions;
import it.lorisdemicheli.minecraft_servers_controller.domain.ServerInstanceDto;
import it.lorisdemicheli.minecraft_servers_controller.domain.ServerState;
import it.lorisdemicheli.minecraft_servers_controller.domain.SmartServerTypeDto;
import it.lorisdemicheli.minecraft_servers_controller.exception.ConflictException;
import it.lorisdemicheli.minecraft_servers_controller.exception.InvalidRequestException;
import tools.jackson.databind.ObjectMapper;

class ServerServiceTest {

  KubernetesGateway k8s = mock(KubernetesGateway.class);
  ServerLifecycleManager lifecycle = mock(ServerLifecycleManager.class);
  MinecraftServerOptions options = TestOptions.valid();
  ServerManifestFactory factory = new ServerManifestFactory(options, new ObjectMapper());
  it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient curseForge =
      mock(it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient.class);
  ServerService service = new ServerService(k8s, factory, lifecycle, options, curseForge);

  static ServerInstanceDto dto() {
    ServerInstanceDto dto = new ServerInstanceDto();
    dto.setName("alpha");
    dto.setType(SmartServerTypeDto.VANILLA);
    dto.setEula(true);
    dto.setVersion("1.21.4");
    return dto;
  }

  @Test
  void validCreateIsDelegatedAndMapped() {
    when(lifecycle.create(any())).thenAnswer(i -> factory.statefulSet(i.getArgument(0)));
    ServerInstanceDto created = service.create(dto());
    assertEquals("alpha", created.getName());
    assertEquals(ServerState.STOPPED, created.getState());
  }

  @Test
  void invalidConfigurationsAreRefusedBeforeAnyChange() {
    ServerInstanceDto[] bad = new ServerInstanceDto[8];
    for (int i = 0; i < bad.length; i++) {
      bad[i] = dto();
    }
    bad[0].setName("Bad_Name");
    bad[1].setName("console"); // reserved
    bad[2].setCpu(50);
    bad[3].setMemory(100);
    bad[4].setEula(false);
    bad[5].setVersion("1.21; rm -rf /");
    bad[6].setType(SmartServerTypeDto.MODRINTH); // no project
    bad[7].setType(null);
    for (ServerInstanceDto d : bad) {
      assertThrows(RuntimeException.class, () -> service.create(d));
    }
    verify(lifecycle, never()).create(any());
  }

  @Test
  void acceptedVersions() {
    when(lifecycle.create(any())).thenAnswer(i -> factory.statefulSet(i.getArgument(0)));
    for (String v : new String[] {"LATEST", "snapshot", "1.20", "1.21.4", "1.21-pre1", "24w14a"}) {
      ServerInstanceDto d = dto();
      d.setVersion(v);
      assertDoesNotThrow(() -> service.create(d), v);
    }
  }

  @Test
  void curseForgeNeedsAValidPageAndAConfiguredKey() {
    ServerInstanceDto d = dto();
    d.setType(SmartServerTypeDto.CURSEFORGE);
    d.setCurseforgePageUrl("https://evil.example/modpack");
    assertThrows(InvalidRequestException.class, () -> service.create(d));
    d.setCurseforgePageUrl("https://www.curseforge.com/minecraft/modpacks/all-the-mods-9");
    assertThrows(ConflictException.class, () -> service.create(d), "no API key configured");
  }

  @Test
  void advancedCurseForgeOptionsAreValidated() {
    options.setCurseForgeApiKey("key");
    // a blank file id is pinned to the newest release
    when(curseForge.listFiles("all-the-mods-9")).thenReturn(java.util.List.of(
        new it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient.ModpackFile(
            7L, "rel", "r.zip", "2025-02-01", java.util.List.of(), "RELEASE")));
    when(lifecycle.create(any())).thenAnswer(i -> factory.statefulSet(i.getArgument(0)));
    ServerInstanceDto d = dto();
    d.setType(SmartServerTypeDto.CURSEFORGE);
    d.setVersion(null);
    d.setCurseforgePageUrl("https://www.curseforge.com/minecraft/modpacks/all-the-mods-9");

    d.setCurseforgeFileId("5123456");
    d.setCurseforgeFilenameMatcher("Server Pack 1.2");
    d.setCurseforgeExcludeMods("jei, journeymap");
    assertDoesNotThrow(() -> service.create(d));

    d.setCurseforgeFileId("12ab");
    assertThrows(InvalidRequestException.class, () -> service.create(d));
    d.setCurseforgeFileId("  "); // blank = not set
    assertDoesNotThrow(() -> service.create(d));
    d.setCurseforgeExcludeMods("jei;rm -rf /");
    assertThrows(InvalidRequestException.class, () -> service.create(d));
  }

  @Test
  void modrinthVersionIsValidated() {
    ServerInstanceDto d = dto();
    d.setType(SmartServerTypeDto.MODRINTH);
    d.setVersion(null);
    d.setModrinthProjectId("fabulously-optimized");
    d.setModrinthVersion("bad version!");
    assertThrows(InvalidRequestException.class, () -> service.create(d));
    d.setModrinthVersion("6.1.0+mc1.21.4");
    when(lifecycle.create(any())).thenAnswer(i -> factory.statefulSet(i.getArgument(0)));
    assertDoesNotThrow(() -> service.create(d));
  }

  @Test
  void updateKeepsTheNameFromThePath() {
    when(lifecycle.update(any())).thenAnswer(i -> factory.statefulSet(i.getArgument(0)));
    ServerInstanceDto d = dto();
    d.setName("other");
    d.setEula(false); // not required for updates of existing servers
    assertEquals("alpha", service.update("alpha", d).getName());
  }

  @Test
  void listSkipsStatefulSetsWithoutConfiguration() {
    V1StatefulSet good = factory.statefulSet(dto());
    V1StatefulSet legacy = new V1StatefulSet().metadata(new V1ObjectMeta().name("legacy"));
    when(k8s.listStatefulSets(anyString(), anyString())).thenReturn(List.of(legacy, good));
    assertEquals(List.of("alpha"), service.list().stream().map(ServerInstanceDto::getName).toList());
  }

  @Test
  void lifecycleCallsValidateTheName() {
    assertThrows(InvalidRequestException.class, () -> service.start("../x"));
    assertThrows(InvalidRequestException.class, () -> service.delete("../x", true));
    service.stop("alpha");
    verify(lifecycle).stop("alpha");
  }

  @Test
  void curseForgeServerWithoutFileIdIsPinnedToTheNewestRelease() {
    options.setCurseForgeApiKey("key");
    when(curseForge.listFiles("all-the-mods-9")).thenReturn(java.util.List.of(
        new it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient.ModpackFile(
            30L, "beta", "b.zip", "2025-03-01", java.util.List.of(), "BETA"),
        new it.lorisdemicheli.minecraft_servers_controller.integration.CurseForgeClient.ModpackFile(
            20L, "rel", "r.zip", "2025-02-01", java.util.List.of("NeoForge", "1.21.1"), "RELEASE")));
    when(lifecycle.create(any())).thenAnswer(i -> factory.statefulSet(i.getArgument(0)));
    ServerInstanceDto d = dto();
    d.setType(SmartServerTypeDto.CURSEFORGE);
    d.setVersion(null);
    d.setCurseforgePageUrl("https://www.curseforge.com/minecraft/modpacks/all-the-mods-9");

    ServerInstanceDto pinned = service.create(d);
    assertEquals("20", pinned.getCurseforgeFileId());
    assertEquals("1.21.1", pinned.getMinecraftVersion()); // decides the Java image

    d.setCurseforgeFileId("5");
    assertEquals("5", service.create(d).getCurseforgeFileId());
  }
}
