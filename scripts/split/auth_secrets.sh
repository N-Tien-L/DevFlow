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
    add_storage_secrets "$dir"
}

# The key pair of attachment storage. An existing file stays, so this also completes an older demo state.
add_storage_secrets() {
    local dir=$1 name
    for name in storage_access_key storage_secret_key; do
        [[ -s "$dir/$name" ]] && continue
        # MinIO accepts at most 40 characters for a secret key.
        rm -f "$dir/$name.new"
        openssl rand -hex "$([[ $name == storage_access_key ]] && echo 16 || echo 20)" > "$dir/$name.new"
        chmod 0444 "$dir/$name.new"
        mv -f "$dir/$name.new" "$dir/$name"
    done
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

# compose.split.web.yml mounts it. Notification encrypts the stored chat webhook addresses with it. An existing key
# stays, because the stored addresses are lost without it.
add_chat_secret() {
    [[ -s "$1/chat_webhook_key" ]] && return
    rm -f "$1/chat_webhook_key.new"
    openssl rand -base64 32 > "$1/chat_webhook_key.new"
    chmod 0444 "$1/chat_webhook_key.new"
    mv -f "$1/chat_webhook_key.new" "$1/chat_webhook_key"
}

# compose.split.metrics.yml mounts it. An existing password stays.
add_grafana_secret() {
    [[ -s "$1/grafana_admin_password" ]] && return
    rm -f "$1/grafana_admin_password.new"
    openssl rand -hex 24 > "$1/grafana_admin_password.new"
    chmod 0444 "$1/grafana_admin_password.new"
    mv -f "$1/grafana_admin_password.new" "$1/grafana_admin_password"
}

new_auth_secrets() {
    local dir=$1
    openssl genpkey -algorithm ED25519 -outform DER -out "$dir/auth_jwt_private"
    openssl pkey -inform DER -in "$dir/auth_jwt_private" -pubout -outform DER -out "$dir/auth_jwt_public"
    openssl rand -hex 32 > "$dir/auth_turnstile"
    openssl rand -hex 32 > "$dir/auth_github_client"
    printf 'mfa-1=%s\n' "$(openssl rand -base64 32)" > "$dir/auth_mfa_keys"
}
