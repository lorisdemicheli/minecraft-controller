package it.lorisdemicheli.minecraft_servers_controller.domain;

import java.util.ArrayList;
import java.util.List;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1EnvVarSource;
import io.kubernetes.client.openapi.models.V1SecretKeySelector;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerOptions;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public enum SmartServerTypeDto {
  VANILLA("VANILLA") {
    @Override
    public List<V1EnvVar> specificEnv(ServerInstanceDto instance,
        MinecraftServerOptions serverOptions) {
      List<V1EnvVar> envs = new ArrayList<>();
      envs.add(new V1EnvVar().name("VERSION").value(instance.getVersion()));
      return envs;
    }
  }, //
  PLUGIN("PAPER") {
    @Override
    public List<V1EnvVar> specificEnv(ServerInstanceDto instance,
        MinecraftServerOptions serverOptions) {
      List<V1EnvVar> envs = new ArrayList<>();
      envs.add(new V1EnvVar().name("VERSION").value(instance.getVersion()));
      return envs;
    }
  }, //
  MOD("FORGE") {
    @Override
    public List<V1EnvVar> specificEnv(ServerInstanceDto instance,
        MinecraftServerOptions serverOptions) {
      List<V1EnvVar> envs = new ArrayList<>();
      envs.add(new V1EnvVar().name("VERSION").value(instance.getVersion()));
      return envs;
    }
  }, //
  MODRINTH("MODRINTH") {
    @Override
    public List<V1EnvVar> specificEnv(ServerInstanceDto instance,
        MinecraftServerOptions serverOptions) {
      List<V1EnvVar> envs = new ArrayList<>();
      envs.add(new V1EnvVar().name("MODRINTH_PROJECT").value(instance.getModrinthProjectId()));
      addIfSet(envs, "MODRINTH_VERSION", instance.getModrinthVersion());
      return envs;
    }
  }, //
  CURSEFORGE("AUTO_CURSEFORGE") {
    @Override
    public List<V1EnvVar> specificEnv(ServerInstanceDto instance,
        MinecraftServerOptions serverOptions) {
      List<V1EnvVar> envs = new ArrayList<>();
      MinecraftServerOptions.SecretRef secret = serverOptions.getCurseForgeApiKeySecret();
      if (secret != null && secret.isSet()) {
        // the key stays in its Secret: it is not readable from the StatefulSet
        envs.add(new V1EnvVar().name("CF_API_KEY")
            .valueFrom(new V1EnvVarSource().secretKeyRef(
                new V1SecretKeySelector().name(secret.getName()).key(secret.getKey()))));
      } else {
        envs.add(new V1EnvVar().name("CF_API_KEY").value(serverOptions.getCurseForgeApiKey()));
      }
      envs.add(new V1EnvVar().name("CF_PAGE_URL").value(instance.getCurseforgePageUrl()));
      addIfSet(envs, "CF_FILE_ID", instance.getCurseforgeFileId());
      addIfSet(envs, "CF_FILENAME_MATCHER", instance.getCurseforgeFilenameMatcher());
      addIfSet(envs, "CF_EXCLUDE_MODS", instance.getCurseforgeExcludeMods());
      addIfSet(envs, "CF_FORCE_INCLUDE_MODS", instance.getCurseforgeForceIncludeMods());
      return envs;
    }
  };

  private final String value;

  private static void addIfSet(List<V1EnvVar> envs, String name, String value) {
    if (value != null && !value.isBlank()) {
      envs.add(new V1EnvVar().name(name).value(value.strip()));
    }
  }

  protected abstract List<V1EnvVar> specificEnv(ServerInstanceDto instance,
      MinecraftServerOptions serverOptions);

  public List<V1EnvVar> getEnvs(ServerInstanceDto instance, MinecraftServerOptions serverOptions) {
    List<V1EnvVar> envs = new ArrayList<>();
    envs.add(new V1EnvVar().name("TYPE").value(this.value));
    envs.addAll(specificEnv(instance, serverOptions));
    return envs;
  }

}
