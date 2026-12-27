package io.devflow.split.auth;

import static io.devflow.split.contract.auth.SplitAuthHeaders.*;
import static io.devflow.split.contract.auth.SplitJwtVerificationResult.*;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.devflow.auth.internal.security.SessionTokenCodec;
import io.devflow.split.contract.auth.SplitJwtClaims;
import io.devflow.split.contract.auth.SplitJwtKeyRecord;
import io.devflow.split.contract.auth.SplitJwtVerificationResult;
import io.devflow.split.contract.auth.SplitJwtVerifier;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** The Auth-owned signer and its verification key ring. Public descriptors never contain the signing key. */
public final class AsymmetricSplitJwtVerifier implements SplitJwtVerifier, SessionTokenCodec {
    private static final String ALG = "EdDSA";
    private static final String JCA_ALG = "Ed25519";
    public static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    private static final int MAX_TOKEN_LENGTH = 4096;
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-]+");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

    private final KeyRing keys;
    private final Consumer<SplitJwtClaims> onIssue;

    /** SPI instances share one local signer and session state. */
    public AsymmetricSplitJwtVerifier() {
        this(DefaultKeys.INSTANCE, LocalSplitAuthState.SHARED::register);
    }

    /** Starts an independent Auth signer with an Auth-owned key pair. */
    public AsymmetricSplitJwtVerifier(Clock clock, String initialKeyId, KeyPair initialKey) {
        this(new KeyRing(clock, initialKeyId, initialKey), claims -> {});
    }

    public static AsymmetricSplitJwtVerifier fromKeyFiles(Clock clock, String keyId,
                                                        String privateFile, String publicFile) {
        if (privateFile == null && publicFile == null && keyId == null) {
            return new AsymmetricSplitJwtVerifier(clock, "ephemeral", generateKeyPair());
        }
        if (privateFile == null || publicFile == null || keyId == null || keyId.isBlank()) {
            throw new IllegalStateException("Split signing requires both DER key files and a key ID");
        }
        try {
            var keys = KeyFactory.getInstance(JCA_ALG);
            var publicKey = keys.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(Path.of(publicFile))));
            var privateKey = keys.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of(privateFile))));
            return new AsymmetricSplitJwtVerifier(clock, keyId, new KeyPair(publicKey, privateKey));
        } catch (GeneralSecurityException | IOException failure) {
            throw new IllegalStateException("Cannot load split signing keys");
        }
    }

    private AsymmetricSplitJwtVerifier(KeyRing keys, Consumer<SplitJwtClaims> onIssue) {
        this.keys = keys;
        this.onIssue = onIssue;
    }

    @Override
    public String issueAccessToken(UUID userId, String email, int tokenVersion, UUID sessionId, Instant now) {
        return issueToken(userId, email, tokenVersion, sessionId, UUID.randomUUID(), now, now.plus(ACCESS_TTL),
                TOKEN_TYPE_ACCESS);
    }

    @Override
    public String generateAccessToken(UUID userId, String email, int tokenVersion, UUID familyId) {
        return issueAccessToken(userId, email, tokenVersion, Objects.requireNonNull(familyId), keys.clock.instant());
    }

    @Override
    public String generateRefreshToken(UUID userId, String email, int tokenVersion, UUID jti,
                                       Instant issuedAt, Instant expiresAt) {
        return issueToken(userId, email, tokenVersion, null, jti, issuedAt, expiresAt, TOKEN_TYPE_REFRESH);
    }

    @Override
    public RefreshClaims parseRefresh(String token) {
        var verified = verifyToken(token, keys.clock.instant(), TOKEN_TYPE_REFRESH);
        if (!verified.valid()) {
            return null;
        }
        var claims = verified.claims();
        return new RefreshClaims(claims.userId(), claims.jti(), claims.tokenVersion());
    }

    private String issueToken(UUID userId, String email, int tokenVersion, UUID sessionId, UUID jti,
                              Instant issuedAt, Instant expiresAt, String tokenType) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(jti, "jti");
        if (tokenVersion < 0) {
            throw new IllegalArgumentException("tokenVersion must be non-negative");
        }
        synchronized (keys) {
            Signer signer = keys.signer;
            if (signer == null) {
                throw new IllegalStateException("No active split signing key");
            }
            ObjectNode header = JSON.createObjectNode().put(JWT_HEADER_ALG, ALG).put(JWT_HEADER_KID, signer.id());
            ObjectNode claims = JSON.createObjectNode()
                    .put(CLAIM_SUB, userId.toString())
                    .put(CLAIM_EMAIL, email)
                    .put(CLAIM_ISS, SPLIT_ISSUER)
                    .put(CLAIM_AUD, SPLIT_AUDIENCE)
                    .put(CLAIM_TYPE, tokenType)
                    .put(CLAIM_TOKEN_VERSION, tokenVersion)
                    .put(CLAIM_JTI, jti.toString())
                    .put(CLAIM_IAT, issuedAt.getEpochSecond())
                    .put(CLAIM_EXP, expiresAt.getEpochSecond());
            if (sessionId != null) {
                claims.put(CLAIM_SESSION_ID, sessionId.toString());
            }

            try {
                String signingInput = encode(header) + "." + encode(claims);
                String token = signingInput + "." + BASE64URL.encodeToString(sign(signer.key(), ascii(signingInput)));
                if (TOKEN_TYPE_ACCESS.equals(tokenType)) {
                    onIssue.accept(new SplitJwtClaims(userId, email, SPLIT_ISSUER, SPLIT_AUDIENCE, tokenType,
                            tokenVersion, sessionId, jti, signer.id(), ALG,
                            Instant.ofEpochSecond(issuedAt.getEpochSecond()), Instant.ofEpochSecond(expiresAt.getEpochSecond())));
                }
                return token;
            } catch (IOException | GeneralSecurityException failure) {
                throw new IllegalStateException("Cannot issue split session token", failure);
            }
        }
    }

    @Override
    public SplitJwtVerificationResult verifyAccessToken(String rawToken, Instant now) {
        return verifyToken(rawToken, now, TOKEN_TYPE_ACCESS);
    }

    private SplitJwtVerificationResult verifyToken(String rawToken, Instant now, String tokenType) {
        Objects.requireNonNull(now, "now");
        if (rawToken == null || rawToken.length() > MAX_TOKEN_LENGTH) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
        String[] parts = rawToken.split("\\.", -1);
        if (parts.length != 3 || !SEGMENT.matcher(parts[0]).matches() || !SEGMENT.matcher(parts[1]).matches()) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
        try {
            JsonNode header = JSON.readTree(decode(parts[0]));
            if (header == null || !header.isObject()) {
                return rejected(401, CODE_INVALID_TOKEN);
            }
            String alg = header.path(JWT_HEADER_ALG).textValue();
            if (!ALG.equals(alg) || !ALLOWED_ASYMMETRIC_ALGORITHMS.contains(alg)) {
                return rejected(401, CODE_UNSUPPORTED_ALGORITHM);
            }
            if (header.has("crit") || header.has("b64")) {
                return rejected(401, CODE_INVALID_TOKEN);
            }
            String kid = header.path(JWT_HEADER_KID).textValue();
            PublicKey key = keys.verificationKey(kid);
            if (key == null) {
                return rejected(401, CODE_UNKNOWN_KEY);
            }
            byte[] signature = decode(parts[2]);
            if (signature.length != 64 || !verify(key, ascii(parts[0] + "." + parts[1]), signature)) {
                return rejected(401, CODE_INVALID_TOKEN);
            }
            return validateClaims(JSON.readTree(decode(parts[1])), kid, now, tokenType);
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | DateTimeException malformed) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
    }

    private static SplitJwtVerificationResult validateClaims(JsonNode claims, String kid, Instant now,
                                                             String tokenType) {
        if (claims == null || !claims.isObject()
                || !SPLIT_ISSUER.equals(claims.path(CLAIM_ISS).textValue())
                || !SPLIT_AUDIENCE.equals(claims.path(CLAIM_AUD).textValue())
                || !tokenType.equals(claims.path(CLAIM_TYPE).textValue())) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
        Instant expiresAt = timestamp(claims.path(CLAIM_EXP));
        if (!now.isBefore(expiresAt)) {
            return rejected(401, CODE_TOKEN_EXPIRED);
        }
        Instant issuedAt = timestamp(claims.path(CLAIM_IAT));
        JsonNode notBefore = claims.path("nbf");
        if (issuedAt.isAfter(now) || !expiresAt.isAfter(issuedAt)
                || (!notBefore.isMissingNode() && now.isBefore(timestamp(notBefore)))) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
        JsonNode session = claims.path(CLAIM_SESSION_ID);
        UUID familyId = null;
        if (TOKEN_TYPE_ACCESS.equals(tokenType)) {
            if (session.isMissingNode() || session.isNull()) {
                return rejected(401, CODE_MISSING_SESSION_ID);
            }
            familyId = uuid(session);
        } else if (!session.isMissingNode()) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
        JsonNode version = claims.path(CLAIM_TOKEN_VERSION);
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 0) {
            return rejected(401, CODE_INVALID_TOKEN);
        }
        return accepted(new SplitJwtClaims(uuid(claims.path(CLAIM_SUB)), claims.path(CLAIM_EMAIL).textValue(),
                SPLIT_ISSUER, SPLIT_AUDIENCE, tokenType, version.intValue(), familyId,
                uuid(claims.path(CLAIM_JTI)), kid, ALG, issuedAt, expiresAt));
    }

    @Override
    public void rotateSigningKey(String newKeyId) {
        keys.rotate(newKeyId, generateKeyPair());
    }

    @Override
    public void revokeVerificationKey(String keyId) {
        keys.revoke(keyId);
    }

    @Override
    public List<SplitJwtKeyRecord> publicVerificationKeys() {
        return keys.descriptors();
    }

    private static Instant timestamp(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException("Invalid JWT timestamp");
        }
        return Instant.ofEpochSecond(value.longValue());
    }

    private static UUID uuid(JsonNode value) {
        if (!value.isTextual() || value.textValue().length() != 36) {
            throw new IllegalArgumentException("Invalid JWT UUID");
        }
        return UUID.fromString(value.textValue());
    }

    private static String encode(ObjectNode json) throws IOException {
        return BASE64URL.encodeToString(JSON.writeValueAsBytes(json));
    }

    private static byte[] decode(String value) {
        byte[] decoded = Base64.getUrlDecoder().decode(value);
        if (!BASE64URL.encodeToString(decoded).equals(value)) {
            throw new IllegalArgumentException("Invalid compact JWT encoding");
        }
        return decoded;
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static KeyPair generateKeyPair() {
        try {
            return KeyPairGenerator.getInstance(JCA_ALG).generateKeyPair();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Cannot generate split signing key", failure);
        }
    }

    private static byte[] sign(PrivateKey key, byte[] input) throws GeneralSecurityException {
        Signature signature = Signature.getInstance(JCA_ALG);
        signature.initSign(key);
        signature.update(input);
        return signature.sign();
    }

    private static boolean verify(PublicKey key, byte[] input, byte[] signed) throws GeneralSecurityException {
        Signature signature = Signature.getInstance(JCA_ALG);
        signature.initVerify(key);
        signature.update(input);
        return signature.verify(signed);
    }

    private static final class DefaultKeys {
        private static final KeyRing INSTANCE = new KeyRing(
                Clock.systemUTC(), UUID.randomUUID().toString(), generateKeyPair());
    }

    private record Signer(String id, PrivateKey key) {}

    private record VerificationKey(PublicKey key, Instant activatedAt, boolean active) {
        SplitJwtKeyRecord descriptor(String id, boolean signing) {
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, ascii("\n")).encodeToString(key.getEncoded())
                    + "\n-----END PUBLIC KEY-----\n";
            return new SplitJwtKeyRecord(id, ALG, pem, signing, active, activatedAt, Instant.MAX);
        }
    }

    private static final class KeyRing {
        private final Clock clock;
        private final Map<String, VerificationKey> publicKeys = new LinkedHashMap<>();
        private Signer signer;

        KeyRing(Clock clock, String id, KeyPair pair) {
            this.clock = Objects.requireNonNull(clock, "clock");
            byte[] challenge = ascii("devflow-split-auth signing key validation");
            try {
                if (!verify(pair.getPublic(), challenge, sign(pair.getPrivate(), challenge))) {
                    throw new IllegalArgumentException("Split signing key pair does not match");
                }
            } catch (GeneralSecurityException failure) {
                throw new IllegalArgumentException("Split signer requires an Ed25519 key pair", failure);
            }
            rotate(id, pair);
        }

        synchronized void rotate(String id, KeyPair pair) {
            if (id == null || id.isBlank() || publicKeys.containsKey(id)) {
                throw new IllegalArgumentException("Signing key ID must be new and non-blank");
            }
            publicKeys.put(id, new VerificationKey(pair.getPublic(), clock.instant(), true));
            signer = new Signer(id, pair.getPrivate());
        }

        synchronized void revoke(String id) {
            publicKeys.computeIfPresent(id, (keyId, entry) ->
                    new VerificationKey(entry.key(), entry.activatedAt(), false));
            if (signer != null && signer.id().equals(id)) {
                signer = null;
            }
        }

        synchronized PublicKey verificationKey(String id) {
            VerificationKey key = publicKeys.get(id);
            return key != null && key.active() ? key.key() : null;
        }

        synchronized List<SplitJwtKeyRecord> descriptors() {
            return publicKeys.entrySet().stream()
                    .map(entry -> entry.getValue().descriptor(entry.getKey(),
                            signer != null && signer.id().equals(entry.getKey())))
                    .toList();
        }
    }
}
