#include <jni.h>
#include <vector>
#include <exception>
#include <limits>
#include <utility>
#include <array>
#include <string>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <stdexcept>
#include <cmath>
#include <algorithm>
#include <cstdint>
#include <NCollection_List.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <gp_Dir.hxx>
#include <gp_Pln.hxx>
#include <gp_Cylinder.hxx>
#include <gp_Circ.hxx>
#include <gp_Lin.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepClass3d_SolidClassifier.hxx>
#include <IntCurvesFace_ShapeIntersector.hxx>
#include <gp_Vec.hxx>
#include <BRepAdaptor_Curve.hxx>
#include <GeomAbs_SurfaceType.hxx>
#include <GeomAbs_CurveType.hxx>
#include <TopoDS_Edge.hxx>
#include <TopExp.hxx>
#include <TopTools_ShapeMapHasher.hxx>
#include <NCollection_IndexedMap.hxx>
#include <BRepBndLib.hxx>
#include <Bnd_Box.hxx>
#include <XCAFDoc.hxx>
#include <XCAFDoc_MaterialTool.hxx>
#include <TDataStd_TreeNode.hxx>
#include <TCollection_HAsciiString.hxx>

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

// A native session owns the located analytic shapes independently of the XCAF document.
// The array order is exactly the same as the mesh component order sent to Kotlin.
struct StepSession {
    std::vector<TopoDS_Shape> shapes;
    std::mutex queryMutex;
};
static std::mutex sessionMutex;
static std::mutex importMutex;
static std::unordered_map<jlong, std::shared_ptr<StepSession>> sessions;
static jlong nextSessionId = 1;

static std::shared_ptr<StepSession> findSession(jlong id) {
    std::lock_guard<std::mutex> guard(sessionMutex);
    auto it = sessions.find(id);
    return it == sessions.end() ? nullptr : it->second;
}

struct MaterialInfo {
    bool present = false;
    std::string name, description, densityName, densityType;
    double density = 0.0;
};

static std::string asciiValue(const Handle(TCollection_HAsciiString)& value) {
    return value.IsNull() ? std::string() : std::string(value->ToCString());
}

static MaterialInfo materialForLabel(const TDF_Label& label,
                                     const Handle(XCAFDoc_MaterialTool)& tool) {
    MaterialInfo result;
    if (label.IsNull() || tool.IsNull()) return result;
    try {
        Handle(TDataStd_TreeNode) node;
        if (!label.FindAttribute(XCAFDoc::MaterialRefGUID(), node) || !node->HasFather()) return result;
        Handle(TCollection_HAsciiString) name, description, densityName, densityType;
        double density = 0.0;
        if (tool->GetMaterial(node->Father()->Label(), name, description, density, densityName, densityType)) {
            result.present = true;
            result.name = asciiValue(name);
            result.description = asciiValue(description);
            result.density = std::isfinite(density) && density > 0.0 ? density : 0.0;
            result.densityName = asciiValue(densityName);
            result.densityType = asciiValue(densityType);
        }
    } catch (...) {
        // Missing or malformed optional material metadata must not prevent geometry import.
        return MaterialInfo{};
    }
    return result;
}

// Decode normal UTF-8 rather than assuming JNI modified UTF-8 for source metadata.
static jstring sourceString(JNIEnv* env, const std::string& value) {
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(value.size()));
    if (bytes == nullptr) return nullptr;
    if (!value.empty()) env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(value.size()),
        reinterpret_cast<const jbyte*>(value.data()));
    jclass cls = env->FindClass("java/lang/String");
    jstring charset = env->NewStringUTF("UTF-8");
    jmethodID ctor = cls == nullptr ? nullptr : env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    jstring result = ctor != nullptr && charset != nullptr
        ? static_cast<jstring>(env->NewObject(cls, ctor, bytes, charset)) : nullptr;
    env->DeleteLocalRef(bytes);
    if (charset != nullptr) env->DeleteLocalRef(charset);
    if (cls != nullptr) env->DeleteLocalRef(cls);
    return result;
}

static void collectXcaf(
    const TDF_Label &label,
    const Handle(XCAFDoc_ShapeTool) &shapeTool,
    const Handle(XCAFDoc_ColorTool) &colorTool,
    const Handle(XCAFDoc_MaterialTool) &materialTool,
    const std::string &parentPath,
    const std::string &parentId,
    const TopLoc_Location &parentLocation,
    std::vector<std::string> &names,
    std::vector<std::string> &ids,
    std::vector<std::vector<jfloat>> &geometries,
    std::vector<std::array<jfloat, 3>> &colors,
    std::vector<MaterialInfo> &materials,
    std::vector<TopoDS_Shape> &shapes,
    size_t &totalFloats,
    int depth
) {
    if (label.IsNull()) return;
    if (depth > 64) throw std::runtime_error("XCAF assembly nesting exceeds safety limit");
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
            collectXcaf(children.Value(i), shapeTool, colorTool, materialTool, fullName, fullId, worldLocation,
                        names, ids, geometries, colors, materials, shapes, totalFloats, depth + 1);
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

    MaterialInfo material = materialForLabel(label, materialTool);
    if (!material.present && label != target) material = materialForLabel(target, materialTool);
    auto append = [&](const TopoDS_Shape& shape, const std::string& id, std::vector<jfloat>& vertices) {
        if (vertices.size() > 54000000u - totalFloats) throw std::runtime_error("STEP geometry exceeds safety limit");
        totalFloats += vertices.size();
        names.push_back(fullName);
        ids.push_back(id);
        geometries.push_back(std::move(vertices));
        colors.push_back(rgb);
        materials.push_back(material);
        shapes.push_back(shape);
    };
    bool foundSolid = false;
    int solidIndex = 0;
    for (TopExp_Explorer solids(componentShape, TopAbs_SOLID); solids.More(); solids.Next()) {
        ++solidIndex;
        std::vector<jfloat> vertices;
        if (extractXcafShape(solids.Current(), vertices)) {
            append(solids.Current(), fullId + "/solid:" + std::to_string(solidIndex), vertices);
            foundSolid = true;
        }
    }
    if (!foundSolid) {
        std::vector<jfloat> vertices;
        if (extractXcafShape(componentShape, vertices)) {
            append(componentShape, fullId + "/shape", vertices);
        }
    }
}

extern "C"
JNIEXPORT jobject JNICALL
Java_com_cadview3d_app_NativeCoreBridge_loadStepXcafModel(JNIEnv *env, jobject, jstring pathValue) {
    if (pathValue == nullptr) return nullptr;
    const char *path = env->GetStringUTFChars(pathValue, nullptr);
    if (path == nullptr) return nullptr;
    std::vector<std::string> names, ids;
    std::vector<std::vector<jfloat>> geometries;
    std::vector<std::array<jfloat, 3>> colors;
    std::vector<MaterialInfo> materials;
    std::vector<TopoDS_Shape> shapes;
    {
        // XCAF application and STEP transfer use shared OCCT services.
        std::lock_guard<std::mutex> guard(importMutex);
        Handle(TDocStd_Document) document;
        try {
            XCAFApp_Application::GetApplication()->NewDocument(TCollection_ExtendedString("MDTV-XCAF"), document);
            STEPCAFControl_Reader reader;
            reader.SetNameMode(Standard_True);
            reader.SetColorMode(Standard_True);
            reader.SetLayerMode(Standard_True);
            reader.SetPropsMode(Standard_True);
            reader.SetMatMode(Standard_True);
            if (reader.ReadFile(path) == IFSelect_RetDone && reader.Transfer(document)) {
                Handle(XCAFDoc_ShapeTool) shapeTool = XCAFDoc_DocumentTool::ShapeTool(document->Main());
                Handle(XCAFDoc_ColorTool) colorTool = XCAFDoc_DocumentTool::ColorTool(document->Main());
                Handle(XCAFDoc_MaterialTool) materialTool = XCAFDoc_DocumentTool::MaterialTool(document->Main());
                TDF_LabelSequence roots;
                shapeTool->GetFreeShapes(roots);
                size_t totalFloats = 0;
                for (Standard_Integer i = 1; i <= roots.Length(); ++i) {
                    collectXcaf(roots.Value(i), shapeTool, colorTool, materialTool, "", "xcaf",
                        TopLoc_Location(), names, ids, geometries, colors, materials, shapes, totalFloats, 0);
                }
            }
        } catch (...) {
            geometries.clear();
            shapes.clear();
        }
        try {
            if (!document.IsNull()) XCAFApp_Application::GetApplication()->Close(document);
        } catch (...) {
            geometries.clear();
            shapes.clear();
        }
    }
    env->ReleaseStringUTFChars(pathValue, path);
    if (geometries.empty() || shapes.size() != geometries.size() ||
        materials.size() != geometries.size() || names.size() != geometries.size() ||
        ids.size() != geometries.size() || colors.size() != geometries.size()) return nullptr;

    jclass componentClass = env->FindClass("com/cadview3d/app/StepNativeComponent");
    jclass materialClass = env->FindClass("com/cadview3d/app/StepMaterial");
    jclass modelClass = env->FindClass("com/cadview3d/app/StepNativeModel");
    if (componentClass == nullptr || materialClass == nullptr || modelClass == nullptr) return nullptr;
    jmethodID constructor = env->GetMethodID(componentClass, "<init>",
        "(Ljava/lang/String;[F[FLjava/lang/String;Lcom/cadview3d/app/StepMaterial;)V");
    jmethodID materialCtor = env->GetMethodID(materialClass, "<init>",
        "(Ljava/lang/String;Ljava/lang/String;DLjava/lang/String;Ljava/lang/String;)V");
    jmethodID modelCtor = env->GetMethodID(modelClass, "<init>", "(J[Lcom/cadview3d/app/StepNativeComponent;)V");
    if (constructor == nullptr || materialCtor == nullptr || modelCtor == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(geometries.size()), componentClass, nullptr);
    if (result == nullptr) return nullptr;
    for (size_t i = 0; i < geometries.size(); ++i) {
        if (env->PushLocalFrame(16) < 0) return nullptr;
        jstring name = sourceString(env, names[i]);
        jstring id = env->NewStringUTF(ids[i].c_str());
        jfloatArray positions = env->NewFloatArray(static_cast<jsize>(geometries[i].size()));
        jfloatArray color = env->NewFloatArray(3);
        if (name == nullptr || id == nullptr || positions == nullptr || color == nullptr) {
            env->PopLocalFrame(nullptr);
            return nullptr;
        }
        env->SetFloatArrayRegion(positions, 0, static_cast<jsize>(geometries[i].size()), geometries[i].data());
        env->SetFloatArrayRegion(color, 0, 3, colors[i].data());
        jobject material = nullptr;
        const auto& meta = materials[i];
        if (meta.present) {
            jstring matName = sourceString(env, meta.name);
            jstring description = sourceString(env, meta.description);
            jstring densName = sourceString(env, meta.densityName);
            jstring densType = sourceString(env, meta.densityType);
            if (matName == nullptr || description == nullptr || densName == nullptr || densType == nullptr) {
                env->PopLocalFrame(nullptr);
                return nullptr;
            }
            material = env->NewObject(materialClass, materialCtor, matName, description, meta.density, densName, densType);
            if (material == nullptr) { env->PopLocalFrame(nullptr); return nullptr; }
        }
        jobject item = env->NewObject(componentClass, constructor, name, positions, color, id, material);
        if (item != nullptr) env->SetObjectArrayElement(result, static_cast<jsize>(i), item);
        env->PopLocalFrame(nullptr);
        if (item == nullptr || env->ExceptionCheck()) return nullptr;
    }

    try {
        auto session = std::make_shared<StepSession>();
        session->shapes = std::move(shapes);
        std::lock_guard<std::mutex> guard(sessionMutex);
        const jlong token = nextSessionId++;
        jobject model = env->NewObject(modelClass, modelCtor, token, result);
        if (model == nullptr || env->ExceptionCheck()) return nullptr;
        sessions.emplace(token, std::move(session));
        return model;
    } catch (...) {
        return nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_cadview3d_app_NativeCoreBridge_releaseStepModel(JNIEnv*, jobject, jlong token) {
    std::shared_ptr<StepSession> removed;
    {
        std::lock_guard<std::mutex> guard(sessionMutex);
        auto it = sessions.find(token);
        if (it == sessions.end()) return;
        removed = std::move(it->second);
        sessions.erase(it);
    }
    // Destroy outside the registry lock; an in-flight query keeps its shared_ptr alive.
}

extern "C"
JNIEXPORT jdoubleArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_stepBounds(JNIEnv* env, jobject, jlong token, jint componentIndex) {
    auto session = findSession(token);
    if (!session) return nullptr;
    if (componentIndex < -1 || (componentIndex >= 0 &&
        static_cast<size_t>(componentIndex) >= session->shapes.size())) return nullptr;
    try {
        std::lock_guard<std::mutex> guard(session->queryMutex);
        Bnd_Box box;
        auto add = [&](const TopoDS_Shape& shape) {
            // Do not use the triangle mesh or enlarge by B-Rep tolerances.
            BRepBndLib::AddOptimal(shape, box, Standard_False, Standard_False);
        };
        if (componentIndex == -1) {
            for (const auto& shape : session->shapes) add(shape);
        } else {
            add(session->shapes[static_cast<size_t>(componentIndex)]);
        }
        if (box.IsVoid() || box.IsOpen()) return nullptr;
        double x0, y0, z0, x1, y1, z1;
        box.Get(x0, y0, z0, x1, y1, z1);
        const jdouble bounds[6] = {x0,y0,z0,x1,y1,z1};
        for (double value : bounds) if (!std::isfinite(value)) return nullptr;
        jdoubleArray result = env->NewDoubleArray(6);
        if (result != nullptr) env->SetDoubleArrayRegion(result, 0, 6, bounds);
        return result;
    } catch (...) {
        return nullptr;
    }
}

// Intersect the retained analytic solid with a bounded plane face. The finite
// face is larger than the exact located B-Rep bounds in every in-plane direction.
// The result is analytic planar faces (including inner wires); only the display
// representation is tessellated. Null means unsupported/failure, empty arrays
// mean a successful intersection with no material area.
extern "C"
JNIEXPORT jobjectArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_stepSection(
    JNIEnv* env, jobject, jlong token, jint index, jdouble nx, jdouble ny, jdouble nz,
    jdouble position, jdouble units, jdouble ox, jdouble oy, jdouble oz,
    jdouble sx, jdouble sy, jdouble sz) {
    auto session = findSession(token);
    if (!session || index < 0 || static_cast<size_t>(index) >= session->shapes.size()) return nullptr;
    const double inputs[] = {nx,ny,nz,position,units,ox,oy,oz,sx,sy,sz};
    for (double x : inputs) if (!std::isfinite(x)) return nullptr;
    const double norm = std::sqrt(nx*nx + ny*ny + nz*nz);
    if (units <= 0.0 || norm < 1e-9) return nullptr;
    nx /= norm; ny /= norm; nz /= norm;
    position /= norm;
    const double planeDistance = units*(position - nx*sx - ny*sy - nz*sz) + nx*ox + ny*oy + nz*oz;
    constexpr size_t maxCap = 600000, maxLines = 480000;
    std::vector<jfloat> cap, lines;
    try {
        std::lock_guard<std::mutex> guard(session->queryMutex);
        const auto& shape = session->shapes[static_cast<size_t>(index)];
        // A shell or surface has no defined filled material cross-section.
        TopExp_Explorer solids(shape, TopAbs_SOLID);
        if (shape.ShapeType() != TopAbs_SOLID && !solids.More()) return nullptr;
        Bnd_Box box;
        BRepBndLib::AddOptimal(shape, box, Standard_False, Standard_False);
        if (box.IsVoid() || box.IsOpen()) return nullptr;
        double x0,y0,z0,x1,y1,z1;
        box.Get(x0,y0,z0,x1,y1,z1);
        const double lo = nx*(nx >= 0 ? x0 : x1) + ny*(ny >= 0 ? y0 : y1) + nz*(nz >= 0 ? z0 : z1);
        const double hi = nx*(nx >= 0 ? x1 : x0) + ny*(ny >= 0 ? y1 : y0) + nz*(nz >= 0 ? z1 : z0);
        if (planeDistance >= lo - 1e-7 && planeDistance <= hi + 1e-7) {
            const double cx=(x0+x1)*0.5, cy=(y0+y1)*0.5, cz=(z0+z1)*0.5;
            const double delta = planeDistance - nx*cx - ny*cy - nz*cz;
            const double span = std::sqrt((x1-x0)*(x1-x0)+(y1-y0)*(y1-y0)+(z1-z0)*(z1-z0)) + std::max(1e-3,units*0.01);
            if (!std::isfinite(span) || span <= 0) return nullptr;
            gp_Pln plane(gp_Pnt(cx+nx*delta,cy+ny*delta,cz+nz*delta),gp_Dir(nx,ny,nz));
            BRepBuilderAPI_MakeFace cutter(plane,-span,span,-span,span);
            if (!cutter.IsDone()) return nullptr;
            NCollection_List<TopoDS_Shape> arguments, tools;
            arguments.Append(shape);
            tools.Append(cutter.Face());
            BRepAlgoAPI_Common common;
            common.SetArguments(arguments);
            common.SetTools(tools);
            common.SetNonDestructive(Standard_True);
            common.Build();
            if (!common.IsDone() || common.HasErrors()) return nullptr;
            const TopoDS_Shape cut = common.Shape();
            if (cut.IsNull()) return nullptr;
            TopExp_Explorer faces(cut, TopAbs_FACE);
            if (faces.More()) {
                const double deflection = std::max(1e-5,units*0.0005);
                BRepMesh_IncrementalMesh mesher(cut,deflection,Standard_False,0.2,Standard_False);
                if (!mesher.IsDone()) return nullptr;
                for (;faces.More();faces.Next()) {
                    const TopoDS_Face face=TopoDS::Face(faces.Current());
                    TopLoc_Location loc;
                    const Handle(Poly_Triangulation) tri=BRep_Tool::Triangulation(face,loc);
                    if (tri.IsNull() || tri->NbTriangles() <= 0) return nullptr;
                    if (static_cast<size_t>(tri->NbTriangles()) > (maxCap-cap.size())/9u) return nullptr;
                    const gp_Trsf tr=loc.Transformation();
                    auto append = [&](std::vector<jfloat>& output, int node) {
                        gp_Pnt point=tri->Node(node).Transformed(tr);
                        double x=(point.X()-ox)/units+sx, y=(point.Y()-oy)/units+sy, z=(point.Z()-oz)/units+sz;
                        // Force only floating point residuals onto the rendered plane.
                        const double correction=position-nx*x-ny*y-nz*z;
                        x+=nx*correction; y+=ny*correction; z+=nz*correction;
                        if (!std::isfinite(x)||!std::isfinite(y)||!std::isfinite(z)) throw std::runtime_error("invalid section vertex");
                        output.push_back(static_cast<jfloat>(x)); output.push_back(static_cast<jfloat>(y)); output.push_back(static_cast<jfloat>(z));
                    };
                    // Boundary edges from the triangulated analytic face preserve
                    // both inner and outer wires and exactly match its rendered cap.
                    // Interior triangulation edges occur twice and are not drawn.
                    std::unordered_map<uint64_t,int> edgeUse;
                    auto edge=[&](int a,int b) {
                        if (a==b) return;
                        const uint64_t key=(static_cast<uint64_t>(std::min(a,b))<<32) | static_cast<uint32_t>(std::max(a,b));
                        ++edgeUse[key];
                    };
                    for (int i=1;i<=tri->NbTriangles();++i) {
                        int a,b,c;
                        tri->Triangle(i).Get(a,b,c);
                        if(face.Orientation()==TopAbs_REVERSED) std::swap(b,c);
                        append(cap,a);append(cap,b);append(cap,c);
                        edge(a,b);edge(b,c);edge(c,a);
                    }
                    for(const auto& entry:edgeUse) {
                        if(entry.second!=1) continue;
                        if(lines.size()+6>maxLines) return nullptr;
                        append(lines,static_cast<int>(entry.first>>32));
                        append(lines,static_cast<int>(entry.first&0xffffffffu));
                    }
                }
            }
        }
    } catch (...) {
        return nullptr;
    }
    jclass cls=env->FindClass("[F");
    if(cls==nullptr) return nullptr;
    jobjectArray result=env->NewObjectArray(2,cls,nullptr);
    if(result==nullptr) return nullptr;
    for(int i=0;i<2;++i) {
        const auto& values=i==0?cap:lines;
        jfloatArray item=env->NewFloatArray(static_cast<jsize>(values.size()));
        if(item==nullptr) return nullptr;
        if(!values.empty()) env->SetFloatArrayRegion(item,0,static_cast<jsize>(values.size()),values.data());
        env->SetObjectArrayElement(result,i,item);
        env->DeleteLocalRef(item);
        if(env->ExceptionCheck()) return nullptr;
    }
    return result;
}

// Analytic feature inventory in the located, original STEP coordinate system.
// Header: [truncated, unreadable]. Rows (12 doubles):
// kind (1 cylinder, 2 circular edge, 3 straight edge), topology index,
// radius, axial span / edge length, center XYZ, unit axis XYZ, sweep radians,
// cylindrical radial orientation (-1 inward, +1 outward, 0 unknown).
// Cylinder span is a parameter-domain extent, NOT inferred hole depth.
extern "C"
JNIEXPORT jdoubleArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_stepFeatures(JNIEnv* env, jobject, jlong token, jint index) {
    auto session = findSession(token);
    if (!session || index < 0 || static_cast<size_t>(index) >= session->shapes.size()) return nullptr;
    constexpr size_t stride=12, maxFeatures=4000;
    constexpr int maxTopology=200000;
    std::vector<jdouble> result{0.0,0.0};
    try {
        std::lock_guard<std::mutex> guard(session->queryMutex);
        const auto& shape=session->shapes[static_cast<size_t>(index)];
        auto append=[&](int kind,int id,double radius,double length,const gp_Pnt& center,const gp_Dir& axis,double sweep,int orientation) {
            const jdouble row[stride]={static_cast<double>(kind),static_cast<double>(id),radius,length,
                center.X(),center.Y(),center.Z(),axis.X(),axis.Y(),axis.Z(),sweep,static_cast<double>(orientation)};
            for(double value:row) if(!std::isfinite(value)) { ++result[1]; return; }
            if ((result.size()-2)/stride>=maxFeatures) {result[0]=1.0;return;}
            result.insert(result.end(),row,row+stride);
        };
        NCollection_IndexedMap<TopoDS_Shape,TopTools_ShapeMapHasher> faces,edges;
        TopExp::MapShapes(shape,TopAbs_FACE,faces);
        for(int i=1;i<=faces.Extent();++i) {
            if(i>maxTopology || (result.size()-2)/stride>=maxFeatures){result[0]=1.0;break;}
            try {
                const auto face=TopoDS::Face(faces(i));
                BRepAdaptor_Surface surface(face,Standard_True);
                if(surface.GetType()!=GeomAbs_Cylinder) continue;
                const auto cylinder=surface.Cylinder();
                const auto axis=cylinder.Axis();
                const double u0=surface.FirstUParameter(),u1=surface.LastUParameter();
                const double v0=surface.FirstVParameter(),v1=surface.LastVParameter();
                if(!std::isfinite(u0)||!std::isfinite(u1)||!std::isfinite(v0)||!std::isfinite(v1)||v1<v0||u1<u0) {++result[1];continue;}
                const gp_Pnt mid=surface.Value((u0+u1)*0.5,(v0+v1)*0.5);
                const auto direction=axis.Direction();
                const gp_Pnt origin=axis.Location();
                const double t=(mid.X()-origin.X())*direction.X()+(mid.Y()-origin.Y())*direction.Y()+(mid.Z()-origin.Z())*direction.Z();
                const gp_Pnt center(origin.X()+t*direction.X(),origin.Y()+t*direction.Y(),origin.Z()+t*direction.Z());
                int radial=0;
                if(face.Orientation()==TopAbs_FORWARD || face.Orientation()==TopAbs_REVERSED)
                    radial=(cylinder.Position().Direct() == (face.Orientation()==TopAbs_FORWARD)) ? 1 : -1;
                append(1,i,cylinder.Radius(),v1-v0,center,direction,u1-u0,radial);
            } catch(...) {++result[1];}
        }
        // Topology map removes duplicated uses of shared edges; split arcs
        // remain distinct edges, intentionally not inferred to be separate holes.
        if((result.size()-2)/stride<maxFeatures) {
            TopExp::MapShapes(shape,TopAbs_EDGE,edges);
            for(int i=1;i<=edges.Extent();++i) {
                if(i>maxTopology || (result.size()-2)/stride>=maxFeatures){result[0]=1.0;break;}
                try {
                    const auto edge=TopoDS::Edge(edges(i));
                    if(BRep_Tool::Degenerated(edge))continue;
                    BRepAdaptor_Curve curve(edge);
                    const double a=curve.FirstParameter(),z=curve.LastParameter();
                    if(!std::isfinite(a)||!std::isfinite(z)||z<a){++result[1];continue;}
                    if(curve.GetType()==GeomAbs_Circle) {
                        const auto circle=curve.Circle();
                        append(2,i,circle.Radius(),circle.Radius()*(z-a),circle.Location(),circle.Axis().Direction(),z-a,0);
                    } else if(curve.GetType()==GeomAbs_Line) {
                        const auto aPoint=curve.Value(a),zPoint=curve.Value(z);
                        const gp_Pnt mid((aPoint.X()+zPoint.X())*0.5,(aPoint.Y()+zPoint.Y())*0.5,(aPoint.Z()+zPoint.Z())*0.5);
                        append(3,i,0.0,aPoint.Distance(zPoint),mid,curve.Line().Direction(),0.0,0);
                    }
                } catch(...) {++result[1];}
            }
        } else if(edges.Extent()==0) result[0]=1.0;
    } catch(...) {return nullptr;}
    jdoubleArray output=env->NewDoubleArray(static_cast<jsize>(result.size()));
    if(output!=nullptr) env->SetDoubleArrayRegion(output,0,static_cast<jsize>(result.size()),result.data());
    return output;
}

// Hole candidates are limited to full, inward-facing cylindrical walls with
// complete circular rims. Split/partial walls, threads and freeform transitions
// are deliberately not inferred. A group can have several coaxial diameters.
// Header [limited, unsupported]. Rows: group id, type (0 unknown,1 through,2 blind,
// 3 enclosed), steps, group span, diameter, segment span, center XYZ, axis XYZ.
extern "C"
JNIEXPORT jdoubleArray JNICALL
Java_com_cadview3d_app_NativeCoreBridge_stepHoles(JNIEnv* env,jobject,jlong token,jint index) {
    auto session=findSession(token);
    if(!session || index<0 || static_cast<size_t>(index)>=session->shapes.size()) return nullptr;
    constexpr double tau=6.2831853071795864769, tol=1e-5;
    constexpr size_t maxWalls=256;
    struct Wall { gp_Pnt center; gp_Dir axis; double radius,length; };
    std::vector<jdouble> output{0.0,0.0};
    try {
        std::lock_guard<std::mutex> guard(session->queryMutex);
        const auto& shape=session->shapes[static_cast<size_t>(index)];
        TopExp_Explorer solids(shape,TopAbs_SOLID);
        if(!solids.More()) output[1]=1;
        else {
            const TopoDS_Shape solid=solids.Current();
            solids.Next();
            if(solids.More()) output[1]=1;
            else {
                Bnd_Box box;
                BRepBndLib::AddOptimal(solid,box,Standard_False,Standard_False);
                if(box.IsVoid() || box.IsOpen()) return nullptr;
                double x0,y0,z0,x1,y1,z1; box.Get(x0,y0,z0,x1,y1,z1);
                const double span=std::sqrt((x1-x0)*(x1-x0)+(y1-y0)*(y1-y0)+(z1-z0)*(z1-z0))+1.0;
                if(!std::isfinite(span))return nullptr;
                std::vector<Wall> walls;
                NCollection_IndexedMap<TopoDS_Shape,TopTools_ShapeMapHasher> faces;
                TopExp::MapShapes(solid,TopAbs_FACE,faces);
                if(faces.Extent()>50000) output[0]=1;
                else for(int i=1;i<=faces.Extent();++i) {
                    if(walls.size()>=maxWalls){output[0]=1;break;}
                    try {
                        const auto face=TopoDS::Face(faces(i));
                        BRepAdaptor_Surface s(face,Standard_True);
                        if(s.GetType()!=GeomAbs_Cylinder)continue;
                        const auto cyl=s.Cylinder();
                        if(face.Orientation()!=TopAbs_FORWARD && face.Orientation()!=TopAbs_REVERSED)continue;
                        if(cyl.Position().Direct()==(face.Orientation()==TopAbs_FORWARD))continue;
                        const double u0=s.FirstUParameter(),u1=s.LastUParameter(),v0=s.FirstVParameter(),v1=s.LastVParameter();
                        if(!std::isfinite(u0)||!std::isfinite(u1)||!std::isfinite(v0)||!std::isfinite(v1)||std::abs(u1-u0-tau)>1e-6||v1-v0<tol)continue;
                        const auto axis=cyl.Axis();
                        const gp_Pnt mid=s.Value((u0+u1)*0.5,(v0+v1)*0.5);
                        const gp_Vec fromOrigin(axis.Location(),mid);
                        const double t=fromOrigin.Dot(gp_Vec(axis.Direction()));
                        const gp_Pnt center=axis.Location().Translated(gp_Vec(axis.Direction())*t);
                        // Require full circular boundaries at both ends. Only seam
                        // edges may be ignored; intersected or trimmed wall is unknown.
                        NCollection_IndexedMap<TopoDS_Shape,TopTools_ShapeMapHasher> edges;
                        TopExp::MapShapes(face,TopAbs_EDGE,edges);
                        double rim0=0,rim1=0;
                        bool valid=true;
                        for(int j=1;j<=edges.Extent();++j){
                            const auto edge=TopoDS::Edge(edges(j));
                            if(BRep_Tool::IsClosed(edge,face))continue;
                            if(BRep_Tool::Degenerated(edge)){valid=false;break;}
                            BRepAdaptor_Curve c(edge);
                            if(c.GetType()!=GeomAbs_Circle){valid=false;break;}
                            const auto circle=c.Circle();
                            const gp_Vec v(center,circle.Location());
                            const double axial=v.Dot(gp_Vec(axis.Direction()));
                            if(std::abs(circle.Radius()-cyl.Radius())>tol ||
                                v.Crossed(gp_Vec(axis.Direction())).Magnitude()>tol ||
                                std::abs(std::abs(circle.Axis().Direction().Dot(axis.Direction()))-1.0)>1e-8){valid=false;break;}
                            const double sweep=c.LastParameter()-c.FirstParameter();
                            if(!std::isfinite(sweep)||sweep<=0){valid=false;break;}
                            if(std::abs(axial+(v1-v0)*0.5)<tol)rim0+=sweep;
                            else if(std::abs(axial-(v1-v0)*0.5)<tol)rim1+=sweep;
                            else {valid=false;break;}
                        }
                        if(valid && std::abs(rim0-tau)<1e-5 && std::abs(rim1-tau)<1e-5)
                            walls.push_back({center,axis.Direction(),cyl.Radius(),v1-v0});
                    } catch(...) {output[1]=1;}
                }
                if(output[0]==0 && !walls.empty()){
                    IntCurvesFace_ShapeIntersector intersector;
                    intersector.Load(solid,tol*0.1);
                    BRepClass3d_SolidClassifier classifier(solid);
                    std::vector<bool> used(walls.size(),false);
                    int group=0;
                    for(size_t i=0;i<walls.size();++i){
                        if(used[i])continue;
                        const auto origin=walls[i].center;
                        const auto axis=walls[i].axis;
                        const gp_Vec dir(axis);
                        std::vector<size_t> members{i};
                        used[i]=true;
                        auto axial=[&](size_t j){return gp_Vec(origin,walls[j].center).Dot(dir);};
                        double lo=-walls[i].length*0.5,hi=walls[i].length*0.5;
                        bool changed=true;
                        while(changed){
                            changed=false;
                            for(size_t j=0;j<walls.size();++j){
                                if(used[j] || std::abs(std::abs(axis.Dot(walls[j].axis))-1.0)>1e-8 ||
                                    gp_Vec(origin,walls[j].center).Crossed(dir).Magnitude()>tol)continue;
                                const double l=axial(j)-walls[j].length*0.5,h=axial(j)+walls[j].length*0.5;
                                // Adjacent axial intervals only; don't join separated
                                // holes merely because their axes coincide.
                                if(std::abs(l-hi)>tol && std::abs(h-lo)>tol)continue;
                                used[j]=true;members.push_back(j);lo=std::min(lo,l);hi=std::max(hi,h);changed=true;
                            }
                        }
                        std::sort(members.begin(),members.end(),[&](size_t a,size_t b){return axial(a)<axial(b);});
                        int type=0;
                        try{
                            const double eps=std::min((hi-lo)*0.01,std::max(1e-4,tol*10));
                            intersector.Perform(gp_Lin(origin,axis),-span,span);
                            bool free=intersector.IsDone();
                            if(free){
                                // Any intersection inside the candidate axis interval
                                // means it isn't a proven continuous empty passage.
                                for(int j=1;j<=intersector.NbPnt();++j){
                                    const double t=intersector.WParameter(j);
                                    if(t>lo+tol && t<hi-tol)free=false;
                                }
                                for(auto j:members){
                                    classifier.Perform(origin.Translated(dir*axial(j)),tol*0.1);
                                    if(classifier.State()!=TopAbs_OUT)free=false;
                                }
                            }
                            auto endType=[&](double end,int sign){
                                bool hit=false,near=false;
                                for(int j=1;j<=intersector.NbPnt();++j){
                                    const double delta=sign*(intersector.WParameter(j)-end);
                                    if(delta>=-tol)hit=true;
                                    if(std::abs(delta)<=tol)near=true;
                                }
                                classifier.Perform(origin.Translated(dir*(end+sign*eps)),tol*0.1);
                                if(!hit && classifier.State()==TopAbs_OUT)return 1; // unobstructed to exterior bounds
                                if(near && classifier.State()==TopAbs_IN)return 2; // solid cap at rim plane
                                return 0;
                            };
                            if(free){
                                const int left=endType(lo,-1),right=endType(hi,1);
                                if(left==1 && right==1)type=1;
                                else if((left==1 && right==2)||(left==2 && right==1))type=2;
                                else if(left==2 && right==2)type=3;
                            }
                        } catch(...) {output[1]=1;}
                        // Unknown/enclosed candidates have no asserted hole depth.
                        ++group;
                        for(auto j:members){
                            const auto& w=walls[j];
                            const double row[12]={double(group),double(type),double(members.size()),hi-lo,
                                w.radius*2,w.length,w.center.X(),w.center.Y(),w.center.Z(),axis.X(),axis.Y(),axis.Z()};
                            output.insert(output.end(),row,row+12);
                        }
                    }
                }
            }
        }
    } catch(...) {return nullptr;}
    jdoubleArray result=env->NewDoubleArray(static_cast<jsize>(output.size()));
    if(result!=nullptr)env->SetDoubleArrayRegion(result,0,static_cast<jsize>(output.size()),output.data());
    return result;
}

// Exact face hit inside the visible ray interval provided by the renderer.
// The topology index uses the same face map as stepFeatures. A non-cylinder
// first face, no hit, failed query, or ambiguous coincident hit returns 0.
extern "C"
JNIEXPORT jint JNICALL
Java_com_cadview3d_app_NativeCoreBridge_stepPickCylinder(JNIEnv* env,jobject,jlong token,jint index,
    jdoubleArray origin,jdoubleArray direction,jdouble lower,jdouble upper) {
    auto session=findSession(token);
    if(!session || index<0 || static_cast<size_t>(index)>=session->shapes.size() ||
        origin==nullptr || direction==nullptr || env->GetArrayLength(origin)!=3 ||
        env->GetArrayLength(direction)!=3 || !std::isfinite(lower)||!std::isfinite(upper)||upper<=lower)return 0;
    jdouble o[3],d[3];env->GetDoubleArrayRegion(origin,0,3,o);env->GetDoubleArrayRegion(direction,0,3,d);
    if(env->ExceptionCheck())return 0;
    for(int i=0;i<3;++i)if(!std::isfinite(o[i])||!std::isfinite(d[i]))return 0;
    try{
        std::lock_guard<std::mutex> guard(session->queryMutex);
        const auto& shape=session->shapes[static_cast<size_t>(index)];
        NCollection_IndexedMap<TopoDS_Shape,TopTools_ShapeMapHasher> faces;
        TopExp::MapShapes(shape,TopAbs_FACE,faces);
        if(faces.Extent()>50000)return 0;
        IntCurvesFace_ShapeIntersector hit;
        hit.Load(shape,1e-6);
        hit.Perform(gp_Lin(gp_Pnt(o[0],o[1],o[2]),gp_Dir(d[0],d[1],d[2])),lower,upper);
        if(!hit.IsDone()||hit.NbPnt()==0)return 0;
        int closest=1;
        for(int i=2;i<=hit.NbPnt();++i)
            if(hit.WParameter(i)<hit.WParameter(closest))closest=i;
        const auto face=hit.Face(closest);
        for(int i=1;i<=hit.NbPnt();++i)
            if(i!=closest && std::abs(hit.WParameter(i)-hit.WParameter(closest))<1e-6 && !hit.Face(i).IsSame(face))return 0;
        BRepAdaptor_Surface surface(face,Standard_True);
        if(surface.GetType()!=GeomAbs_Cylinder)return 0;
        return faces.FindIndex(face);
    }catch(...){return 0;}
}
