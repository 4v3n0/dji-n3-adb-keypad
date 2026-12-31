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

## Firmware V01.00.1500 (experimental): directions use `omc_keys`

Observed on one Goggles N3 on firmware `01.00.15.00` with TinkerGlass `v0.5.0-dev` installed. The device, root shell, `gpio_keys` on `event0`, `ext_key` on `event2` and SELinux `Permissive` all matched the 0900 setup, but the TinkerGlass menu ignored direction keys sent to `event2`.

| Input | Device | Result on 1500 |
|---|---|---|
| Select (28), Back (158) | `gpio_keys`, `/dev/input/event0` | Worked in the stock menu and the TinkerGlass menu |
| Directions | `ext_key`, `/dev/input/event2` | Worked in the stock menu; ignored by the TinkerGlass menu |
| Directions | `omc_keys`, `/dev/input/event3` | Worked in both menus. Down (103) moved the TinkerGlass highlight down |

The apps therefore send Up, Down, Left and Right to `event3` on firmware 1500 and to `event2` on firmware 0900, with the same key codes as in the table above. They never send a direction to both devices. On 1500 they also require `omc_keys` on `event3`.

`tinkerglass_settings` held `event0` and `event3` open. This is an observation, not a documented interface, and it may change with a TinkerGlass update.
