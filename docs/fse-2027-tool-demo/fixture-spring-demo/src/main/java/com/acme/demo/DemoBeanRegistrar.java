package com.acme.demo;

import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.core.env.Environment;

public class DemoBeanRegistrar implements BeanRegistrar {

    @Override
    public void register(BeanRegistry registry, Environment env) {
        if (env.matchesProfiles("audit")) {
            registry.registerBean("auditTrail", AuditTrailRecorder.class, spec -> spec.lazyInit());
        }
    }

    public static final class AuditTrailRecorder {
        public String label() {
            return "audit-enabled";
        }
    }
}
