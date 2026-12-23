#!/usr/bin/env bash
# Retakes the README's stills and the website's clips, and says which no longer look like the app.
#   scripts/showcase.sh                     check them all
#   scripts/showcase.sh lyrics queue        only these
#   scripts/showcase.sh --update [NAME…]    refilm what's changed (or what's named) into docs/
# More in scripts/showcase/README.md.
exec python3 "$(dirname "$0")/showcase/run.py" "$@"
