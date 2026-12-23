# Build and publish

The Node.js package workflow builds a thin Node-API addon per target against
the verified shared libraries. It packs a single tarball and installs
it on all five targets. Download the barleader-npm artifact for local tests.
No existing tag or Java release needs to change.

By default delivery is `test`, which never contacts the registry to upload.
For the first version without package settings, the optional `stage` job
requires a short-lived granular token with stage-only access, stored as
the GitHub environment secret NPM_STAGE_TOKEN in the `npm` environment.
Restrict the environment to master. Do not enable bypass 2FA. Staging a
new name creates a public 0.0.0-stage placeholder. Review the staged package
on npmjs.com and approve with 2FA. Revoke the bootstrap token afterwards.

For an existing package, configure npm Trusted Publishing with owner
`kamilkrzywanski`, repository `barleader`, workflow `nodejs.yml` and environment
`npm`, allowing npm publish. Restrict the GitHub environment to master.
Run the Node.js package workflow on master with delivery set to `publish`. Only the
post-test job requests an OIDC token. No long-lived npm token is needed.

Alternatively, skip the staging token and publish once from the tested
artifact using an authenticated npm CLI and two-factor authentication.
Run `npm publish ./barleader-*.tgz --access public --ignore-scripts`
after review. Configure Trusted Publishing for the next version. Never
attempt to republish the same version.

To build for local testing, use Node 24, Python 3, a C++ compiler, and the
steps in the addon job with your runtime identifier. From bindings/nodejs
copy the repository LICENSE and NOTICE here before running npm pack. A local
single-target build is unsuitable for publishing.

## Versioning

Update `bindings/sdk-version` and the five archive hashes in
`bindings/fetch-sdk.py` when upgrading the SDK. The pack job replaces
the development version in the npm manifest and lockfile using
`npm version "$(cat ../sdk-version)" --no-git-tag-version --ignore-scripts`.
Run that command from bindings/nodejs to reproduce the release metadata locally.
