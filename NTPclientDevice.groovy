/**
 *  NTP Client Device
 *
 *  Child device driver for the NTP Time Client app.
 *  Sends NTPv4 client requests and reports detailed response diagnostics.
 *
 * Copyright (c) 2026, Sylvain Robitaille
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted according to the terms set out in
 * the accompanying LICENSE file, which should be distributed with
 * this file.
 */


/* Notes
 * 
 * 2026-11-28 - Sylvain Robitaille
 *    - initial coding; ddevice driver
 * 
 * 2026-12-06 - Sylvain Robitaille
 *    - update documentation.
 * 
 * 2026-12-08 - Sylvain Robitaille
 *    - set singleThreaded to true, to ensure that only one
 *      instance of this driver is running for each device.
 *    - and Initialize capability and initialize() handler
 *      to be sure that we're starting in a known state when
 *      the hub boots.
 *    - process incoming replies iff we currently have
 *      a request pending.
 *    - submit a request to our server iff we don't already
 *      have one pending.
 */

static String version() {return "1.1"}

metadata {
    definition(
        name: "NTP Client Device",
        namespace: "TheRockgarden",
        author: "Sylvain Robitaille (TheRockgarden)",
        description: "(${version()}) Child device for the NTP Time Client app.",
        singleThreaded: true
    ) {
        capability "Sensor"
        capability "Initialize"

        attribute "status", "string"
        attribute "server", "string"
        attribute "lastResponse", "string"
        attribute "offsetMs", "number"
        attribute "roundTripMs", "number"
        attribute "jitterMs", "number"
        attribute "stratum", "number"
        attribute "leapIndicator", "string"
        attribute "referenceId", "string"
        attribute "reachability", "string"
        attribute "consecutiveFailures", "number"
        attribute "successfulResponses", "number"

        command "poll"
        command "markTimedOut"
    }

    preferences {
        input "logLevel", "enum",
            title: "Log level",
            required: false,
            defaultValue: "info",
            options: ["none", "info", "debug", "trace"]
    }
}

def initialize() {
    state.consecutiveFailures = 0
    sendEvent(name: "consecutiveFailures", value: state.consecutiveFailures)
}

def configureServer(Map server) {
    state.host = server.host
    state.port = server.port ?: 123
    state.label = server.label ?: server.host
    state.preferred = server.preferred == true

    sendEvent(name: "server", value: "${state.host}:${state.port}")
    sendEvent(name: "status", value: state.status ?: "configured")
}

def poll() {
    if (!state.host) {
        logWarn "No NTP server is configured."
        return
    }

    if (!state.pending) {
        def request = buildNtpRequest()
        def timeout = parentTimeoutSeconds()

        state.pending = true
        state.requestedAt = now()
        state.t1Ntp = requestTimestamp

        sendEvent(name: "status", value: "querying")

        def hexPacket = request.encodeHex().toString()

        def action = new hubitat.device.HubAction(
            hexPacket,
            hubitat.device.Protocol.LAN,
            [
                type: hubitat.device.HubAction.Type.LAN_TYPE_UDPCLIENT,
                destinationAddress: "${state.host}:${state.port}",
                encoding: hubitat.device.HubAction.Encoding.HEX_STRING,
                callback: "parseNtpResponse"
            ]
        )

        sendHubCommand(action)

        runIn(timeout, "markTimedOut")

        logDebug "Sent NTP client request to ${state.host}:${state.port}."
    }
}

void parseNtpResponse(String message) {
    if (state.pending) {
        state.pending = false
        unschedule("markTimedOut")

        try {
            def lanMessage = parseLanMessage(message)
            def payload = lanMessage?.payload

            if (!payload) {
                reportFailure("Empty response payload.")
                return
            }

            byte[] packet = decodePayload(payload)

            if (!packet || packet.length < 48) {
                reportFailure("Response was shorter than the 48-byte NTP header.")
                return
            }

            processNtpPacket(packet)
        }
        catch (Exception e) {
            reportFailure("Unable to process NTP response: ${e.message}")
        }
    }
}

def parse(String description) {
    // Fallback path if Hubitat delivers the UDP response through parse().
    parseNtpResponse(description)
}

private void processNtpPacket(byte[] packet) {
    long t4 = toNtpTimestamp(now())
    long t1 = state.t1Ntp ?: 0L
    long t2 = readLong(packet, 32)
    long t3 = readLong(packet, 40)

    if (t1 == 0L || t2 == 0L || t3 == 0L) {
        reportFailure("Response contained an invalid or zero timestamp.")
        return
    }

    long offsetUnits = ((t2 - t1) + (t3 - t4)) / 2
    long delayUnits = (t4 - t1) - (t3 - t2)

    BigDecimal offsetMs = unitsToMilliseconds(offsetUnits)
    BigDecimal roundTripMs = unitsToMilliseconds(delayUnits)

    if (roundTripMs < BigDecimal.ZERO) {
        reportFailure("Negative round-trip delay; response timestamps were inconsistent.")
        return
    }

    int firstByte = packet[0] & 0xFF
    int leapCode = (firstByte & 0xC0) >> 6
    int version = (firstByte & 0x38) >> 3
    int mode = firstByte & 0x07
    int stratum = packet[1] & 0xFF

    String leapIndicator =
        leapCode == 0 ? "no warning" :
        leapCode == 1 ? "insert leap second" :
        leapCode == 2 ? "delete leap second" :
        "alarm: unsynchronized"

    String referenceId = decodeReferenceId(packet)

    BigDecimal previousOffset = state.lastOffsetMs != null ?
        new BigDecimal(state.lastOffsetMs.toString()) : null

    BigDecimal jitterMs = previousOffset != null ?
        (offsetMs - previousOffset).abs() : BigDecimal.ZERO

    state.lastOffsetMs = offsetMs.toDouble()

    sendEvent(name: "status", value: leapCode == 3 ? "unsynchronized" : "synchronized")
    sendEvent(name: "lastResponse", value: formatNow())
    sendEvent(name: "offsetMs", value: round(offsetMs, 3))
    sendEvent(name: "roundTripMs", value: round(roundTripMs, 3))
    sendEvent(name: "jitterMs", value: round(jitterMs, 3))
    sendEvent(name: "stratum", value: stratum)
    sendEvent(name: "leapIndicator", value: leapIndicator)
    sendEvent(name: "referenceId", value: referenceId)
    sendEvent(name: "reachability", value: "reachable")
    sendEvent(name: "consecutiveFailures", value: 0)

    state.successfulResponses = safeLong(state.successfulResponses, 0L) + 1L
    sendEvent(name: "successfulResponses", value: state.successfulResponses)

    reportToParent(offsetMs, roundTripMs, stratum, leapCode, true)

    logInfo(
        "NTP response from ${state.host}:${state.port}: " +
        "offset=${round(offsetMs, 3)} ms, " +
        "delay=${round(roundTripMs, 3)} ms, " +
        "stratum=${stratum}, version=${version}, mode=${mode}, " +
        "leap=${leapIndicator}."
    )

    if (logLevel in ["debug", "trace"]) {
        logDebug "Raw NTP response: ${packet.encodeHex().toString()}"
    }
}

def markTimedOut() {
    if (state.pending) {
        state.pending = false
        reportFailure("No response received before timeout.")
    }
}

private void reportFailure(String reason) {
    long failures = safeLong(state.consecutiveFailures, 0L) + 1L

    state.consecutiveFailures = failures

    sendEvent(name: "status", value: "error")
    sendEvent(name: "reachability", value: "unreachable")
    sendEvent(name: "consecutiveFailures", value: failures)
    sendEvent(name: "lastResponse", value: formatNow())

    reportToParent(null, null, null, null, false)

    logWarn "NTP query failed for ${state.host}:${state.port}: ${reason} (consecutive failures: ${failures})"
}

private void reportToParent(
    BigDecimal offsetMs,
    BigDecimal roundTripMs,
    Integer stratum,
    Integer leapCode,
    boolean valid
) {
    if (parent) {
        parent.ntpResponseReceived(
            device.deviceNetworkId,
            state.label,
            state.host,
            state.port,
            offsetMs,
            roundTripMs,
            stratum,
            leapCode,
            valid
        )

        if (logLevel in ["debug", "trace"]) {
            log.debug "Reported NTP result to parent app."
        }
    }
    else {
        log.warn "Parent app is unavailable; unable to report NTP result."
    }
}

private byte[] buildNtpRequest() {
    byte[] packet = new byte[48]

    // LI=0, Version=4, Mode=3 (client).
    packet[0] = 0x1B
    packet[1] = 0
    packet[2] = 6
    packet[3] = -6

    long timestamp = toNtpTimestamp(now())
    writeLong(packet, 40, timestamp)

    requestTimestamp = timestamp

    return packet
}

private byte[] decodePayload(Object payload) {
    if (payload instanceof byte[]) {
        return payload
    }

    if (payload instanceof String) {
        String text = payload.toString().trim()

        if (text.startsWith("0x")) {
            text = text.substring(2)
        }

        return hubitat.helper.HexUtils.hexStringToByteArray(text)
    }

    return null
}

private String decodeReferenceId(byte[] packet) {
    if (packet[1] == 0) {
        return "unspecified"
    }

    byte[] id = new byte[4]

    for (int i = 0; i < 4; i++) {
        id[i] = packet[12 + i]
    }

    return new String(id, "ISO-8859-1").replaceAll("[^\\x20-\\x7e]", "?")
}

private long toNtpTimestamp(long hubMilliseconds) {
    long seconds = (hubMilliseconds / 1000L) + 2208988800L
    long fraction = ((hubMilliseconds % 1000L) * 4294967296L) / 1000L

    return (seconds << 32) | (fraction & 0xFFFFFFFFL)
}

private BigDecimal unitsToMilliseconds(long ntpUnits) {
    return new BigDecimal(ntpUnits).multiply(new BigDecimal("1000"))
        .divide(new BigDecimal("4294967296"), 6, BigDecimal.ROUND_HALF_UP)
}

private long readLong(byte[] data, int offset) {
    long value = 0

    for (int i = 0; i < 8; i++) {
        value = (value << 8) | (data[offset + i] & 0xFF)
    }

    return value
}

private void writeLong(byte[] data, int offset, long value) {
    for (int i = 7; i >= 0; i--) {
        data[offset + i] = (byte) (value & 0xFF)
        value >>= 8
    }
}

private BigDecimal round(BigDecimal value, int places) {
    return value.setScale(places, BigDecimal.ROUND_HALF_UP)
}

private long safeLong(value, long fallback) {
    try {
        return value != null ? Long.parseLong(value.toString()) : fallback
    }
    catch (ignored) {
        return fallback
    }
}

private String formatNow() {
    return new Date().format("yyyy-MM-dd HH:mm:ss", location.timeZone)
}

private int parentTimeoutSeconds() {
    return 5
}

private void logInfo(message) {
    if (logLevel in [null, "info", "debug", "trace"]) {
        log.info message
    }
}

private void logWarn(message) {
    if (logLevel != "none") {
        log.warn message
    }
}

private void logDebug(message) {
    if (logLevel in ["debug", "trace"]) {
        log.debug message
    }
}
