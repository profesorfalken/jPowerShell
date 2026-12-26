# Contributing

## Build and test

```bash
mvn clean verify
```

The build runs unit and real-PowerShell functional tests, packages sources and Javadoc,
and checks JaCoCo coverage (minimum 60% lines and 50% branches). CI covers JDK 8, 11, 17
and 21 on Ubuntu and Windows, with an additional pwsh pass on Windows. macOS is supported
at runtime with `pwsh` but is not part of the CI matrix. CI fails for missing reports,
skipped tests or test failures.

## Release

The version is published to Maven Central from a Git tag with the `release-profile`: it
signs the artifacts with GPG, deploys them to the Central Portal and leaves the bundle for
manual publication in the Portal (`autoPublish` is false). The tag must point to the
commit used for the deploy.
