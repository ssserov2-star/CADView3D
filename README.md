# CADView 3D

Android ARM64 CAD/3D viewer bootstrap.

## Current scope
- Kotlin + Jetpack Compose Android shell.
- Android Storage Access Framework file picker.
- File extension recognition: STEP/STP, IGES/IGS, STL, 3MF, SCAD, OBJ, DXF, GLB/GLTF and PLY.
- C++ / JNI native bridge.
- GitHub Actions ARM64 debug APK and (when signing secrets are configured) signed release APK.

**Status:** this bootstrap identifies selected file formats but does not yet parse or render geometry. Geometry readers, OCCT, Filament, measurements, section planes and assembly hierarchy are planned stages.

## Android updates and signing

The Android package name is fixed as `com.cadview3d.app`. The workflow assigns an increasing `versionCode` from the GitHub Actions run number.

For reliable in-place updates, every release must be signed with the same private signing key. Do not commit the keystore to this public repository and do not lose it: if the signing key changes, Android will reject an update over the installed app.

### One-time signing key setup

Create a keystore on a trusted computer with a JDK installed:

```bash
keytool -genkeypair -v -keystore cadview3d-release.jks -alias cadview3d -keyalg RSA -keysize 3072 -validity 10000
```

Keep the keystore and its passwords in a safe backup. Convert the keystore to Base64:

- Linux: `base64 -w 0 cadview3d-release.jks`
- macOS: `base64 < cadview3d-release.jks | tr -d '\\n'`
- Windows PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\\cadview3d-release.jks")) | Set-Clipboard`

In GitHub, open **Settings → Secrets and variables → Actions → New repository secret** and add:

| Secret name | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Complete Base64 output of the keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | `cadview3d` |
| `ANDROID_KEY_PASSWORD` | Password for the key (may equal the keystore password) |

After adding all four secrets, run the **Android APK** workflow again from **Actions → Android APK → Run workflow**. Download `CADView3D-release-arm64` and install `app-release.apk`. Future builds will use the same signing identity and can be installed as normal Android updates.

The debug APK is retained for development only. Do not switch between debug and release APKs on the same installation: they may have different signing certificates.

**Migration note:** the earlier CI build used an ephemeral debug signing key. If that APK is already installed, Android cannot update it with the new persistent release key. A one-time uninstall/reinstall may therefore be required to move to the permanent release channel. After that migration, future signed releases can update in place and retain app data. If the earlier APK has not been installed, install the first persistent release directly.

## Build

GitHub Actions installs Gradle and Android SDK/NDK. It always builds a debug APK; after the signing secrets are configured, it also builds and uploads a signed release APK.

## Planned geometry stack
- Open CASCADE Technology (OCCT): STEP/STP and IGES/IGS.
- Filament: GPU rendering and GLB/GLTF scenes.
- lib3mf: 3MF package and model data.
- Dedicated mesh readers: STL, OBJ and PLY.
- OpenSCAD command-line engine: SCAD evaluation/export.
- DXF parser and 2D drawing view.

## Target
- ABI: `arm64-v8a`
- minSdk: 26
- compileSdk / targetSdk: 36
- JDK: 17

## Release distribution

Release builds use the repository's persistent Android signing secrets and a monotonically increasing version code so future APKs can update an existing installation.
