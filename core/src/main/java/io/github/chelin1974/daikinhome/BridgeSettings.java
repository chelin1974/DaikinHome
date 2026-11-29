package io.github.chelin1974.daikinhome;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Everything the bridge needs to run, already validated and clamped.
 *
 * <p>Deliberately not tied to any config format. The CLI builds one of these from a JSON
 * file; the Spring Boot service builds one from {@code application.yml}, environment
 * variables or anything else Spring binds. Validation lives here so both routes reject the
 * same mistakes with the same message.
 *
 * <p>Which credentials are required depends on {@link #backend()}: the Open API needs an API
 * key, email and integrator token; the SkyportHome cloud needs the app's email and password.
 * Fields the chosen backend does not use are null.
 *
 * <p>{@code otlpEndpoint} is where readings go as OpenTelemetry metrics (OTLP/HTTP), or null to
 * not send them.
 */
public record BridgeSettings(
    String apiKey,
    String email,
    String integratorToken,
    String baseUrl,
    Duration pollInterval,
    Duration requestTimeout,
    boolean showIndoorHumidity,
    boolean showOutdoorTemperatureSensor,
    String bridgeName,
    int port,
    Path storagePath,
    Backend backend,
    String password,
    String bindAddress,
    URI otlpEndpoint,
    Duration metricsInterval) {

  /** Which Daikin cloud the bridge talks to. */
  public enum Backend {
    /** The documented Open API: API key, email and integrator token. */
    OPEN_API,

    /**
     * The cloud behind the SkyportHome app: email and password. Needed for accounts Daikin
     * has moved to SkyportHome, which can no longer log in anywhere else.
     */
    SKYPORT;

    /**
     * Parses a config value. Accepts the enum names plus the obvious spellings
     * ({@code openapi}, {@code open-api}, {@code skyport}, {@code skyporthome}).
     */
    public static Backend parse(final String value) {
      final var normalised = value.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s_-]", "");
      return switch (normalised) {
        case "openapi", "integrator", "integratorapi" -> OPEN_API;
        case "skyport", "skyporthome", "skyportcloud" -> SKYPORT;
        default ->
            throw new SettingsException(
                "unknown backend \"" + value + "\". Use \"skyport\" (email and password, for"
                    + " accounts on the SkyportHome app) or \"openapi\" (API key and"
                    + " integrator token).");
      };
    }
  }

  /**
   * Daikin documents a polling floor of one request per thermostat every three minutes.
   * Polling faster gets the integration rate limited, so the bridge refuses to go below
   * this no matter what the configuration says.
   */
  public static final Duration MIN_POLL_INTERVAL = Duration.ofSeconds(180);

  /**
   * How long a change takes to appear in the cloud's own view of the thermostat. Daikin
   * documents a 15 second minimum; the extra margin avoids reading back a stale value and
   * bouncing the Home app UI.
   */
  public static final Duration WRITE_SETTLE = Duration.ofSeconds(20);

  /**
   * How long to batch characteristic writes before sending them. Changing mode and
   * temperature in the Home app produces several writes within a few hundred milliseconds;
   * they collapse into one API call.
   */
  public static final Duration WRITE_DEBOUNCE = Duration.ofMillis(750);

  public static final Duration MIN_REQUEST_TIMEOUT = Duration.ofSeconds(5);

  /** How often readings go to the metrics endpoint unless configured otherwise. */
  public static final Duration DEFAULT_METRICS_INTERVAL = Duration.ofSeconds(60);
  public static final Duration MIN_METRICS_INTERVAL = Duration.ofSeconds(10);

  /** Where Prometheus 3 accepts OTLP/HTTP metrics, relative to its base URL. */
  public static final String PROMETHEUS_OTLP_PATH = "/api/v1/otlp/v1/metrics";
  public static final String DEFAULT_BRIDGE_NAME = "Daikin One";
  public static final int DEFAULT_PORT = 51826;
  public static final String DEFAULT_STATE_FILE = "daikin-home.state.json";

  /** Thrown when the supplied settings cannot produce a working bridge. */
  public static class SettingsException extends RuntimeException {
    public SettingsException(final String message) {
      super(message);
    }

    public SettingsException(final String message, final Throwable cause) {
      super(message, cause);
    }
  }

  /** A configured path: absolute as given, relative against {@code base}. */
  private static Path resolveAgainst(final Path base, final String configured) {
    final Path path = Path.of(configured);
    return path.isAbsolute() || base == null ? path : base.resolve(path);
  }

  public static Builder builder() {
    return new Builder();
  }

  /** Redacts credentials, so a settings object can be logged safely. */
  @Override
  public String toString() {
    return "BridgeSettings[backend="
        + backend
        + ", email="
        + email
        + ", baseUrl="
        + baseUrl
        + ", pollInterval="
        + pollInterval
        + ", bridgeName="
        + bridgeName
        + ", port="
        + port
        + ", bindAddress="
        + bindAddress
        + ", storagePath="
        + storagePath
        + ", otlpEndpoint="
        + otlpEndpoint
        + "]";
  }

  /** True when the caller asked for a faster poll than Daikin permits. */
  public static boolean pollIntervalWasClamped(final Integer requestedSeconds) {
    return requestedSeconds != null
        && Duration.ofSeconds(requestedSeconds).compareTo(MIN_POLL_INTERVAL) < 0;
  }

  /**
   * Collects raw values and applies defaults, clamping and validation on {@link #build()}.
   *
   * <p>Null means "not supplied" for every setter, so a config source can pass through
   * whatever it has without special-casing absent values.
   */
  public static final class Builder {
    private String apiKey;
    private String email;
    private String integratorToken;
    private String baseUrl;
    private Integer pollIntervalSeconds;
    private Integer requestTimeoutSeconds;
    private Boolean showIndoorHumidity;
    private Boolean showOutdoorTemperatureSensor;
    private String bridgeName;
    private Integer port;
    private String storagePath;
    private String dataDirectory;
    private Path storageDirectory;
    private String backend;
    private String password;
    private String bindAddress;
    private String prometheusUrl;
    private String otlpEndpoint;
    private Integer metricsIntervalSeconds;

    /**
     * Base URL of a Prometheus 3 started with {@code --web.enable-otlp-receiver}, such as
     * {@code http://localhost:9090}. Readings go to its OTLP endpoint.
     */
    public Builder prometheusUrl(final String value) {
      this.prometheusUrl = value;
      return this;
    }

    /** Full OTLP/HTTP metrics URL, for a collector or anything other than Prometheus. Wins over prometheusUrl. */
    public Builder otlpEndpoint(final String value) {
      this.otlpEndpoint = value;
      return this;
    }

    /** Seconds between metric pushes; at least 10, 60 when absent. */
    public Builder metricsIntervalSeconds(final Integer value) {
      this.metricsIntervalSeconds = value;
      return this;
    }

    public Builder apiKey(final String value) {
      this.apiKey = value;
      return this;
    }

    public Builder email(final String value) {
      this.email = value;
      return this;
    }

    public Builder integratorToken(final String value) {
      this.integratorToken = value;
      return this;
    }

    public Builder baseUrl(final String value) {
      this.baseUrl = value;
      return this;
    }

    public Builder pollIntervalSeconds(final Integer value) {
      this.pollIntervalSeconds = value;
      return this;
    }

    public Builder requestTimeoutSeconds(final Integer value) {
      this.requestTimeoutSeconds = value;
      return this;
    }

    public Builder showIndoorHumidity(final Boolean value) {
      this.showIndoorHumidity = value;
      return this;
    }

    public Builder showOutdoorTemperatureSensor(final Boolean value) {
      this.showOutdoorTemperatureSensor = value;
      return this;
    }

    public Builder bridgeName(final String value) {
      this.bridgeName = value;
      return this;
    }

    public Builder port(final Integer value) {
      this.port = value;
      return this;
    }

    /** Where every written file lands; relative to the config file, or absolute. */
    public Builder dataDirectory(final String value) {
      this.dataDirectory = value;
      return this;
    }

    public Builder storagePath(final String value) {
      this.storagePath = value;
      return this;
    }

    /**
     * {@code skyport} or {@code openapi}. When absent, a password without an API key means
     * {@code skyport}; anything else means {@code openapi}.
     */
    public Builder backend(final String value) {
      this.backend = value;
      return this;
    }

    /**
     * LAN address to advertise HomeKit on, e.g. {@code 192.168.1.20}. Null picks one
     * automatically; set it when the Home app cannot find the bridge.
     */
    public Builder bindAddress(final String value) {
      this.bindAddress = value;
      return this;
    }

    /** SkyportHome app password. Used by the {@code skyport} backend only. */
    public Builder password(final String value) {
      this.password = value;
      return this;
    }

    /** Where the state file lands when {@code storagePath} is not given. */
    public Builder storageDirectory(final Path value) {
      this.storageDirectory = value;
      return this;
    }

    public BridgeSettings build() {
      Backend chosen;
      if (!isBlank(backend)) {
        chosen = Backend.parse(backend);
      } else if (isBlank(apiKey) && !isBlank(password)) {
        chosen = Backend.SKYPORT;
      } else {
        chosen = Backend.OPEN_API;
      }

      final var missing = new ArrayList<String>();
      if (chosen == Backend.SKYPORT) {
        if (isBlank(email)) {
          missing.add("email");
        }
        // Not isBlank: a password of spaces is unusual but not invalid.
        if (password == null || password.isEmpty()) {
          missing.add("password");
        }
        if (!missing.isEmpty()) {
          throw new SettingsException(
              "missing required setting"
                  + (missing.size() > 1 ? "s" : "")
                  + " for the skyport backend: "
                  + String.join(", ", missing)
                  + ". Use the email and password you sign in to the SkyportHome app with.");
        }
      } else {
        if (isBlank(apiKey)) {
          missing.add("apiKey");
        }
        if (isBlank(email)) {
          missing.add("email");
        }
        if (isBlank(integratorToken)) {
          missing.add("integratorToken");
        }
        if (!missing.isEmpty()) {
          throw new SettingsException(
              "missing required setting"
                  + (missing.size() > 1 ? "s" : "")
                  + ": "
                  + String.join(", ", missing)
                  + ". In the Daikin One app, request an integrator token under \"Daikin One"
                  + " Care -> home integration\" and read the API key from the developer menu"
                  + " in the same section. If your account has moved to the SkyportHome app,"
                  + " set \"backend\": \"skyport\" with your email and password instead.");
        }
      }

      final Duration requested =
          Duration.ofSeconds(pollIntervalSeconds == null ? 180 : pollIntervalSeconds);
      final Duration poll = requested.compareTo(MIN_POLL_INTERVAL) < 0 ? MIN_POLL_INTERVAL : requested;

      Duration timeout =
          Duration.ofSeconds(requestTimeoutSeconds == null ? 20 : requestTimeoutSeconds);
      if (timeout.compareTo(MIN_REQUEST_TIMEOUT) < 0) {
        timeout = MIN_REQUEST_TIMEOUT;
      }

      // One rule, shared with the SpanHome and CellGateHome bridges: an absolute storagePath
      // is taken as given, and a relative one is resolved against the configuration file's
      // own directory - never the process working directory, which is whatever happened to
      // launch the bridge and differs between a shell, a systemd unit and a container.
      //
      // This also keeps the two flavours of this bridge in step. The CLI resolved a relative
      // path against the working directory while the service resolved it against the config
      // file, so "storagePath": "data/daikin-home.state.json" meant two different files
      // depending on which jar you ran - and losing track of that file un-pairs every
      // controller.
      // Where everything the bridge writes goes. Only the pairing state today, but the same
      // setting as the SpanHome and CellGateHome bridges, so one answer covers all three and a
      // second written file later needs no new knob. Relative to the configuration file's
      // directory, or absolute; unset it is that directory, so nothing moves for an existing
      // setup.
      final Path data =
          isBlank(dataDirectory)
              ? storageDirectory
              : resolveAgainst(storageDirectory, dataDirectory.trim());

      Path storage;
      if (!isBlank(storagePath)) {
        final Path configured = Path.of(storagePath.trim());
        storage = configured.isAbsolute() || data == null ? configured : data.resolve(configured);
      } else if (data != null) {
        storage = data.resolve(DEFAULT_STATE_FILE);
      } else {
        storage = Path.of(DEFAULT_STATE_FILE);
      }

      URI metricsEndpoint = null;
      if (!isBlank(otlpEndpoint)) {
        metricsEndpoint = httpUri("otlpEndpoint", otlpEndpoint.trim());
      } else if (!isBlank(prometheusUrl)) {
        metricsEndpoint = httpUri("prometheusUrl",
            prometheusUrl.trim().replaceAll("/+$", "") + PROMETHEUS_OTLP_PATH);
      }
      final Duration metrics = metricsIntervalSeconds == null
          ? DEFAULT_METRICS_INTERVAL
          : Duration.ofSeconds(Math.max(MIN_METRICS_INTERVAL.toSeconds(), metricsIntervalSeconds));

      final var openApi = chosen == Backend.OPEN_API;
      return new BridgeSettings(
          openApi ? apiKey.trim() : null,
          email.trim(),
          openApi ? integratorToken.trim() : null,
          isBlank(baseUrl) ? null : baseUrl.trim(),
          poll,
          timeout,
          showIndoorHumidity == null || showIndoorHumidity,
          showOutdoorTemperatureSensor == null || showOutdoorTemperatureSensor,
          isBlank(bridgeName) ? DEFAULT_BRIDGE_NAME : bridgeName.trim(),
          port == null ? DEFAULT_PORT : port,
          storage,
          chosen,
          openApi ? null : password,
          isBlank(bindAddress) ? null : bindAddress.trim(),
          metricsEndpoint,
          metrics);
    }

    private static URI httpUri(final String setting, final String value) {
      try {
        final URI uri = URI.create(value);
        if (("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null) {
          return uri;
        }
      } catch (IllegalArgumentException e) {
        // fall through
      }
      throw new SettingsException(
          setting + " \"" + value + "\" is not an http(s) URL, such as http://localhost:9090.");
    }

    private static boolean isBlank(final String value) {
      return value == null || value.isBlank();
    }
  }
}
