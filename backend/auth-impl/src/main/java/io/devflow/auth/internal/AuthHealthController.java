package io.devflow.auth.internal;

import io.devflow.auth.internal.mfa.MfaKeyReadiness;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Per-module health check. Aggregated application health lives at /actuator/health. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthHealthController {

    private final MfaKeyReadiness readiness;

    AuthHealthController(MfaKeyReadiness readiness) {
        this.readiness = readiness;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        boolean ready = readiness.isMfaReady();
        return ResponseEntity.status(ready ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("module", "auth", "status", ready ? "UP" : "DOWN"));
    }
}
