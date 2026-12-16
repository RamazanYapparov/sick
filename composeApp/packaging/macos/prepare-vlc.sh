#!/bin/sh
set -eu

image=$1
out=$2
mount=$(mktemp -d)
trap 'rmdir "$mount"' EXIT
hdiutil attach -readonly -nobrowse -quiet -mountpoint "$mount" "$image"
trap 'hdiutil detach -quiet "$mount" && rmdir "$mount"' EXIT

vlc="$mount/VLC.app/Contents/MacOS"
mkdir -p "$out/lib" "$out/plugins"
# vlcj looks for the unversioned names and finds plugins relative to lib/.
cp -L "$vlc/lib/libvlc.dylib" "$vlc/lib/libvlccore.dylib" "$out/lib/"
rsync -a --delete --exclude=libmacosx_plugin.dylib --include='*_plugin.dylib' --exclude='*' \
    "$vlc/plugins/" "$out/plugins/"
cp "$(dirname "$0")/COPYING.txt" "$out/"
