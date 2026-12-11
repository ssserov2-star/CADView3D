#include <jni.h>
#include <vector>
#include <exception>
#include <limits>
#include <utility>
#include <array>
#include <string>

#include <STEPControl_Reader.hxx>
#include <STEPCAFControl_Reader.hxx>
#include <XCAFApp_Application.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_ColorType.hxx>
#include <TDocStd_Document.hxx>
#include <TDF_Label.hxx>
#include <TDF_LabelSequence.hxx>
#include <TDF_Tool.hxx>
#include <TCollection_AsciiString.hxx>
#include <TDataStd_Name.hxx>
#include <TCollection_ExtendedString.hxx>
#include <Quantity_Color.hxx>
#include <TopAbs_ShapeEnum.hxx>
#include <IFSelect_ReturnStatus.hxx>
#include <TopoDS_Shape.hxx>
#include <TopoDS_Face.hxx>
#include <TopoDS_Solid.hxx>
#include <TopoDS.hxx>
#include <TopAbs_ShapeEnum.hxx>
#include <gp_Trsf.hxx>
#include <TopExp_Explorer.hxx>
#include <TopAbs_Orientation.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRep_Tool.hxx>
#include <Poly_Triangulation.hxx>
#include <TopLoc_Location.hxx>
#include <gp_Pnt.hxx>

extern "C"
JNIEXPORT jstring JNICALL
Java_com_cadview3d_app_NativeCoreBridge_version(JNIEnv *env, jobject) {
    return env->NewStringUTF("CADView + Open CASCADE 8.0.2");
}

extern "C"
JNIEXPORT jfloatArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_loadStep(JNIEnv *env, jobject, jstring pathValue) {
    if (pathValue == nullptr) return env->NewFloatArray(0);
    const char *path = env->GetStringUTFChars(pathValue, nullptr);
    if (path == nullptr) return env->NewFloatArray(0);

    std::vector<jfloat> vertices;
    try {
        STEPControl_Reader reader;
        const IFSelect_ReturnStatus readStatus = reader.ReadFile(path);
        if (readStatus != IFSelect_RetDone) {
            env->ReleaseStringUTFChars(pathValue, path);
            return env->NewFloatArray(0);
        }
        if (reader.TransferRoots() == 0) {
            env->ReleaseStringUTFChars(pathValue, path);
            return env->NewFloatArray(0);
        }

        const TopoDS_Shape shape = reader.OneShape();
        if (shape.IsNull()) {
            env->ReleaseStringUTFChars(pathValue, path);
            return env->NewFloatArray(0);
        }

        BRepMesh_IncrementalMesh mesher(shape, 0.25, Standard_False, 0.35, Standard_True);
        if (!mesher.IsDone()) {
            env->ReleaseStringUTFChars(pathValue, path);
            return env->NewFloatArray(0);
        }

        for (TopExp_Explorer explorer(shape, TopAbs_FACE); explorer.More(); explorer.Next()) {
            const TopoDS_Face face = TopoDS::Face(explorer.Current());
            TopLoc_Location location;
            const Handle(Poly_Triangulation) triangulation = BRep_Tool::Triangulation(face, location);
            if (triangulation.IsNull()) continue;

            const gp_Trsf transform = location.Transformation();
            const bool reverse = face.Orientation() == TopAbs_REVERSED;
            for (Standard_Integer i = 1; i <= triangulation->NbTriangles(); ++i) {
                Standard_Integer n1, n2, n3;
                triangulation->Triangle(i).Get(n1, n2, n3);
                if (reverse) std::swap(n2, n3);
                const gp_Pnt p1 = triangulation->Node(n1).Transformed(transform);
                const gp_Pnt p2 = triangulation->Node(n2).Transformed(transform);
                const gp_Pnt p3 = triangulation->Node(n3).Transformed(transform);
                const gp_Pnt points[3] = {p1, p2, p3};
                for (const gp_Pnt &p : points) {
                    vertices.push_back(static_cast<jfloat>(p.X()));
                    vertices.push_back(static_cast<jfloat>(p.Y()));
                    vertices.push_back(static_cast<jfloat>(p.Z()));
                }
                if (vertices.size() > 54000000) { // safety cap: 2 million triangles
                    vertices.clear();
                    break;
                }
            }
            if (vertices.empty() && triangulation->NbTriangles() > 0) break;
        }
    } catch (const std::exception &) {
        vertices.clear();
    } catch (...) {
        vertices.clear();
    }

    env->ReleaseStringUTFChars(pathValue, path);
    if (vertices.empty() || vertices.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        return env->NewFloatArray(0);
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(vertices.size()));
    if (result != nullptr) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(vertices.size()), vertices.data());
    return result;
}


static bool extractShapeVertices(const TopoDS_Shape &shape, std::vector<jfloat> &vertices) {
    BRepMesh_IncrementalMesh mesher(shape, 0.25, Standard_False, 0.35, Standard_True);
    if (!mesher.IsDone()) return false;
    for (TopExp_Explorer explorer(shape, TopAbs_FACE); explorer.More(); explorer.Next()) {
        const TopoDS_Face face = TopoDS::Face(explorer.Current());
        TopLoc_Location location;
        const Handle(Poly_Triangulation) triangulation = BRep_Tool::Triangulation(face, location);
        if (triangulation.IsNull()) continue;
        const gp_Trsf transform = location.Transformation();
        const bool reverse = face.Orientation() == TopAbs_REVERSED;
        for (Standard_Integer i = 1; i <= triangulation->NbTriangles(); ++i) {
            Standard_Integer n1, n2, n3;
            triangulation->Triangle(i).Get(n1, n2, n3);
            if (reverse) std::swap(n2, n3);
            const gp_Pnt p1 = triangulation->Node(n1).Transformed(transform);
            const gp_Pnt p2 = triangulation->Node(n2).Transformed(transform);
            const gp_Pnt p3 = triangulation->Node(n3).Transformed(transform);
            const gp_Pnt points[3] = {p1, p2, p3};
            for (const gp_Pnt &p : points) {
                vertices.push_back(static_cast<jfloat>(p.X()));
                vertices.push_back(static_cast<jfloat>(p.Y()));
                vertices.push_back(static_cast<jfloat>(p.Z()));
            }
            if (vertices.size() > 54000000) return false;
        }
    }
    return !vertices.empty();
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_loadStepComponents(JNIEnv *env, jobject, jstring pathValue) {
    if (pathValue == nullptr) return nullptr;
    const char *path = env->GetStringUTFChars(pathValue, nullptr);
    if (path == nullptr) return nullptr;
    std::vector<std::vector<jfloat>> components;
    try {
        STEPControl_Reader reader;
        if (reader.ReadFile(path) != IFSelect_RetDone || reader.TransferRoots() == 0) {
            env->ReleaseStringUTFChars(pathValue, path);
            return nullptr;
        }
        const TopoDS_Shape shape = reader.OneShape();
        if (shape.IsNull()) {
            env->ReleaseStringUTFChars(pathValue, path);
            return nullptr;
        }
        for (TopExp_Explorer explorer(shape, TopAbs_SOLID); explorer.More(); explorer.Next()) {
            std::vector<jfloat> vertices;
            if (extractShapeVertices(explorer.Current(), vertices)) {
                components.push_back(std::move(vertices));
            }
            size_t totalFloats = 0;
            for (const auto &part : components) totalFloats += part.size();
            if (totalFloats > 54000000) { components.clear(); break; }
        }
        // Some STEP files contain a shell or a surface without a closed solid.
        if (components.empty()) {
            std::vector<jfloat> vertices;
            if (extractShapeVertices(shape, vertices)) components.push_back(std::move(vertices));
        }
    } catch (...) {
        components.clear();
    }
    env->ReleaseStringUTFChars(pathValue, path);
    if (components.empty()) return nullptr;
    jclass floatArrayClass = env->FindClass("[F");
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(components.size()), floatArrayClass, nullptr);
    if (result == nullptr) return nullptr;
    for (size_t i = 0; i < components.size(); ++i) {
        const auto &part = components[i];
        jfloatArray item = env->NewFloatArray(static_cast<jsize>(part.size()));
        if (item == nullptr) return nullptr;
        env->SetFloatArrayRegion(item, 0, static_cast<jsize>(part.size()), part.data());
        env->SetObjectArrayElement(result, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
    }
    return result;
}


static std::string labelName(const TDF_Label &label, const std::string &fallback) {
    Handle(TDataStd_Name) name;
    if (!label.IsNull() && label.FindAttribute(TDataStd_Name::GetID(), name)) {
        TCollection_AsciiString text(name->Get(), '?');
        if (!text.IsEmpty()) return text.ToCString();
    }
    return fallback;
}

static bool extractXcafShape(const TopoDS_Shape &shape, std::vector<jfloat> &vertices) {
    if (shape.IsNull()) return false;
    BRepMesh_IncrementalMesh mesher(shape, 0.25, Standard_False, 0.35, Standard_True);
    if (!mesher.IsDone()) return false;
    for (TopExp_Explorer explorer(shape, TopAbs_FACE); explorer.More(); explorer.Next()) {
        const TopoDS_Face face = TopoDS::Face(explorer.Current());
        TopLoc_Location location;
        const Handle(Poly_Triangulation) triangulation = BRep_Tool::Triangulation(face, location);
        if (triangulation.IsNull()) continue;
        const gp_Trsf transform = location.Transformation();
        const bool reverse = face.Orientation() == TopAbs_REVERSED;
        for (Standard_Integer i = 1; i <= triangulation->NbTriangles(); ++i) {
            Standard_Integer n1, n2, n3;
            triangulation->Triangle(i).Get(n1, n2, n3);
            if (reverse) std::swap(n2, n3);
            const gp_Pnt p1 = triangulation->Node(n1).Transformed(transform);
            const gp_Pnt p2 = triangulation->Node(n2).Transformed(transform);
            const gp_Pnt p3 = triangulation->Node(n3).Transformed(transform);
            const gp_Pnt points[3] = {p1, p2, p3};
            for (const gp_Pnt &point : points) {
                vertices.push_back(static_cast<jfloat>(point.X()));
                vertices.push_back(static_cast<jfloat>(point.Y()));
                vertices.push_back(static_cast<jfloat>(point.Z()));
            }
            if (vertices.size() > 54000000) return false;
        }
    }
    return !vertices.empty();
}

static void collectXcaf(
    const TDF_Label &label,
    const Handle(XCAFDoc_ShapeTool) &shapeTool,
    const Handle(XCAFDoc_ColorTool) &colorTool,
    const std::string &parentPath,
    const std::string &parentId,
    const TopLoc_Location &parentLocation,
    std::vector<std::string> &names,
    std::vector<std::string> &ids,
    std::vector<std::vector<jfloat>> &geometries,
    std::vector<std::array<jfloat, 3>> &colors,
    int depth
) {
    if (depth > 64 || label.IsNull()) return;
    TDF_Label target = label;
    if (XCAFDoc_ShapeTool::IsReference(label)) {
        TDF_Label referred;
        if (XCAFDoc_ShapeTool::GetReferredShape(label, referred)) target = referred;
    }
    std::string localName = labelName(label, labelName(target, "Component"));
    const std::string fullName = parentPath.empty() ? localName : parentPath + " / " + localName;
    TCollection_AsciiString entry;
    TDF_Tool::Entry(label, entry);
    const std::string fullId = parentId + "/" + entry.ToCString();

    // Only direct children are traversed. Recursing over a flattened child list
    // would duplicate descendants and lose the placement of nested occurrences.
    TDF_LabelSequence children;
    if (XCAFDoc_ShapeTool::IsAssembly(target) &&
        shapeTool->GetComponents(target, children, Standard_False)) {
        const TopoDS_Shape instance = shapeTool->GetShape(label);
        const TopLoc_Location localLocation = instance.IsNull()
            ? XCAFDoc_ShapeTool::GetLocation(label) : instance.Location();
        const TopLoc_Location worldLocation = parentLocation.Multiplied(localLocation);
        for (Standard_Integer i = 1; i <= children.Length(); ++i) {
            collectXcaf(children.Value(i), shapeTool, colorTool, fullName, fullId, worldLocation,
                        names, ids, geometries, colors, depth + 1);
        }
        return;
    }

    TopoDS_Shape componentShape = shapeTool->GetShape(label);
    if (componentShape.IsNull()) {
        componentShape = shapeTool->GetShape(target);
        if (!componentShape.IsNull() && label != target) {
            componentShape = componentShape.Moved(XCAFDoc_ShapeTool::GetLocation(label));
        }
    }
    if (componentShape.IsNull()) return;
    // GetShape(label) already includes its own occurrence placement. Apply only
    // the accumulated parent placement to the leaf to avoid double transforms.
    componentShape = componentShape.Moved(parentLocation);

    Quantity_Color sourceColor(0.68, 0.72, 0.82, Quantity_TOC_RGB);
    bool hasColor = colorTool->GetColor(label, XCAFDoc_ColorSurf, sourceColor);
    if (!hasColor) hasColor = colorTool->GetColor(target, XCAFDoc_ColorSurf, sourceColor);
    if (!hasColor) hasColor = colorTool->GetColor(label, XCAFDoc_ColorGen, sourceColor);
    if (!hasColor) colorTool->GetColor(target, XCAFDoc_ColorGen, sourceColor);
    const std::array<jfloat, 3> rgb = {
        static_cast<jfloat>(sourceColor.Red()),
        static_cast<jfloat>(sourceColor.Green()),
        static_cast<jfloat>(sourceColor.Blue())
    };

    bool foundSolid = false;
    int solidIndex = 0;
    for (TopExp_Explorer solids(componentShape, TopAbs_SOLID); solids.More(); solids.Next()) {
        ++solidIndex;
        std::vector<jfloat> vertices;
        if (extractXcafShape(solids.Current(), vertices)) {
            names.push_back(fullName);
            ids.push_back(fullId + "/solid:" + std::to_string(solidIndex));
            geometries.push_back(std::move(vertices));
            colors.push_back(rgb);
            foundSolid = true;
        }
        size_t total = 0;
        for (const auto &part : geometries) total += part.size();
        if (total > 54000000) return;
    }
    if (!foundSolid) {
        std::vector<jfloat> vertices;
        if (extractXcafShape(componentShape, vertices)) {
            names.push_back(fullName);
            ids.push_back(fullId + "/shape");
            geometries.push_back(std::move(vertices));
            colors.push_back(rgb);
        }
    }
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_loadStepXcafComponents(JNIEnv *env, jobject, jstring pathValue) {
    if (pathValue == nullptr) return nullptr;
    const char *path = env->GetStringUTFChars(pathValue, nullptr);
    if (path == nullptr) return nullptr;

    std::vector<std::string> names;
    std::vector<std::string> ids;
    std::vector<std::vector<jfloat>> geometries;
    std::vector<std::array<jfloat, 3>> colors;
    try {
        Handle(TDocStd_Document) document;
        XCAFApp_Application::GetApplication()->NewDocument(TCollection_ExtendedString("MDTV-XCAF"), document);
        STEPCAFControl_Reader reader;
        reader.SetNameMode(Standard_True);
        reader.SetColorMode(Standard_True);
        reader.SetLayerMode(Standard_True);
        reader.SetPropsMode(Standard_True);
        if (reader.ReadFile(path) == IFSelect_RetDone && reader.Transfer(document)) {
            Handle(XCAFDoc_ShapeTool) shapeTool = XCAFDoc_DocumentTool::ShapeTool(document->Main());
            Handle(XCAFDoc_ColorTool) colorTool = XCAFDoc_DocumentTool::ColorTool(document->Main());
            TDF_LabelSequence roots;
            shapeTool->GetFreeShapes(roots);
            for (Standard_Integer i = 1; i <= roots.Length(); ++i) {
                collectXcaf(roots.Value(i), shapeTool, colorTool, "", "xcaf", TopLoc_Location(), names, ids, geometries, colors, 0);
                size_t total = 0;
                for (const auto &part : geometries) total += part.size();
                if (total > 54000000) break;
            }
        }
        if (!document.IsNull()) XCAFApp_Application::GetApplication()->Close(document);
    } catch (...) {
        names.clear(); ids.clear(); geometries.clear(); colors.clear();
    }
    env->ReleaseStringUTFChars(pathValue, path);
    if (geometries.empty()) return nullptr;

    jclass componentClass = env->FindClass("com/cadview3d/app/StepNativeComponent");
    if (componentClass == nullptr) return nullptr;
    jmethodID constructor = env->GetMethodID(componentClass, "<init>", "(Ljava/lang/String;[F[FLjava/lang/String;)V");
    if (constructor == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(geometries.size()), componentClass, nullptr);
    if (result == nullptr) return nullptr;
    for (size_t i = 0; i < geometries.size(); ++i) {
        jstring name = env->NewStringUTF(names[i].c_str());
        jstring id = env->NewStringUTF(ids[i].c_str());
        jfloatArray positions = env->NewFloatArray(static_cast<jsize>(geometries[i].size()));
        jfloatArray color = env->NewFloatArray(3);
        if (name == nullptr || id == nullptr || positions == nullptr || color == nullptr) return nullptr;
        env->SetFloatArrayRegion(positions, 0, static_cast<jsize>(geometries[i].size()), geometries[i].data());
        env->SetFloatArrayRegion(color, 0, 3, colors[i].data());
        jobject item = env->NewObject(componentClass, constructor, name, positions, color, id);
        env->SetObjectArrayElement(result, static_cast<jsize>(i), item);
        env->DeleteLocalRef(name); env->DeleteLocalRef(id); env->DeleteLocalRef(positions);
        env->DeleteLocalRef(color); env->DeleteLocalRef(item);
    }
    return result;
}
