#!/bin/sh
# Writes one line per day to counts.jsonl: how often each file of each release was downloaded so far.
# Runs once a day on GitHub (.github/workflows/counts.yml on master). A second run on one day replaces that day's line.
set -eu
cd "$(dirname "$0")"
counts() {
    gh api "repos/dreed47/$1/releases?per_page=100" |
        jq -c '[.[] | select(.draft | not) | {key: .tag_name, value: ([.assets[] | {key: .name, value: .download_count}] | from_entries)}] | from_entries'
}
day=$(date -u +%F)
me=$(counts iptv-me)
manager=$(counts iptv-manager)
line=$(jq -nc --arg day "$day" --argjson me "$me" --argjson manager "$manager" '{day: $day, "iptv-me": $me, "iptv-manager": $manager}')
touch counts.jsonl
{ grep -v "^{\"day\":\"$day\"" counts.jsonl || true; echo "$line"; } > counts.new
mv counts.new counts.jsonl
