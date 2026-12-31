# Goggles N3 input mapping

Verified on **DJI Goggles N3**, device `e3t_zv300`, firmware `01.00.09.00`. Firmware V01.00.1500 is accepted experimentally using the same mapping, but all six controls still need hardware verification. Every platform must use this mapping and these checks.

## Pre-flight checks (send nothing if any fails)

| Check | Command | Expected |
|---|---|---|
| Device | `getprop ro.product.device` | `e3t_zv300` |
| Firmware | `getprop dji.prop.external_version` | `01.00.09.00` (tested); `01.00.15.00` or `01.00.1500` (accepted formats for experimental V01.00.1500) |
| Root shell | `id` | starts with `uid=0` |
| Input devices | `cat /proc/bus/input/devices` | `gpio_keys` on `event0`, `ext_key` on `event2` |

## Keys

| Action | Input node | Key code |
|---|---|---|
| Up | `/dev/input/event2` | 108 |
| Down | `/dev/input/event2` | 103 |
| Left | `/dev/input/event2` | 106 |
| Right | `/dev/input/event2` | 105 |
| Select | `/dev/input/event0` | 28 |
| Back | `/dev/input/event0` | 158 |

## One key press

Key down, sync, key up, sync. Report success only if every write succeeds:

```sh
sendevent DEV 1 CODE 1 && { sendevent DEV 0 0 0; r=$?; sendevent DEV 1 CODE 0 && sendevent DEV 0 0 0 && [ $r -eq 0 ]; }; echo __RC=$?
```

`__RC=0` means the press was delivered.
