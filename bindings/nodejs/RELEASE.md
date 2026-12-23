# Build and publish

Follow the [shared release procedure](../../RELEASE.md). The build job
links a Node-API addon for each platform against the corresponding SDK
from this run. It sets the npm version from the release input, packs once
and tests the installed tarball on all five targets. Download the
`barleader-npm` artifact for local tests. The publisher uses npm OIDC.

To build for local testing, use Node 24, Python 3 and a C++ compiler.
Follow the addon job in build-nodejs.yml with your runtime identifier.
Provide the SDK archives using `--source` or leave that option out to
download the pinned development SDK. Copy LICENSE and NOTICE from the
repository root into bindings/nodejs before running npm pack.
A local single-target build is unsuitable for publishing.
