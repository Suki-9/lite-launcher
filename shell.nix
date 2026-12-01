# Android build environment for LiteLauncher (NixOS / WSL)
# Usage:  cd ~/projects/lite-launcher && nix-shell --run "./gradlew assembleRelease"
{ pkgs ? import <nixpkgs> {
    config = {
      allowUnfree = true;
      android_sdk.accept_license = true;
    };
  }
}:
let
  buildToolsVersion = "35.0.0";
  android = pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "35" ];
    buildToolsVersions = [ buildToolsVersion ];
    includeEmulator = false;
    includeSystemImages = false;
    includeNDK = false;
    includeSources = false;
  };
  sdk = android.androidsdk;
  sdkRoot = "${sdk}/libexec/android-sdk";
in
pkgs.mkShell {
  packages = [ pkgs.jdk17 sdk ];
  JAVA_HOME = pkgs.jdk17.home;
  ANDROID_HOME = sdkRoot;
  ANDROID_SDK_ROOT = sdkRoot;
  # Use Nix-patched aapt2 instead of the one Gradle downloads from Maven
  GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdkRoot}/build-tools/${buildToolsVersion}/aapt2";
}
