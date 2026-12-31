#!/bin/sh
# The operator API, from the machine itself. Load the env file first, then call:
#
#   set -a; . /etc/sharecamera/server.env; set +a
#   sh deploy/admin.sh GET /admin/stats
#   sh deploy/admin.sh POST /admin/photos/<PHOTO_ID>/remove '{"reason":"..."}'
#
# The token is taken from ADMIN_TOKEN and handed to curl on standard input, so that it is
# never printed and never shows in the process list.
set -eu
# A trace would print the token.
set +x

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
    echo "usage: admin.sh GET|POST /admin/... ['{json body}']" >&2
    exit 2
fi
if [ -z "${ADMIN_TOKEN:-}" ]; then
    echo "admin.sh: ADMIN_TOKEN is empty; load the server's env file first" >&2
    exit 2
fi
method=$1
path=$2
case $path in
    /admin/*) ;;
    *)
        echo "admin.sh: the path has to start with /admin/" >&2
        exit 2
        ;;
esac

call() {
    printf 'header = "Authorization: Bearer %s"\n' "$ADMIN_TOKEN" |
        curl --config - --silent --show-error --globoff --request "$method" "$@" \
            "http://127.0.0.1:8080$path"
}

if [ "$#" -eq 3 ]; then
    response=$(call --header 'Content-Type: application/json' --data-raw "$3")
else
    response=$(call)
fi

if command -v jq >/dev/null 2>&1; then
    printf '%s\n' "$response" | jq .
else
    printf '%s\n' "$response"
fi
