# The built site (web/dist). The web app depends on ../sdk by path, so both are built here.
{
  lib,
  stdenv,
  nodejs,
  fetchNpmDeps,
}: let
  sdkDeps = fetchNpmDeps {
    name = "chennai-two-sdk-npm-deps";
    src = ../sdk;
    # update after changing sdk/package-lock.json: set to lib.fakeHash, build, copy the reported hash
    hash = "sha256-rSz6rbEMkfgWq8yaxvyGPOxdDVujwUlQoJKL3230m2w=";
  };
  webDeps = fetchNpmDeps {
    name = "chennai-two-web-npm-deps";
    src = ../web;
    # same, for web/package-lock.json
    hash = "sha256-/yWdGr7Z+q3/ofusiK7+FrnOC2a8EWPsOkwgAztRkww=";
  };
in
  stdenv.mkDerivation {
    pname = "chennai-two";
    version = "0.1.0";

    src = lib.fileset.toSource {
      root = ../.;
      fileset = lib.fileset.unions [
        ../sdk/src
        ../sdk/package.json
        ../sdk/package-lock.json
        ../sdk/tsconfig.json
        ../web/src
        ../web/public
        ../web/index.html
        ../web/package.json
        ../web/package-lock.json
        ../web/tsconfig.json
        ../web/vite.config.ts
      ];
    };

    nativeBuildInputs = [nodejs];

    buildPhase = ''
      runHook preBuild
      export HOME=$TMPDIR

      cd sdk
      npm ci --offline --ignore-scripts --cache ${sdkDeps}
      patchShebangs node_modules
      npm run build
      cd ../web
      npm ci --offline --ignore-scripts --cache ${webDeps}
      patchShebangs node_modules
      npm run build
      cd ..

      runHook postBuild
    '';

    installPhase = ''
      runHook preInstall
      cp -r web/dist $out
      runHook postInstall
    '';
  }
