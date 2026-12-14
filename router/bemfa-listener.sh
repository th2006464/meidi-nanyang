#!/bin/sh
set -eu

profile=/etc/meidi-nanyang/profile.json
case "${1:-}" in
    --apply|--observe) mode=$1 ;;
    *) exit 2 ;;
esac

handle_messages() {
    while IFS=' ' read -r topic message; do
        case "$message" in
            on|'{"on":true}') ;;
            *) continue ;;
        esac
        case "$topic" in
            heater43006) temperature=43 ;;
            heater44006) temperature=44 ;;
            heater46006) temperature=46 ;;
            *) continue ;;
        esac
        if [ "$mode" = --observe ]; then
            echo "Would set target to $temperature C"
            continue
        fi
        key=$(jsonfilter -i "$profile" -e '@.http_key')
        if result=$(printf 'header = "Authorization: Bearer %s"\n' "$key" |
            curl -fsS --max-time 14 -K - -X POST \
                "http://192.168.8.1:8765/cgi-bin/heater?temperature=$temperature") &&
            [ "$result" = '成功' ]; then
            echo "Verified target $temperature C"
        else
            echo "Target $temperature C failed" >&2
        fi
    done
}

if [ "${2:-}" = --stdin ] && [ "$mode" = --observe ]; then
    handle_messages
    exit
fi

export XDG_CONFIG_HOME=/etc/meidi-nanyang/bemfa
[ -s "$XDG_CONFIG_HOME/mosquitto_sub" ] || exit 1
runtime=$(mktemp -d)
trap 'rm -rf "$runtime"' EXIT
mkfifo "$runtime/messages"
/usr/bin/mosquitto_sub -h bemfa.com -p 9503 \
    --cafile /etc/ssl/certs/ca-certificates.crt -R -F '%t %p' \
    -t heater43006 -t heater44006 -t heater46006 >"$runtime/messages" &
subscriber=$!
trap 'kill "$subscriber" 2>/dev/null || true; exit 0' INT TERM
handle_messages <"$runtime/messages"
wait "$subscriber"
