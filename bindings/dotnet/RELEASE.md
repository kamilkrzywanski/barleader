# Build and publish Barleader for .NET

Before upgrading the native SDK, update the version in `bindings/sdk-version`
and the five archive hashes in `bindings/fetch-sdk.py`. The library and
the consumer test read the same version through Directory.Build.props.

## Build and test from the repository root

```sh
python3 bindings/fetch-sdk.py bindings/dotnet/runtimes
dotnet pack bindings/dotnet/src -c Release -o target/nuget
dotnet restore bindings/dotnet/tests --source target/nuget
dotnet run --project bindings/dotnet/tests --no-restore
```

## Publish from GitHub Actions

Create a Trusted Publishing policy on nuget.org for repository owner
`kamilkrzywanski`, repository `barleader`, workflow `dotnet.yml`, environment
`nuget`. Limit the scope to `Barleader`, including new packages for the first
release. Restrict the GitHub environment to master.

After merging, run the .NET package workflow on master. Enable publish and
confirm the NuGet profile name (default `kamilkrzywanski`) in nuget_user. The job obtains a
short-lived key through OIDC and pushes the very same .nupkg tested on five
runners. PRs and ordinary manual runs only build and test. No new tag is needed.
