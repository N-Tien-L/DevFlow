# Sourced by the rehearsals and the demo. Each function writes generated files into one private directory.

# Everything that compose.split.yml mounts.
new_stack_secrets() {
    local dir=$1 broker_pass
    for secret in admin {auth,board,gitci,ai,notification}_{runtime,migration} internal_hmac; do
        openssl rand -hex 32 > "$dir/$secret"
    done
    broker_pass=$(openssl rand -hex 32)
    printf 'default_user = devflow\ndefault_pass = %s\n' "$broker_pass" > "$dir/broker"
    printf '%s\n' "$broker_pass" > "$dir/broker_password"
    printf 'requirepass %s\n' "$(openssl rand -hex 32)" > "$dir/cache"
    openssl rand -base64 32 > "$dir/gitci_key"
    new_auth_secrets "$dir"
}

# A self-signed certificate for compose.split.web.yml.
new_edge_certificate() {
    local dir=$1 host=$2
    openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -noenc -days 90 -subj "/CN=$host" \
        -addext "subjectAltName=DNS:$host" -addext 'extendedKeyUsage=serverAuth' \
        -keyout "$dir/tls_privkey" -out "$dir/tls_fullchain" 2>/dev/null
}

# compose.split.web.yml mounts it. Empty means no AI provider; the operator writes a key into it later.
add_ai_secret() {
    [[ -e "$1/ai_provider_key" ]] || install -m 0444 /dev/null "$1/ai_provider_key"
}

new_auth_secrets() {
    local dir=$1
    openssl genpkey -algorithm ED25519 -outform DER -out "$dir/auth_jwt_private"
    openssl pkey -inform DER -in "$dir/auth_jwt_private" -pubout -outform DER -out "$dir/auth_jwt_public"
    openssl rand -hex 32 > "$dir/auth_turnstile"
    openssl rand -hex 32 > "$dir/auth_github_client"
    printf 'mfa-1=%s\n' "$(openssl rand -base64 32)" > "$dir/auth_mfa_keys"
}
