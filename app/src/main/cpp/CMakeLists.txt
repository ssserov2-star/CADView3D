cmake_minimum_required(VERSION 3.22.1)
project(cadview LANGUAGES CXX)

include(FetchContent)

# Build only the OCCT modules needed for STEP import and mesh extraction.
set(BUILD_LIBRARY_TYPE Static CACHE STRING "" FORCE)
set(BUILD_MODULE_FoundationClasses ON CACHE BOOL "" FORCE)
set(BUILD_MODULE_ModelingData ON CACHE BOOL "" FORCE)
set(BUILD_MODULE_ModelingAlgorithms ON CACHE BOOL "" FORCE)
set(BUILD_MODULE_ApplicationFramework ON CACHE BOOL "" FORCE)
set(BUILD_MODULE_DataExchange ON CACHE BOOL "" FORCE)
set(BUILD_MODULE_Visualization OFF CACHE BOOL "" FORCE)
set(BUILD_MODULE_Draw OFF CACHE BOOL "" FORCE)
set(BUILD_USE_PCH OFF CACHE BOOL "" FORCE)
set(BUILD_DOC_Overview OFF CACHE BOOL "" FORCE)
set(BUILD_DOC_RefMan OFF CACHE BOOL "" FORCE)
set(BUILD_GTEST OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(USE_TK OFF CACHE BOOL "" FORCE)
set(USE_FREETYPE OFF CACHE BOOL "" FORCE)
set(USE_OPENGL OFF CACHE BOOL "" FORCE)
set(USE_GLES2 OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    occt
    GIT_REPOSITORY https://github.com/Open-Cascade-SAS/OCCT.git
    GIT_TAG V8_0_2
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(occt)

# OCCT 8.0.2's version header is expected in the top-level binary
# include directory. Ensure it exists for Android/Ninja subproject builds.
set(OCC_VERSION_MAJOR 8)
set(OCC_VERSION_MINOR 0)
set(OCC_VERSION_MAINTENANCE 2)
set(OCC_VERSION_DATE "2025-01-01")
set(SET_OCC_VERSION_DEVELOPMENT "")
file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/include/opencascade")
if(NOT EXISTS "${CMAKE_BINARY_DIR}/include/opencascade/Standard_Version.hxx")
    configure_file(
        "${occt_SOURCE_DIR}/adm/templates/Standard_Version.hxx.in"
        "${CMAKE_BINARY_DIR}/include/opencascade/Standard_Version.hxx"
        @ONLY
    )
endif()

add_library(cadview SHARED native-lib.cpp)
target_compile_features(cadview PRIVATE cxx_std_17)

# OCCT 8 stores public headers in nested package directories.
file(GLOB_RECURSE OCCT_PUBLIC_HEADERS
    "${occt_SOURCE_DIR}/src/*.hxx"
)
set(OCCT_PUBLIC_INCLUDE_DIRS)
foreach(header ${OCCT_PUBLIC_HEADERS})
    get_filename_component(header_dir "${header}" DIRECTORY)
    list(APPEND OCCT_PUBLIC_INCLUDE_DIRS "${header_dir}")
endforeach()
list(REMOVE_DUPLICATES OCCT_PUBLIC_INCLUDE_DIRS)

# OCCT generates its public aggregate headers (including Standard_Version.hxx)
# into its build-tree include directory, not into src/.
target_include_directories(cadview PRIVATE
    ${OCCT_PUBLIC_INCLUDE_DIRS}
    ${occt_BINARY_DIR}/inc
    ${occt_BINARY_DIR}/include/opencascade
    ${occt_BINARY_DIR}/${INSTALL_DIR_INCLUDE}
)

target_link_libraries(cadview PRIVATE TKDESTEP TKMesh TKTopAlgo TKBO TKXCAF TKCAF TKLCAF TKCDF)
find_library(log-lib log)
target_link_libraries(cadview PRIVATE ${log-lib})
