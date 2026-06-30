/**
 * Kumo Cloud AC Unit - Hubitat Child Device Driver
 * Parent: KumoCloud Connect app
 *
 * Written from scratch against the undocumented Kumo Cloud V3 API, with thanks to
 * the following projects for V3 API research and inspiration:
 *   - sburke781/hubitat (UnifiedThermostat) - https://github.com/sburke781/hubitat/tree/master/UnifiedThermostat
 *   - jjustinwilson/comfort_HA (Home Assistant integration) - https://github.com/jjustinwilson/comfort_HA
 *   - ventz/kumo-cloud-v3-api-comfort-client (Python CLI) - https://github.com/ventz/kumo-cloud-v3-api-comfort-client
 */
import groovy.json.JsonOutput

metadata {
    definition(
        name:      "Kumo Cloud AC Unit",
        namespace: "kumocloud",
        author:    "craigspree",
        version:   "1.0.0",
        importUrl: "https://raw.githubusercontent.com/craigspree/hubitat-drivers/main/kumo-cloud/KumoCloudDevice.groovy"
    ) {
        capability "Thermostat"
        capability "TemperatureMeasurement"
        capability "RelativeHumidityMeasurement"
        capability "Refresh"

        attribute "fanSpeedDisplay", "string"
        attribute "airDirection",    "string"
        attribute "filterDirty",     "string"
        attribute "connected",       "string"
        attribute "rssi",            "number"
        attribute "lastUpdated",     "string"

        command "dry"
        command "fanOnly"
        command "setAirDirection", [[name: "direction", type: "ENUM",
            constraints: ["auto", "swing", "highest", "high", "middle", "low", "lowest"]]]
        command "setFanSpeed", [[name: "speed", type: "ENUM",
            constraints: ["auto", "quiet", "low", "medium", "high", "powerful"]]]
    }

    preferences {
        input "debugLogging", "bool", title: "Enable Debug Logging", defaultValue: false
    }
}

// ─── Lifecycle ─────────────────────────────────────────────────────────────────

def installed() {
    sendEvent(name: "supportedThermostatModes",
              value: JsonOutput.toJson(["off", "heat", "cool", "auto", "fan only", "dry"]))
    sendEvent(name: "supportedThermostatFanModes",
              value: JsonOutput.toJson(["auto", "quiet", "low", "medium", "high", "powerful"]))
    sendEvent(name: "thermostatFanMode", value: "auto")
    sendEvent(name: "fanSpeedDisplay",   value: "auto")
}

def updated() { /* nothing needed */ }

// ─── Thermostat Commands ───────────────────────────────────────────────────────

def setHeatingSetpoint(temp) {
    def c = toC(temp as BigDecimal)
    sendCommandToParent([spHeat: c])
    sendEvent(name: "heatingSetpoint", value: temp, unit: location.temperatureScale)
}

def setCoolingSetpoint(temp) {
    def c = toC(temp as BigDecimal)
    sendCommandToParent([spCool: c])
    sendEvent(name: "coolingSetpoint", value: temp, unit: location.temperatureScale)
}

def setThermostatMode(String mode) {
    if (mode == "off") {
        sendCommandToParent([operationMode: "off"])
    } else {
        def apiMode = modeToApi(mode)
        if (!apiMode) return
        sendCommandToParent([operationMode: apiMode, power: 1])
    }
    sendEvent(name: "thermostatMode", value: mode)
}

def setThermostatFanMode(String fanMode) {
    def apiSpeed = fanDisplayToApi(fanMode)
    sendCommandToParent([fanSpeed: apiSpeed])
    sendEvent(name: "thermostatFanMode", value: fanMode)
    sendEvent(name: "fanSpeedDisplay",   value: fanMode)
}

def heat()    { setThermostatMode("heat") }
def cool()    { setThermostatMode("cool") }
def auto()    { setThermostatMode("auto") }
def off()     { setThermostatMode("off") }
def fanOnly() { setThermostatMode("fan only") }
def dry()     { setThermostatMode("dry") }

def setAirDirection(String direction) {
    sendCommandToParent([airDirection: vaneDisplayToApi(direction)])
    sendEvent(name: "airDirection", value: direction)
}

def setFanSpeed(String speed) { setThermostatFanMode(speed) }

def refresh() {
    def serial = getDataValue("deviceSerial")
    if (serial) parent.pollDevice(serial)
}

// ─── State Update (called by parent app) ──────────────────────────────────────

def applyUpdate(Map data) {
    if (!data) return
    logDebug "applyUpdate: ${data}"

    def scale = location.temperatureScale

    if (data.roomTemp != null)
        sendEvent(name: "temperature",      value: toDisplay(data.roomTemp as BigDecimal, scale), unit: scale)
    if (data.spCool != null)
        sendEvent(name: "coolingSetpoint",  value: toDisplay(data.spCool   as BigDecimal, scale), unit: scale)
    if (data.spHeat != null)
        sendEvent(name: "heatingSetpoint",  value: toDisplay(data.spHeat   as BigDecimal, scale), unit: scale)

    // Mode + power
    def power  = data.power
    def opMode = data.operationMode as String
    def hubMode = (power == 0 || opMode == "off") ? "off" : apiModeToHub(opMode)
    if (hubMode) sendEvent(name: "thermostatMode", value: hubMode)

    // Operating state
    sendEvent(name: "thermostatOperatingState",
              value: deriveOperatingState(power, opMode,
                                         data.roomTemp as BigDecimal,
                                         data.spCool   as BigDecimal,
                                         data.spHeat   as BigDecimal))

    // Fan speed
    if (data.fanSpeed) {
        def disp = fanApiToDisplay(data.fanSpeed as String)
        sendEvent(name: "thermostatFanMode", value: disp)
        sendEvent(name: "fanSpeedDisplay",   value: disp)
    } else if (device.currentValue("thermostatFanMode") == null) {
        sendEvent(name: "thermostatFanMode", value: "auto")
        sendEvent(name: "fanSpeedDisplay",   value: "auto")
    }

    // Vane direction
    if (data.airDirection)
        sendEvent(name: "airDirection", value: vaneApiToDisplay(data.airDirection as String))

    // Humidity / RSSI / connectivity
    if (data.humidity  != null)
        sendEvent(name: "humidity",   value: data.humidity,  unit: "%")
    if (data.rssi      != null)
        sendEvent(name: "rssi",       value: data.rssi,      unit: "dBm")
    if (data.connected != null)
        sendEvent(name: "connected",  value: data.connected ? "true" : "false")

    // Filter alert
    if (data.displayConfig?.filter != null)
        sendEvent(name: "filterDirty", value: data.displayConfig.filter ? "true" : "false")

    sendEvent(name: "lastUpdated", value: new Date().format("yyyy-MM-dd HH:mm:ss"))
}

// ─── Temperature Helpers ───────────────────────────────────────────────────────

// Convert display temp (hub scale) → Celsius for API
private BigDecimal toC(BigDecimal displayTemp) {
    if (location.temperatureScale == "C") return displayTemp.setScale(1, BigDecimal.ROUND_HALF_UP)
    return ((displayTemp - 32) * 5 / 9).setScale(1, BigDecimal.ROUND_HALF_UP)
}

// Convert Celsius (from API) → display value in hub scale
private Number toDisplay(BigDecimal celsius, String scale) {
    if (scale == "C") return celsius.setScale(1, BigDecimal.ROUND_HALF_UP)
    return ((celsius * 9 / 5) + 32).setScale(0, BigDecimal.ROUND_HALF_UP).intValue()
}

// ─── Mode Mappings ─────────────────────────────────────────────────────────────

private String modeToApi(String hubMode) {
    switch (hubMode) {
        case "heat":     return "heat"
        case "cool":     return "cool"
        case "auto":     return "auto"
        case "fan only": return "vent"
        case "dry":      return "dry"
        default: log.warn "Unknown thermostat mode: ${hubMode}"; return null
    }
}

private String apiModeToHub(String apiMode) {
    switch (apiMode) {
        case "heat": return "heat"
        case "cool": return "cool"
        case "auto": return "auto"
        case "vent": return "fan only"
        case "dry":  return "dry"
        default:     return apiMode
    }
}

// ─── Fan Speed Mappings ────────────────────────────────────────────────────────

private String fanApiToDisplay(String api) {
    switch (api) {
        case "superQuiet":    return "quiet"
        case "quiet":         return "low"
        case "low":           return "medium"
        case "powerful":      return "high"
        case "superPowerful": return "powerful"
        case "auto":          return "auto"
        default:              return api
    }
}

private String fanDisplayToApi(String display) {
    switch (display) {
        case "quiet":    return "superQuiet"
        case "low":      return "quiet"
        case "medium":   return "low"
        case "high":     return "powerful"
        case "powerful": return "superPowerful"
        case "auto":     return "auto"
        default:         return display
    }
}

// ─── Vane / Air Direction Mappings ─────────────────────────────────────────────

private String vaneApiToDisplay(String api) {
    switch (api) {
        case "vertical":     return "lowest"
        case "midvertical":  return "low"
        case "midpoint":     return "middle"
        case "midhorizontal":return "high"
        case "horizontal":   return "highest"
        case "swing":        return "swing"
        case "auto":         return "auto"
        default:             return api
    }
}

private String vaneDisplayToApi(String display) {
    switch (display) {
        case "lowest":   return "vertical"
        case "low":      return "midvertical"
        case "middle":   return "midpoint"
        case "high":     return "midhorizontal"
        case "highest":  return "horizontal"
        case "swing":    return "swing"
        case "auto":     return "auto"
        default:         return display
    }
}

// ─── Operating State ───────────────────────────────────────────────────────────

private String deriveOperatingState(power, String opMode,
                                    BigDecimal roomTemp,
                                    BigDecimal spCool,
                                    BigDecimal spHeat) {
    if (power == 0) return "idle"
    switch (opMode) {
        case "cool":
            return (roomTemp != null && spCool != null && roomTemp > spCool) ? "cooling" : "idle"
        case "heat":
            return (roomTemp != null && spHeat != null && roomTemp < spHeat) ? "heating" : "idle"
        case "dry":
        case "vent":
            return "fan only"
        default:
            return "idle"
    }
}

// ─── Parent Communication ──────────────────────────────────────────────────────

private void sendCommandToParent(Map commands) {
    def serial = getDataValue("deviceSerial")
    if (!serial) { log.error "sendCommandToParent: deviceSerial not set"; return }
    parent.sendCommand(serial, commands)
}

// ─── Logging ───────────────────────────────────────────────────────────────────

private void logDebug(String msg) {
    if (settings.debugLogging) log.debug msg
}
