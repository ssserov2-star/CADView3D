# CADView 3D

Android ARM64 CAD/3D viewer bootstrap.

## Current scope
- Kotlin + Jetpack Compose Android shell.
- Android Storage Access Framework file picker.
- File extension recognition: STEP/STP, IGES/IGS, STL, 3MF, SCAD, OBJ, DXF, GLB/GLTF and PLY.
- C++ / JNI native bridge.
- GitHub Actions ARM64 debug APK build.

**Status:** this bootstrap identifies selected file formats but does not yet parse or render geometry. Geometry readers, OCCT, Filament, measurements, section planes and assembly hierarchy are planned stages.

## Build
GitHub Actions installs Gradle and Android SDK/NDK, then runs:

```bash
gradle --no-daemon :app:assembleDebug
```

The APK is uploaded as the `CADView3D-debug-arm64` workflow artifact.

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
