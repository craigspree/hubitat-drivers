/**
 * Kumo Cloud Connect - Hubitat Parent App
 * Mitsubishi mini-split integration via V3 API
 *
 * Written from scratch against the undocumented Kumo Cloud V3 API, with thanks to
 * the following projects for V3 API research and inspiration:
 *   - sburke781/hubitat (UnifiedThermostat) - https://github.com/sburke781/hubitat/tree/master/UnifiedThermostat
 *   - jjustinwilson/comfort_HA (Home Assistant integration) - https://github.com/jjustinwilson/comfort_HA
 *   - ventz/kumo-cloud-v3-api-comfort-client (Python CLI) - https://github.com/ventz/kumo-cloud-v3-api-comfort-client
 */
import groovy.transform.Field

definition(
    name:        "Kumo Cloud Connect",
    namespace:   "kumocloud",
    author:      "craigspree",
    description: "Mitsubishi Kumo Cloud mini-split integration via V3 API",
    category:    "Convenience",
    iconUrl:     "",
    iconX2Url:   "",
    singleInstance: true,
    version:     "1.0.0",
    importUrl:   "https://raw.githubusercontent.com/craigspree/hubitat-drivers/main/kumo-cloud/KumoCloudConnect.groovy"
)

preferences {
    page(name: "mainPage")
}

def mainPage() {
    dynamicPage(name: "mainPage", title: "Kumo Cloud Connect", install: true, uninstall: true) {
        section("Credentials") {
            input "email",    "email",    title: "Kumo Cloud Email",    required: true
            input "password", "password", title: "Kumo Cloud Password", required: true
        }
        section("Polling") {
            input "pollInterval", "enum", title: "Poll Interval",
                options: ["30": "30 seconds", "60": "1 minute", "120": "2 minutes", "300": "5 minutes"],
                defaultValue: "60", required: true
        }
        section("Debug") {
            input "debugLogging", "bool", title: "Enable Debug Logging", defaultValue: false
        }
        section {
            paragraph "Tap Done to save and discover devices."
        }
    }
}

// ─── Lifecycle ─────────────────────────────────────────────────────────────────

def installed()   { initialize() }
def updated()     { initialize() }

def uninstalled() {
    getChildDevices().each { deleteChildDevice(it.deviceNetworkId) }
}

def initialize(evt=null) {
    unschedule()
    subscribe(location, "systemStart", initialize)
    schedulePolling()
    if (login()) {
        discoverDevices()
    }
}

// ─── Auth ──────────────────────────────────────────────────────────────────────

@Field String BASE_URL    = "https://app-prod.kumocloud.com"
@Field String APP_VERSION = "3.2.3"
@Field long   TOKEN_TTL   = 18 * 60 * 1000L
@Field long   TOKEN_GUARD = 5 * 60 * 1000L

def login() {
    def ok = false
    try {
        httpPostJson([
            uri:         "${BASE_URL}/v3/login",
            headers:     baseHeaders(),
            body:        [username: settings.email, password: settings.password, appVersion: APP_VERSION],
            contentType: "application/json"
        ]) { resp ->
            def tok = resp.data?.token
            if (tok?.access && tok?.refresh) {
                state.accessToken  = tok.access
                state.refreshToken = tok.refresh
                state.tokenExpiry  = now() + TOKEN_TTL
                logDebug "Login successful"
                ok = true
            } else {
                log.error "Login: unexpected response: ${resp.data}"
            }
        }
    } catch (e) {
        log.error "Login failed: ${e.message}"
    }
    return ok
}

def refreshAccessToken() {
    def ok = false
    try {
        httpPostJson([
            uri:         "${BASE_URL}/v3/refresh",
            headers:     baseHeaders() + ["Authorization": "Bearer ${state.refreshToken}"],
            body:        [refresh: state.refreshToken],
            contentType: "application/json"
        ]) { resp ->
            // /v3/refresh returns tokens at top level — no 'token' wrapper like /v3/login
            if (resp.data?.access && resp.data?.refresh) {
                state.accessToken  = resp.data.access
                state.refreshToken = resp.data.refresh
                state.tokenExpiry  = now() + TOKEN_TTL
                logDebug "Token refreshed"
                ok = true
            } else {
                log.error "Refresh: unexpected response: ${resp.data}"
            }
        }
    } catch (e) {
        log.warn "Token refresh failed (${e.message}), re-logging in"
        ok = login()
    }
    return ok
}

def ensureToken() {
    if (!state.accessToken) return login()
    if ((state.tokenExpiry ?: 0) - now() < TOKEN_GUARD) return refreshAccessToken()
    return true
}

// Called by child devices to get a valid access token
def getAccessToken() {
    ensureToken()
    return state.accessToken
}

// ─── HTTP Helpers ──────────────────────────────────────────────────────────────

private Map baseHeaders() {
    return [
        "Accept":        "application/json",
        "Content-Type":  "application/json",
        "x-app-version": APP_VERSION,
        "app-env":       "prd",
        "User-Agent":    "kumocloud/1122 CFNetwork/3860.200.71 Darwin/25.1.0",
        "Cache-Control": "no-cache, no-store",
        "x-allow-cache": "false"
    ]
}

private Map authHeaders() {
    return baseHeaders() + ["Authorization": "Bearer ${state.accessToken}"]
}

// ─── Discovery ─────────────────────────────────────────────────────────────────

def discoverDevices() {
    if (!ensureToken()) { log.error "discoverDevices: auth failed"; return }

    def sites = getSites()
    if (!sites) { log.warn "No sites returned from API"; return }

    state.siteIds = sites.collect { it.id }
    logDebug "Sites: ${state.siteIds}"

    sites.each { site ->
        getZones(site.id)?.each { zone ->
            def serial = zone.adapter?.deviceSerial
            if (!serial) { log.warn "Zone '${zone.name}' has no deviceSerial — skipped"; return }
            createChildDevice(serial, zone.name ?: "Kumo Unit", zone.id as String, site.id as String)
        }
    }
}

private List getSites() {
    def sites = null
    try {
        httpGet([
            uri:         "${BASE_URL}/v3/sites/",
            headers:     authHeaders(),
            contentType: "application/json"
        ]) { resp ->
            sites = resp.data
            logDebug "getSites: ${sites?.size()} site(s)"
        }
    } catch (e) {
        log.error "getSites failed: ${e.message}"
    }
    return sites
}

private List getZones(siteId) {
    def zones = null
    try {
        httpGet([
            uri:         "${BASE_URL}/v3/sites/${siteId}/zones",
            headers:     authHeaders(),
            contentType: "application/json"
        ]) { resp ->
            zones = resp.data
            logDebug "getZones(${siteId}): ${zones?.size()} zone(s)"
        }
    } catch (e) {
        log.error "getZones(${siteId}) failed: ${e.message}"
    }
    return zones
}

private void createChildDevice(String serial, String name, String zoneId, String siteId) {
    def existing = getChildDevice(serial)
    if (existing) {
        logDebug "Device '${name}' (${serial}) already exists — updating data"
        existing.updateDataValue("zoneId", zoneId)
        existing.updateDataValue("siteId", siteId)
        return
    }
    try {
        def child = addChildDevice("kumocloud", "Kumo Cloud AC Unit", serial,
                                  [label: name, name: "Kumo Cloud AC Unit"])
        child.updateDataValue("deviceSerial", serial)
        child.updateDataValue("zoneId", zoneId)
        child.updateDataValue("siteId", siteId)
        log.info "Created device '${name}' (${serial})"
    } catch (e) {
        log.error "Failed to create device '${name}' (${serial}): ${e.message}"
    }
}

// ─── Polling ───────────────────────────────────────────────────────────────────

private void schedulePolling() {
    unschedule("pollDevices")
    switch (settings.pollInterval) {
        case "30":  schedule("0/30 * * * * ?", "pollDevices"); break
        case "120": schedule("0 0/2 * * * ?",  "pollDevices"); break
        case "300": runEvery5Minutes("pollDevices");            break
        default:    runEvery1Minute("pollDevices");             break  // 60s
    }
    logDebug "Polling every ${settings.pollInterval}s"
}

def pollDevices() {
    if (!ensureToken()) { log.warn "pollDevices: auth failed"; return }
    state.siteIds?.each { siteId ->
        getZones(siteId)?.each { zone ->
            def serial = zone.adapter?.deviceSerial
            if (!serial) return
            try {
                getChildDevice(serial)?.applyUpdate(zone.adapter)
            } catch (e) {
                log.error "pollDevices: applyUpdate failed for ${serial}: ${e.message}"
            }
        }
    }
}

// Called by child device refresh() — polls only that unit's site
def pollDevice(String serial) {
    if (!ensureToken()) return
    for (siteId in (state.siteIds ?: [])) {
        def zone = getZones(siteId)?.find { it.adapter?.deviceSerial == serial }
        if (zone) {
            try {
                getChildDevice(serial)?.applyUpdate(zone.adapter)
            } catch (e) {
                log.error "pollDevice: applyUpdate failed for ${serial}: ${e.message}"
            }
            return
        }
    }
    log.warn "pollDevice: serial ${serial} not found in any site"
}

// ─── Commands ──────────────────────────────────────────────────────────────────

// Called by child devices
def sendCommand(String serial, Map commands) {
    if (!ensureToken()) { log.error "sendCommand: auth failed"; return }
    logDebug "sendCommand(${serial}): ${commands}"
    if (!doSendCommand(serial, commands)) {
        log.warn "sendCommand: retrying after forced re-auth"
        state.remove("accessToken")
        state.remove("tokenExpiry")
        if (ensureToken()) doSendCommand(serial, commands)
    }
}

private boolean doSendCommand(String serial, Map commands) {
    def success = false
    try {
        httpPostJson([
            uri:         "${BASE_URL}/v3/devices/send-command",
            headers:     authHeaders(),
            body:        [deviceSerial: serial, commands: commands],
            contentType: "application/json"
        ]) { resp ->
            logDebug "sendCommand response: ${resp.data}"
            success = true
        }
    } catch (e) {
        log.warn "sendCommand(${serial}) failed: ${e.message}"
    }
    return success
}

// ─── Logging ───────────────────────────────────────────────────────────────────

private void logDebug(String msg) {
    if (settings.debugLogging) log.debug msg
}
