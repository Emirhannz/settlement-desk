package com.settlementdesk.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    @GetMapping("/csrf")
    Token csrf(CsrfToken token) {
        return new Token(token.getToken(), token.getHeaderName());
    }

    @GetMapping("/session")
    Session session(Authentication auth) {
        return new Session(auth.getName(), auth.getAuthorities().stream()
            .map(authority -> authority.getAuthority().replaceFirst("^ROLE_", "")).toList());
    }

    record Token(String token, String headerName) {}
    record Session(String username, List<String> roles) {}
}
