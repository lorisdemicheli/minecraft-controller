package it.lorisdemicheli.minecraft_servers_controller.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import io.kubernetes.client.custom.IntOrString;
import io.kubernetes.client.custom.Quantity;
import io.kubernetes.client.openapi.models.V1AppArmorProfile;
import io.kubernetes.client.openapi.models.V1Capabilities;
import io.kubernetes.client.openapi.models.V1Container;
import io.kubernetes.client.openapi.models.V1ContainerPort;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1ExecAction;
import io.kubernetes.client.openapi.models.V1LabelSelector;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1PersistentVolumeClaimVolumeSource;
import io.kubernetes.client.openapi.models.V1PodSecurityContext;
import io.kubernetes.client.openapi.models.V1PodSpec;
import io.kubernetes.client.openapi.models.V1PodTemplateSpec;
import io.kubernetes.client.openapi.models.V1Probe;
import io.kubernetes.client.openapi.models.V1ResourceRequirements;
import io.kubernetes.client.openapi.models.V1SeccompProfile;
import io.kubernetes.client.openapi.models.V1SecurityContext;
import io.kubernetes.client.openapi.models.V1Service;
import io.kubernetes.client.openapi.models.V1ServicePort;
import io.kubernetes.client.openapi.models.V1ServiceSpec;
import io.kubernetes.client.openapi.models.V1StatefulSet;
import io.kubernetes.client.openapi.models.V1StatefulSetSpec;
import io.kubernetes.client.openapi.models.V1Volume;
import io.kubernetes.client.openapi.models.V1VolumeMount;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerLabel;
import it.lorisdemicheli.minecraft_servers_controller.config.MinecraftServerOptions;
import it.lorisdemicheli.minecraft_servers_controller.domain.JavaRuntime;
import it.lorisdemicheli.minecraft_servers_controller.domain.ServerConfig;
import it.lorisdemicheli.minecraft_servers_controller.domain.SmartServerTypeDto;
import it.lorisdemicheli.minecraft_servers_controller.domain.ServerInstanceDto;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;

/** Builds (and updates) the Kubernetes objects of a server. No cluster access here. */
@Component
@RequiredArgsConstructor
public class ServerManifestFactory {

  public static final String CONTAINER_NAME = "minecraft";
  public static final String SELECTOR = MinecraftServerLabel.LABEL_MANAGED_BY + "="
      + MinecraftServerLabel.MANAGED_BY_VALUE;

  private static final String DATA_VOLUME = "data";
  private static final int MINECRAFT_PORT = 25565;
  private static final int DEFAULT_ID = 1000;

  private final MinecraftServerOptions options;
  private final ObjectMapper objectMapper;

  public static String podName(String server) {
    return server + "-0";
  }

  // ---------------------------------------------------------------- build

  public V1Service service(ServerInstanceDto dto) {
    String name = dto.getName();
    return new V1Service() //
        .metadata(new V1ObjectMeta() //
            .name(name) //
            .labels(selectorLabels(name)) //
            .putAnnotationsItem(MinecraftServerLabel.ANNOTATION_ROUTER,
                name + "." + options.getBaseDomain()))
        .spec(new V1ServiceSpec() //
            .selector(selectorLabels(name)) //
            .addPortsItem(new V1ServicePort() //
                // mc-router only picks a port named "minecraft" or "mc-router"
                .name("minecraft") //
                .protocol("TCP") //
                .port(MINECRAFT_PORT) //
                .targetPort(new IntOrString(MINECRAFT_PORT))));
  }

  public V1StatefulSet statefulSet(ServerInstanceDto dto) {
    String name = dto.getName();

    V1Container container = new V1Container() //
        .name(CONTAINER_NAME) //
        .image(serverImage(dto)) //
        .addPortsItem(new V1ContainerPort().name("minecraft").containerPort(MINECRAFT_PORT)) //
        .env(envs(dto)) //
        .resources(resources(dto)) //
        .securityContext(containerSecurity()) //
        // A big modpack can need a long time to install and start: nothing else is checked
        // (and nothing is killed) until the startup probe succeeds, up to 30 minutes.
        .startupProbe(mcHealth().initialDelaySeconds(30).periodSeconds(10).failureThreshold(180)) //
        .readinessProbe(mcHealth().periodSeconds(10)) //
        .livenessProbe(mcHealth().periodSeconds(30).failureThreshold(6)) //
        // every server gets its own folder (subPath) of the one shared volume
        .addVolumeMountsItem(
            new V1VolumeMount().name(DATA_VOLUME).mountPath("/data").subPath(name));

    return new V1StatefulSet() //
        .metadata(new V1ObjectMeta() //
            .name(name) //
            .labels(selectorLabels(name)) //
            .putAnnotationsItem(MinecraftServerLabel.ANNOTATION_CONFIG, toJson(dto)))
        .spec(new V1StatefulSetSpec() //
            .serviceName(name) //
            .replicas(0) //
            .selector(new V1LabelSelector().matchLabels(selectorLabels(name)))
            .template(new V1PodTemplateSpec() //
                .metadata(new V1ObjectMeta().labels(selectorLabels(name)))
                .spec(new V1PodSpec() //
                    .terminationGracePeriodSeconds(
                        (long) options.getTerminationGracePeriodSeconds())
                    // Minecraft never talks to the Kubernetes API: no token in the pod
                    .automountServiceAccountToken(false) //
                    .enableServiceLinks(false) //
                    .securityContext(podSecurity()) //
                    .addContainersItem(container) //
                    .addVolumesItem(new V1Volume() //
                        .name(DATA_VOLUME) //
                        .persistentVolumeClaim(new V1PersistentVolumeClaimVolumeSource()
                            .claimName(options.getStorage().getClaimName())))))); 
  }

  /**
   * Applies a new configuration to an existing StatefulSet (selector and storage untouched). The
   * pod settings derived from the controller's configuration are refreshed too.
   */
  public void apply(V1StatefulSet sts, ServerInstanceDto dto) {
    sts.getMetadata().putAnnotationsItem(MinecraftServerLabel.ANNOTATION_CONFIG, toJson(dto));
    V1PodSpec pod = sts.getSpec().getTemplate().getSpec();
    pod.setAutomountServiceAccountToken(false);
    pod.setSecurityContext(podSecurity());
    V1Container container = pod.getContainers().stream()
        .filter(c -> CONTAINER_NAME.equals(c.getName())).findFirst()
        .orElse(pod.getContainers().get(0));
    container.setImage(serverImage(dto));
    container.setEnv(envs(dto));
    container.setResources(resources(dto));
    container.setSecurityContext(containerSecurity());
  }

  /**
   * Command that writes a line to the server console. With the default (root) image setup it has
   * to run as the {@code minecraft} user that owns the console pipe.
   */
  public String[] consoleCommand(String line) {
    return options.getServerSecurity().isRunAsNonRoot()
        ? new String[] {"mc-send-to-console", line}
        : new String[] {"gosu", "minecraft", "mc-send-to-console", line};
  }

  // ---------------------------------------------------------------- read

  public Optional<ServerConfig> readConfig(V1StatefulSet sts) {
    Map<String, String> annotations = sts.getMetadata().getAnnotations();
    String json = annotations == null ? null : annotations.get(MinecraftServerLabel.ANNOTATION_CONFIG);
    if (json == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(objectMapper.readValue(json, ServerConfig.class));
    } catch (RuntimeException e) {
      return Optional.empty();
    }
  }

  // ---------------------------------------------------------------- pieces

  private List<V1EnvVar> envs(ServerInstanceDto dto) {
    List<V1EnvVar> envs = new ArrayList<>(dto.getType().getEnvs(dto, options));
    envs.add(env("EULA", Boolean.toString(dto.isEula())));
    envs.add(env("CREATE_CONSOLE_IN_PIPE", "TRUE"));
    envs.add(env("MEMORY", String.format("%dM", dto.getMemory())));
    envs.add(env("JVM_OPTS", "--enable-native-access=ALL-UNNAMED"));
    // files must stay owned by the same user the controller runs as
    if (options.getStorage().getUid() != DEFAULT_ID) {
      envs.add(env("UID", Integer.toString(options.getStorage().getUid())));
    }
    if (options.getStorage().getGid() != DEFAULT_ID) {
      envs.add(env("GID", Integer.toString(options.getStorage().getGid())));
    }
    return envs;
  }

  /**
   * The memory chosen by the user is the Java heap ({@code MEMORY}); the container limit adds an
   * overhead for metaspace, threads, direct buffers... Requests are a percentage of the limits
   * (100% by default, i.e. Guaranteed QoS).
   */
  V1ResourceRequirements resources(ServerInstanceDto dto) {
    var r = options.getServerResources();
    long heapMb = dto.getMemory();
    long overheadMb = Math.max(heapMb * r.getMemoryOverheadPercent() / 100, r.getMemoryOverheadMinMb());
    long memoryLimitMb = heapMb + overheadMb;
    long memoryRequestMb = ceilPercent(memoryLimitMb, r.getMemoryRequestPercent());
    long cpuRequest = Math.max(10, ceilPercent(dto.getCpu(), r.getCpuRequestPercent()));

    V1ResourceRequirements resources = new V1ResourceRequirements() //
        .putRequestsItem("cpu", new Quantity(cpuRequest + "m")) //
        .putRequestsItem("memory", new Quantity(memoryRequestMb + "Mi")) //
        .putLimitsItem("memory", new Quantity(memoryLimitMb + "Mi"));
    if (r.isCpuLimitEnabled()) {
      resources.putLimitsItem("cpu", new Quantity(dto.getCpu() + "m"));
    }
    return resources;
  }

  private static long ceilPercent(long value, int percent) {
    return (value * percent + 99) / 100;
  }

  private V1PodSecurityContext podSecurity() {
    V1PodSecurityContext security = new V1PodSecurityContext()
        .seccompProfile(new V1SeccompProfile().type("RuntimeDefault"));
    if (options.getServerSecurity().isRunAsNonRoot()) {
      long uid = options.getStorage().getUid();
      long gid = options.getStorage().getGid();
      security.runAsNonRoot(true).runAsUser(uid).runAsGroup(gid).fsGroup(gid);
    }
    return security;
  }

  /**
   * Never privileged and no privilege escalation (setuid binaries). As root (default) the image
   * keeps the capabilities it needs to chown /data and switch to the minecraft user.
   */
  private V1SecurityContext containerSecurity() {
    V1SecurityContext security =
        new V1SecurityContext().privileged(false).allowPrivilegeEscalation(false);
    if (options.getServerSecurity().isRunAsNonRoot()) {
      security.capabilities(new V1Capabilities().addDropItem("ALL"));
    }
    if (options.getServerSecurity().isAppArmorUnconfined()) {
      // see ServerPodSecurityOptions#appArmorUnconfined: gosu hangs with the stacked profile
      security.appArmorProfile(new V1AppArmorProfile().type("Unconfined"));
    }
    return security;
  }

  private static V1Probe mcHealth() {
    return new V1Probe().exec(new V1ExecAction().addCommandItem("mc-health")).timeoutSeconds(10);
  }

  private static V1EnvVar env(String name, String value) {
    return new V1EnvVar().name(name).value(value);
  }

  private static Map<String, String> selectorLabels(String name) {
    return Map.of(MinecraftServerLabel.LABEL_SERVER_NAME, name, //
        MinecraftServerLabel.LABEL_MANAGED_BY, MinecraftServerLabel.MANAGED_BY_VALUE);
  }

  /** The configured image with the Java tag that the server's Minecraft version needs. */
  String serverImage(ServerInstanceDto dto) {
    boolean modpack = dto.getType() == SmartServerTypeDto.CURSEFORGE
        || dto.getType() == SmartServerTypeDto.MODRINTH;
    String minecraft = modpack ? dto.getMinecraftVersion() : dto.getVersion();
    return JavaRuntime.image(options.getServerImage(), minecraft, modpack);
  }

  private String toJson(ServerInstanceDto dto) {
    return objectMapper.writeValueAsString(ServerConfig.from(dto));
  }
}
