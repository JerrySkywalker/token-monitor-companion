# Embedded Snapshot v1

`Snapshot.toEmbeddedSnapshot().encode()` projects the Companion's current cached snapshot to
UTF-8 JSON with the same field names and array limits as the StopWatch relay endpoint.
An encoded snapshot is at most 8192 bytes.

- `version` is 1. `asOf` is the retrieval time in Unix seconds. `stale` carries the phone's
  freshness state. Individual quota and device rows also carry their own freshness state.
- `today` and `month` contain totals. `tools` and `models` contain up to four rows each.
- `limits` and `limitsMore` contain up to 12 quota windows each. Provider IDs and anonymous
  account numbers give the StopWatch its colors and grouping. Percentages represent remaining
  quota. A 5-hour window and a monthly window remain separate rows. Windows without a known
  period, balances, and spend readings are omitted from this quota list.
- `trend` contains up to 30 UTC days. Missing measurements use `null`.
- `devices` contains up to 12 collectors in the phone's configured display order.
  Labels default to `Device 1`, `Device 2`, and so on. A per-watch setting can
  send the collector's display name with `named: true` instead.

The projection contains no endpoint, bearer token, account ID or collector ID.
An opted-in display name can include a hostname.
Monetary and token values use `null` when unknown. Zero remains a valid observation.

## BLE framing

The StopWatch advertises service `8ab50001-b091-42fc-b54f-c04e09de9dac` during
pairing and for reconnects by a bonded phone. The service uses these characteristics.

| UUID | Properties |
| --- | --- |
| `8ab50002-b091-42fc-b54f-c04e09de9dac` | Write with response |
| `8ab50003-b091-42fc-b54f-c04e09de9dac` | Read status and transfer receipt |

The link uses authenticated LE Secure Connections with passkey pairing. The
StopWatch displays the passkey, and Android supplies it through the system pairing dialog.
Both characteristics require an authenticated, encrypted bond. The service accepts snapshot
frames when the StopWatch has Phone BLE selected.

The Kotlin codec accepts ATT MTUs from 23 through 517. Write each frame in order,
with a GATT write response, using at most `min(MTU - 3, 512)` bytes. Multi-byte
fields use little-endian order.

Companion uses the default ATT MTU of 23 if Android fails to deliver the MTU
negotiation callback. Snapshot framing and acknowledgements are unchanged.

| Opcode | Header after `u8 version = 1, u8 opcode, u16 sequence` |
| ----- | ------------------------------------------------------ |
| 1 START | `u16 length, u32 CRC-32/ISO-HDLC` over the complete UTF-8 payload |
| 2 DATA | `u16 offset` followed by a nonempty payload chunk |
| 3 COMMIT | Empty |

A receiver stages one sequence per connection. Every DATA offset must follow the previous
chunk. COMMIT validates sequence, length, and checksum. The watch then validates and applies
the JSON on its UI task. After COMMIT, read status until the receipt for that sequence is
applied or rejected. On malformed frames, disconnect, or eight seconds without another frame,
the receiver discards the incomplete transfer and keeps the last valid snapshot. Restart a
failed transfer with a new sequence.

The status response contains nine bytes in order.

| Field | Values |
| --- | --- |
| `u8 version` | 1 |
| `u8 source` | 0 Wi-Fi relay, 1 Phone BLE |
| `u8 receipt` | 0 idle, 1 pending, 2 applied, 3 rejected |
| `u16 sequence` | Sequence of the most recent COMMIT |
| `u32 refresh` | Counter incremented when the watch requests a new snapshot |

To use this transport, select **Phone BLE → Pair phone** in the StopWatch's
data-source settings. In the Android app open **设置 → StopWatch**, find the
watch and type the code shown on it in Android's pairing dialog. Keep background
sync enabled from the StopWatch page if the phone should deliver new Hub data
when the app is out of view. Android controls how long it allows the foreground
connected-device service to run. If replacing a phone or resetting the watch,
remove the old bond in Android Bluetooth settings and on the StopWatch.
