# DaikinHome

Puts a Daikin One thermostat into Apple Home.

Daikin has not announced native HomeKit or Matter support for the One family, and its
documentation still points at Daikin's own app and cloud. But Daikin does publish a
[Cloud Open API](https://daikinone.com/openapi/) covering the **One+**, **One Touch** and
**One Lite** thermostats, with read *and* write access. This project sits on that API and
speaks the HomeKit Accessory Protocol directly, via
[HAP-Java](https://github.com/hap-java/HAP-Java) — the library behind
[openHAB's HomeKit add-on](https://www.openhab.org/addons/bindings/homekit/).

```
Daikin One  →  Daikin Cloud Open API  →  this bridge  →  Apple Home / Siri
```

No Homebridge, no Home Assistant, no Node.js. No hardware changes, no replacing the
thermostat, and the Daikin app keeps working exactly as before. It can also send every reading
to Prometheus as OpenTelemetry metrics, for history and Grafana.

**Contents:** [Which backend](#which-backend-open-api-or-skyporthome) ·
[What shows up in Home](#what-shows-up-in-home) · [Requirements](#requirements) ·
[Getting your Daikin credentials](#getting-your-daikin-credentials) ·
[Getting started](#getting-started) · [Running it as a service](#running-it-as-a-service) ·
[Configuration](#configuration) · [Spring Boot service](#run-spring-boot-service) ·
[History with Prometheus](#history-with-prometheus-opentelemetry) ·
[Troubleshooting](#troubleshooting)

## Which backend: Open API or SkyportHome

In 2026 Daikin renamed the Daikin One Home app to **SkyportHome** and started moving accounts,
one at a time, to a new cloud (`api.skyportcloud.com`). A moved account can no longer log in
to the old endpoints: with the right password it gets `400 {"message":"NotAuthorizedException"}`,
which looks exactly like a wrong password. Homebridge's `homebridge-daikin-oneplus` fails this
way on moved accounts.

The bridge supports both clouds. Pick with `"backend"` in the config:

| `backend` | Logs in with | Use it when |
| --- | --- | --- |
| `skyport` | the email and password you use in the SkyportHome app | your account is on SkyportHome |
| `openapi` *(default)* | API key + email + integrator token | the documented Open API works for your account |

**Not sure which you're on?** Run this (the leading space keeps it out of your shell history):

```bash
 curl -s -X POST https://api.skyportcloud.com/users/auth/login \
   -H "Content-Type: application/json" \
   -d '{"email":"you@example.com","password":"YOUR_PASSWORD"}'
```

A reply containing `AccessToken` means your account is on SkyportHome: use `skyport`.
`Incorrect e-mail or password.` means a typo; anything else, try `openapi`.

The `skyport` backend uses an API that Daikin has not published. Its endpoints and payload
format come from the SkyportHome web client, as mapped in
[apetrycki/daikinskyport#156](https://github.com/apetrycki/daikinskyport/issues/156). It can
change without notice. See [SkyportHome backend](#skyporthome-backend) for what it does and
doesn't cover.

## Two ways to run it

Same bridge, same behaviour. Pick by what you need around it.

| | **CLI** (`cli/`) | **Spring Boot service** (`web/`) |
| --- | --- | --- |
| Jar | `cli/target/daikin-home.jar` (~9 MB) | `web/target/daikin-home-web.jar` (~32 MB) |
| Config | a JSON file | the same JSON file, or `application.yml`, env vars, CLI args |
| HomeKit | yes | yes |
| REST API | — | yes |
| Thermostat Board page | — | yes, on `/` |
| Health checks / metrics | — | `/actuator/health` |
| Use it when | you just want the thermostat in Home | you want a page to look at, or it reachable from your own automations or monitoring |

Both build from the same `core/` module, so a fix in the Daikin client or the HomeKit
mapping applies to both.

## What shows up in Home

| Home app | Backed by |
| --- | --- |
| Thermostat tile — Off / Heat / Cool / Auto | `mode` |
| Current temperature | `tempIndoor` |
| Target temperature, and heat/cool thresholds in Auto | `heatSetpoint` / `coolSetpoint` |
| Heating / Cooling / Idle status | `equipmentStatus` |
| Indoor humidity | `humIndoor` |
| Outdoor temperature sensor *(optional)* | `tempOutdoor` |

Everything works with Siri and with Home automations.

## Requirements

- **Java 27**: `brew install openjdk@27` on a Mac, `sudo apt install openjdk-27-jre-headless`
  on Debian or Ubuntu. Maven to build (`brew install maven`, `sudo apt install maven`). The
  build targets 27, so an older JDK will not compile it. Note that 27 is a six-month release
  rather than an LTS — it is superseded by 28 in March 2027. The Docker image bundles its own
  JDK, so the container needs nothing installed here.
- **A machine that stays on**, on the same LAN as your Home hub — a Raspberry Pi, a NAS, a
  spare Mac. HomeKit finds the bridge over mDNS, so it has to be on the same network segment
  as your Apple TV or HomePod. Don't put it behind Docker's default bridge network unless
  you use `--network host`.
- Remote access (away from home) needs a Home Hub, exactly as with any HomeKit accessory.

## Getting your Daikin credentials

**`skyport` backend:** nothing to fetch. Use the email and password you sign in to the
SkyportHome app with. Start from `daikin.config.skyport.example.json`.

**`openapi` backend:** you need three things: an **API key**, the **email address** on your Daikin One account, and
an **integrator token**. All three come from the Daikin One Home app (the same app is branded
Amana or Goodman on those systems, and Daikin's own docs call it the "SkyportHome" app — the
menus are identical).

**1. Request the integrator token.** In the app: **Daikin One Care → home integration → get
integration token**. You have to accept the Integration Token Terms and re-enter your account
password. The token is tied to the account that *owns* the thermostat — if someone else in
the household owns it, the token has to be generated on their account.

**2. Enable the developer menu**, which is where the API key lives:

- **iOS** — open the system **Settings** app, scroll to the Daikin One app, and switch on
  **developer menu**.
- **Android** — in the app, go to **Daikin One Care → home integration** and tap the page
  description **five times**.

**3. Get the API key.** Back in the app: **Daikin One Care → home integration → developer**.
Accept the Daikin B2B Terms and the Open API License Terms, and the API key is shown there.

Keep both the API key and the integrator token secret — together they grant full control of
your HVAC system.

## Getting started

**1. Build.** From the repo folder:

```bash
mvn package
```

This builds both jars: `cli/target/daikin-home.jar` and `web/target/daikin-home-web.jar`.

**2. Configure.** Copy the example for your backend and fill in your credentials:

```bash
# -n never overwrites an existing config. Without it, re-running this on a machine that is
# already set up replaces your real credentials with the example's placeholders - which the
# Daikin API then rejects with HTTP 403.
cp -n daikin.config.skyport.example.json daikin.config.json   # SkyportHome account
cp -n daikin.config.example.json daikin.config.json           # or: Open API
chmod 600 daikin.config.json
$EDITOR daikin.config.json
```

**3. Check your credentials** before going anywhere near HomeKit:

```bash
java -jar cli/target/daikin-home.jar --config daikin.config.json --probe
```

That authenticates, lists your thermostats, and dumps the raw JSON each one returns. Keep
that dump — Daikin's payload varies by model and firmware, and it's the fastest way to tell
"the bridge has a bug" apart from "your thermostat doesn't report that field".

**4. Start it and pair.**

```bash
java -jar cli/target/daikin-home.jar --config daikin.config.json
```

It runs in that terminal until you press **Ctrl+C**, and prints a setup code at startup:

```
  +------------------------------------------+
  |  Add the bridge in the Home app using     |
  |  setup code:  379-96-555                 |
  +------------------------------------------+
```

In the Home app: **+ → Add Accessory → More options… → pick the bridge → enter that code**,
and accept the "uncertified accessory" warning. The thermostats and their outdoor sensor
arrive together.

**5. History (optional).** `docker compose -f compose.history.yaml up -d` starts Prometheus and
Grafana; add `"prometheusUrl": "http://localhost:9090"` to send readings to it. See
[History with Prometheus](#history-with-prometheus-opentelemetry).

Once it works, stop it with Ctrl+C and set it up as a service, below, so it keeps running
without a terminal.

## Running it as a service

Run it as a service so it starts on its own after a reboot and restarts if it crashes. Stop any
copy running in a terminal first: two can't share the HomeKit port. The pairing lives in
`daikin-home.state.json`, so as long as that file comes along, you don't need to pair again.

### macOS (launchd)

On a Mac the bridge runs as a launchd agent: it starts when you log in and is restarted if it
stops.

**1. Create the agent.** From the repo folder, after `mvn package`, paste this whole block.
It records where your Java and the repo are, and writes the agent definition:

```bash
JAVA="$(which java)"
DIR="$(pwd)"
cat > ~/Library/LaunchAgents/io.github.chelin1974.daikinhome.plist <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>io.github.chelin1974.daikinhome</string>
  <key>ProgramArguments</key>
  <array>
    <string>$JAVA</string>
    <string>-jar</string>
    <string>$DIR/cli/target/daikin-home.jar</string>
    <string>--config</string>
    <string>$DIR/daikin.config.json</string>
  </array>
  <key>WorkingDirectory</key><string>$DIR</string>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>$HOME/Library/Logs/daikin-home.log</string>
  <key>StandardErrorPath</key><string>$HOME/Library/Logs/daikin-home.log</string>
</dict>
</plist>
EOF
```

**2. Start it.**

```bash
launchctl bootstrap gui/$(id -u) ~/Library/LaunchAgents/io.github.chelin1974.daikinhome.plist
```

**3. Check the log.** The setup code, if it isn't paired yet, is in it:

```bash
tail -f ~/Library/Logs/daikin-home.log
```

Press Ctrl+C to stop watching; the agent keeps running.

| To | Run |
| --- | --- |
| Restart (after a config change or `mvn package`) | `launchctl kickstart -k gui/$(id -u)/io.github.chelin1974.daikinhome` |
| Stop and remove | `launchctl bootout gui/$(id -u)/io.github.chelin1974.daikinhome` |
| Check it's running | `launchctl print gui/$(id -u)/io.github.chelin1974.daikinhome \| grep state` |
| Read the log | `tail -50 ~/Library/Logs/daikin-home.log` |

The agent runs only while you're logged in and the Mac is awake. A sleeping laptop, lid
closed included, takes the accessories to "No Response" until it wakes. For an always-on
setup, use a Mac mini set to never sleep, or a Linux box.

### Linux (systemd)

On Linux the bridge runs as a systemd service under its own user, from `/opt/daikin-home`.
`daikin-home.service` in this repo is the unit file.

**1. Install Java** (21 or newer), e.g. on Debian or Ubuntu:

```bash
sudo apt install openjdk-21-jre-headless
```

**2. Create a user and a folder for it, and copy in the jar and your config.** If the bridge
was already paired on another machine, copy its `daikin-home.state.json` too, so you don't
have to pair again.

```bash
sudo useradd --system --home-dir /opt/daikin-home --shell /usr/sbin/nologin daikin
sudo mkdir -p /opt/daikin-home
sudo cp cli/target/daikin-home.jar daikin.config.json /opt/daikin-home/
sudo cp daikin-home.state.json /opt/daikin-home/ 2>/dev/null || true
sudo chown -R daikin: /opt/daikin-home
sudo chmod 700 /opt/daikin-home
```

**3. Install and start the service.**

```bash
sudo cp daikin-home.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now daikin-home
```

**4. Check the log.** The setup code, if it isn't paired yet, is in it:

```bash
journalctl -u daikin-home -f
```

| To | Run |
| --- | --- |
| Restart (after a config change) | `sudo systemctl restart daikin-home` |
| Stop / start | `sudo systemctl stop daikin-home` / `sudo systemctl start daikin-home` |
| Check it's running | `systemctl status daikin-home` |
| Read the log | `journalctl -u daikin-home -n 100` |
| Stop it starting at boot | `sudo systemctl disable daikin-home` |

**Firewall.** If the machine runs one, open HomeKit's port and Bonjour:

```bash
sudo ufw allow 51826/tcp   # HomeKit (the "port" setting; 51827 in the SkyportHome example)
sudo ufw allow 5353/udp    # Bonjour, so the Home app can find the bridge
```

For the Spring Boot flavour, use `daikin-home-web.service` instead; see
[Run: Spring Boot service](#run-spring-boot-service).

### Updating

```bash
git pull
mvn package
```

Then restart it: on a Mac, `launchctl kickstart -k gui/$(id -u)/io.github.chelin1974.daikinhome`;
on Linux, copy the new jar over and restart:

```bash
sudo cp cli/target/daikin-home.jar /opt/daikin-home/
sudo systemctl restart daikin-home
```

## Docker and Kubernetes

A `Dockerfile` builds the Spring Boot flavour, `compose.yaml` runs it under plain Docker,
and `deploy/k8s/` holds Kubernetes manifests. Images are published to
`ghcr.io/chelin1974/daikin-home` by `.github/workflows/image.yml` for amd64 and arm64.

```bash
mkdir -p data                               # where the pairing state lives
docker compose up -d                        # reads your daikin.config.json
kubectl apply -k deploy/k8s                 # then create the Secret - see deploy/k8s/README.md
```

### The pairing state is shared with the host

`compose.yaml` bind-mounts `./data` at `/data` and points `DAIKIN_STORAGE_PATH` at
`/data/daikin-home.state.json`, so the pairing state is an ordinary file you can see, back up
and reuse. It used to be a named Docker volume, which meant a bridge you had already added to
the Home app from the command line looked brand new to the container, and you were asked to
pair it a second time.

**If you paired outside Docker and want the container to keep that pairing**, move the state
file in before the first `docker compose up`:

```bash
mkdir -p data
mv daikin-home.state.json data/              # wherever your CLI run wrote it
```

**If you already had the container paired on the old named volume**, copy it out rather than
starting over:

```bash
docker compose down
mkdir -p data
docker run --rm -v daikin-home_daikin-state:/from -v "$PWD/data":/to \
  alpine cp /from/daikin-home.state.json /to/
docker compose up -d
docker volume rm daikin-home_daikin-state   # once you have checked it still pairs
```

To go the other way — container first, CLI afterwards — point the CLI at the same file with
`"storagePath": "data/daikin-home.state.json"` in `daikin.config.json`.

Only ever run **one** of them at a time. Two bridges sharing this file both advertise the same
HomeKit identity and both write the same state, which shows up as accessories flapping to "No
Response".

On a Linux host the container runs as UID 10001 and the bind-mounted directory has to be
writable by it, or the bridge reports `Permission denied` on that path:

```bash
mkdir -p data && sudo chown 10001:10001 data
```

Docker Desktop on a Mac maps ownership for you, so this is not needed there.

`compose.yaml` mounts `./data` and nothing else: the configuration lives in it alongside
everything the bridge writes, which is one directory to mount, one to back up, and one answer
to "where is my pairing state?". The service is pointed at `/data/daikin.config.json` with
`DAIKIN_CONFIG_FILE`, and `DAIKIN_DATA_DIRECTORY=/data` says where the written files go rather
than leaving it to follow the configuration. The SpanHome and CellGateHome bridges are laid out
the same way.

So put your configuration in `data/`:

```bash
mkdir -p data
cp -n daikin.config.example.json data/daikin.config.json   # then fill it in
```

Run outside Docker against the same copy with `--config data/daikin.config.json`, and the two
share one configuration and one pairing. Any single setting can still be overridden with a
`DAIKIN_*` environment variable, which wins over the file.

Kubernetes goes the other way and configures everything through those variables, from a Secret,
which `deploy/k8s/create-secret.sh` builds from the same JSON.

**One thing decides the shape of all of it: HomeKit needs mDNS multicast on your LAN, and
a container on a bridge or overlay network cannot do multicast.** Discovery and resolution
are multicast to `224.0.0.251:5353` on the local link; without it the Home app never finds
the bridge, and a bridge that was already paired stops resolving and shows every accessory
as "No Response".

So both run on the host's network — `network_mode: host` under Docker, `hostNetwork: true`
in Kubernetes. That in turn means:

- The container's ports are the host's ports: `8080` for the REST API, `51826` for HomeKit.
- In Kubernetes the pod must be pinned to a node that is physically on the same LAN as your
  Apple TV or HomePod, which is what the `homekit=true` `nodeSelector` is for. mDNS does not
  cross subnets, so **a cloud cluster cannot host this at all** — it needs a node at home.
- Docker Desktop on macOS and Windows does not give a container the real LAN, so host
  networking does not help there. Run it on a Linux box on your network.

Two more things that are easy to get wrong:

- **The pairing state must be on a volume.** `daikin-home.state.json` holds the bridge's
  HomeKit identity and every paired controller's key; lose it and you re-pair everything.
- **One replica, `strategy: Recreate`.** Two of these would fight over the HomeKit port,
  advertise the same bridge, and write the same state file. A rolling update would deadlock
  on the port.

One failure gets special handling. JmDNS — the mDNS responder HomeKit depends on — can die
under a running bridge, and when it does it never comes back: the bridge keeps serving HTTP
and reporting healthy while being invisible to Apple Home. The bridge now watches for that,
through the library's own `cannotRecoverFromIOError` callback and a periodic check that
multicast still works, and reports it on `/actuator/health` (`discoverable: false`) and
`/api/bridge`. The Spring service also marks its liveness BROKEN so a Kubernetes probe
restarts the pod; the CLI exits 70 so systemd does. That is the difference between a
liveness probe that catches a dead JVM and one that catches the fault you actually hit.

`deploy/k8s/README.md` has the full walkthrough, including why the readiness probe
deliberately avoids `/actuator/health`.

## Configuration

`daikin.config.json`, passed with `--config`. Restart the bridge after changing it. (The Spring
Boot service takes the same settings under `daikin.*`; see below.)

| Setting | Default | Notes |
| --- | --- | --- |
| `backend` | `openapi` | `skyport` or `openapi`. A `password` with no `apiKey` selects `skyport`. |
| `email`, `password` | — | Required for `skyport`. The SkyportHome app login. |
| `apiKey`, `email`, `integratorToken` | — | Required for `openapi`. |
| `pollIntervalSeconds` | `180` | Values below 180 are raised back to 180 (see below). |
| `showIndoorHumidity` | `true` | Adds humidity to the thermostat tile. |
| `showOutdoorTemperatureSensor` | `true` | Separate sensor accessory. |
| `requestTimeoutSeconds` | `20` | Per-request timeout. |
| `bridgeName` | `Daikin One` | Shown while pairing. |
| `port` | `51826` | HomeKit listen port. |
| `bindAddress` | chosen automatically | LAN IP to advertise HomeKit on, e.g. `192.168.1.20`. Set it if the Home app can't find the bridge. |
| `storagePath` | next to the config file | Pairing state — see below. |
| `baseUrl` | Daikin's endpoint | Override only if Daikin moves the API. |
| `prometheusUrl` | none | Prometheus 3 base URL, e.g. `http://localhost:9090`. Sends readings as OpenTelemetry metrics — see below. |
| `otlpEndpoint` | `<prometheusUrl>/api/v1/otlp/v1/metrics` | Full OTLP/HTTP metrics URL, for an OpenTelemetry Collector or other backend. |
| `metricsIntervalSeconds` | `60` | Seconds between metric pushes; at least 10. |

## Run: Spring Boot service

```bash
# The daikin.config.json in the working directory, same as the CLI reads
java -jar web/target/daikin-home-web.jar

# Or a file somewhere else
DAIKIN_CONFIG_FILE=/etc/daikin-home/daikin.config.json \
  java -jar web/target/daikin-home-web.jar

# Or no file at all - environment variables on their own are enough
DAIKIN_BACKEND=skyport DAIKIN_EMAIL=you@example.com DAIKIN_PASSWORD=... \
  java -jar web/target/daikin-home-web.jar
```

Everything the CLI does, plus the Thermostat Board page and an HTTP API on port 8080.

Configuration comes from four places, highest precedence first: command-line arguments,
environment variables, `daikin.config.json`, then the defaults in `application.yml`. The
config file is looked for in the working directory, or wherever `DAIKIN_CONFIG_FILE` points;
if it isn't there and you didn't ask for one, it is simply skipped, so environment variables
alone remain a complete way to configure the service — which is what the Kubernetes
manifests do. Naming a file that then doesn't exist *is* an error, since it can only be a
mistake.

That ordering is the useful part: the file holds your settings once, and a deployment
overrides individual ones without the file being rewritten per environment.

Under the hood these are Spring properties under the `daikin.*` prefix, so `application.yml`
works too:

```yaml
daikin:
  backend: skyport             # or openapi
  email: you@example.com
  password: ...                # skyport
  api-key: ...                 # openapi
  integrator-token: ...        # openapi
  poll-interval-seconds: 180
  bridge-name: Daikin One
  homekit-port: 51826          # not server.port — that's the HTTP port
  storage-path: daikin-home.state.json
server:
  port: 8080
```

**As a service on Linux**, `daikin-home-web.service` is the matching systemd unit. It reads
your credentials from `/etc/daikin-home.env`, so they don't sit in the world-readable unit:

```bash
sudo useradd --system --home-dir /opt/daikin-home --shell /usr/sbin/nologin daikin
sudo mkdir -p /opt/daikin-home
sudo cp web/target/daikin-home-web.jar /opt/daikin-home/
sudo chown -R daikin: /opt/daikin-home
sudo install -m 600 /dev/null /etc/daikin-home.env
sudoedit /etc/daikin-home.env      # DAIKIN_BACKEND=skyport, DAIKIN_EMAIL=..., DAIKIN_PASSWORD=...
sudo cp daikin-home-web.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now daikin-home-web
journalctl -u daikin-home-web -f
```

Add `DAIKIN_PROMETHEUS_URL=http://localhost:9090` to the same file to send metrics.

### REST API

| Method | Path | Does |
| --- | --- | --- |
| `GET` | `/api/thermostats` | Every thermostat with its last polled state |
| `GET` | `/api/thermostats/{id}` | One thermostat |
| `PUT` | `/api/thermostats/{id}` | Change mode and/or setpoints |
| `POST` | `/api/thermostats/{id}/refresh` | Force a read instead of waiting for the next poll |
| `GET` | `/api/bridge` | HomeKit status: running, paired, setup code, whether a passcode is required |
| `GET` | `/actuator/health` | Health, including the bridge |
| `GET` | `/` | The Thermostat Board page |

Modes are strings, not Daikin's integers: `off`, `heat`, `cool`, `auto`, `emergencyHeat`.

```bash
curl -X PUT localhost:8080/api/thermostats/{id} \
  -H 'Content-Type: application/json' \
  -H 'X-Passcode: ...' \
  -d '{"mode":"heat","heatSetpoint":21.5}'
```

`X-Passcode` is needed only when `dashboardPasscode` is set, and only on the two routes that
change something — `PUT /api/thermostats/{id}` and `POST /api/thermostats/{id}/refresh`.
Reads never ask for it. Five wrong passcodes lock that address out for five minutes.

Unlike SpanHome, which refuses to switch a circuit at all until a passcode is configured,
this bridge lets writes through when there is none: the REST API shipped before the passcode
did, and turning it off by default would break scripts already calling it.

Every field of the body is optional. The response is the thermostat's state **after** the
change, which may not be what you asked for — setpoints are clamped into the thermostat's own
range and kept apart by its minimum separation. Ask for a cool setpoint of 99 and you will
get back 32.2.

Failures are [RFC 7807 problem details](https://www.rfc-editor.org/rfc/rfc7807) with honest
status codes: `400` for a bad request, `404` for an unknown thermostat, `502` when the Daikin
cloud rejects *us* (including bad credentials — that is not the caller's fault, so it is not
a 401), `504` when the cloud is unreachable, and `429` passed through when Daikin rate limits
the integration.

The service starts even when Daikin is unreachable. It comes up, reports `DOWN` on
`/actuator/health` with the reason, and retries in the background — a service you cannot
reach because its dependency is down is a service you cannot diagnose. Bad credentials are
the exception: they will never fix themselves, so the retry loop stops and health says
`retrying: false`.

## History with Prometheus (OpenTelemetry)

The bridge can send its readings as OpenTelemetry metrics over OTLP/HTTP, so they're kept and
graphed by Prometheus, Grafana or anything that takes OTLP. No extra libraries: it posts the
OTLP JSON encoding itself, on its own thread, so a backend that is down never affects HomeKit.
It logs the first failure, then a reminder every ten minutes.

**1. Start Prometheus and Grafana.** With Docker, from the repo folder:

```bash
docker compose -f compose.history.yaml up -d
```

That runs Prometheus 3.5 on http://localhost:9090, with the OTLP receiver on and 400 days of
retention, and Grafana on http://localhost:3000 (admin / admin the first time) with Prometheus
as its data source and the Daikin Home dashboard below. It needs no `.env`, and works the
same whether the bridge runs in Docker or not. Data lives in Docker volumes, so it survives
restarts and upgrades; `docker compose -f compose.history.yaml down` stops them and keeps it,
`down -v` deletes it. Without Docker, run any Prometheus 3 with `--web.enable-otlp-receiver`
and this repo's `prometheus.yml`.

If you also run [SpanHome](https://github.com/chelin1974/SpanHome), its compose file runs the
same pair on the same ports: run only one of the two stacks and point both bridges at it.

**2. Point the bridge at it.** Set `prometheusUrl` in `daikin.config.json` (or
`daikin.prometheus-url` in `application.yml`, or `DAIKIN_PROMETHEUS_URL` in `compose.yaml`),
and restart the bridge:

```json
"prometheusUrl": "http://localhost:9090"
```

Readings are the bridge's last poll of each thermostat, sent every 60 seconds; Daikin's data
itself changes every three minutes or so. Readings a thermostat doesn't report are left out.

| In Prometheus | What it is |
| --- | --- |
| `daikin_indoor_temperature_celsius` | Indoor temperature |
| `daikin_indoor_humidity_percent` | Indoor relative humidity |
| `daikin_outdoor_temperature_celsius` | Outdoor temperature |
| `daikin_outdoor_humidity_percent` | Outdoor relative humidity |
| `daikin_heat_setpoint_celsius`, `daikin_cool_setpoint_celsius` | Setpoints |
| `daikin_equipment_active{activity=...}` | 1 for what the equipment is doing: `heating`, `cooling`, `dehumidifying`, `fan`, `idle`; 0 for the rest |
| `daikin_mode_active{mode=...}` | 1 for the mode: `off`, `heat`, `cool`, `auto`, `emergency_heat`; 0 for the rest |

Every series has `thermostat`, `thermostat_id` and, when Daikin reports one, `location`.
Some queries:

```promql
daikin_indoor_temperature_celsius * 9 / 5 + 32                     # indoor temperature in °F
sum by (thermostat) (avg_over_time(daikin_equipment_active{activity="heating"}[24h])) * 24
                                                                    # hours heating, last 24 h
daikin_indoor_temperature_celsius - on (thermostat) daikin_heat_setpoint_celsius   # above setpoint
```

### Grafana dashboard

`grafana/dashboards/daikin-home.json` is a **Daikin Home** dashboard for these metrics:
temperatures against setpoints, humidity, what the equipment is doing, heating and cooling
hours, and the HVAC circuits' power from SpanHome, when it sends to the same Prometheus. Pick
thermostats at the top, and the time range at the top right.

`compose.history.yaml` loads it into Grafana at every start, under **Dashboards**. Changes you
save in Grafana last until this repo's copy changes; to keep one for good, export the
dashboard's JSON over the file. For another Grafana, such as SpanHome's, go to **Dashboards →
New → Import** and upload the file, or copy it into SpanHome's `grafana/dashboards` folder so
it loads at start. It uses whichever Prometheus data source Grafana has.

## The state file

`daikin-home.state.json` holds the bridge's HomeKit identity and every paired controller's
key. **Back it up, and don't delete it.** Losing it means iOS finds a stranger where its
bridge used to be, and every accessory goes "No Response" until you remove and re-add the
bridge. It also contains the setup code in plain text, so it's written owner-only — treat it
like a password file.

## How it behaves

**Polling is slow, on purpose.** Daikin documents a floor of one request per thermostat every
three minutes and rate limits integrations that exceed it. The bridge enforces that floor
regardless of what the config asks for. The practical consequence: a change made *at the wall
unit* can take up to one polling interval to appear in the Home app. `POST /refresh` is the
escape hatch.

**Changes from Home are immediate.** They are sent right away and the Home app shows the new
value instantly rather than snapping back — the bridge serves an optimistic view until the
cloud confirms (Daikin needs ~15 seconds), then re-reads the thermostat. If the write is
rejected, the log says why and the tile reverts to the thermostat's real state.

**Writes are batched.** Changing the mode and then the temperature is one API call, not two —
HomeKit fires several characteristic writes for one gesture.

**Setpoints are kept legal.** The thermostat requires the heat setpoint to sit below the cool
setpoint by at least its `setpointDelta`, with both inside
`setpointMinimum`/`setpointMaximum`. Drag one threshold into the other in Home and the bridge
moves the *other* one out of the way rather than sending a request the thermostat would
reject.

**Emergency heat is preserved.** HomeKit has no emergency-heat mode, so a system in em-heat
reads as *Heat*. Re-selecting Heat in the Home app will not silently downgrade it; picking any
other mode leaves em-heat as you'd expect.

## SkyportHome backend

What it does: logs in with your app email and password (logging in again when the hour-long
session ends), lists thermostats, reads each one from `GET /devices/{id}/live`, and writes
mode and setpoints with `POST /cmd/{id}/msp`. The same pacing, retry and rate-limit handling
as the Open API client applies, and a rejected password is never retried, so a typo cannot
lock the account.

How it translates:

- **Temperatures** arrive in Daikin's raw "VUT" units, °C = 0.5 × raw − 40, so the thermostat
  works in half degrees. Raw 254 and 255 mean a shorted or disconnected sensor and are ignored.
- **Equipment status** maps idle and waiting to *Idle*, heating to *Heating*, and cooling and
  free cooling to *Cooling*. An error code falls back to the selected mode.
- **Humidity** of 0 is treated as "no sensor", since real indoor air is never 0 %.
- **Setpoint limits** use the One family's 50–90 °F range, with a 1 °C minimum gap between
  heat and cool. If rounding to half degrees would close that gap, the cool setpoint moves up.

Gaps specific to this backend:

- **Outdoor temperature:** the field name in the live payload isn't confirmed yet. The bridge
  checks the likely names; if none is present, it skips the outdoor sensor rather than showing
  0°. If your system has one, run `--probe` and look in the `skyport` block for it.
- **Emergency heat** is sent as plain heat, because the command's em-heat value is unknown.
- **Two-factor authentication** isn't supported. If it's on for the account, login fails with
  a message saying so.
- **Your password sits in the config file in plain text.** Keep `daikin.config.json`
  owner-only (`chmod 600`); it's already in `.gitignore`.

## Known gaps

- **Emergency heat cannot be turned on** from Home — only preserved. HomeKit has no matching
  mode. The REST API accepts `emergencyHeat` if you want it.
- **Fan-only shows as Off.** When `equipmentStatus` is fan-only, HomeKit's current state has
  nowhere to put it. Overcool-to-dehumidify does show as Cooling, because the compressor
  genuinely is cooling.
- **No schedule or fan control.** The Daikin API exposes `scheduleEnabled` and `fanCirculate`,
  but the write behaviour is not verified, so this bridge does not touch them.
- **No air quality, zoning, or humidifier control.** The One+ reports more than this bridge
  surfaces. Run `--probe`; if your thermostat reports something useful, it's a small addition.
- **On your home network, a passcode is the only thing between a device and your heating.**
  Port 8080 answers private, link-local and loopback addresses only, so a router that
  forwards it by mistake is not enough on its own to expose it — but every phone, laptop and
  smart TV on your LAN is inside that line. Set `dashboardPasscode` to require one for the
  routes that change something. Unset, as it ships, anything on your network can turn your
  heating on.
- **HAP-Java's last release on Maven Central is 2.0.7 (March 2023).** It is stable and in
  production use via openHAB, but it is not moving quickly. Worth knowing before you build on
  it.

## Troubleshooting

**`400 {"message":"NotAuthorizedException"}` with the right password** — your account has
moved to SkyportHome. Switch to `"backend": "skyport"`.

**"the SkyportHome cloud rejected the login"** — wrong email or password for the `skyport`
backend. Sign out and back in to the SkyportHome app to confirm them.

**Running next to Homebridge on the same machine** — both default to HomeKit port 51826.
Give this bridge another `port` (the SkyportHome example config uses 51827).

**"Daikin API rejected the credentials"** — the API key, email or integrator token is wrong,
or the token was generated on an account that doesn't own the thermostat. Verify with
`--probe` first.

**No thermostats found** — same cause, almost always the account-ownership one.

**The bridge doesn't appear in the Home app** — check the `advertised at` line in the log
first. If it shows `127.0.0.1` or an address that isn't on your home network, set
`bindAddress` to the machine's LAN IP (`ipconfig getifaddr en0` on a Mac). Otherwise mDNS
isn't reaching your phone. Check the
bridge is on the same network segment (not a guest VLAN), and if it's in Docker, that it's
using host networking.

**"Daikin API rate limited this integration"** — something is polling too fast. Check whether
another integration is using the same API key; the limit applies to the key, not to this
bridge.

**Accessories show "No Response" after a restart** — the state file was lost or a different
one is being used. Check `storagePath`.

**Every accessory went "No Response" at once, with the bridge still running** — look in the
log for `HomeKit advertisement is dead`. The bridge checks every minute that it still answers
Bonjour queries for itself, and after three failures in a row it exits with status 70 so
systemd, Docker or Kubernetes starts it afresh.

## Development

```bash
mvn test        # runs the tests in all three modules
mvn package     # both runnable jars
```

| Module | Contains |
| --- | --- |
| `core` | The Daikin client, the HomeKit mapping, the bridge. No Spring, no CLI. |
| `cli` | JSON config, `main`, the probe tool. |
| `web` | Spring Boot: REST controllers, config properties, health indicator. |

| Path | What it does |
| --- | --- |
| `core/…/Mapping.java` | Pure Daikin ↔ HomeKit translation. No network, no state — **start here** |
| `core/…/daikin/DaikinCloud` | The interface both backends implement |
| `core/…/daikin/DaikinOneClient` | Open API client: tokens, retries, pacing, listing normalisation |
| `core/…/daikin/SkyportCloudClient` | SkyportHome client: email/password session, same pacing and retries |
| `core/…/daikin/SkyportPayload` | Pure Skyport ↔ Open API translation (VUT units, status codes) |
| `core/…/homekit/DaikinThermostat` | The HomeKit accessory: reads, debounced writes, subscriptions |
| `core/…/homekit/FileAuthInfo` | Pairing state on disk |
| `core/…/DaikinHomeBridge` | Startup, discovery, polling. Implements `ThermostatGateway` |

The core tests run against a real local HTTP server standing in for the Daikin cloud
(`FakeDaikinCloud`, and `FakeSkyportCloud` for the SkyportHome backend), so header handling, status codes, URL encoding and JSON parsing are
genuinely exercised rather than mocked. The web tests drive the controllers through MockMvc
against an in-memory `ThermostatGateway`, which still runs the real clamping logic — so they
test behaviour, not a stub that agrees with everything.

## License

MIT
