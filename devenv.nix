{ pkgs, inputs, ... }:
let
  android = import inputs.nixpkgs {
    system = pkgs.stdenv.hostPlatform.system;
    config = {
      allowUnfree = true;
      android_sdk.accept_license = true;
    };
  };
  sdk = android.androidenv.composeAndroidPackages {
    platformVersions = [ "36" ];
    buildToolsVersions = [ "35.0.0" ];
    includeNDK = true;
    ndkVersions = [ "28.2.13676358" ];
    includeEmulator = false;
    includeCmake = false;
  };
  home = "${sdk.androidsdk}/libexec/android-sdk";
in
{
  packages = with pkgs; [
    jdk21
    ktfmt
    actionlint
    nodejs_24
    panache
    taplo
    sdk.androidsdk
  ];
  env.JAVA_HOME = "${pkgs.jdk21}";
  env.ANDROID_HOME = home;
  env.ANDROID_NDK_HOME = "${home}/ndk/28.2.13676358";
  env.GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${home}/build-tools/35.0.0/aapt2";
  languages.rust = {
    enable = true;
    toolchainFile = ./rust-toolchain.toml;
  };
  git-hooks.hooks = {
    rustfmt.enable = true;
    ktfmt = {
      enable = true;
      entry = "ktfmt --kotlinlang-style";
      files = "[.]kts?$";
      language = "system";
    };
    panache-format = {
      enable = true;
      entry = "panache format --force-exclude";
      files = "[.]md$";
      language = "system";
    };
    clippy = {
      enable = true;
      settings.allFeatures = true;
    };
  };
}
