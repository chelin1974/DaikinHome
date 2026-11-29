package io.github.chelin1974.daikinhome;

import io.github.chelin1974.daikinhome.daikin.DaikinCloud;
import io.github.chelin1974.daikinhome.daikin.DaikinDevice;
import io.github.chelin1974.daikinhome.daikin.DaikinDeviceSummary;
import io.github.chelin1974.daikinhome.daikin.DaikinExceptions.DaikinAuthException;
import io.github.chelin1974.daikinhome.homekit.DaikinThermostat;
import io.github.chelin1974.daikinhome.homekit.FileAuthInfo;
import io.github.chelin1974.daikinhome.homekit.MdnsWatchdog;
import io.github.chelin1974.daikinhome.homekit.OutdoorTemperatureSensor;
import io.github.hapjava.server.HomekitAccessoryCategories;
import io.github.hapjava.server.impl.HomekitRoot;
import io.github.hapjava.server.impl.HomekitServer;
import javax.jmdns.JmDNS;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Discovers Daikin thermostats, publishes them to HomeKit, and keeps them refreshed.
 *
 * <p>Embeddable on purpose: {@link #start()} returns as soon as the bridge is up rather than
 * blocking, so a CLI can park on {@link #awaitTermination()} while a Spring Boot service
 * simply keeps it as a bean. The accessors below let a front end read and change thermostat
 * state through the same code path HomeKit uses.
 */
public final class DaikinHomeBridge implements ThermostatGateway, AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(DaikinHomeBridge.class);

  /** HomeKit reserves accessory ID 1 for the bridge itself. */
  private static final int FIRST_ACCESSORY_ID = 2;

  private final BridgeSettings settings;
  private final DaikinCloud client;
  private final ScheduledExecutorService scheduler =
      Executors.newScheduledThreadPool(
          2,
          runnable -> {
            final Thread thread = new Thread(runnable, "daikin-home");
            thread.setDaemon(true);
            return thread;
          });

  private final Map<String, DaikinDeviceSummary> summaries = new LinkedHashMap<>();
  private final Map<String, DaikinThermostat> thermostats = new LinkedHashMap<>();
  private final Map<String, OutdoorTemperatureSensor> outdoorSensors = new LinkedHashMap<>();
  private final CountDownLatch terminated = new CountDownLatch(1);

  private HomekitServer server;
  private HomekitRoot bridge;
  private FileAuthInfo authInfo;
  private MdnsWatchdog mdnsWatchdog;
  private JmDNS jmdns;
  private volatile Consumer<String> advertisementFailureListener = reason -> {};
  private io.github.chelin1974.daikinhome.metrics.OtlpExporter exporter;
  private volatile boolean running;
  private volatile boolean shuttingDown;

  public DaikinHomeBridge(final BridgeSettings settings) {
    this(settings, DaikinClients.create(settings));
  }

  /** Injects a client, so tests can point the bridge at a local server. */
  public DaikinHomeBridge(final BridgeSettings settings, final DaikinCloud client) {
    this.settings = settings;
    this.client = client;
  }

  /**
   * Discovers thermostats, publishes them to HomeKit, and starts polling.
   *
   * <p>Returns once the bridge is listening. Throws if the credentials are rejected — that
   * is not something to retry past.
   */
  public synchronized void start() throws IOException {
    if (running) {
      return;
    }

    log.info("connecting to {} ({} backend)", client.baseUrl(), settings.backend());
    final List<DaikinDeviceSummary> devices = client.getDevices();

    if (devices.isEmpty()) {
      log.warn(
          "the Daikin account has no thermostats this backend can see. {}",
          DaikinClients.noDevicesHint(settings));
      return;
    }

    authInfo = FileAuthInfo.loadOrCreate(settings.storagePath());
    final InetAddress address = NetworkAddresses.resolve(settings.bindAddress());
    if (address.isLoopbackAddress()) {
      log.warn(
          "advertising HomeKit on {}, a loopback address your iPhone cannot reach. Set"
              + " \"bindAddress\" to this machine's LAN IP.",
          address.getHostAddress());
    }
    // The bridge creates the JmDNS instance itself rather than letting HAP-Java do it:
    // a delegate - the callback that fires when JmDNS gives up recovering - can only be
    // installed on an instance we hold. HomekitServer(JmDNS, port) then advertises
    // through it and binds HTTP to jmdns.getInetAddress(), which is this same address.
    mdnsWatchdog = new MdnsWatchdog(address, this::onAdvertisementDead);
    jmdns = mdnsWatchdog.createJmDns(address);
    server = new HomekitServer(jmdns, settings.port());
    bridge =
        server.createBridge(
            authInfo,
            settings.bridgeName(),
            HomekitAccessoryCategories.BRIDGES,
            "Daikin",
            "Daikin One Bridge",
            "daikin-home-bridge",
            "1.0.0",
            "1.0.0");

    var nextId = FIRST_ACCESSORY_ID;

    for (final var summary : devices) {
      // Read the thermostat before publishing it. HomeKit fixes a characteristic's
      // permitted range when the service is built, so the setpoint limits have to be known
      // first, or the sliders are stuck on HAP's generic defaults.
      final var initial = readInitialState(summary);

      final var thermostat =
          new DaikinThermostat(
              nextId++,
              summary,
              initial,
              client,
              scheduler,
              settings.showIndoorHumidity(),
              () -> refresh(summary.id()));

      summaries.put(summary.id(), summary);
      thermostats.put(summary.id(), thermostat);
      bridge.addAccessory(thermostat);

      if (settings.showOutdoorTemperatureSensor() && hasOutdoorReading(initial)) {
        final var sensor =
            new OutdoorTemperatureSensor(
                nextId++, summary.name() + " Outdoor", summary.id() + "-outdoor", initial);
        outdoorSensors.put(summary.id(), sensor);
        bridge.addAccessory(sensor);
      }

      log.info(
          "added thermostat \"{}\"{}",
          summary.name(),
          summary.locationName() == null ? "" : " at " + summary.locationName());
    }

    bridge.start();
    running = true;
    log.info(
        "HomeKit bridge \"{}\" advertised at {}:{}",
        settings.bridgeName(),
        address.getHostAddress(),
        settings.port());

    if (!isPaired()) {
      log.info("");
      log.info("  +------------------------------------------+");
      log.info("  |  Add the bridge in the Home app using     |");
      log.info("  |  setup code:  {}                 |", authInfo.getPin());
      log.info("  +------------------------------------------+");
      log.info("");
    }

    mdnsWatchdog.schedule(scheduler, MdnsWatchdog.DEFAULT_PROBE_INTERVAL);

    scheduler.scheduleWithFixedDelay(
        this::refreshAll,
        settings.pollInterval().toSeconds(),
        settings.pollInterval().toSeconds(),
        TimeUnit.SECONDS);

    log.info(
        "polling {} thermostat(s) every {}s",
        thermostats.size(),
        settings.pollInterval().toSeconds());

    if (settings.otlpEndpoint() != null) {
      // Its own thread: a slow or missing metrics backend never holds up HomeKit.
      exporter = new io.github.chelin1974.daikinhome.metrics.OtlpExporter(
          settings.otlpEndpoint(), this, settings.metricsInterval(), "1.0.0");
      exporter.start();
    }
  }

  /** Blocks until {@link #stop()} is called. */
  public void awaitTermination() throws InterruptedException {
    terminated.await();
  }

  public synchronized void stop() {
    if (shuttingDown) {
      return;
    }
    shuttingDown = true;
    running = false;

    if (exporter != null) {
      exporter.close();
    }
    thermostats.values().forEach(DaikinThermostat::dispose);
    if (mdnsWatchdog != null) {
      mdnsWatchdog.stop();
    }
    scheduler.shutdownNow();
    if (bridge != null) {
      bridge.stop();
    }
    if (server != null) {
      server.stop();
    }
    if (jmdns != null) {
      try {
        // Ours to close, since start() created it.
        jmdns.close();
      } catch (IOException e) {
        log.debug("could not close JmDNS cleanly: {}", e.getMessage());
      }
    }
    terminated.countDown();
  }

  @Override
  public void close() {
    stop();
  }

  // ------------------------------------------------------------------ state

  @Override
  public boolean isRunning() {
    return running;
  }

  /**
   * Why Apple Home can no longer reach this bridge, or empty while it still can.
   *
   * <p>Separate from {@link #isRunning()} on purpose. A bridge whose mDNS responder has
   * died is still running - still polling, still serving HTTP - and still completely
   * invisible to HomeKit. Treating those as one flag is what let the failure go unnoticed.
   */
  @Override
  public Optional<String> advertisementFailure() {
    return mdnsWatchdog == null ? Optional.empty() : mdnsWatchdog.deadReason();
  }

  /**
   * Called once if the HomeKit advertisement dies.
   *
   * <p>The bridge keeps serving either way, so that the reason stays readable; it is for
   * the caller to decide what to do about it. The Spring front end marks the application's
   * liveness BROKEN so a Kubernetes probe restarts the pod; the CLI exits non-zero so
   * systemd does.
   */
  public void onAdvertisementFailure(final Consumer<String> listener) {
    this.advertisementFailureListener = listener == null ? reason -> {} : listener;
  }

  private void onAdvertisementDead(final String reason) {
    try {
      advertisementFailureListener.accept(reason);
    } catch (RuntimeException e) {
      log.warn("the advertisement-failure listener failed: {}", e.getMessage());
    }
  }

  @Override
  public BridgeSettings settings() {
    return settings;
  }

  public DaikinCloud client() {
    return client;
  }

  /** True once at least one controller has paired with the bridge. */
  @Override
  public boolean isPaired() {
    return authInfo != null && authInfo.hasUser();
  }

  /**
   * The HomeKit setup code, present only while the bridge is unpaired.
   *
   * <p>Withheld after pairing so it does not leak from an API response or a status page
   * once it no longer needs to be shown.
   */
  @Override
  public Optional<String> setupCode() {
    return authInfo == null || authInfo.hasUser()
        ? Optional.empty()
        : Optional.of(authInfo.getPin());
  }

  /** Every thermostat the bridge published, in discovery order. */
  @Override
  public List<DaikinDeviceSummary> devices() {
    return List.copyOf(summaries.values());
  }

  @Override
  public Optional<DaikinDeviceSummary> device(final String deviceId) {
    return Optional.ofNullable(summaries.get(deviceId));
  }

  /** Last known state of one thermostat. Served from cache; never hits the network. */
  @Override
  public DaikinDevice state(final String deviceId) {
    return thermostat(deviceId).state();
  }

  /**
   * Applies a change immediately and returns what was actually sent.
   *
   * <p>Goes through the same accessory the Home app drives, so HomeKit sees the new value
   * at once and the follow-up refresh is scheduled as usual.
   */
  @Override
  public Mapping.MspUpdate apply(final String deviceId, final Mapping.Desired desired, final Mapping.Anchor anchor) {
    return thermostat(deviceId).applyNow(desired, anchor);
  }

  /** Re-reads one thermostat from the Daikin cloud and republishes it to HomeKit. */
  @Override
  public void refresh(final String deviceId) {
    if (shuttingDown) {
      return;
    }

    final var thermostat = thermostats.get(deviceId);
    if (thermostat == null) {
      return;
    }

    try {
      final var device = client.getDevice(deviceId);
      thermostat.applyState(device);
      final var sensor = outdoorSensors.get(deviceId);
      if (sensor != null) {
        sensor.applyState(device);
      }
    } catch (DaikinAuthException e) {
      log.error("Daikin rejected the credentials: {}", e.getMessage());
    } catch (RuntimeException e) {
      log.warn("could not refresh \"{}\": {}", thermostat.displayName(), e.getMessage());
    }
  }

  public void refreshAll() {
    // Sequential on purpose: the client paces requests anyway, and a burst of parallel
    // reads is exactly what Daikin rate limits.
    for (final var deviceId : new ArrayList<>(thermostats.keySet())) {
      if (shuttingDown) {
        return;
      }
      refresh(deviceId);
    }
  }

  /**
   * Whether an outdoor sensor would show a real value.
   *
   * <p>The Open API always reports {@code tempOutdoor}, so its sensor is published even when
   * the startup read failed. Where the Skyport payload keeps the outdoor temperature is not
   * yet confirmed, and a sensor stuck at 0° is worse than none, so there it is published only
   * when the first read found one.
   */
  private boolean hasOutdoorReading(final DaikinDevice initial) {
    if (settings.backend() != BridgeSettings.Backend.SKYPORT) {
      return true;
    }
    if (initial.tempOutdoor == null) {
      log.info(
          "no outdoor temperature found for \"{}\"; skipping the outdoor sensor. Run --probe"
              + " and check the skyport block if your system has an outdoor sensor.",
          initial.name);
      return false;
    }
    return true;
  }

  private DaikinThermostat thermostat(final String deviceId) {
    final var thermostat = thermostats.get(deviceId);
    if (thermostat == null) {
      throw new NoSuchElementException("no thermostat with id " + deviceId);
    }
    return thermostat;
  }

  /**
   * Reads a thermostat at startup.
   *
   * <p>A thermostat that cannot be read right now is still published, using defaults, so a
   * cloud hiccup at boot does not leave the accessory missing from Home entirely.
   */
  private DaikinDevice readInitialState(final DaikinDeviceSummary summary) {
    try {
      return client.getDevice(summary.id());
    } catch (DaikinAuthException e) {
      throw e;
    } catch (RuntimeException e) {
      log.warn(
          "could not read \"{}\" at startup, publishing it with default ranges: {}",
          summary.name(),
          e.getMessage());
      final var placeholder = new DaikinDevice();
      placeholder.id = summary.id();
      placeholder.name = summary.name();
      return placeholder;
    }
  }
}
