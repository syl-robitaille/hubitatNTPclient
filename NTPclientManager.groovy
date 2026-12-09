/**
 *  NTP Time Client
 *
 *  SNTP-like NTP client and diagnostics for Hubitat Elevation.
 *  Queries up to four configurable NTP servers, reports diagnostics,
 *  and can optionally apply conservative corrections to the hub clock.
 *
 * Copyright (c) 2026, Sylvain Robitaille
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted according to the terms set out in
 * the accompanying LICENSE file, which should be distributed with
 * this file.
 *
 * Latest version is available at
 * https://github.com/syl-robitaille/hubitatNTPclient
 *
 */

/* Notes
 * 
 * 2026-11-28 - Sylvain Robitaille
 *    - initial coding; attempting to use location.hub.setTime() to adjust
 *      the hub's time of day.  That method is available only to a device
 *      driver, and thus fails.
 * 
 * 2026-11-29 - Sylvain Robitaille
 *    - Add for experimentation, a call to the hub's web API, using an
 *      undocumented call (discussed on Hubitat community forum). 
 *    - replace location.hub.setTime() with location.hub.updateSystemTime()
 *      as found in the developer's documentation.
 *    - mark experimental code as to be removed.
 * 
 * 2026-12-05 - Sylvain Robitaille
 *    - adjust our call to the web API to use localhost:8080
 * 
 * 2026-12-06 - Sylvain Robitaille
 *    - Post the time adjustment in the web API call
 *    - add a calculated delay, to try to get the offset as close to
 *      zero as possible
 * 
 * 2026-12-07 - Sylvain Robitaille
 *    - with thanks to "hubitrep" from the Hubitate Community Forum,
 *      correct scheduling of poll intervals.
 *    - evaluate results at the end of polling loop, rather than after
 *      each configured server replies.
 *    - assert that we want to run in a single thread to prevent
 *      concurrent writes to our results from losing new incoming
 *      values.
 * 
 * 2026-12-08 - Sylvain Robitaille
 *    - set singleInstance in our definition to true, to keep from
 *      having multiple competing instances.
 *    - use hubStartupHandler() to ensure we're properly initialized
 *      after the hub boots.
 *    - delay the startup polling cycle, to give the hub a chance to
 *      settle.
 */

static String version() {return "1.4"}

definition(
    name: "NTP Time Client",
    namespace: "TheRockgarden",
    author: "Sylvain Robitaille (TheRockgarden)",
    description: "(${version()}) Configurable NTP client for Hubitat.",
    singleInstance: true,
    singleThreaded: true,
    category: "Convenience",
    iconUrl: "",
    iconX2Url: "",
    iconX3Url: ""
)

preferences {
    page(name: "mainPage")
}

def mainPage() {
    dynamicPage(name: "mainPage", title: "NTP Time Client", install: true, uninstall: true) {

        section("Site settings") {
            input "siteName", "text",
                title: "Site name",
                required: true,
                defaultValue: "Primary site"

            input "pollMinutes", "number",
                title: "Poll interval in minutes",
                required: true,
                defaultValue: 15,
                range: "1..1440"

            input "timeoutSeconds", "number",
                title: "Response timeout in seconds",
                required: true,
                defaultValue: 5,
                range: "1..60"

            input "logLevel", "enum",
                title: "Log level",
                required: false,
                defaultValue: "info",
                options: ["none", "info", "debug", "trace"]
        }

        section("NTP server 1") {
            input "server1Label", "text",
                title: "Label",
                required: false,
                defaultValue: "Local NTP server"

            input "server1Host", "text",
                title: "IP address or hostname",
                required: false

            input "server1Port", "number",
                title: "UDP port",
                required: false,
                defaultValue: 123,
                range: "1..65535"

            input "server1Preferred", "bool",
                title: "Preferred correction source",
                required: false,
                defaultValue: false
        }

        section("NTP server 2") {
            input "server2Label", "text",
                title: "Label",
                required: false

            input "server2Host", "text",
                title: "IP address or hostname",
                required: false

            input "server2Port", "number",
                title: "UDP port",
                required: false,
                defaultValue: 123,
                range: "1..65535"

            input "server2Preferred", "bool",
                title: "Preferred correction source",
                required: false,
                defaultValue: false
        }

        section("NTP server 3") {
            input "server3Label", "text",
                title: "Label",
                required: false

            input "server3Host", "text",
                title: "IP address or hostname",
                required: false

            input "server3Port", "number",
                title: "UDP port",
                required: false,
                defaultValue: 123,
                range: "1..65535"

            input "server3Preferred", "bool",
                title: "Preferred correction source",
                required: false,
                defaultValue: false
        }

        section("NTP server 4") {
            input "server4Label", "text",
                title: "Label",
                required: false

            input "server4Host", "text",
                title: "IP address or hostname",
                required: false

            input "server4Port", "number",
                title: "UDP port",
                required: false,
                defaultValue: 123,
                range: "1..65535"

            input "server4Preferred", "bool",
                title: "Preferred correction source",
                required: false,
                defaultValue: false
        }

        section("Hub time correction") {
            input "useLegacyLocalEndpoint", "bool",
                title: "Use experimental local Hubitat endpoint",
                description: "Undocumented and version-sensitive. Use only on a trusted local network.",
                required: false,
                defaultValue: false

            input "enableCorrections", "bool",
                title: "Apply corrections to the Hubitat clock",
                description: "Disabled by default. When enabled, the app may step the hub clock using a selected NTP server.",
                required: false,
                defaultValue: false

            input "minimumCorrectionMs", "number",
                title: "Minimum correction to apply (milliseconds)",
                description: "Smaller differences are ignored.",
                required: false,
                defaultValue: 250,
                range: "1..60000"

            input "maximumCorrectionMs", "number",
                title: "Maximum correction to apply (milliseconds)",
                description: "Larger differences are reported but not applied.",
                required: false,
                defaultValue: 5000,
                range: "1..600000"

            input "maximumDelayMs", "number",
                title: "Maximum acceptable round-trip delay (milliseconds)",
                required: false,
                defaultValue: 250,
                range: "1..10000"

            input "agreementToleranceMs", "number",
                title: "Server agreement tolerance (milliseconds)",
                description: "Servers must agree within this range before a correction is applied.",
                required: false,
                defaultValue: 250,
                range: "1..10000"

            input "minimumAgreeingServers", "number",
                title: "Minimum agreeing servers",
                description: "Use 1 only if you configure a single trusted server.",
                required: false,
                defaultValue: 2,
                range: "1..4"

            input "correctionCooldownMinutes", "number",
                title: "Correction cooldown in minutes",
                required: false,
                defaultValue: 10,
                range: "1..1440"
        }

        section("Correction safety") {
            paragraph(
                "Corrections are disabled by default. The app will not apply a correction unless enough valid servers agree, the correction is within the configured limits, and the cooldown period has expired."
            )
        }

        section("Current correction status") {
            paragraph(
                state.correctionStatus ?: "No correction has been attempted."
            )
        }
    }
}

def hubStartupHandler() {
    updated()
}

def installed() {
    initialize()
}

def updated() {
    unsubscribe()
    unschedule()
    initialize()
}

def initialize() {
    logInfo "NTP Time Client initialized for ${settings.siteName ?: 'unspecified site'}."

    state.results = state.results ?: [:]
    state.correctionStatus = state.correctionStatus ?: "No correction has been attempted."
    state.correctionInProgress = state.correctionInProgress ?: false

    createOrUpdateChildren()
    removeUnusedChildren()
    subscribeToChildren()
    schedulePolling()

    runIn(timeoutSeconds, "pollNow")
}

private void subscribeToChildren() {
    unsubscribe()

    getChildDevices().each { child ->
        subscribe(child, "offsetMs", "childMeasurementUpdated")
        subscribe(child, "roundTripMs", "childMeasurementUpdated")
        subscribe(child, "stratum", "childMeasurementUpdated")
        subscribe(child, "status", "childMeasurementUpdated")
    }
}

def childMeasurementUpdated(event) {
    // Measurements are pushed directly by the child through
    // ntpResponseReceived(); this handler exists mainly to refresh the UI.
}

/*
 * setup / query our child devices
 */
private List getConfiguredServers() {
    def servers = []

    1.upto(4) { index ->
        def host = settings["server${index}Host"]?.toString()?.trim()
        def label = settings["server${index}Label"]?.toString()?.trim()
        def port = safeInt(settings["server${index}Port"], 123)
        def preferred = settings["server${index}Preferred"] == true

        if (host) {
            servers << [
                index: index,
                label: label ?: "NTP server ${index}",
                host: host,
                port: port,
                preferred: preferred
            ]
        }
    }

    return servers
}

private void createOrUpdateChildren() {
    def servers = getConfiguredServers()

    if (!servers) {
        logWarn "No NTP servers are configured."
        return
    }

    servers.each { server ->
        def dni = serverDni(server)
        def child = getChildDevice(dni)

        if (!child) {
            child = addChildDevice(
                "TheRockgarden",
                "NTP Client Device",
                dni,
                [
                    name: server.label,
                    label: server.label
                ]
            )

            logInfo "Created NTP server device: ${child.displayName}"
        }

        child.configureServer(server)
    }
}

private void removeUnusedChildren() {
    def servers = getConfiguredServers()
    def activeDnis = servers.collect { serverDni(it) }

    getChildDevices().each { child ->
        if (!activeDnis.contains(child.deviceNetworkId)) {
            logInfo "Removing unused NTP server device: ${child.displayName}"
            deleteChildDevice(child.deviceNetworkId)
        }
    }
}

private String serverDni(Map server) {
    def host = server.host.replaceAll("[^A-Za-z0-9_.-]", "_")
    def port = server.port

    return "ntp_${host}_${port}"
}

private void schedulePolling() {
    def minutes = safeInt(settings.pollMinutes, 15)

    String cron =
    minutes < 60   ? "0 */${minutes} * * * ?" :
    minutes < 1440 ? "0 0 */${minutes.intdiv(60)} * * ?" :
                     "0 0 0 * * ?"
    schedule(cron, "pollNow")
}

def pollNow() {
    def servers = getConfiguredServers()

    if (!servers) {
        logWarn "No NTP servers are configured."
        return
    }

    logInfo "Polling ${servers.size()} NTP server(s)."

    servers.each { server ->
        def child = getChildDevice(serverDni(server))

        if (child) {
            child.poll()
        }
    }
    /*
     * wait timeoutSeconds for all configured servers to respond,
     * then evaluate the results.
     */
    runIn(timeoutSeconds, "evaluateCorrection")
}

def serverTimedOut(String dni) {
    def child = getChildDevice(dni)

    if (child) {
        child.markTimedOut()
    }

    recordResult(dni, null)
}

def ntpResponseReceived(
    String dni,
    String label,
    String host,
    Integer port,
    BigDecimal offsetMs,
    BigDecimal roundTripMs,
    Integer stratum,
    Integer leapCode,
    boolean valid
) {
    def server = getConfiguredServers().find { serverDni(it) == dni }
    def result = [
        label: label,
        preferred: server?.preferred == true,
        host: host,
        port: port,
        offsetMs: offsetMs,
        roundTripMs: roundTripMs,
        stratum: stratum,
        leapCode: leapCode,
        valid: valid,
        receivedAt: now()
    ]

    logDebug "Received NTP result from ${label}: valid=${valid}, offset=${offsetMs} ms, delay=${roundTripMs} ms, stratum=${stratum}."
    recordResult(dni, result)
}

private void recordResult(String dni, Map result) {
    state.results = state.results ?: [:]
    state.results[dni] = result
}

/*
 * decide whether to apply a correction
 */
private void evaluateCorrection() {
    def servers = getConfiguredServers()
    def validResults = []

    servers.each { server ->
        def result = state.results[serverDni(server)]

        if (result && result.valid) {
            validResults << result
        }
    }

    if (!validResults) {
        state.correctionStatus = "No valid NTP responses available."
        logWarn state.correctionStatus
        return
    }

    def acceptable = validResults.findAll { result ->
        result.stratum >= 1 &&
        result.stratum <= 15 &&
        result.leapCode != 3 &&
        result.roundTripMs != null &&
        result.roundTripMs <= safeInt(settings.maximumDelayMs, 250)
    }

    if (!acceptable) {
        state.correctionStatus = "No NTP response met the quality requirements."
        logWarn state.correctionStatus
        return
    }

    def selected = selectServer(acceptable)

    if (!selected) {
        state.correctionStatus = "No suitable correction source was selected."
        logWarn state.correctionStatus
        return
    }

    def agreeing = acceptable.findAll { result ->
        (result.offsetMs - selected.offsetMs).abs() <=
            safeInt(settings.agreementToleranceMs, 250)
    }

    def requiredAgreement = safeInt(settings.minimumAgreeingServers, 2)

    if (agreeing.size() < requiredAgreement) {
        state.correctionStatus =
            "Only ${agreeing.size()} server(s) agree; ${requiredAgreement} required. No correction applied."
        logWarn state.correctionStatus
        return
    }

    BigDecimal correctionMs = selected.offsetMs
    BigDecimal absoluteCorrectionMs = correctionMs.abs()
    int minimum = safeInt(settings.minimumCorrectionMs, 250)
    int maximum = safeInt(settings.maximumCorrectionMs, 5000)

    if (absoluteCorrectionMs < minimum) {
        state.correctionStatus =
            "Offset ${correctionMs} ms is below the ${minimum} ms correction threshold. No correction applied."
        logInfo state.correctionStatus
        return
    }

    if (absoluteCorrectionMs > maximum) {
        state.correctionStatus =
            "Offset ${correctionMs} ms exceeds the ${maximum} ms safety limit. No correction applied."
        logWarn state.correctionStatus
        return
    }

    if (!correctionCooldownExpired()) {
        state.correctionStatus =
            "Correction cooldown is active. No correction applied."
        logInfo state.correctionStatus
        return
    }

    if (settings.enableCorrections != true) {
        state.correctionStatus =
            "Correction of ${correctionMs} ms from ${selected.label} is available, but corrections are disabled."
        logInfo state.correctionStatus
        return
    }

    applyCorrection(selected, correctionMs)
}

/*
 * Decide which server's time to use
 */
private Map selectServer(List results) {
    def preferred = results.findAll { it.preferred }

    if (preferred) {
        return preferred.sort { it.roundTripMs }.first()
    }

    return results.sort { a, b ->
        def stratumComparison = a.stratum <=> b.stratum

        if (stratumComparison != 0) {
            return stratumComparison
        }

        return a.roundTripMs <=> b.roundTripMs
    }.first()
}

/*
 * safety margin, to keep from adjusting clock too frequently
 */
private boolean correctionCooldownExpired() {
    long lastCorrection = safeLong(state.lastCorrectionAt, 0L)
    long cooldownMs = safeInt(settings.correctionCooldownMinutes, 10) * 60000L

    return lastCorrection == 0L || (now() - lastCorrection) >= cooldownMs
}

/*
 * avoid overlapping adjustments
 */
def clearCorrectionInProgress() {
    state.correctionInProgress = false
}

/*
 * Update the Hubitat system clock.
 */
private void applyCorrection(Map server, BigDecimal correctionMs) {
    if (state.correctionInProgress == true) {
        logInfo "A correction request is already in progress; ignoring duplicate request."
        return
    }

    state.correctionInProgress = true

    long correctedEpochMilliseconds = now() + correctionMs.setScale(0, BigDecimal.ROUND_HALF_UP).longValue()

    try {
        state.lastCorrectionAt = now()
        state.lastCorrectionMs = correctionMs.toDouble()
        state.lastCorrectionSource = "${server.label} (${server.host}:${server.port})"

        state.correctionStatus =
            "Applied ${correctionMs} ms correction from ${state.lastCorrectionSource}."

        logInfo state.correctionStatus

        setHubEpochMilliseconds(correctedEpochMilliseconds, server, correctionMs)
    }
    catch (Exception e) {
        state.correctionStatus =
            "Unable to apply correction: ${e.message}. Diagnostics remain active."

        logError state.correctionStatus
    }

    state.correctionInProgress = false
}

private void setHubEpochMilliseconds(long epochMilliseconds, Map server, BigDecimal correctionMs) {
    if (settings.useLegacyLocalEndpoint == true) {
        scheduleLegacyTimeUpdate(epochMilliseconds, server, correctionMs)
        return
    } else {
        location.hub.updateSystemTime(new Date(epochMilliseconds))
    }
}

/*
 * apply the time correction as close to the next whole second as we
 * can get.
 */
private void scheduleLegacyTimeUpdate(
    long epochMilliseconds,
    Map server,
    BigDecimal correctionMs
) {
    long scheduledAtMs = now()

    // Next whole second at or after the corrected time
    long targetMs = ((epochMilliseconds + 999L).intdiv(1000L)) * 1000L
    long delayMs = Math.max(1L, targetMs - epochMilliseconds)

    logDebug "Legacy update: waiting ${delayMs} ms for the next whole second."

    runInMillis(
        delayMs,
        "sendScheduledLegacyTimeUpdate",
        [data: [
            epochMilliseconds: epochMilliseconds,
            scheduledAtMs: scheduledAtMs,
            correctionMs: correctionMs.toString(),
            label: server.label?.toString(),
            host: server.host?.toString(),
            port: server.port?.toString()
        ]]
    )
}

def sendScheduledLegacyTimeUpdate(Map data) {
    try {
        long elapsedMs = now() - data.scheduledAtMs.toString().toLong()
        long actualMs = data.epochMilliseconds.toString().toLong() + elapsedMs

        // Should be within a few ms of a whole second; round to be safe
        long wholeSecondMs = Math.round(actualMs / 1000.0d) * 1000L
        long residualMs = actualMs - wholeSecondMs

        logDebug "Legacy update: firing ${residualMs} ms from the whole-second boundary."

        Map server = [
            label: data.label,
            host: data.host,
            port: data.port
        ]

        applyTimeThroughLegacyEndpoint(
            wholeSecondMs,
            server,
            new BigDecimal(data.correctionMs.toString())
        )
    }
    catch (Exception e) {
        logError "Scheduled legacy time update failed: ${e.message}"
    }
}

/*
 * use undocumented (except for what we can find on hubitat community
 * forum) web API to adjust time/
 */
private void applyTimeThroughLegacyEndpoint(
    long epochMilliseconds,
    Map server,
    BigDecimal correctionMs
) {
    //def hubIp = location.hub?.localIP?.toString()?.trim()
    def hubIp = "127.0.0.1:8080"

    if (!hubIp) {
        throw new RuntimeException(
            "Unable to determine the Hubitat hub IP address."
        )
    }

    def timeString = new Date(epochMilliseconds).format(
        "dd MMM yyyy HH:mm:ss",
        location.timeZone
    )

    def uri = "http://${hubIp}/location/updateTime"
    //uri += "?time=${timeString.replace(' ', '+')}"

    logDebug "Legacy endpoint request: URI=${uri}, time=${timeString}"

    asynchttpPost(
        "handleLegacyUpdateTimeResponse",
        [
            uri: uri,
            requestContentType: "text/plain",
            body: timeString
        ],
        [
            correctionMs: correctionMs.toDouble(),
            source: "${server.label} (${server.host}:${server.port})"
        ]
    )
}

def handleLegacyUpdateTimeResponse(response, data) {
    def status = response?.status

    logDebug "Legacy endpoint response status: ${status ?: 'unknown'}"

    if (status == 200) {
        state.correctionStatus =
            "Legacy endpoint HTTP request accepted. " +
            "Requested correction: ${data?.correctionMs} ms from ${data?.source}."

        logInfo state.correctionStatus
    }
    else {
        state.correctionStatus =
            "Legacy endpoint did not accept the time update " +
            "(HTTP ${status ?: 'unknown'})."

        logWarn state.correctionStatus
    }
}

/*
 * Utility methods.
 */
private int safeInt(value, int fallback) {
    try {
        return value != null ? Integer.parseInt(value.toString()) : fallback
    }
    catch (ignored) {
        return fallback
    }
}

private long safeLong(value, long fallback) {
    try {
        return value != null ? Long.parseLong(value.toString()) : fallback
    }
    catch (ignored) {
        return fallback
    }
}

private void logDebug(message) {
    if (settings.logLevel in ["debug", "trace"]) {
        log.debug message
    }
}

private void logInfo(message) {
    if (settings.logLevel in [null, "info", "debug", "trace"]) {
        log.info message
    }
}

private void logWarn(message) {
    if (settings.logLevel != "none") {
        log.warn message
    }
}

private void logError(message) {
    if (settings.logLevel != "none") {
        log.error message
    }
}
