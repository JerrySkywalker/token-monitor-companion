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
- `devices` contains up to 12 collectors identified as `Device 1`, `Device 2`, and so on.

The projection contains no endpoint, bearer token, account ID, collector ID or hostname.
Monetary and token values use `null` when unknown. Zero remains a valid observation.

## BLE framing

The Kotlin codec is a reference for a future GATT service. It accepts ATT MTUs from 23
through 517. Write each frame in order, with a GATT write response, using at most
`min(MTU - 3, 512)` bytes. Multi-byte fields use little-endian order.

| Opcode | Header after `u8 version = 1, u8 opcode, u16 sequence` |
| ----- | ------------------------------------------------------ |
| 1 START | `u16 length, u32 CRC-32/ISO-HDLC` over the complete UTF-8 payload |
| 2 DATA | `u16 offset` followed by a nonempty payload chunk |
| 3 COMMIT | Empty |

A receiver stages one sequence per connection. Every DATA offset must follow the previous
chunk. COMMIT validates sequence, length, checksum and JSON before replacing the displayed
snapshot. On malformed data, disconnect or timeout, discard the staged transfer and keep
the last valid snapshot. Restart a failed transfer with a new sequence.
CRC detects corruption. Access control belongs to the encrypted, paired BLE link.
