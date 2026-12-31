# Bản aarch64 Linux chạy bằng qemu-user trên host: kiểm nhánh NEON và libc++ 19 trước khi dùng lượt CI.
# Không phải bản Android và không dùng NDK. Cần -DVPMT_SYSROOT=<thư mục bung các gói Debian arm64-cross>.
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_TRY_COMPILE_PLATFORM_VARIABLES VPMT_SYSROOT VPMT_LLD)
set(CMAKE_C_COMPILER clang)
set(CMAKE_CXX_COMPILER clang++)
set(CMAKE_C_COMPILER_TARGET aarch64-linux-gnu)
set(CMAKE_CXX_COMPILER_TARGET aarch64-linux-gnu)
# --sysroot để trình liên kết hiểu đường dẫn tuyệt đối trong libm.a và libc.so của Debian.
set(libc ${VPMT_SYSROOT}/usr/aarch64-linux-gnu)
set(llvm ${VPMT_SYSROOT}/usr/lib/llvm-19)
set(gcc ${VPMT_SYSROOT}/usr/lib/gcc-cross/aarch64-linux-gnu/14)
set(CMAKE_C_FLAGS_INIT "-nostdlibinc -isystem ${libc}/include")
set(CMAKE_CXX_FLAGS_INIT "-nostdlibinc -nostdinc++ -isystem ${llvm}/include/c++/v1 -isystem ${libc}/include")
set(CMAKE_EXE_LINKER_FLAGS_INIT
    "-static --sysroot=${VPMT_SYSROOT} -fuse-ld=lld --ld-path=${VPMT_LLD} -nostdlib++ -B${libc}/lib -B${gcc} -L${libc}/lib -L${gcc} -L${llvm}/lib")
# Liên kết cả libvpmt.so bằng lld như NDK, để bắt lỗi PIC, TLS và ký hiệu trước lượt CI.
set(CMAKE_SHARED_LINKER_FLAGS_INIT
    "--sysroot=${VPMT_SYSROOT} -fuse-ld=lld --ld-path=${VPMT_LLD} -nostdlib++ -B${libc}/lib -B${gcc} -L${libc}/lib -L${gcc} -L${llvm}/lib")
set(CMAKE_CXX_STANDARD_LIBRARIES "-l:libc++.a -l:libc++abi.a -l:libunwind.a")
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH ${libc})
