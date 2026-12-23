# Build and publish Barleader for .NET

Follow the [shared release procedure](../../RELEASE.md). The workflow uses
the SDKs built from the tagged commit and sets the version for both the
package and consumer tests. Local builds default to the pinned SDK.

## Build and test from the repository root

```sh
python3 bindings/fetch-sdk.py bindings/dotnet/runtimes
dotnet pack bindings/dotnet/src -c Release -o target/nuget
dotnet restore bindings/dotnet/tests --source target/nuget
dotnet run --project bindings/dotnet/tests --no-restore
```
