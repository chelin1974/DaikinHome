package io.github.chelin1974.daikinhome.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.chelin1974.daikinhome.BridgeSettings;
import io.github.chelin1974.daikinhome.ThermostatGateway;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Status of the HomeKit side: is it up, is it paired, what is the setup code. */
@RestController
@RequestMapping(path = "/api/bridge", produces = MediaType.APPLICATION_JSON_VALUE)
public class BridgeController {

  private final ThermostatGateway gateway;
  private final BridgeStatus status;
  private final PasscodeGuard guard;

  public BridgeController(
      final ThermostatGateway gateway, final BridgeStatus status, final PasscodeGuard guard) {
    this.gateway = gateway;
    this.status = status;
    this.guard = guard;
  }

  /**
   * @param setupCode present only while unpaired — withheld afterwards so it does not keep
   *     appearing in responses once it is no longer needed
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record BridgeStatusDto(
      boolean running,
      boolean paired,
      String setupCode,
      String bridgeName,
      int homekitPort,
      long pollIntervalSeconds,
      int thermostatCount,
      String error,
      // False when the mDNS responder has died: the bridge is running but nothing in
      // Apple Home can reach it.
      boolean discoverable,
      String advertisementError,
      // True when a dashboardPasscode is configured, so the page knows whether to ask for
      // one before it tries to change anything.
      boolean passcodeRequired) {}

  @GetMapping
  public BridgeStatusDto status() {
    final var settings = gateway.settings();

    return new BridgeStatusDto(
        gateway.isRunning(),
        gateway.isPaired(),
        gateway.setupCode().orElse(null),
        settings.bridgeName(),
        settings.port(),
        settings.pollInterval().toSeconds(),
        gateway.devices().size(),
        status.lastError(),
        gateway.advertisementFailure().isEmpty(),
        gateway.advertisementFailure().orElse(null),
        guard.enabled());
  }
}
