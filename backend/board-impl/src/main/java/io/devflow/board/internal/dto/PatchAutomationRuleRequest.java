package io.devflow.board.internal.dto;

import io.devflow.board.api.AutomationActionConfig;
import io.devflow.board.api.AutomationActionType;
import io.devflow.board.api.AutomationTriggerConfig;
import io.devflow.board.api.AutomationTriggerType;
import java.util.LinkedHashSet;
import java.util.Set;

/** PATCH DTO for board automation rule edits distinguishing omitted properties from explicit nulls (T-075). */
public final class PatchAutomationRuleRequest {

    private String name;
    private Boolean enabled;
    private AutomationTriggerType triggerType;
    private AutomationTriggerConfig triggerConfig;
    private AutomationActionType actionType;
    private AutomationActionConfig actionConfig;
    private final Set<String> suppliedFields = new LinkedHashSet<>();

    public void setName(String name) {
        suppliedFields.add("name");
        this.name = name;
    }

    public void setEnabled(Boolean enabled) {
        suppliedFields.add("enabled");
        this.enabled = enabled;
    }

    public void setTriggerType(AutomationTriggerType triggerType) {
        suppliedFields.add("triggerType");
        this.triggerType = triggerType;
    }

    public void setTriggerConfig(AutomationTriggerConfig triggerConfig) {
        suppliedFields.add("triggerConfig");
        this.triggerConfig = triggerConfig;
    }

    public void setActionType(AutomationActionType actionType) {
        suppliedFields.add("actionType");
        this.actionType = actionType;
    }

    public void setActionConfig(AutomationActionConfig actionConfig) {
        suppliedFields.add("actionConfig");
        this.actionConfig = actionConfig;
    }

    public String name() {
        return name;
    }

    public Boolean enabled() {
        return enabled;
    }

    public AutomationTriggerType triggerType() {
        return triggerType;
    }

    public AutomationTriggerConfig triggerConfig() {
        return triggerConfig;
    }

    public AutomationActionType actionType() {
        return actionType;
    }

    public AutomationActionConfig actionConfig() {
        return actionConfig;
    }

    public boolean hasName() {
        return suppliedFields.contains("name");
    }

    public boolean hasEnabled() {
        return suppliedFields.contains("enabled");
    }

    public boolean hasTriggerType() {
        return suppliedFields.contains("triggerType");
    }

    public boolean hasTriggerConfig() {
        return suppliedFields.contains("triggerConfig");
    }

    public boolean hasActionType() {
        return suppliedFields.contains("actionType");
    }

    public boolean hasActionConfig() {
        return suppliedFields.contains("actionConfig");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }
}
