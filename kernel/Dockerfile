# Reproducible PDOF kernel build. Output: /out (jniLibs-ready lib*.so files,
# configs, GPL source tarball).
#
#   docker build -f kernel/Dockerfile -t pdof-kernel .
#   docker create --name pdof-kernel pdof-kernel /bin/true
#   docker cp pdof-kernel:/out app/src/main/jniLibs/arm64-v8a   (see README)
#
# The kernel tree is zalexdev/linux-um-arm64 (GPLv2) at the commit pinned by
# UML_COMMIT; PDOF's patches live in kernel/patches and are applied by
# scripts/build-kernel.sh.
FROM debian:trixie AS builder
ARG NDK_VERSION=r29
ARG UML_COMMIT=32e5e10b8
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
    git ca-certificates wget unzip make clang lld llvm bc bison flex \
    libssl-dev libelf-dev python3 zstd file xz-utils rsync cpio \
    && rm -rf /var/lib/apt/lists/*

RUN wget -q --tries=3 --timeout=60 \
      "https://dl.google.com/android/repository/android-ndk-${NDK_VERSION}-linux.zip" -O /tmp/ndk.zip \
    && unzip -q /tmp/ndk.zip -d /opt \
    && mv "/opt/android-ndk-${NDK_VERSION}" /opt/ndk \
    && rm /tmp/ndk.zip \
    && test -x /opt/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang
ENV NDK=/opt/ndk

WORKDIR /work
COPY . /work
# No `|| true` here: a masked kernel-build failure leaves /out empty and the
# build then fails later with a confusing "path not found".
RUN UML_COMMIT="$UML_COMMIT" bash scripts/build-kernel.sh
RUN mkdir -p /out \
    && cp app/src/main/jniLibs/arm64-v8a/libpdof-*.so dist/kernel/config-*.config /out/ \
    && cp dist/kernel/*.tar.zst /out/ \
    && ls -l /out

FROM scratch AS artifacts
COPY --from=builder /out/ /
