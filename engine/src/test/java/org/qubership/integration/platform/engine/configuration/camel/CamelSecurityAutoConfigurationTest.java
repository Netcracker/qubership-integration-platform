package org.qubership.integration.platform.engine.configuration.camel;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.security.ExchangeRolesVoter;
import org.qubership.integration.platform.engine.util.DevModeUtil;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.access.AccessDecisionManager;
import org.springframework.security.access.vote.RoleVoter;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

class CamelSecurityAutoConfigurationTest {
    @Test
    void exposesLegacyBeansToDownstreamPolicy() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DevModeUtil.class, () -> mock(DevModeUtil.class));
            context.register(CamelSecurityAutoConfiguration.class, ExchangeRolesVoter.class);
            context.registerBean(DownstreamPolicy.class);
            context.refresh();

            DownstreamPolicy policy = context.getBean(DownstreamPolicy.class);
            assertSame(context.getBean("roleVoter"), policy.roleVoter);
            assertSame(context.getBean("exchangeRbacAccessDecisionManager"), policy.manager);
            assertNotNull(policy.manager);
        }
    }

    static class DownstreamPolicy {
        final RoleVoter roleVoter;
        final AccessDecisionManager manager;

        DownstreamPolicy(RoleVoter roleVoter, AccessDecisionManager manager) {
            this.roleVoter = roleVoter;
            this.manager = manager;
        }
    }
}
