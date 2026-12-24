# Build and test

You need JDK 17 or later, Maven and Node.js 22 or later.

```sh
./build.sh
java -cp target/classes tests/Corpus.java target/corpus
node tests/api.mjs
node tests/parity.mjs
node tests/browser.mjs google-chrome
node tests/browser.mjs firefox
```

`build.sh` compiles the reader of this checkout with TeaVM and fills `dist`.
`Corpus.java` reads sample images on the JVM and stores the results. The other
tests repeat those reads and expect the same answers.

To try the demo, run `python3 -m http.server` here and open `/demo/`.

## When the build fails after a change to the reader

- `... would be compiled from the JDK`: the reader uses a Java class that TeaVM
  lacks. Add a class to `src/main/java/.../wasm/shim` and name it in
  `BrowserClasses`. OpenJDK classes must not get into the package, because they
  are under another licence.
- `... was not found`: a class in `shim` lacks a method that the reader now calls.
- `TextDecoder... has changed`: update `MoreCharsets`.

## Publish

The package is not part of the [release workflow](../../RELEASE.md) yet. CI
builds and tests it and keeps the tarball as the `barleader-wasm` artifact.
Before the first release, create the npm package and its trusted publisher.
