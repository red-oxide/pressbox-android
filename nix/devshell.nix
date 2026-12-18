# SPDX-FileCopyrightText: 2026 Chris Palmer <chris@red-oxide.org>
# SPDX-License-Identifier: GPL-3.0-only

{ inputs, ... }:
{
  perSystem =
    {
      pkgs,
      config,
      system,
      ...
    }:
    let
      # The Android SDK is unfree, and its licenses must be accepted.
      androidPkgs = import inputs.nixpkgs {
        inherit system;
        config = {
          allowUnfree = true;
          android_sdk.accept_license = true;
        };
      };

      # Gradle comes from the wrapper (./gradlew); this provides a JDK and
      # the SDK it builds against.
      mkAndroidShell =
        { sdkArgs, tools }:
        let
          android = androidPkgs.androidenv.composeAndroidPackages (
            {
              platformVersions = [ "36" ];
              buildToolsVersions = [ "36.0.0" ];
              includeNDK = false;
            }
            // sdkArgs
          );
          sdk = "${android.androidsdk}/libexec/android-sdk";
        in
        pkgs.mkShell {
          packages = [
            config.treefmt.build.wrapper
            pkgs.jdk17
            pkgs.just
            pkgs.reuse
            (tools android)
          ];
          ANDROID_HOME = sdk;
          ANDROID_SDK_ROOT = sdk;
          JAVA_HOME = pkgs.jdk17.home;
          # The SDK's aapt2 is linked for FHS systems; use the one from nixpkgs.
          GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/36.0.0/aapt2";
        };
    in
    {
      devShells = {
        default = mkAndroidShell {
          sdkArgs.includeEmulator = false;
          tools = android: android.platform-tools;
        };

        # With the emulator and an Android 16 system image, for `just emulator`
        # and `just screenshots`. Apart, as they are several GB.
        emulator = mkAndroidShell {
          sdkArgs = {
            includeEmulator = true;
            includeSystemImages = true;
            systemImageTypes = [ "google_apis" ];
            abiVersions = [ "x86_64" ];
          };
          tools = android: android.androidsdk;
        };
      };

      formatter = config.treefmt.build.wrapper;
    };
}
