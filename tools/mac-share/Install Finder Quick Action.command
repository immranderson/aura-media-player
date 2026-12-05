#!/bin/sh
cd "$(dirname "$0")" || exit 1
exec /usr/bin/python3 finder_action.py --install
