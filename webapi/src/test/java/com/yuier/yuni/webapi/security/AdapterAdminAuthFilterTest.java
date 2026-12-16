package com.yuier.yuni.webapi.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdapterAdminAuthFilterTest {

    @Test
    void configuredTokenIsRequiredForAdapterManagementPaths() throws Exception {
        AdapterAdminAuthFilter filter = new AdapterAdminAuthFilter("admin-secret");
        MockHttpServletRequest missing = request("/admin/adapter/list", "10.0.0.8");
        MockHttpServletResponse missingResponse = new MockHttpServletResponse();
        MockFilterChain missingChain = new MockFilterChain();
        filter.doFilter(missing, missingResponse, missingChain);
        assertEquals(401, missingResponse.getStatus());
        assertNull(missingChain.getRequest());

        MockHttpServletRequest wrong = request("/admin/adapter/list", "10.0.0.8");
        wrong.addHeader("X-Admin-Token", "wrong");
        MockHttpServletResponse wrongResponse = new MockHttpServletResponse();
        filter.doFilter(wrong, wrongResponse, new MockFilterChain());
        assertEquals(401, wrongResponse.getStatus());

        MockHttpServletRequest correct = request("/admin/adapter/status", "10.0.0.8");
        correct.addHeader("Authorization", "Bearer admin-secret");
        MockHttpServletResponse correctResponse = new MockHttpServletResponse();
        MockFilterChain correctChain = new MockFilterChain();
        filter.doFilter(correct, correctResponse, correctChain);
        assertEquals(200, correctResponse.getStatus());
        assertNotNull(correctChain.getRequest());
    }

    @Test
    void unconfiguredTokenOnlyAcceptsLoopbackForAllAdminPathsUnlessPreflight() throws Exception {
        AdapterAdminAuthFilter filter = new AdapterAdminAuthFilter("");
        MockHttpServletRequest remote = request("/admin/adapter/delete", "10.0.0.8");
        MockHttpServletResponse remoteResponse = new MockHttpServletResponse();
        MockFilterChain remoteChain = new MockFilterChain();
        filter.doFilter(remote, remoteResponse, remoteChain);
        assertEquals(403, remoteResponse.getStatus());
        assertNull(remoteChain.getRequest());

        MockHttpServletRequest local = request("/admin/adapter/delete", "127.0.0.1");
        MockFilterChain localChain = new MockFilterChain();
        filter.doFilter(local, new MockHttpServletResponse(), localChain);
        assertNotNull(localChain.getRequest());

        MockHttpServletRequest otherPath = request("/admin/plugin/list", "10.0.0.8");
        MockFilterChain otherChain = new MockFilterChain();
        MockHttpServletResponse otherResponse = new MockHttpServletResponse();
        filter.doFilter(otherPath, otherResponse, otherChain);
        assertEquals(403, otherResponse.getStatus(), "所有管理接口使用同一访问控制");
        assertNull(otherChain.getRequest());

        MockHttpServletRequest nonAdmin = request("/api/dashboard/status", "10.0.0.8");
        MockFilterChain nonAdminChain = new MockFilterChain();
        filter.doFilter(nonAdmin, new MockHttpServletResponse(), nonAdminChain);
        assertNotNull(nonAdminChain.getRequest(), "非管理接口不由管理面过滤器接管");

        MockHttpServletRequest proxied = request("/admin/plugin/list", "127.0.0.1");
        proxied.addHeader("X-Forwarded-For", "203.0.113.8");
        MockHttpServletResponse proxiedResponse = new MockHttpServletResponse();
        MockFilterChain proxiedChain = new MockFilterChain();
        filter.doFilter(proxied, proxiedResponse, proxiedChain);
        assertEquals(403, proxiedResponse.getStatus(), "代理到回环的请求不能绕过本机限制");
        assertNull(proxiedChain.getRequest());

        MockHttpServletRequest preflight = request("/admin/adapter/update", "10.0.0.8");
        preflight.setMethod("OPTIONS");
        MockFilterChain preflightChain = new MockFilterChain();
        filter.doFilter(preflight, new MockHttpServletResponse(), preflightChain);
        assertNotNull(preflightChain.getRequest());
        assertTrue(preflightChain.getRequest() == preflight);
    }

    private static MockHttpServletRequest request(String uri, String remoteAddress) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setRequestURI(uri);
        request.setRemoteAddr(remoteAddress);
        return request;
    }
}
