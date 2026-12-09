#include <jni.h>
#include <vector>
#include <exception>
#include <limits>
#include <utility>

#include <STEPControl_Reader.hxx>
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
