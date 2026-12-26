package io.devflow.split.contract.auth;

import java.util.Set;

/**
 * Frozen internal auth, JWT signing/rotation, and budget constants shared by gateway,
 * service-auth, and service-board (design.md §2 and §5).
 */
public final class SplitAuthHeaders {

    public static final String HEADER_CORRELATION_ID = "X-DevFlow-Correlation-Id";
    public static final String HEADER_DEADLINE_EPOCH_MS = "X-DevFlow-Deadline-Epoch-Ms";
    public static final String HEADER_CALLER_SERVICE = "X-DevFlow-Caller-Service";
    public static final String HEADER_ACTOR_ASSERTION = "X-DevFlow-Actor-Assertion";
    public static final String HEADER_ASSERTION_ID = "X-DevFlow-Assertion-Id";

    public static final String JWT_HEADER_KID = "kid";
    public static final String JWT_HEADER_ALG = "alg";

    public static final String CLAIM_SUB = "sub";
    public static final String CLAIM_EMAIL = "email";
    public static final String CLAIM_ISS = "iss";
    public static final String CLAIM_AUD = "aud";
    public static final String CLAIM_EXP = "exp";
    public static final String CLAIM_IAT = "iat";
    public static final String CLAIM_JTI = "jti";
    public static final String CLAIM_TYPE = "type";
    public static final String CLAIM_TOKEN_VERSION = "tv";
    public static final String CLAIM_SESSION_ID = "sid";

    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_REFRESH = "refresh";
    public static final String SPLIT_ISSUER = "devflow-split-auth";
    public static final String SPLIT_AUDIENCE = "devflow-split-api";

    /** Split issuer uses asymmetric signing keys only; HS256 monolith secret and none are forbidden. */
    public static final Set<String> ALLOWED_ASYMMETRIC_ALGORITHMS = Set.of("EdDSA", "ES256", "RS256");

    public static final String PAT_PREFIX = "dfp_";

    /** design.md §5: No duplicate session store or 30-second positive cache on split auth decisions. */
    public static final long MAX_POSITIVE_CACHE_TTL_MS = 0L;

    /** design.md §2: Shared internal call deadline and connect timeout budgets. */
    public static final long INTERNAL_BUDGET_MS = 2_000L;
    public static final long INTERNAL_CONNECT_TIMEOUT_MS = 300L;
    public static final int MAX_BATCH_IDS = 100;
    public static final int MAX_EXCERPT_BYTES = 16_384;

    private SplitAuthHeaders() {
    }
}
