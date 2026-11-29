package io.github.chelin1974.daikinhome.cli;

import io.github.chelin1974.daikinhome.BridgeSettings;
import io.github.chelin1974.daikinhome.BridgeSettings.SettingsException;
import io.github.chelin1974.daikinhome.DaikinHomeBridge;
import io.github.chelin1974.daikinhome.Failures;
import io.github.chelin1974.daikinhome.JsonConfig;
import io.github.chelin1974.daikinhome.daikin.DaikinExceptions.DaikinAuthException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point for the plain (non-Spring) bridge.
 *
 * <pre>
 *   java -jar daikin-home.jar --config daikin.config.json
 *   java -jar daikin-home.jar --config daikin.config.json --probe
 * </pre>
 *
 * <p>Runs until interrupted. Something has to keep it alive — a systemd unit, a Docker
 * container, or launchd — and it has to be on the same network as the Home hub.
 */
public final class Main {

  private static final Logger log = LoggerFactory.getLogger(Main.class);

  private Main() {}

  public static void main(final String[] args) {
    final var options = parseArgs(args);

    if (options.containsKey("help") || options.containsKey("h")) {
      System.out.println(
          """
          usage: java -jar daikin-home.jar [options]

            --config <path>   configuration file (default: daikin.config.json)
            --probe           authenticate, list thermostats, dump raw JSON, and exit
            --help            show this message
          """);
      return;
    }

    final Path configPath = Path.of(options.getOrDefault("config", "daikin.config.json"));

    try {
      final var settings = JsonConfig.load(configPath);

      if (options.containsKey("probe")) {
        System.exit(ProbeTool.run(settings));
      }

      if (BridgeSettings.pollIntervalWasClamped(
          JsonConfig.requestedPollIntervalSeconds(configPath))) {
        log.warn(
            "pollIntervalSeconds was raised to {}s: Daikin rate limits integrations that poll"
                + " a thermostat more than once every three minutes.",
            BridgeSettings.MIN_POLL_INTERVAL.toSeconds());
      }

      final var bridge = new DaikinHomeBridge(settings);
      Runtime.getRuntime().addShutdownHook(new Thread(bridge::stop, "daikin-home-shutdown"));

      // If the mDNS responder dies the bridge is invisible to Apple Home and JmDNS will
      // not recover, so the only fix is a fresh process. Exit non-zero and let the
      // supervisor restart us - daikin-home.service sets Restart=on-failure. Run by hand
      // without a supervisor, this stops instead of pretending to work.
      bridge.onAdvertisementFailure(
          reason -> {
            log.error("exiting so the service manager restarts the bridge: {}", reason);
            System.exit(70);
          });

      bridge.start();
      bridge.awaitTermination();
    } catch (SettingsException e) {
      log.error("configuration problem: {}", e.getMessage());
      System.exit(1);
    } catch (DaikinAuthException e) {
      log.error("{}", e.getMessage());
      System.exit(1);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      // The whole cause chain: the outermost message names the operation, the cause names
      // the fault, and only the two together say what to do about it.
      log.error("failed to start: {}", Failures.describe(e), e);
      System.exit(1);
    }
  }

  /** Parses {@code --key value} and {@code --flag} into a map. */
  static Map<String, String> parseArgs(final String[] args) {
    final var options = new LinkedHashMap<String, String>();
    for (var i = 0; i < args.length; i++) {
      if (!args[i].startsWith("--")) {
        continue;
      }
      final var key = args[i].substring(2);
      if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
        options.put(key, args[++i]);
      } else {
        options.put(key, "true");
      }
    }
    return options;
  }
}
