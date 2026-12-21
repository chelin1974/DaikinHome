package io.github.chelin1974.daikinhome.web;

import io.github.chelin1974.daikinhome.DaikinHomeBridge;
import jakarta.annotation.PostConstruct;
import java.util.function.IntConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Turns a dead HomeKit advertisement into a failed liveness probe, and then a restart.
 *
 * <p>Without this the liveness probe is decorative. The bridge's mDNS responder can die —
 * a network change is enough — and from then on nothing in Apple Home can reach the
 * bridge, while the JVM, Tomcat and the REST API all carry on perfectly healthy. Both
 * {@code /actuator/health/liveness} and a Kubernetes probe pointed at it would keep
 * answering 200 forever.
 *
 * <p>Publishing {@link LivenessState#BROKEN} is Spring's own mechanism for "this process
 * is beyond helping itself": {@code /actuator/health/liveness} turns DOWN, a Kubernetes
 * liveness probe fails, and the pod is restarted. Restarting is the correct remedy here,
 * because JmDNS does not recover on its own.
 *
 * <p>BROKEN alone only helps under Kubernetes. Docker marks a container unhealthy and leaves it
 * running ({@code restart: unless-stopped} acts on an exit, never on a failed healthcheck, and
 * compose.yaml's healthcheck deliberately does not read actuator health anyway), and systemd's
 * {@code Restart=on-failure} waits for the process to end. Under either, the thermostats stayed
 * "No Response" until someone restarted the bridge by hand. So after publishing BROKEN this
 * exits with status 70, as the CLI flavour does, and every supervisor restarts it.
 *
 * <p>Readiness is deliberately left alone. The REST API still works and is the only way to
 * read the reason, so pulling the pod out of its Service would hide the diagnosis.
 */
@Component
public class MdnsLivenessMonitor {

  private static final Logger log = LoggerFactory.getLogger(MdnsLivenessMonitor.class);

  private final DaikinHomeBridge bridge;
  private final ApplicationEventPublisher events;

  /** The CLI's exit status for the same failure, so both flavours read the same in a log. */
  static final int ADVERTISEMENT_DEAD_EXIT = 70;

  /**
   * Ends the process. Replaced in tests.
   *
   * <p>From a thread of its own, because {@code System.exit} runs the shutdown hooks and waits
   * for them, and Spring's hook stops the bridge, which shuts down the bridge's scheduler - the
   * very thread the watchdog reports the failure on.
   */
  IntConsumer exit =
      status -> new Thread(() -> System.exit(status), "daikin-bridge-exit").start();

  public MdnsLivenessMonitor(final DaikinHomeBridge bridge, final ApplicationEventPublisher events) {
    this.bridge = bridge;
    this.events = events;
  }

  @PostConstruct
  void subscribe() {
    bridge.onAdvertisementFailure(this::markBroken);
  }

  /** Visible for tests. */
  void markBroken(final String reason) {
    log.error(
        "marking this instance's liveness BROKEN so it gets restarted: {}", reason);
    AvailabilityChangeEvent.publish(events, this, LivenessState.BROKEN);
    log.error("exiting so the service manager restarts the bridge");
    exit.accept(ADVERTISEMENT_DEAD_EXIT);
  }
}
