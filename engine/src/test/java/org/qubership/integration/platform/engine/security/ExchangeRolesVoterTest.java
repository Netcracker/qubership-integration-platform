package org.qubership.integration.platform.engine.security;

import org.apache.camel.Exchange;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.util.DevModeUtil;
import org.springframework.security.access.AccessDecisionVoter;
import org.springframework.security.access.vote.RoleVoter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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

    @Test
    void authorizeGrantsUserWithRequiredRole() {
        assertTrue(authorize(exchangeWithRoles("ROLE_ADMIN"), userWithRole("ROLE_ADMIN"), false));
    }

    @Test
    void authorizeDeniesUserWithAnotherRole() {
        assertFalse(authorize(exchangeWithRoles("ROLE_ADMIN"), userWithRole("ROLE_USER"), false));
    }

    @Test
    void authorizeRemovesPolicyFromExchangeExactlyOnce() {
        Exchange exchange = exchangeWithRoles("ROLE_ADMIN");

        assertFalse(authorize(exchange, userWithRole("ROLE_USER"), false));
        verify(exchange, times(1)).getProperty(Properties.RBAC_ACCESS_POLICY, CipSecurityAccessPolicy.class);
        verify(exchange, times(1)).removeProperty(Properties.RBAC_ACCESS_POLICY);
    }

    @Test
    void authorizeDeniesNullAuthenticationWhenRolesAreRequired() {
        assertFalse(authorize(exchangeWithRoles("ROLE_ADMIN"), null, false));
    }

    @Test
    void authorizeGrantsWhenRoleListIsEmpty() {
        assertTrue(authorize(exchangeWithRoles(), userWithRole("ROLE_USER"), false));
    }

    @Test
    void authorizeGrantsWithoutPolicy() {
        assertTrue(authorize(mock(Exchange.class), userWithRole("ROLE_USER"), false));
    }

    @Test
    void authorizeGrantsInDevelopmentMode() {
        assertTrue(authorize(exchangeWithRoles("ROLE_ADMIN"), userWithRole("ROLE_USER"), true));
    }

    private static boolean authorize(Exchange exchange, Authentication authentication, boolean devMode) {
        DevModeUtil devModeUtil = mock(DevModeUtil.class);
        when(devModeUtil.isDevMode()).thenReturn(devMode);
        return new ExchangeRolesVoter(new RoleVoter(), devModeUtil)
                .authorize(() -> authentication, exchange)
                .isGranted();
    }

    private static Exchange exchangeWithRoles(String... roles) {
        Exchange exchange = mock(Exchange.class);
        when(exchange.getProperty(Properties.RBAC_ACCESS_POLICY, CipSecurityAccessPolicy.class))
                .thenReturn(CipSecurityAccessPolicy.fromStrings(List.of(roles)));
        return exchange;
    }

    private static Authentication userWithRole(String role) {
        return new UsernamePasswordAuthenticationToken("user", "password",
                List.of(new SimpleGrantedAuthority(role)));
    }

}
