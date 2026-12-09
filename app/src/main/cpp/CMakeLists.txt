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

add_library(cadview SHARED native-lib.cpp)
target_compile_features(cadview PRIVATE cxx_std_17)

# OCCT keeps public headers inside toolkit package directories.
target_include_directories(cadview PRIVATE
    ${occt_SOURCE_DIR}/src/FoundationClasses/TKernel
    ${occt_SOURCE_DIR}/src/FoundationClasses/TKMath
    ${occt_SOURCE_DIR}/src/ModelingData/TKBRep
    ${occt_SOURCE_DIR}/src/ModelingAlgorithms/TKTopAlgo
    ${occt_SOURCE_DIR}/src/ModelingAlgorithms/TKMesh
    ${occt_SOURCE_DIR}/src/DataExchange/TKXSBase
    ${occt_SOURCE_DIR}/src/DataExchange/TKDESTEP
)

target_link_libraries(cadview PRIVATE TKDESTEP TKMesh)
find_library(log-lib log)
target_link_libraries(cadview PRIVATE ${log-lib})
