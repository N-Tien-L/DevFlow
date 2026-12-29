package io.devflow.ai.internal.risk;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The AI module's own scheduling switch for the deadline-risk scan and the pace purge (T-037). Other modules enable
 * scheduling too; the annotation is idempotent, and declaring it here keeps the module self-contained.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class RiskSchedulingConfiguration {
}
