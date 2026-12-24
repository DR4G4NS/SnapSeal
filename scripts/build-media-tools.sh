#!/usr/bin/env bash
set -euo pipefail
# Build in an isolated workspace, outside the source tree. Nothing is installed globally.
# Example: ANDROID_NDK_HOME=/opt/android-ndk-r28c bash /path/to/build-media-tools.sh all
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the NDK r28c directory}"
root=$(pwd -P)
case "$root" in
  *" "*) echo "Choose a working directory without spaces" >&2; exit 2 ;;
esac
mode=${1:-all}
script="$(cd "$(dirname "$0")" && pwd -P)/$(basename "$0")"
host=linux-x86_64
case "$(uname -s)" in
  MSYS*|MINGW*) host=windows-x86_64; export PATH="/ucrt64/bin:$PATH"; ndk=$(cygpath -u "$ANDROID_NDK_HOME") ;;
  Darwin*) host=darwin-x86_64; ndk=$ANDROID_NDK_HOME ;;
  *) ndk=$ANDROID_NDK_HOME ;;
esac
export PATH="$root/tools/usr/bin:$ndk/toolchains/llvm/prebuilt/$host/bin:$PATH"
export LC_ALL=C
export SOURCE_DATE_EPOCH=1735689600
target=aarch64-linux-android
export CC="clang --target=${target}29"
export CXX="clang++ --target=${target}29"
export CPP="$CC -E"
export AR=llvm-ar RANLIB=llvm-ranlib NM=llvm-nm STRIP=llvm-strip
export CFLAGS="-O3 -fPIC -ffunction-sections -fdata-sections -fno-ident -ffile-prefix-map=$root=."
export CXXFLAGS="$CFLAGS"
export LDFLAGS="-Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1"
prefix="$root/build/prefix"
mkdir -p "$prefix"
export PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig"
export PKG_CONFIG_PATH=
conf=( --host="$target" --prefix="$prefix" --disable-shared --enable-static --disable-dependency-tracking --with-pic )
jobs=${JOBS:-6}
if command -v sha256sum >/dev/null; then
  hash=(sha256sum)
else
  hash=(shasum -a 256)
fi

fetch() {
    local url=$1 checksum=$2 folder=$3 path="$root/src/${1##*/}"
    if [[ ! -f "$path" ]]; then
        curl -q --fail --show-error --location --proto '=https' --proto-redir '=https' \
          --retry 2 --output "$path.download" "$url"
        printf '%s  %s\n' "$checksum" "$path.download" | "${hash[@]}" --check -
        mv "$path.download" "$path"
    fi
    printf '%s  %s\n' "$checksum" "$path" | "${hash[@]}" --check -
    if [[ ! -d "$root/src/$folder" ]]; then
        tar -C "$root/src" -xf "$path"
    fi
    test -f "$root/src/$folder/configure"
}

case "$mode" in
  all)
    bash "$script" fetch
    bash "$script" lame
    bash "$script" opus
    bash "$script" ffmpeg
    ;;
  fetch)
    mkdir -p "$root/src"
    fetch https://distfiles.macports.org/lame/lame-3.100.tar.gz \
      ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e lame-3.100
    fetch https://ftp.osuosl.org/pub/xiph/releases/opus/opus-1.6.1.tar.gz \
      6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1 opus-1.6.1
    fetch https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz \
      1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433 ffmpeg-9.1
    ;;
  lame)
    cd "$root/src/lame-3.100"
    bash ./configure "${conf[@]}" --disable-frontend --disable-decoder --disable-gtktest --disable-analyzer-hooks
    make -j"$jobs" -C libmp3lame
    make -C libmp3lame install
    make -C include install
    ;;
  opus)
    cd "$root/src/opus-1.6.1"
    bash ./configure "${conf[@]}" --disable-doc --disable-extra-programs
    make -j"$jobs" libopus.la
    make install
    ;;
  ffmpeg)
    cd "$root/src/ffmpeg-9.1"
    bash ./configure --prefix=/usr/local --enable-cross-compile --arch=aarch64 --target-os=android \
      --host-cc=clang --cc="$CC" --cxx="$CXX" --ar="$AR" --nm="$NM" --ranlib="$RANLIB" --strip="$STRIP" \
      --pkg-config=pkg-config --pkg-config-flags=--static \
      --extra-cflags="-I../../build/prefix/include" --extra-ldflags="-L../../build/prefix/lib" \
      --enable-pic --enable-static --disable-shared --disable-stripping --disable-doc --disable-debug \
      --disable-network --disable-autodetect --disable-ffplay --disable-avdevice --disable-everything \
      --enable-ffmpeg --enable-ffprobe --enable-libmp3lame --enable-libopus --enable-zlib \
      --enable-protocol=file,pipe \
      --enable-muxer=mp4,mov,ipod,matroska,webm,mp3,ogg,opus,wav,flac,adts,aiff,mpegts,avi,flv,webvtt,srt,ass,ffmetadata,image2,null,ac3,eac3 \
      '--enable-demuxer=mov,matroska,mp3,ogg,wav,flac,aac,aiff,mpegts,avi,flv,webvtt,srt,ass,ffmetadata,image2,image2pipe,mjpeg,jpeg_pipe,png_pipe,ac3,eac3,dts,mpegvideo,mpegps,ape,asf,amr,au,tta,rm,pcm_*,wavpack' \
      '--enable-decoder=aac,aac_latm,ac3,eac3,mp3float,mp3,mp3adu,mp2float,mp2,mp1,opus,vorbis,alac,flac,ape,wavpack,amrnb,amrwb,wmav1,wmav2,wmapro,wmalossless,tta,real_144,real_288,cook,pcm_*,adpcm_*,ass,ssa,movtext,webvtt,subrip,srt,ttml,text,mjpeg,png,webp,h264' \
      --enable-encoder=aac,libmp3lame,libopus,movtext,webvtt,subrip,ass,srt,text,pcm_s16le,flac,mjpeg,png \
      --enable-parser=aac,aac_latm,mpegaudio,mpeg4video,h264,hevc,av1,vp8,vp9,mjpeg,png,opus,vorbis,flac,dca,ac3,webp,mpegvideo \
      --enable-filter=aresample,anull,aformat,atrim,trim,format,null,scale,transpose,hflip,vflip,rotate,crop,setsar,fps,volume,pan \
      --enable-bsf=aac_adtstoasc,extract_extradata,h264_mp4toannexb,hevc_mp4toannexb,vp9_superframe,vp9_superframe_split,mpeg4_unpack_bframes,opus_metadata,null,filter_units
    make -j"$jobs" ffmpeg ffprobe
    output="$root/build/arm64-v8a"
    mkdir -p "$output"
    for program in ffmpeg ffprobe; do
      llvm-strip --strip-all -o "$output/lib$program.so" "$program"
      llvm-readelf -lW "$output/lib$program.so" | awk '
        /LOAD/ { print; if ($NF != "0x4000") exit 1; seen = 1 }
        END { if (!seen) exit 1 }'
    done
    cd "$output"
    "${hash[@]}" libffmpeg.so libffprobe.so > SHA256SUMS
    cat SHA256SUMS
    ;;
  *)
    echo "Expected all, fetch, lame, opus or ffmpeg" >&2
    exit 2
    ;;
esac
echo "COMPLETED $mode"
