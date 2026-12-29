# PearlWire agent guide

PearlWire is a fork of Velocity. These rules keep PearlWire code separate from
upstream code.

## Configuration

- Put every new config option in `pearlwire.toml`, the file for
  PearlWire-specific settings. Create the file and its loader with the first
  option that needs them.
- Add the option to `default-pearlwire.toml` on a single line, with its comment
  right above it. The proxy then adds it to existing files.
- Do not add new options to `velocity.toml`, `default-velocity.toml` or
  `VelocityConfiguration`. Existing Velocity options stay where they are.

## Packages

- Put all new code in `org.pearlwire`, including new classes that existing
  Velocity code calls.
- Code stays in `com.velocitypowered` only when it directly modifies an existing
  Velocity class. Keep those edits small and call into `org.pearlwire` for the
  new behavior.
- Mirror Velocity's modules and package structure, replacing the
  `com.velocitypowered` prefix with `org.pearlwire`:

| Velocity | PearlWire |
| --- | --- |
| `com.velocitypowered.api.event` | `org.pearlwire.api.event` |
| `com.velocitypowered.proxy.config` | `org.pearlwire.proxy.config` |
| `com.velocitypowered.proxy.command.builtin` | `org.pearlwire.proxy.command.builtin` |

- Tests for new code use the same `org.pearlwire` package as the code they test.
- Do not move or rename existing `com.velocitypowered` classes.
