#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ $# -ne 3 && ( $# -ne 4 || ${4-} != --offline ) ]]; then
    echo 'Usage: bash course/prepare-build.sh BUILD_DIR PI_URL PRIVATE_ENV_FILE' >&2
    exit 2
fi
build_dir=$(realpath -m "$1")
pi_url=$2
env_file=$(realpath "$3")
if [[ "$build_dir" == "$(pwd)" || "$build_dir" == "$(pwd)/"* ]]; then
    echo 'Choose a build directory outside the Git checkout.' >&2
    exit 2
fi
mkdir -p "$build_dir"
rsync -a --exclude build --exclude managed_components firmware/ "$build_dir/"
rm -f -- "$build_dir/main/assets/lang_config.h"
python3 course/course-profile.py "$build_dir/sdkconfig" --pi-url "$pi_url" --env-file "$env_file"
mkdir -p "$build_dir/iot-audio"
espeak-ng -v cmn -s 155 --stdout '指令已执行' | ffmpeg -loglevel error -y -i pipe:0 \
    -c:a libopus -ar 16000 -ac 1 "$build_dir/iot-audio/iot_ok.ogg"
espeak-ng -v cmn -s 155 --stdout '指令执行失败' | ffmpeg -loglevel error -y -i pipe:0 \
    -c:a libopus -ar 16000 -ac 1 "$build_dir/iot-audio/iot_failed.ogg"
