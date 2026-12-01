package org.qubership.integration.platform.engine.security;

import org.apache.camel.Exchange;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.util.DevModeUtil;
import org.springframework.security.access.AccessDecisionVoter;
import org.springframework.security.access.vote.RoleVoter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExchangeRolesVoterTest {
    @Test
    void votesOnPolicyAndRemovesItFromExchange() {
        RoleVoter roleVoter = new RoleVoter();
        roleVoter.setRolePrefix("ROLE_");
        ExchangeRolesVoter voter = new ExchangeRolesVoter(roleVoter, mock(DevModeUtil.class));
        Exchange exchange = mock(Exchange.class);
        CipSecurityAccessPolicy policy = CipSecurityAccessPolicy.fromStrings(List.of("ROLE_ADMIN"));
        when(exchange.getProperty(Properties.RBAC_ACCESS_POLICY, CipSecurityAccessPolicy.class)).thenReturn(policy);
        var authentication = new UsernamePasswordAuthenticationToken("user", "password",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        assertEquals(AccessDecisionVoter.ACCESS_GRANTED, voter.vote(authentication, exchange, List.of()));
        assertEquals(AccessDecisionVoter.ACCESS_DENIED, voter.vote(null, exchange, List.of()));
        verify(exchange, org.mockito.Mockito.times(2)).removeProperty(Properties.RBAC_ACCESS_POLICY);
    }

    @Test
    void deniesNullAuthenticationEvenWithoutApplicableRoles() {
        RoleVoter roleVoter = new RoleVoter();
        roleVoter.setRolePrefix("ROLE_");
        ExchangeRolesVoter voter = new ExchangeRolesVoter(roleVoter, mock(DevModeUtil.class));
        Exchange exchange = mock(Exchange.class);
        when(exchange.getProperty(Properties.RBAC_ACCESS_POLICY, CipSecurityAccessPolicy.class))
                .thenReturn(CipSecurityAccessPolicy.fromStrings(List.of("OTHER")));

        assertEquals(AccessDecisionVoter.ACCESS_DENIED, voter.vote(null, exchange, List.of()));
    }

    @Test
    void grantsWithoutPolicyOrInDevelopmentMode() {
        DevModeUtil devMode = mock(DevModeUtil.class);
        ExchangeRolesVoter voter = new ExchangeRolesVoter(new RoleVoter(), devMode);
        Exchange exchange = mock(Exchange.class);
        assertEquals(AccessDecisionVoter.ACCESS_GRANTED, voter.vote(null, exchange, List.of()));

        when(exchange.getProperty(Properties.RBAC_ACCESS_POLICY, CipSecurityAccessPolicy.class))
                .thenReturn(CipSecurityAccessPolicy.fromStrings(List.of("ROLE_ADMIN")));
        when(devMode.isDevMode()).thenReturn(true);
        assertEquals(AccessDecisionVoter.ACCESS_GRANTED, voter.vote(null, exchange, List.of()));
    }

}
