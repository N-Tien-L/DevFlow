#!/usr/bin/env bash
# Validate supplied DNS and certificate files without opening ingress.
set -euo pipefail
if [[ $# != 4 ]]; then
    echo "Usage: $0 private-hostname private-ip leaf.pem intermediate-chain.pem" >&2
    exit 2
fi
python3 - "$1" "$2" <<'PY'
import ipaddress
import socket
import sys

host, ip = sys.argv[1:]
target = ipaddress.ip_address(ip)
if not any(target in ipaddress.ip_network(cidr) for cidr in
           ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', 'fc00::/7')):
    raise SystemExit("Expected a private test address")
addresses = {ipaddress.ip_address(item[4][0]) for item in socket.getaddrinfo(host, 443)}
if addresses != {target}:
    raise SystemExit("Unexpected DNS answer")
PY
openssl x509 -in "$3" -noout -checkend 86400
openssl verify -purpose sslserver -verify_hostname "$1" -untrusted "$4" "$3"
