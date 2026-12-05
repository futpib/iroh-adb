#!/usr/bin/env bash
set -euo pipefail
if [[ $# != 1 ]]; then
    echo 'Usage: ADB_SERVER_PORT=5037 setup-adb.sh PHONE_SERIAL' >&2
    exit 2
fi
adb_args=(-P "${ADB_SERVER_PORT:-5037}" -s "$1")
listen_addrs=$(adb "${adb_args[@]}" shell getprop service.adb.listen_addrs | tr -d '\r')
if [[ -n $listen_addrs ]]; then
    echo "Keeping existing ADB listeners: $listen_addrs"
    echo 'Set the matching ADB port in the app. No device settings were changed.'
    exit 0
fi
port=$(adb "${adb_args[@]}" shell getprop service.adb.tcp.port | tr -d '\r')
if [[ -z $port ]]; then
    port=$(adb "${adb_args[@]}" shell getprop persist.adb.tcp.port | tr -d '\r')
fi
if [[ $port =~ ^[0-9]+$ ]] && ((port >= 1 && port <= 65535)); then
    echo "Keeping existing network ADB on port $port. Set this port in the app."
    exit 0
fi
adb "${adb_args[@]}" tcpip 5555
timeout 30 adb "${adb_args[@]}" wait-for-device
echo 'Network ADB is enabled on port 5555 for this boot, without root.'
echo 'Direct network ADB and Iroh can use the same listener. Repeat after reboot if the ROM does not restore it.'
