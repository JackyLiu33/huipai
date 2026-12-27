#!/usr/bin/env bash
# 把暗房编译成电脑上能跑的 dark：bash tools/lab/make.sh [放到哪]
set -e
cd "$(dirname "$0")"
S=../../app/src/main/cpp
${CXX:-g++} -std=c++20 -O3 -march=native -ffast-math -Wall -Wextra -I$S dark.cpp $S/{base,color,merge,light,finish}.cpp -o "${1:-/tmp/dark}" -lpthread
