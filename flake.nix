{
  description = "Chennai One APK reverse-engineering shell";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAll = f: nixpkgs.lib.genAttrs systems (s: f nixpkgs.legacyPackages.${s});
    in {
      devShells = forAll (pkgs:
        let
          apkeditorJar = pkgs.fetchurl {
            url = "https://github.com/REAndroid/APKEditor/releases/download/V1.4.9/APKEditor-1.4.9.jar";
            hash = "sha256-qc1A34GIRUVr5taW3mEQyJ7fSwoFgMuDQ47Wslo2bmc=";
          };
          hermes-dec = pkgs.python3Packages.buildPythonApplication {
            pname = "hermes-dec";
            version = "0.1.8";
            pyproject = true;
            src = pkgs.fetchFromGitHub {
              owner = "P1sec";
              repo = "hermes-dec";
              rev = "2e796663e1fedb93dca51060797ebf3327b3fedb";
              hash = "sha256-2Xn2qHWY6AQT8AAEVgkiOnvcr681Qv8Kjux53WTme4Y=";
            };
            build-system = [ pkgs.python3Packages.setuptools pkgs.python3Packages.wheel ];
            doCheck = false;
          };
          apkeditor = pkgs.writeShellScriptBin "apkeditor" ''
            exec ${pkgs.jre}/bin/java -jar ${apkeditorJar} "$@"
          '';
          androidPkgs = import nixpkgs {
            inherit (pkgs.stdenv.hostPlatform) system;
            config = { allowUnfree = true; android_sdk.accept_license = true; };
          };
          sdk = androidPkgs.androidenv.composeAndroidPackages {
            platformVersions = [ "34" ];
            includeEmulator = true;
            includeSystemImages = true;
            systemImageTypes = [ "google_apis" "google_apis_playstore" ];
            abiVersions = [ "x86_64" ];
            cmdLineToolsVersion = "13.0";
          };
          sdkRoot = "${sdk.androidsdk}/libexec/android-sdk";
          # Lean SDK for building android/ (no emulator or system images).
          buildSdk = androidPkgs.androidenv.composeAndroidPackages {
            platformVersions = [ "35" ];
            buildToolsVersions = [ "35.0.0" ];
            includeEmulator = false;
            includeSystemImages = false;
          };
          buildSdkRoot = "${buildSdk.androidsdk}/libexec/android-sdk";
        in {
          # nix develop .#emulator
          emulator = pkgs.mkShell {
            packages = [ sdk.androidsdk pkgs.android-tools pkgs.mitmproxy pkgs.jre ];
            ANDROID_SDK_ROOT = sdkRoot;
            ANDROID_HOME = sdkRoot;
            ANDROID_AVD_HOME = "$PWD/.android/avd";
            shellHook = ''
              export ANDROID_AVD_HOME="$PWD/.android/avd"
              export ANDROID_USER_HOME="$PWD/.android"
              mkdir -p "$ANDROID_AVD_HOME"
            '';
          };
          default = pkgs.mkShell {
            packages = with pkgs; [ openssl mitmproxy hermes-dec apkeditor apktool jadx apksigner android-tools jre ];
          };
          # nix develop .#android -- android/ (native Kotlin client)
          android = pkgs.mkShell {
            packages = [ pkgs.gradle pkgs.jdk21 buildSdk.androidsdk pkgs.android-tools ];
            ANDROID_HOME = buildSdkRoot;
            ANDROID_SDK_ROOT = buildSdkRoot;
            # AGP's downloaded aapt2 is a dynamically linked binary that NixOS can't run; use the SDK's.
            GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${buildSdkRoot}/build-tools/35.0.0/aapt2";
          };
          # nix develop .#web -- sdk/ + web/ (preliminary web client, see STACK.md)
          web = pkgs.mkShell {
            packages = with pkgs; [ nodejs_22 ];
          };
        });
    };
}
