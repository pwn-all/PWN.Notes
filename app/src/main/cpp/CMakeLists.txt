cmake_minimum_required(VERSION 3.22.1)
project(ort C)

# Мост к ONNX Runtime из sherpa-onnx. С самим ORT не линкуемся: он открывается в рантайме
# (см. ort.c), и сборке не нужно ничего знать ни о его версии, ни о его заголовках.
add_library(ort SHARED ort.c)
target_compile_options(ort PRIVATE -Wall -Wextra -Werror)
# BTI и PAC: на ARMv9 загрузчик включает PROT_BTI, и после ошибки памяти в разборе модели
# цепочку ROP/JOP собрать труднее. Флаг есть только у AArch64, другим ABI он незнаком.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(ort PRIVATE -mbranch-protection=standard)
endif()
target_link_libraries(ort dl)
