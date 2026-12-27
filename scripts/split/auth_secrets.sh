# Sourced by the rehearsals. Writes the generated Auth keys that a disposable stack needs.
new_auth_secrets() {
    local dir=$1
    openssl genpkey -algorithm ED25519 -outform DER -out "$dir/auth_jwt_private"
    openssl pkey -inform DER -in "$dir/auth_jwt_private" -pubout -outform DER -out "$dir/auth_jwt_public"
    openssl rand -hex 32 > "$dir/auth_turnstile"
    openssl rand -hex 32 > "$dir/auth_github_client"
    printf 'mfa-1=%s\n' "$(openssl rand -base64 32)" > "$dir/auth_mfa_keys"
}
