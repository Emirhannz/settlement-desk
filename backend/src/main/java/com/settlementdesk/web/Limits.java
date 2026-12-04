package com.settlementdesk.web;

import org.springframework.http.ResponseEntity;

import java.util.List;

final class Limits {
    static int limit(int value) {
        if (value < 1 || value > 200) {
            throw new IllegalArgumentException("Sayfa boyutu 1 ile 200 arasında olmalı.");
        }
        return value;
    }

    static int offset(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Sayfa başlangıcı sıfır veya pozitif olmalı.");
        }
        return value;
    }

    static <T> ResponseEntity<List<T>> page(List<T> rows, int limit, int offset) {
        if (rows.size() > limit) {
            return ResponseEntity.ok().header("X-Next-Offset", Long.toString((long) offset + limit))
                .body(rows.subList(0, limit));
        }
        return ResponseEntity.ok(rows);
    }

    private Limits() {}
}
