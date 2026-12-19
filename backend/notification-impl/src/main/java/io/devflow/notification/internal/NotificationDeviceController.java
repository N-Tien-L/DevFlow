package io.devflow.notification.internal;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.devflow.notification.api.NotificationDeviceResponse;
import io.devflow.notification.internal.NotificationRateLimiter.Quota;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated endpoints for registering, listing (masked), and removing mobile Expo Push devices. */
@RestController
@RequestMapping("/api/v1/notifications/devices")
public class NotificationDeviceController {
    private final NotificationDeviceService devices;
    private final NotificationRateLimiter limiter;

    public NotificationDeviceController(NotificationDeviceService devices, NotificationRateLimiter limiter) {
        this.devices = devices;
        this.limiter = limiter;
    }

    @PostMapping
    public ResponseEntity<NotificationDeviceResponse> register(Authentication authentication,
            @Valid @RequestBody RegisterDeviceRequest request) {
        UUID user = userId(authentication, Quota.MUTATION);
        NotificationDeviceResponse response = devices.register(
                user, request.token(), DevicePlatform.valueOf(request.platform()), request.deviceName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    @GetMapping
    public ResponseEntity<List<NotificationDeviceResponse>> list(Authentication authentication) {
        UUID user = userId(authentication, Quota.GENERAL);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(devices.list(user));
    }

    @DeleteMapping("/{deviceId}")
    public ResponseEntity<Void> delete(Authentication authentication, @PathVariable UUID deviceId) {
        UUID user = userId(authentication, Quota.MUTATION);
        devices.delete(user, deviceId);
        return ResponseEntity.noContent().build();
    }

    private UUID userId(Authentication authentication, Quota quota) {
        UUID user = NotificationController.authenticatedUser(authentication);
        limiter.check(user, quota);
        return user;
    }

    public record RegisterDeviceRequest(
            @NotBlank @Size(max = 255)
            @Pattern(regexp = NotificationDeviceService.EXPO_TOKEN_REGEX)
            String token,
            @NotNull @Pattern(regexp = "IOS|ANDROID")
            String platform,
            @Size(max = 120)
            String deviceName) {

        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Unexpected notification device field");
        }

        @Override
        public String toString() {
            return "RegisterDeviceRequest[platform=" + platform
                    + ", token=" + NotificationDeviceService.maskToken(token) + "]";
        }
    }
}
