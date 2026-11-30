# Contributing to Placard

Thanks for your interest in contributing to Placard!

## Prerequisites
- **JDK 21+** (Java 25 supported; the build targets Java 21 bytecode)
- **Git**

## Building & Testing
Use the included Gradle wrapper:
```bash
./gradlew clean test build
```
On Windows PowerShell:
```powershell
.\gradlew.bat clean test build
```
The compiled plugin jar is written to `placard-paper/build/libs/placard-<version>.jar`.

## Architecture & Coding Guidelines
- **Module Boundaries**:
  - `placard-api` must have zero PacketEvents or Bukkit/Paper dependencies.
  - Packet transport lives behind `PacketBackend` SPI in `placard-core` and is implemented in `placard-packets-packetevents`.
  - No NMS or CraftBukkit reflection.
- **Folia Safety**:
  - Per-player work must run on the player's entity scheduler (`scheduler.runPlayer(...)`); never mutate player state from Netty threads.
  - Blocking I/O (SQLite, YAML, skin lookups) must run asynchronously.
- **Code Style**:
  - Keep diffs minimal and focused on the task.
  - Match existing Kotlin/Java formatting and naming conventions.
  - Avoid unnecessary comments; only comment non-obvious "why" details or public API contracts.
  - Ensure `./gradlew clean test build` succeeds with zero compiler warnings.

## Pull Request Process
1. Fork the repository and create a branch from `main`.
2. Make your changes and add/update unit tests where appropriate.
3. Run `./gradlew clean test build` and verify all tests pass.
4. Open a pull request describing what changed, why, and how it was tested.

## License
By contributing, you agree that your contributions will be licensed under the [GNU Lesser General Public License v3.0](LICENSE).
