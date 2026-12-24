# Release Barleader

Use the **release** workflow for Java, the C SDK, the CLI, the three language
packages and the browser package. The version comes from one tag. Only a tag push publishes anything
in this workflow. The separate registry workflows also support manual recovery.

## Continuous integration

Every pull request runs Maven on Java 17, 21 and 25, including Android API
checks on Java 21. Pushes to master run these checks again after merging.
Feature branch pushes do not start a second copy.

[Package checks](scripts/ci_plan.py) use the complete pull request diff.
Changes across several rows below run the union of their checks.

| Changed files | Additional checks |
| --- | --- |
| Reader, Maven configuration, test images or license files | Browser package in Chrome and Firefox, Linux x64 SDK, Python wheel and CLI |
| Browser package or Pages | Browser package |
| Python | SDK, wheel and CLI on all five platforms. Shared ECI vectors also run the browser checks. |
| Node.js or .NET | All five native builds and the affected package and its consumer tests |
| Native SDK or shared binding tools | All five native builds and both Node.js and .NET |
| Release scripts, shared workflow logic or registry publishers | Full rehearsal including package assembly |

At 01:17 UTC the release workflow runs a full rehearsal on master. It skips
the builds if a scheduled run already succeeded for that commit. Failed or
cancelled attempts are retried the next night. Pages still deploys separately
from master after the browser tests.

## Rehearse

Run **release** manually on the candidate branch with a version such as
`0.6.2`, or use `gh workflow run release.yml --ref master -f version=0.6.2`.
Leave `reader_only` unchecked for the full rehearsal through `assemble`.
Pull requests and scheduled rehearsals use `0.0.0`. None of these runs
needs a signing key or publishing credentials.

To test a branch with the shorter reader checks, use
`gh workflow run release.yml --ref BRANCH -f reader_only=true`.
This skips multi-platform builds and package assembly.

After a full rehearsal, inspect the `tested-packages` artifact. It contains five SDKs, five standalone
commands, five wheels, one NuGet package, two npm tarballs (Node.js and browser) and SHA256SUMS.txt.
The .NET and Node.js builds use the SDK archives from this run. The versions
and checksums pinned in the local SDK downloader are only a development
fallback. No pin update is required to release a new version.

## Publish

1. Merge to master, including a nonempty `## X.Y.Z` section in CHANGELOG.md.
   Check the PR results and confirm the registry settings below. Always tag
   a reviewed master commit containing the publishing workflows.
2. Push a fresh tag from a maintainer account. For example, after fetching
   master, run `git tag v0.6.2 origin/master` and `git push origin v0.6.2`.
3. Watch **release**. All five targets build and test before Maven deploys.
   The signed deployment waits for **Publish** in the Central Portal.
   The other jobs proceed without waiting for that manual approval.
4. GitHub Release attaches the command line jar and the tested packages.
   Four independent jobs dispatch the registered publisher files, check
   the manifest digest from the build and wait for each result. Follow the
   links in the job summaries. Verify the five public registry versions.

## Trusted publishers

All policies use owner `kamilkrzywanski` and repository `barleader`.
The GitHub environments restrict the refs as follows.

| Destination | Workflow | Ref | Environment |
| --- | --- | --- | --- |
| Maven Central | release.yml | v* tags | release |
| PyPI | native.yml | the release tag | pypi |
| NuGet | dotnet.yml | master | nuget |
| npm, `barleader` | nodejs.yml | master | npm |
| npm, `barleader-wasm` | wasm.yml | master | npm |

Keep Central and GPG credentials in the release environment. The other
registries use OIDC. Each npm package has a trusted publisher of its own.
Configure both to allow direct `npm publish`. A new
[npm trusted publisher](https://docs.npmjs.com/trusted-publishers/#trusted-publisher-configuration-expiry)
must publish successfully within two days or be recreated. The previous
staging token is unnecessary. NuGet uses the profile `kamilkrzywanski`
and a policy covering `Barleader`.

## Recover a partial release

Check the remote state first, especially after a timeout. A completed upload
can take time to appear in search. Never move a tag or overwrite published
files. If Central succeeded and GitHub failed, inspect any draft release
and retry only the failed jobs. Do not redeploy Central.

If one registry failed before accepting any files, re-run just its failed
matrix job, or dispatch the corresponding workflow using the ref in the
table, `tag=vX.Y.Z` and `digest` from the original **assemble** summary.
This downloads the original files from GitHub Release and verifies them
before publication. For example, with the original digest in `$DIGEST`:

```sh
gh workflow run nodejs.yml --ref master -f tag=v0.6.2 -f digest="$DIGEST"
```

If only some wheels reached PyPI, check their hashes against the original
manifest before uploading the missing wheels. Re-running the full publisher
can fail on files already present.
