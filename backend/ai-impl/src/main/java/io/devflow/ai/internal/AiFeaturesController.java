package io.devflow.ai.internal;

import io.devflow.ai.api.AiFeatures;
import io.devflow.ai.internal.config.AiProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tells a signed-in client which redesigned features are on. Names no workspace, so there is no membership to check. */
@RestController
@RequestMapping("/api/v1/ai")
public class AiFeaturesController {
    private final AiProperties properties;

    public AiFeaturesController(AiProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/features")
    public AiFeatures features() {
        return new AiFeatures(properties.getProjectAsk().isEnabled(), properties.getTaskHelp().isEnabled(),
                properties.getPlanning().isEnabled(), properties.getRiskLabels().isEnabled());
    }
}
