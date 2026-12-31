"""Shared origin checks for split Compose and QA provider requests."""
import ipaddress
import re

dns_name = re.compile(r'(?=.{4,100}$)([a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?\.)+[a-z]{2,24}')
base_path = re.compile(r'(?!.*/v1/?$)(/[A-Za-z0-9._-]{1,31}){0,3}')


def public_origin(value):
    origin = re.fullmatch(r'https://([^:/?#@]+)(?::([0-9]{1,5}))?', value)
    return origin is not None and dns_name.fullmatch(origin[1]) is not None \
        and (origin[2] is None or 0 < int(origin[2]) < 65536)


def reviewed_ai_url(value):
    """The provider key travels to this address: over TLS, or in clear text to a private address only."""
    private = re.fullmatch(r'http://([0-9.]{7,15}):([1-9][0-9]{1,4})', value)
    if private:
        try:
            address = ipaddress.IPv4Address(private[1])
        except ValueError:
            return False
        return int(private[2]) < 65536 and any(address in ipaddress.ip_network(block) for block in
                                               ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16'))
    parts = re.fullmatch(r'(https://[^/]+)(/.*)?', value)
    return parts is not None and public_origin(parts[1]) and base_path.fullmatch(parts[2] or '') is not None
