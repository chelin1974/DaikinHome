package io.github.chelin1974.daikinhome;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import io.github.chelin1974.daikinhome.BridgeSettings.SettingsException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads the bridge's configuration file.
 *
 * <p>One file serves every way of running the bridge: {@link #load(Path)} turns it into
 * {@link BridgeSettings} for the CLI, and {@link #readAsProperties(Path)} turns it into
 * {@code daikin.*} properties for the Spring Boot service, which is also how the container
 * gets its settings. Keeping both readings here means a new setting is added in one place.
 *
 * <p>Example {@code daikin.config.json} for an account on the SkyportHome app:
 *
 * <pre>{@code
 * {
 *   "backend": "skyport",
 *   "email": "you@example.com",
 *   "password": "..."
 * }
 * }</pre>
 *
 * <p>And for the Open API:
 *
 * <pre>{@code
 * {
 *   "apiKey": "...",
 *   "email": "you@example.com",
 *   "integratorToken": "...",
 *   "pollIntervalSeconds": 180,
 *   "showOutdoorTemperatureSensor": true
 * }
 * }</pre>
 */
public final class JsonConfig {

  private JsonConfig() {}

  /** Raw JSON shape, before defaults, clamping and validation. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  static final class Raw {
    public String backend;
    public String password;
    public String bindAddress;
    public String apiKey;
    public String email;
    public String integratorToken;
    public String baseUrl;
    public Integer pollIntervalSeconds;
    public Integer requestTimeoutSeconds;
    public Boolean showIndoorHumidity;
    public Boolean showOutdoorTemperatureSensor;
    public String bridgeName;
    public Integer port;
    public String dataDirectory;
    public String storagePath;
    public String prometheusUrl;
    public String otlpEndpoint;
    public Integer metricsIntervalSeconds;

    /**
     * Read here only so it survives the trip into {@code readAsProperties}. It is not a
     * {@link BridgeSettings} field: it guards HTTP routes, and the CLI flavour this class
     * builds settings for serves no HTTP. Without the field, {@code ignoreUnknown} would
     * drop it silently and the setting would work from an environment variable but not from
     * the configuration file - the sort of split that takes an hour to notice.
     */
    public String dashboardPasscode;
  }

  public static BridgeSettings load(final Path file) {
    return toSettings(read(file), file.toAbsolutePath().getParent());
  }

  /** Exposed for tests; {@code storageDirectory} is where the state file lands. */
  static BridgeSettings toSettings(final Raw raw, final Path storageDirectory) {
    return BridgeSettings.builder()
        .backend(raw.backend)
        .password(raw.password)
        .bindAddress(raw.bindAddress)
        .apiKey(raw.apiKey)
        .email(raw.email)
        .integratorToken(raw.integratorToken)
        .baseUrl(raw.baseUrl)
        .pollIntervalSeconds(raw.pollIntervalSeconds)
        .requestTimeoutSeconds(raw.requestTimeoutSeconds)
        .showIndoorHumidity(raw.showIndoorHumidity)
        .showOutdoorTemperatureSensor(raw.showOutdoorTemperatureSensor)
        .bridgeName(raw.bridgeName)
        .port(raw.port)
        .dataDirectory(raw.dataDirectory)
        .storagePath(raw.storagePath)
        .prometheusUrl(raw.prometheusUrl)
        .otlpEndpoint(raw.otlpEndpoint)
        .metricsIntervalSeconds(raw.metricsIntervalSeconds)
        .storageDirectory(storageDirectory)
        .build();
  }

  /** The raw poll interval, so the caller can warn that it was clamped. */
  public static Integer requestedPollIntervalSeconds(final Path file) {
    try {
      return new ObjectMapper().readValue(Files.readString(file), Raw.class).pollIntervalSeconds;
    } catch (IOException | JacksonException e) {
      return null;
    }
  }

  /**
   * Reads the same file as {@link #load(Path)}, but as {@code daikin.*} configuration
   * properties rather than a finished {@link BridgeSettings}.
   *
   * <p>This is what lets the Spring Boot flavour read the file the CLI already uses, so one
   * {@code daikin.config.json} serves every way of running the bridge. The caller puts the
   * returned map on Spring's property source list; validation, defaults and clamping still
   * happen once, in {@link BridgeSettings}, exactly as they do for the CLI.
   *
   * <p>Keys absent from the file are absent from the map rather than present and null, so a
   * value from {@code application.yml} is left to stand instead of being overwritten with
   * nothing. {@code storagePath} is relative to the file's own directory, matching
   * {@link #load(Path)}; everything else is passed through as written.
   *
   * @throws SettingsException if the file cannot be read or is not valid JSON
   */
  public static Map<String, Object> readAsProperties(final Path file) {
    final Raw raw = read(file);
    final var directory = file.toAbsolutePath().getParent();

    final var properties = new LinkedHashMap<String, Object>();
    put(properties, "backend", raw.backend);
    put(properties, "password", raw.password);
    put(properties, "bind-address", raw.bindAddress);
    put(properties, "api-key", raw.apiKey);
    put(properties, "email", raw.email);
    put(properties, "integrator-token", raw.integratorToken);
    put(properties, "base-url", raw.baseUrl);
    put(properties, "poll-interval-seconds", raw.pollIntervalSeconds);
    put(properties, "request-timeout-seconds", raw.requestTimeoutSeconds);
    put(properties, "show-indoor-humidity", raw.showIndoorHumidity);
    put(properties, "show-outdoor-temperature-sensor", raw.showOutdoorTemperatureSensor);
    put(properties, "bridge-name", raw.bridgeName);
    // The file calls it "port"; the service has an HTTP port too, so it spells this one out.
    put(properties, "homekit-port", raw.port);
    put(properties, "prometheus-url", raw.prometheusUrl);
    put(properties, "otlp-endpoint", raw.otlpEndpoint);
    put(properties, "metrics-interval-seconds", raw.metricsIntervalSeconds);
    // Used by the service only; see Raw.dashboardPasscode for why it is not a settings field.
    put(properties, "dashboard-passcode", raw.dashboardPasscode);

    // The data directory is always emitted, and always absolute. The service has no notion of
    // "the configuration file's directory" - it is handed properties, not a file - so resolving
    // it here is what makes the service land its files in the same place the CLI does.
    //
    // storagePath is then passed through untouched, so BridgeSettings resolves it against that
    // directory exactly as it does for the CLI. Pre-resolving it here, as this used to, would
    // have quietly bypassed the data directory for anyone with a relative storagePath.
    final Path data =
        raw.dataDirectory == null || raw.dataDirectory.isBlank()
            ? directory
            : resolve(directory, raw.dataDirectory.strip());
    if (data != null) {
      put(properties, "data-directory", data.toString());
    }
    put(properties, "storage-path", raw.storagePath);

    return properties;
  }

  /** A configured path: absolute as given, relative against {@code base}. */
  private static Path resolve(final Path base, final String configured) {
    final Path path = Path.of(configured);
    return path.isAbsolute() || base == null ? path : base.resolve(path);
  }

  private static void put(final Map<String, Object> properties, final String name, final Object value) {
    if (value == null || (value instanceof String text && text.isBlank())) {
      return;
    }
    properties.put("daikin." + name, value instanceof String text ? text.strip() : value);
  }

  private static Raw read(final Path file) {
    if (!Files.isReadable(file)) {
      throw new SettingsException(
          "cannot read the configuration file "
              + file.toAbsolutePath()
              + ". Copy daikin.config.example.json and fill in your Daikin credentials.");
    }
    try {
      return new ObjectMapper().readValue(Files.readString(file), Raw.class);
    } catch (IOException | JacksonException e) {
      throw new SettingsException(
          "could not parse " + file.toAbsolutePath() + ": " + e.getMessage(), e);
    }
  }
}
