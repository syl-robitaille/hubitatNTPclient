# NTP Time Client for Hubitat

A Hubitat Elevation app and companion driver that measure your hub's
clock against one or more **locally configured NTP servers**, report
diagnostic metrics, and optionally correct the hub clock when it drifts.

> **Status:** working on the author's hub. Clock correction optionally
> uses an **undocumented** web API endpoint (see below). It may change
> or stop working in a future Hubitat firmware release.
> 
> - Tested environment: Hubitat C-8 Pro, running firmaware 2.5.3.141.

## Files

| File | Purpose |
|---|---|
| `NTPclientManager.groovy` | Parent app: server list, polling schedule, agreement checks, safety limits, clock correction |
| `NTPclientDevice.groovy` | Child device driver: one device per NTP server, created by the parent app; performs the UDP query and publishes results |
| `LICENSE` | BSD 3-Clause license |

## What it does

- Queries each configured NTP server over UDP using a client-only request
- Creates one child device per server and reports:
  - clock offset and round-trip delay
  - jitter across recent polls
  - stratum, NTP version, mode and leap indicator
  - reachability
- Compares the servers and requires a (configurable) minimum number to agree before applying any correction.
- Adjusts the hub clock, subject to the safety controls below.

*NOTE*: This is *NOT* an NTP server.  It does not use peer/symmetric
mode.  This is strictly an NTP client.

## Installation

1. In the hub UI, open **Drivers Code** > **New Driver**, paste `NTPclientDevice.groovy`, and **Save**.
2. Open **Apps Code** > **New App**, paste `NTPclientManager.groovy`, and **Save**.
3. Open **Apps** > **Add User App** > **NTP Time Client**.
4. Add your NTP servers (hostname or IP address and port, normally 123).
5. Leave clock correction **disabled** for the first runs, and watch the diagnostics.
6. Enable correction only when the servers agree and the reported offsets look believable.

## Settings

| Setting | Meaning |
|---|---|
| Site name | An arbitrary string to identify your site. |
| Poll interval | How often servers are queried.  Values > 60 minutes are rounded to the hour. |
| Response timeout | A timeout beyond which we stop waiting for a response from a given NTP server. |
| Log level | What level of logging we should be sending. |
| NTP server [1-4] | NTP servers to poll. The app creates one child device for each. One can be selected as the *preferred correction source*, in which case it can take precedence over the others. |
| Use experimental local Hubitat endpoint | Selects the web API method described below. |
| Apply corrections to the Hubitat clock | Master switch for any clock change. Off means diagnostics only. |
| Minimum correction to apply | Offsets smaller than this value (in milliseconds) are not corrected.  Set to at least half of the average round-trip delay between your hub and your configured NTP servers. |
| Maximum correction to apply | Larger offsets than this value (in milliseconds) will not be used for time correction, so a bad reply cannot make a big jump. |
| Maximum acceptable round-trip delay | servers whose round-trip response time exceed this value (in milliseconds) will not be used for time correction. |
| Server agreement tolerance | server responses must be within this value (in milliseconds) to be considered in agreement for the purposes of deciding whether to apply a correction. |
| Minimum agreeing servers | How many servers must agree before a correction is applied. |
| Correction cooldown | Minimum time (in minutes) between corrections. |

## Safety behaviour

- Corrections are off by default.
- A correction is skipped if the offset is below the threshold or above the maximum.
- A correction is skipped unless the required number of servers agree.
- A cooldown and a persistent in-progress flag stop repeated or overlapping corrections.
- On any failure the app logs the error and keeps running diagnostics.

## Example log

```text
[NTP Time Client] Polling 3 NTP server(s).
[NTP Host1] NTP response from 192.168.1.2:123: offset=56.841 ms, delay=140.893 ms, stratum=2, version=3, mode=4, leap=no warning.
[NTP Host2] NTP response from 192.168.1.4:123: offset=62.225 ms, delay=139.986 ms, stratum=3, version=3, mode=4, leap=no warning.
[NTP Host3] NTP response from 192.168.1.6:123: offset=44.731 ms, delay=164.905 ms, stratum=3, version=3, mode=4, leap=no warning.
[NTP Time Client] Offset 56.841067 ms is below the 100 ms correction threshold. No correction applied.
```

## Interpreting results

- **Offset** is how far the hub clock is from the server. A positive value means the hub is behind.
- **Delay** is the round-trip time. A single measurement cannot be more accurate than about half the delay, so offsets of a few tens of milliseconds are not meaningful when delays are above 100 ms. Delays this high on a LAN usually reflect the hub's UDP and scheduling latency, not the network.

## Limitations

- The correction endpoint using the web API is unofficial and may change without notice.
- Time is set to whole seconds, so expect residual error of tens of milliseconds at best.
- Accuracy is limited by the hub's UDP stack and scheduling.

## Troubleshooting

| Symptom | Likely cause and action |
|---|---|
| No responses | Check server address, UDP 123 reachability and firewall rules. |
| Offsets keep returning after a correction | Check the logged request body and its time zone; check the response status. |
| Hub time is off by whole hours | Time zone mismatch. |
| `OS process execution is not allowed` | Firmware is newer than when the updateSystemTime() internal method became restricted.  Enable `Use experimental local Hubitat endpoint` to use the web API. |

## TODO

- Better handle loss of query ability with a configured NTP server.
- Examine server agreement check; is that working as intended?

## Acknowledgements

Thanks to members of the Hubitat community (hubitrep and anne.hubitat) for pointing me to the web API and working out the needed request format.

## License

BSD 3-Clause. See `LICENSE`.
