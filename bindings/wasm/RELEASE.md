# Build and test

You need JDK 17 or later, Maven and Node.js 22 or later.

```sh
./build.sh
java -cp target/classes tests/Corpus.java target/corpus
node tests/api.mjs
node tests/parity.mjs
node pages.mjs
node tests/browser.mjs google-chrome
node tests/browser.mjs firefox
```

`build.sh` compiles the reader of this checkout with TeaVM and fills `dist`.
`Corpus.java` reads sample images on the JVM and stores the results. The other
tests repeat those reads and expect the same answers.

## Browser demo

After `./build.sh`, run `node pages.mjs` to assemble the demo in `target/pages`.
Run `python3 -m http.server --bind 127.0.0.1 --directory target/pages` and open
[localhost](http://127.0.0.1:8000/). Rebuild the site after editing `demo/`.

The [browser workflow](../../.github/workflows/build-wasm.yml) tests the assembled
site in Chrome and Firefox. Only a push to `master` that passes the package
job can [deploy it](../../.github/workflows/pages.yml) to GitHub Pages.
The Pages source in the repository settings must be GitHub Actions. The demo
shows the Java project version from the root POM and runs that checkout of
the reader independently of npm releases.

## When the build fails after a change to the reader

- `... would be compiled from the JDK`: the reader uses a Java class that TeaVM
  lacks. Add a class to `src/main/java/.../wasm/shim` and name it in
  `BrowserClasses`. OpenJDK classes must not get into the package, because they
  are under another licence.
- `... was not found`: a class in `shim` lacks a method that the reader now calls.
- `TextDecoder... has changed`: update `MoreCharsets`.

## Publish

Follow the [shared release procedure](../../RELEASE.md). `build-wasm.yml` runs
the steps above, sets the npm version from the release input and tests the
installed tarball. `wasm.yml` publishes that file with npm OIDC.

Version 0.6.1 was built from the reader of the `v0.6.1` tag and this folder, and
published by hand, because npm accepts a trusted publisher only for a package
that exists.
