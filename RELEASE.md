# Release Barleader

Use the **release** workflow for Java, the C SDK, the CLI, the three language
packages and the browser package. The version comes from one tag. Only a tag push publishes anything
in this workflow. The separate registry workflows also support manual recovery.

## Rehearse

Run **release** manually on the candidate branch with a version such as
`0.6.2`, or use `gh workflow run release.yml --ref master -f version=0.6.2`.
Pull requests affecting the release use `0.0.0`. Both paths stop at
`assemble`. They need no signing key or publishing credentials.

Inspect the `tested-packages` artifact. It contains five SDKs, five standalone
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
