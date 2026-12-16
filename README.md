# local-cache-service

This project was created using the [Ktor Project Generator](https://start.ktor.io).
It's intended to be a cache service for accompanied SmileInspector application running locally.

- API documentation: see [API.md](API.md)

## Building & Running

To build or run the project, use one of the following tasks:

| Task                                               | Description                                                          |
|----------------------------------------------------|----------------------------------------------------------------------|
| `./gradlew test`                                   | Run the tests                                                        |
| `./gradlew build`                                  | Build everything                                                     |
| `buildFatJar`                                      | Build an executable JAR of the server with all dependencies included |
| `buildImage`                                       | Build the docker image to use with the fat JAR                       |
| `publishImageToLocalRegistry`                      | Publish the docker image locally                                     |
| `run`                                              | Run the server                                                       |
| `runDocker`                                        | Run using the local docker image                                     |
| `./gradlew clean nativeCompile -Penv=dev --info`   | Build a native binary with GraalVM for Dev env                       |
| `./gradlew clean nativeCompile -Penv=prod --info`  | Build a native binary with GraalVM for Prod env                      |
| `./gradlew clean nativeCompile -Penv=qa --info`    | Build a native binary with GraalVM for QA env                        |
| `./build/native/nativeCompile/local-cache-service` | Run compiled build                                                   |

## Native image (no system JRE required)
This project now uses GraalVM Native Image to produce a single self-contained executable.

Prerequisites:
- A GraalVM distribution installed and on PATH, or use Gradle toolchains with a GraalVM JDK.
- macOS/Linux/Windows are supported by GraalVM; cross-compilation may require containerized build.

Commands:
- Build native image:
  - ./gradlew nativeCompile
  - Output binary: build/native/nativeCompile/local-cache-service (or with .exe on Windows)
- Run native image:
  - macOS/Linux: build/native/nativeCompile/local-cache-service
  - Windows: build/native/nativeCompile/local-cache-service.exe

## Build variants
- `-PapiBaseUrl=<url>` overrides `smileinspector.apiBaseUrl` of the selected `application-<env>.yaml`.
- `-PconfigDir=<dir>` takes `application-<env>.yaml` from `<dir>` instead of `src/main/resources`, for variants kept outside this repository.
- `LCS_ENVIRONMENTS_FILE=<file.json>` adds variants for the Windows installer to `service-tools/windows/update_service_environment.py`, in the same shape as its `environments` dict.

## Windows installer
The WiX installer in `installers/windows` expects the [WinSW](https://github.com/winsw/winsw) executable at `service-tools/windows/lcs-service.exe`.

# License

The source code in this repository is licensed under the GNU General Public License v3.0 only (`GPL-3.0-only`). The full text is in [LICENSE](LICENSE).
