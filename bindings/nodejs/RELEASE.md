# Build and publish

The Node.js package workflow builds a thin Node-API addon per target against
the verified 0.6.1 shared libraries. It packs a single tarball and installs
it on all five targets. Download the barleader-npm artifact for local tests.
No existing tag or Java release needs to change.

For an existing package, configure npm Trusted Publishing with owner
`kamilkrzywanski`, repository `barleader`, workflow `nodejs.yml` and environment
`npm`, allowing npm publish. Restrict the GitHub environment to master.
Run the Node.js package workflow on master with publish enabled. Only the
post-test job requests an OIDC token. No long-lived npm token is needed.

If the name has no package settings yet, bootstrap it once from the tested
artifact using an authenticated npm CLI and two-factor authentication.
Run `npm publish ./barleader-0.6.1.tgz --access public --ignore-scripts`
after review. Configure Trusted Publishing for the next version. Never
attempt to republish the same version.

To build for local testing, use Node 24, Python 3, a C++ compiler, and the
steps in the addon job with your runtime identifier. From bindings/nodejs
copy the repository LICENSE and NOTICE here before running npm pack. A local
single-target build is unsuitable for publishing.
