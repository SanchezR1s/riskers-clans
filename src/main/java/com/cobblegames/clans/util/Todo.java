package com.cobblegames.clans.util;

/** Marks scaffold stubs. Every stub body is `throw Todo.of("module")`; NodeRuntime logs a stubbed module once and keeps booting. */
public final class Todo {
    private Todo() {}
    public static UnsupportedOperationException of(String module) {
        return new UnsupportedOperationException("RiskersClans: module '" + module + "' is a scaffold stub");
    }
}
