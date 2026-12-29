package io.devflow.notification.internal;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.devflow.notification.api.NotificationDigestPreview;
import io.devflow.notification.api.NotificationMuteEntry;
import io.devflow.notification.api.NotificationPreferences;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.Channel;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationPreferenceStore.MuteTarget;
import io.devflow.notification.internal.NotificationPreferenceStore.Scope;
import io.devflow.notification.internal.NotificationRateLimiter.Quota;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationSettingsController {
    private final NotificationSettingsService settings;
    private final Function<UUID, NotificationDigestPreview> preview;
    private final NotificationRateLimiter limiter;
    private final BiFunction<UUID, UUID, List<NotificationMuteEntry>> muteList;
    private final BiFunction<UUID, MuteTarget, NotificationSettingsService.MuteStatus> muteQuery;
    private final MuteMutation muteMutation;

    @org.springframework.beans.factory.annotation.Autowired
    public NotificationSettingsController(NotificationSettingsService settings, NotificationDigests digests,
            NotificationRateLimiter limiter) {
        this(settings, digests::preview, limiter, settings::listMutes, settings::muteStatus, settings::mute);
    }

    NotificationSettingsController(NotificationSettingsService settings,
            Function<UUID, NotificationDigestPreview> preview, NotificationRateLimiter limiter,
            BiFunction<UUID, UUID, List<NotificationMuteEntry>> muteList,
            BiFunction<UUID, MuteTarget, NotificationSettingsService.MuteStatus> muteQuery,
            MuteMutation muteMutation) {
        this.settings = settings;
        this.preview = preview;
        this.limiter = limiter;
        this.muteList = muteList;
        this.muteQuery = muteQuery;
        this.muteMutation = muteMutation;
    }

    @FunctionalInterface
    interface MuteMutation {
        void apply(UUID user, MuteTarget target, boolean muted);
    }

    @GetMapping("/preferences")
    public ResponseEntity<NotificationPreferences> preferences(Authentication authentication) {
        UUID user = userId(authentication, Quota.GENERAL);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.get(user));
    }

    @PutMapping("/preferences")
    public ResponseEntity<NotificationPreferences> preferences(Authentication authentication,
            @Valid @RequestBody PreferencesRequest request) {
        UUID user = userId(authentication, Quota.MUTATION);
        Map<Category, Channel> channels = new EnumMap<>(Category.class);
        for (Category category : Category.values()) {
            ChannelRequest channel = request.channels().get(category.name());
            if (channel == null) {
                throw new NotificationException(400, "Provide settings for all notification categories.");
            }
            channels.put(category, new Channel(channel.inApp(), EmailMode.valueOf(channel.email())));
        }
        var preferences = new NotificationPreferences(request.version(), request.zoneId(), request.digestTime(),
                Map.copyOf(channels), request.pushEnabled(), request.quietHoursEnabled(),
                request.quietHoursStart(), request.quietHoursEnd(), request.criticalBypassEnabled(),
                request.snoozeUntil(), request.emailLanguage());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(settings.replace(user, preferences, Boolean.TRUE.equals(request.clearSnooze())));
    }

    @GetMapping("/mutes")
    public ResponseEntity<List<NotificationMuteEntry>> mutes(Authentication authentication,
            @RequestParam(required = false) UUID workspaceId) {
        UUID user = userId(authentication, Quota.GENERAL);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(muteList.apply(user, workspaceId));
    }

    @GetMapping("/mute")
    public ResponseEntity<NotificationSettingsService.MuteStatus> mute(Authentication authentication,
            @RequestParam UUID workspaceId, @RequestParam Scope scope, @RequestParam UUID targetId) {
        UUID user = userId(authentication, Quota.GENERAL);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(muteQuery.apply(user, new MuteTarget(workspaceId, scope, targetId)));
    }

    @PostMapping("/mute")
    public ResponseEntity<Void> mute(Authentication authentication, @Valid @RequestBody MuteRequest request) {
        UUID user = userId(authentication, Quota.MUTATION);
        muteMutation.apply(user, new MuteTarget(request.workspaceId(), Scope.valueOf(request.scope()), request.targetId()),
                request.muted());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/digest/preview")
    public ResponseEntity<NotificationDigestPreview> preview(Authentication authentication) {
        UUID user = userId(authentication, Quota.PREVIEW);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preview.apply(user));
    }

    private UUID userId(Authentication authentication, Quota quota) {
        UUID user = NotificationController.authenticatedUser(authentication);
        limiter.check(user, quota);
        return user;
    }

    public record PreferencesRequest(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max = 100) String zoneId,
            @NotNull @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String digestTime,
            @NotNull @Size(min = 5, max = 5) Map<String, @NotNull @Valid ChannelRequest> channels,
            Boolean pushEnabled,
            Boolean quietHoursEnabled,
            @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String quietHoursStart,
            @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String quietHoursEnd,
            Boolean criticalBypassEnabled,
            Instant snoozeUntil,
            Boolean clearSnooze,
            @Pattern(regexp = "vi|en") String emailLanguage) {
        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Unexpected notification preference field");
        }
    }

    public record ChannelRequest(@NotNull Boolean inApp, @NotNull @Pattern(regexp = "OFF|IMMEDIATE|DAILY") String email) {
        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Unexpected notification channel field");
        }
    }

    public record MuteRequest(@NotNull UUID workspaceId, @NotNull @Pattern(regexp = "WORKSPACE|BOARD|TASK") String scope,
            @NotNull UUID targetId, @NotNull Boolean muted) {
        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Unexpected notification mute field");
        }
    }
}
