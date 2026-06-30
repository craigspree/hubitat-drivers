# hubitat-drivers

Custom Hubitat Apps and Device Drivers, organized one subfolder per integration.

## Integrations

### [kumo-cloud/](kumo-cloud/)
Mitsubishi Kumo Cloud mini-split integration via the (undocumented) Kumo Cloud V3 API. Replaces the older [sburke781/hubitat UnifiedThermostat](https://github.com/sburke781/hubitat/tree/master/UnifiedThermostat) integration, which broke when Mitsubishi launched the new Comfort app with the V3 API.

- `KumoCloudConnect.groovy` — Hubitat App: V3 auth, device discovery, child device creation, scheduled polling
- `KumoCloudDevice.groovy` — Child device driver: Thermostat, TemperatureMeasurement, RelativeHumidityMeasurement, Refresh

No OAuth or MakerAPI required — the app makes outbound calls from the hub directly to the Kumo Cloud API.

#### Install
1. In Hubitat, go to **Apps Code** → **New App**, paste in `KumoCloudConnect.groovy`, Save.
2. Go to **Drivers Code** → **New Driver**, paste in `KumoCloudDevice.groovy`, Save.
3. Go to **Apps** → **Add User App** → **Kumo Cloud Connect**.
4. Enter your Kumo Cloud account email/password, set a poll interval, tap **Done**. Devices are discovered automatically.

#### Credit
Written from scratch against the V3 API, with thanks to these projects for API research and inspiration:
- [sburke781/hubitat](https://github.com/sburke781/hubitat/tree/master/UnifiedThermostat) — original Hubitat UnifiedThermostat integration
- [jjustinwilson/comfort_HA](https://github.com/jjustinwilson/comfort_HA) — Home Assistant Kumo Cloud integration
- [ventz/kumo-cloud-v3-api-comfort-client](https://github.com/ventz/kumo-cloud-v3-api-comfort-client) — Python V3 API client

## License
MIT — see [LICENSE](LICENSE).
