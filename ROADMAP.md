# CADView3D Roadmap

## Product direction
Balanced development of a mobile CAD assembly viewer: preserve reliable viewing and import first, then add practical assembly inspection and engineering tools.

## Current baseline
- [x] Android Kotlin / Jetpack Compose application.
- [x] STL import and OpenGL rendering.
- [x] STEP/STP import through Open CASCADE 8.0.2.
- [x] Mesh normalization and multi-solid extraction.
- [x] Per-solid automatic colors.
- [x] Component list with visibility toggles and selection from the list.
- [ ] Verify the expanded viewport + component bottom sheet on a physical device.
- [ ] Verify performance and memory use on large assemblies (500k+ triangles / 800+ solids).

## Development principles
1. Keep `main` stable; develop on `feature/occt-step` until a feature is built and device-tested.
2. Do not regress STL or STEP import while adding assembly tools.
3. Preserve component transforms and shared assembly coordinates.
4. Avoid loading or triangulating geometry on the UI thread.
5. Validate each milestone with Debug and signed Release ARM64 builds and representative STEP/STL files.
6. Use XCAF for assembly labels, hierarchy, instances, colors and material metadata rather than guessing names from solid order.

## Milestone 0 — Stabilize the viewer
- [ ] Confirm the latest expanded-viewport layout builds.
- [ ] Test the viewport on phone-sized screens and landscape/portrait.
- [ ] Keep the 3D viewport dominant; move secondary controls into compact overlays/sheets.
- [ ] Add fit-to-model camera framing and reliable reset.
- [ ] Confirm touch gestures: rotate, pinch zoom, two-finger pan.

Acceptance: Debug and signed Release build; no regressions opening the 1,070-, 18,472- and 519,124-triangle STEP test files and representative STL.

## Milestone 1 — Component picking and assembly tree
- [ ] Tap a visible component in 3D to select it.
- [ ] Highlight the selected component and synchronize selection with the component list.
- [ ] Keep list selection and 3D selection bidirectionally synchronized.
- [ ] Add isolate selected / show all / hide selected.
- [ ] Add search, visible/hidden state and component triangle counts.

Acceptance: tap selection is correct for overlapping geometry, hidden components cannot be selected, and interaction remains responsive on 800+ components.

## Milestone 2 — Real STEP assembly structure (OCCT XCAF)
- [ ] Replace basic STEPControl-only import path with STEPCAFControl/XCAF document import.
- [ ] Preserve assembly hierarchy and component instance transforms.
- [ ] Read component/product names and labels.
- [ ] Read STEP colors and material/style attributes where present.
- [ ] Preserve repeated instances without flattening them into unrelated solids.
- [ ] Provide stable component IDs for selection, visibility and later tools.

Acceptance: known assembly opens with meaningful names, hierarchy, original placements and source colors; fallback behavior remains for STEP files without XCAF metadata.

## Milestone 3 — Exploded view
- [ ] Explode selected component or entire assembly.
- [ ] Direction modes: radial, axis-based and manual drag.
- [ ] Adjustable explode distance and per-component offset.
- [ ] Animate explode / reassemble.
- [ ] Reset and preserve original assembly transforms.

Acceptance: exploded view is reversible and does not alter source geometry or component identities.

## Milestone 4 — Section / clipping
- [ ] Interactive section plane with position and direction controls.
- [ ] Plane orientation presets and arbitrary rotation.
- [ ] Generate actual section curves/caps where supported by OCCT.
- [ ] Hatch cut faces with configurable angle, spacing and pattern.
- [ ] Support sectioning large assemblies without freezing the UI.

Acceptance: section boundaries and hatching are geometrically aligned; no false hatch surfaces; plane can be moved interactively.

## Milestone 5 — Measurement tools
- [ ] Point-to-point distance.
- [ ] Point coordinates.
- [ ] Edge/curve length, radius and diameter where topology permits.
- [ ] Angle between edges/faces/planes.
- [ ] Bounding dimensions X/Y/Z.
- [ ] Gap/clearance measurement between selected geometry.

Acceptance: measurements use model-space units and report units/precision clearly; ambiguous mesh-only measurements are identified as approximate.

## Milestone 6 — Labels and callouts
- [ ] Place numbered balloons and leader lines on components.
- [ ] Show component name, ID and optional custom note.
- [ ] Toggle labels globally or by component.
- [ ] Keep labels anchored to model-space points while camera moves.
- [ ] Reuse labels in exploded views and exported images.

Acceptance: labels remain legible, anchored and non-obstructive across camera movement and screen sizes.

## Milestone 7 — Color and material modes
- [ ] Source STEP colors/material styles.
- [ ] Per-component manual color overrides.
- [ ] Palette presets and deterministic random palette.
- [ ] Uniform monochrome mode.
- [ ] Color by component, material or hierarchy group.
- [ ] Reset to source appearance.

Acceptance: changing display mode never modifies source geometry; source appearance can be restored.

## Milestone 8 — Export and technical output
- [ ] Export viewport image (PNG).
- [ ] Save and restore camera/view presets.
- [ ] Export component list / bill of materials (CSV).
- [ ] Export exploded-view image with numbered callouts.
- [ ] Generate a basic technical sheet with orthographic views and dimensions.
- [ ] Add share/save workflow through Android Storage Access Framework.

Acceptance: exported files open in common Android apps and preserve selected view, labels and units.

## Later / optional
- Multiple synchronized viewports (front/top/side/isometric).
- Transparency / ghost mode.
- Multi-plane clipping box.
- Geometry diagnostics and face-normal display.
- Saved inspection sessions and annotations.
- Additional CAD formats after STEP/STL pipeline is stable.

## Current execution order
1. Finish and device-verify Milestone 0.
2. Implement 3D component picking and selection synchronization (Milestone 1).
3. Implement XCAF assembly metadata (Milestone 2).
4. Continue with exploded view, sectioning, measurements, labels, appearance modes and export.
