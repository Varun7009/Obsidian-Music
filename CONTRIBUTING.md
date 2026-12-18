# Contributing to Obsidian Music

Thank you for contributing to Obsidian Music. Follow these guidelines to ensure an efficient development and review process.

## Proposing Contributions
- Substantial features, refactors, or UI redesigns should normally be discussed before implementation. Open an issue on [GitHub](https://github.com/Varun7009/Obsidian-Music/issues) to outline your proposal.
- Straightforward bug fixes, documentation improvements, or minor corrections can be submitted directly as a Pull Request.

## Branch and Pull Request Workflow
When contributing:
- Fork the repository and create a descriptive branch (e.g., `fix/streaming-buffer`, `docs/readme-update`).
- Keep pull requests focused on a single change or bug fix. Avoid mixing unrelated refactors, cosmetic tweaks, or mass reformatting with functional changes.
- Keep your branch reasonably synchronized with `main`.
- Provide a clear PR description explaining what was changed and why.
- Include relevant testing and validation details with your PR.
- Address review feedback promptly and keep discussions focused on technical merits.

## Development Setup
The project requires the following tools:
- **JDK**: Java Development Kit 17 (Eclipse Temurin 17 recommended).
- **Android SDK**: `compileSdk = 36`, `targetSdk = 35`, `minSdk = 24`.
- **C/C++ NDK & CMake**: CMake `3.22.1` and Android NDK `27.0.12077973` (for native `libFLAC` decoding under `app/src/main/cpp`).

## Build and Test Commands
Run Gradle commands from the repository root.

Build (Linux / macOS):
```bash
./gradlew assembleDebug
```

Build (Windows PowerShell):
```powershell
.\gradlew.bat assembleDebug
```

Unit tests (Linux / macOS):
```bash
./gradlew testDebugUnitTest
```

Unit tests (Windows PowerShell):
```powershell
.\gradlew.bat testDebugUnitTest
```

Run a specific test:
```bash
./gradlew testDebugUnitTest --tests "com.varun.obsidian.core.audio.AudioQualityTest"
```

## Code Quality
- Follow idiomatic Kotlin and Jetpack Compose conventions.
- Maintain the project's existing architecture and separation of concerns (UI, domain logic, playback services, DSP, and data repositories).
- Write unit tests for new logic, fixes, and edge cases.
- Contributors should run relevant tests, must not introduce new failures, and should document known pre-existing failures when applicable.
- Keep diffs focused and minimal. Avoid unnecessary third-party dependencies.

## Audio Changes and Telemetry
For audio changes: application telemetry must not be presented as proof of physical hardware behavior unless that hardware behavior was actually verified.

Distinguish clearly between source metadata, decoder format, internal DSP format, `AudioTrack` output, AudioFlinger/HAL state, and advertised device capability.

## Review Process
All pull requests require review and approval by repository maintainers before merging. Maintainers review changes for correctness, architecture fit, and maintainability.

## Dependencies and Licensing
Obsidian Music is licensed under the **GNU General Public License v3.0 (GPLv3)**.

All contributed code and dependencies must be strictly compatible with GPLv3. Avoid introducing external dependencies unless strictly necessary; any new dependency must be evaluated for necessity, binary size, and license compliance.
