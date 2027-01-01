# CLion などで C の部分を読み、直し、デバッガで追うための設定です。ふだんのビルドは bootstrap/build で、CMake は要りません。
# 説明は docs/EDITOR.md にあります
cmake_minimum_required(VERSION 3.20)
project(Lunet C)

if(NOT CMAKE_C_COMPILER_ID MATCHES "Clang|GNU" OR CMAKE_C_COMPILER_FRONTEND_VARIANT STREQUAL "MSVC")
    message(FATAL_ERROR "Lunet needs clang or gcc")
endif()

set(LUNET_PROGRAM "examples/hello.ln" CACHE STRING "The .ln file that the target program is made from")

# できた C には、読んでいる runtime/ のファイルがそのまま入るので、そこで止められます
set(generated "${CMAKE_BINARY_DIR}/generated")
file(WRITE "${generated}/runtime.c" "#include \"${CMAKE_SOURCE_DIR}/runtime/lunet.c\"\n")
file(WRITE "${generated}/machine.c" "#include \"${CMAKE_SOURCE_DIR}/runtime/machine.c\"\n")
set(runtime_files "${CMAKE_SOURCE_DIR}/runtime/lunet.c" "${CMAKE_SOURCE_DIR}/runtime/machine.c")
file(GLOB library_sources CONFIGURE_DEPENDS "${CMAKE_SOURCE_DIR}/stdlib/*.ln")
file(GLOB lunet_sources CONFIGURE_DEPENDS
    "${CMAKE_SOURCE_DIR}/cli/*.ln" "${CMAKE_SOURCE_DIR}/tools/*.ln" "${CMAKE_SOURCE_DIR}/compiler/*.ln")

function(lunet_options target)
    target_compile_options(${target} PRIVATE -std=gnu11 -ffp-contract=off -fno-math-errno ${ARGN})
    if(WIN32)
        target_link_libraries(${target} PRIVATE shell32)
    else()
        target_link_libraries(${target} PRIVATE m pthread)
    endif()
endfunction()

# runtime/lunet.c だけの解析と警告。実行するものは作りません
add_library(runtime OBJECT runtime/lunet.c)
# 生成された C とつながって初めてそろう宣言と、clang だけの指定については、警告しません
lunet_options(runtime -Wall -Wno-unused -Wno-unknown-pragmas -Wno-deprecated-declarations -Wno-undefined-internal
    -Wno-tentative-definition-array)

# リポジトリに入れてある C から作る、1つ目の lunet
add_executable(first bootstrap/lunet.c)
lunet_options(first -w -O1)

# 今のソースの lunet。Debug なら、runtime/ の中で止められます
add_custom_command(
    OUTPUT "${generated}/lunet.c"
    COMMAND first --allow-files --allow-run --runtime "${generated}/runtime.c" --machine "${generated}/machine.c"
        --emit-c "${generated}/lunet.c" cli/lunet.ln
    WORKING_DIRECTORY "${CMAKE_SOURCE_DIR}"
    DEPENDS first ${lunet_sources} ${library_sources}
    VERBATIM)
add_executable(lunet "${generated}/lunet.c")
lunet_options(lunet -w)
set_source_files_properties("${generated}/lunet.c" PROPERTIES OBJECT_DEPENDS "${runtime_files}")
# lunet は、実行時ライブラリを自分の隣から読みます
add_custom_command(TARGET lunet POST_BUILD
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${CMAKE_SOURCE_DIR}/runtime/lunet.c" "$<TARGET_FILE_DIR:lunet>/lunet.c"
    COMMAND "${CMAKE_COMMAND}" -E copy_directory "${CMAKE_SOURCE_DIR}/stdlib" "$<TARGET_FILE_DIR:lunet>/stdlib"
    VERBATIM)

# LUNET_PROGRAM の .ln を実行ファイルにします。その .ln が使う runtime/lunet.c の中をデバッガで追えます
get_filename_component(program_path "${LUNET_PROGRAM}" ABSOLUTE)
add_custom_command(
    OUTPUT "${generated}/program.c"
    COMMAND lunet --allow-files --allow-run --runtime "${generated}/runtime.c" --emit-c "${generated}/program.c" "${program_path}"
    WORKING_DIRECTORY "${CMAKE_SOURCE_DIR}"
    DEPENDS lunet "${program_path}" ${library_sources}
    VERBATIM)
add_executable(program "${generated}/program.c")
lunet_options(program -w)
set_source_files_properties("${generated}/program.c" PROPERTIES OBJECT_DEPENDS "${CMAKE_SOURCE_DIR}/runtime/lunet.c")

# bin/lunet を作り直します。bootstrap/build と同じです
if(WIN32)
    set(build_script cmd /c "bootstrap\\build.cmd")
else()
    set(build_script sh bootstrap/build.sh)
endif()
add_custom_target(bin COMMAND ${build_script} WORKING_DIRECTORY "${CMAKE_SOURCE_DIR}" USES_TERMINAL VERBATIM)

# bin/lunet で、Java を使わない確認をすべて行います
add_custom_target(check
    COMMAND "${CMAKE_SOURCE_DIR}/bin/lunet${CMAKE_EXECUTABLE_SUFFIX}" --allow-files --allow-run tests/run.ln
    WORKING_DIRECTORY "${CMAKE_SOURCE_DIR}" USES_TERMINAL VERBATIM)
add_dependencies(check bin)
